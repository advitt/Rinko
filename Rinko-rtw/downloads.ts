import { desktopButton, embeddedInstaller } from './desktop';
import { getLocale } from '@rintawa/bridge';
import { msg, put, t } from './i18n';
import { listReleases, origins, readJar, type Offer } from './releases';
import { setupInstaller } from './install';
import { encodeBytes, type Client, type AssetRef } from '@rintawa/bridge';

type Download = Pick<Offer,'size' | 'digest'> & { read: (progress: (n:number) => void) => Promise<Uint8Array> };

async function prepare(client: Client, file: Download, progress: (n: number) => void) {
  const handle = await client.request('asset-store.begin-upload', {
    name: null, mediaType: 'application/octet-stream', expectedSize: String(file.size),
  });
  let finished = false;
  try {
    const data = await file.read(progress);
    if (data.length !== file.size) throw Error('bad-payload');
    for (let i=0; i<data.length; i+=32768) {
      const bytes=data.subarray(i,i+32768);
      await client.request('asset-store.append-upload', { handle, bytes: encodeBytes(bytes) });
      progress(65 + Math.floor((i + bytes.length) * 35 / file.size));
    }
    const reference = await client.request('asset-store.finish-upload', { handle }) as AssetRef;
    finished = true;
    if (reference.digest !== file.digest || Number(reference.size) !== file.size)
      throw Error('bad-payload');
    return reference;
  } finally {
    if (!finished) await client.request('asset-store.cancel-upload', { handle }).catch(() => {});
  }
}

export function setupDownloads(client: Client) {
  const panel = document.getElementById('install')!;
  const picker = document.getElementById('release') as HTMLSelectElement;
  const setupVersion = document.getElementById('setup-version')!;
  const releaseLabel = document.querySelector<HTMLLabelElement>('label[for="release"]')!;
  const open = document.getElementById('open-installer') as HTMLButtonElement;
  const launch=document.getElementById('launch-installer') as HTMLButtonElement;
  const save=document.getElementById('save-installer') as HTMLButtonElement;
  const platform=document.getElementById('installer-os') as HTMLSelectElement;
  platform.value=/Linux/i.test(navigator.platform||navigator.userAgent)?'linux':'windows';
  const jar = document.getElementById('download-jar') as HTMLButtonElement;
  const label = document.getElementById('download-notice')!;
  const meter = document.getElementById('download-progress') as HTMLProgressElement;
  const more = document.getElementById('show-install') as HTMLButtonElement;
  const check = document.getElementById('check-releases') as HTMLButtonElement;
  const message = document.getElementById('release-note')!;
  let versions: Offer[] = [];
  let checkedOnce = false, selected = '', retryAt = 0;
  let checking = false, pendingAccess = 0;
  let working = false, expanded = false, found = false;
  const prepared = new Map<string,AssetRef>();
  const installer=setupInstaller(client,()=>versions[picker.selectedIndex],lock);
  const version=()=>versions[picker.selectedIndex]?.version || launch.dataset.defaultVersion || '';
  const cancelLaunch=desktopButton(client,panel,launch,version,label,lock);
  function platformLabel(){
    put(document.getElementById('setup-type')!,platform.value==='linux'?'JAR':'EXE');
  }
  platformLabel();
  platform.onchange=()=>{cancelLaunch();platformLabel();put(label,'');};
  function render(entries: Offer[]) {
    versions = entries;
    setupVersion.hidden = !!entries.length;
    releaseLabel.hidden = !entries.length;
    picker.replaceChildren();
    for (const offer of entries) {
      const version = offer.version.replace(/^0\.2\.83-/, '');
      picker.add(new Option('1.21.1  ·  ' + version + '  ·  ' + offer.channel, offer.version));
    }
    if (selected && entries.some(v => v.version === selected)) picker.value = selected;
    else selected = '';
    sizes();
  }
  function showWarning(code: string) {
    const deadline=retryAt>Date.now() ? retryAt : 0;
    const available = versions.some(v => v.id===0) ? 'fallback' : versions.length ? 'cached' : 'tryLater';
    put(message, () => {
      const reason = code!=='release-limit' ? t('githubOffline') : !deadline ? t('limit')
        : t('limitUntil',{time:new Date(deadline).toLocaleTimeString(getLocale(), {hour:'2-digit',minute:'2-digit',second:'2-digit'})});
      return reason+' '+t(available);
    });
  }

  async function refresh(manual: boolean, retry = false) {
    if (working || checking) return;
    if (retryAt > Date.now()) { showWarning('release-limit'); return; }
    checkedOnce = true;
    checking = true;
    lock(false);
    check.setAttribute('aria-busy','true');
    put(message, msg('checkingReleases'));
    try {
      const result = await listReleases(client, manual);
      render(result.entries);
      retryAt = result.retryAt ?? 0;
      if (result.warning) showWarning(result.warning);
      else put(message, versions.length ? '' : msg('noVersions'));
    } catch (error) {
      const code = error instanceof Error ? error.message : '';
      if (code === 'permission-required') {
        render([]);
        put(message, msg('allowGithub'));
        if (manual && !retry) {
          pendingAccess = Date.now() + 60000;
          await client.request('ui.request-permissions',{
            componentId:'backend',runtime:['http-request'],httpOrigins:origins,secretRead:[],
          }).catch(() => { pendingAccess = 0; put(message, msg('noGithub')); });
        }
      } else {
        if (code === 'release-forbidden') put(message, msg('listDenied'));
        else showWarning(code);
      }
    } finally {
      checking = false;
      lock(working);
      check.removeAttribute('aria-busy');
    }
  }
  check.onclick=()=>{ pendingAccess=0; void refresh(true); };
  client.onPermissionsChanged(()=>{
    if (pendingAccess>Date.now()) {
      pendingAccess = 0;
      setTimeout(()=>void refresh(true,true),0);
    }
  });
  function sizes() {
    installer.reset();
    const release = versions[picker.selectedIndex];
    put(document.getElementById('jar-size')!,release ? () => {
      const size = (release.size / 1048576).toLocaleString(getLocale(), { minimumFractionDigits:1,maximumFractionDigits:1 });
      return 'JAR · '+size+' '+t('mb');
    } : '');
    if (!working && label.dataset.state !== 'saved') put(label, '');
  }
  picker.onchange = () => { cancelLaunch(); selected = picker.value; label.dataset.state = ''; sizes(); lock(false); };
  function show(detected: boolean, running: boolean, discovering = false) {
    found = detected;
    panel.hidden = running || (found && !expanded && !working);
    if (!panel.hidden && !discovering && !working) {
      if (!checkedOnce) void refresh(false);
    }
    more.hidden = running || !found;
    put(more, panel.hidden ? msg('setupMod') : msg('hideSetup'));
    more.setAttribute('aria-expanded', String(!panel.hidden));
  }
  more.onclick = () => { expanded = !expanded; show(found,false); };

  function lock(value:boolean) {
    working=value;
    more.disabled=value;
    check.disabled=value || checking;
    open.disabled=save.disabled=launch.disabled=platform.disabled=value||checking;
    picker.disabled=jar.disabled=open.disabled||!versions.length;
    installer.enable(!jar.disabled,open.disabled);
  }
  async function download(desktop=false) {
    const offer=versions[picker.selectedIndex];
    if(working || checking || (!desktop&&!offer))return;
    cancelLaunch();
    const linux=platform.value==='linux';
    const suffix=document.documentElement.style.colorScheme==='dark'?'_dark':'';
    const name=desktop?'Rinko-Setup'+(linux?'-Linux':'')+(version()?'-'+version():'')+suffix+(linux?'.jar':'.exe'):
      'rinko-'+offer.version+'.jar';
    lock(true);
    label.dataset.state='';
    put(label, msg(desktop?'preparing':'downloading'));
    meter.hidden = false;
    meter.value = 0;
    let key = '';
    try {
      const file: Download = desktop?await embeddedInstaller(linux):{
        size:offer.size, digest:offer.digest, read:progress => readJar(client, offer, progress),
      };
      key = file.digest;
      const reference = prepared.get(key) ?? await prepare(client, file, n => { meter.value = n; });
      prepared.set(key,reference);
      meter.hidden = true;
      put(label, msg('confirmSave'));
      await client.request('ui.asset-download', {reference, name});
      for (;;) {
        const {status} = await client.request('ui.asset-download-status') as {status: string};
        if (status === 'pending') {
          await new Promise(resolve => setTimeout(resolve, 250));
          continue;
        }
        if (status === 'idle') put(label, msg('downloadCancelled'));
        else if (status === 'ready') {
          if(desktop) label.dataset.state='saved';
          put(label, desktop?msg(linux?'savedLinux':'savedWindows',{name}):msg('manualInstall'));
        } else {
          prepared.delete(key);
          put(label, msg('saveCancelled'));
        }
        break;
      }
    } catch (error) {
      label.dataset.state = 'error';
      if (error instanceof Error && error.message==='permission-required') {
        put(label, msg('downloadPermission'));
        await client.request('ui.request-permissions',{
          componentId:'backend',runtime:['http-request'],httpOrigins:origins,secretRead:[],
        }).catch(()=>{});
        return;
      }
      const code = (error as {code?:string})?.code;
      if (code === 'permission-denied' || code === 'forbidden') {
        put(label, msg('assetPermission'));
        await client.request('ui.request-permissions', {
          componentId:'panel', runtime:['asset-read','asset-import'], httpOrigins:[], secretRead:[],
        }).catch(() => {});
        return;
      }
      const reason = error instanceof Error ? error.message : '';
      if (desktop) put(label,msg('installerFailed'));
      else if (reason === 'unreachable')
        put(label, msg('githubConnection'));
      else if (reason === 'bad-payload' || reason === 'invalid-response')
        put(label, msg('verifyFailed'));
      else if (reason === 'release-limit')
        put(label, msg('jarLimit'));
      else if (reason === 'release-forbidden')
        put(label, msg('jarDenied'));
      else if (!prepared.has(key))
        put(label, msg('jarFailed'));
      else put(label, msg('saveFailed'));
    } finally {
      meter.hidden = true;
      lock(false);
      if (found && !panel.hidden) expanded = true;
    }
  }
  save.onclick=()=>void download(true);
  jar.onclick = () => void download();
  return show;
}
