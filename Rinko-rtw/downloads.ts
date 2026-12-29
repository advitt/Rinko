import { desktopButton, embeddedInstaller } from './desktop';
import { getLocale } from '@rintawa/bridge';
import { msg, put, t } from './i18n';
import { importUpdate, listReleases, readUpdate, origins, type Offer, type Update } from './releases';
import { setupInstaller } from './install';
import { encodeBytes, type Client, type AssetRef } from '@rintawa/bridge';

declare const RINKO_HUB_STANDALONE: boolean;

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
  const panel = document.getElementById('install') as HTMLDetailsElement;
  const picker = document.getElementById('release') as HTMLSelectElement;
  const setupVersion = document.getElementById('setup-version')!;
  const releaseLabel = document.querySelector<HTMLLabelElement>('label[for="release"]')!;
  const launch=document.getElementById('launch-installer') as HTMLButtonElement;
  const save=document.getElementById('save-installer') as HTMLButtonElement;
  const platform=document.getElementById('installer-os') as HTMLSelectElement;
  platform.value=/Linux/i.test(navigator.platform||navigator.userAgent)?'linux':'windows';
  const label = document.getElementById('download-notice')!;
  const meter = document.getElementById('download-progress') as HTMLProgressElement;
  const check = document.getElementById('check-releases') as HTMLButtonElement;
  const message = document.getElementById('release-note')!;
  const updates=document.getElementById('updates')!;
  const badge=document.getElementById('update-badge')!;
  const status=document.getElementById('update-status')!;
  const outcome=document.getElementById('update-result')!;
  const checkUpdates=document.querySelector<HTMLButtonElement>('#check-updates')!;
  const importButton=document.querySelector<HTMLButtonElement>('#import-update')!;
  const saveUpdate=document.querySelector<HTMLButtonElement>('#save-update')!;
  const current=document.documentElement.dataset.version ?? '';
  badge.textContent=current;
  updates.hidden=false;
  let available:Update[]=[];
  let imported='';
  function showUpdates(items:Update[]) {
    available=items;
    const next=items.find(item=>item.kind==='panel');
    const desktop=items.filter(item=>item.kind!=='panel').map(item=>
      (item.kind==='windows'?'Windows':'Linux')+' '+item.version).join(', ');
    updates.toggleAttribute('data-new',items.length>0);
    badge.textContent=next ? current+' → '+next.version : current;
    importButton.hidden=!next || next.digest===imported;
    saveUpdate.hidden=!next;
    put(status,()=>[next?t('availablePanel',{version:next.version}):t('noPanelUpdate'),
      desktop?t('availableSetup',{versions:desktop}):''].filter(Boolean).join(' '));
    if (!next || next.digest!==imported) put(outcome,'');
  }
  let versions: Offer[] = [];
  let checkedOnce = false, selected = '', retryAt = 0;
  let checking = false, pendingAccess = 0;
  let working = false, found = false, collapsed = false;
  const prepared = new Map<string,AssetRef>();
  const installer = typeof RINKO_HUB_STANDALONE !== 'undefined' && RINKO_HUB_STANDALONE
    ? undefined
    : setupInstaller(client,()=>versions[picker.selectedIndex],lock,()=>{
        cancelLaunch();
        label.dataset.state='';
        put(label,'');
      });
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
    resetSelection();
  }
  function showWarning(code: string) {
    const deadline=retryAt>Date.now() ? retryAt : 0;
    const available = versions.some(v => v.id===0) ? 'fallback' : versions.length ? 'cached' : 'tryLater';
    put(status,msg('githubOffline'));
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
    put(status,msg('checkingReleases'));
    try {
      const result = await listReleases(client, manual);
      render(result.entries);
      showUpdates(result.updates);
      retryAt = result.retryAt ?? 0;
      if (result.warning) showWarning(result.warning);
      else put(message, versions.length ? '' : msg('noVersions'));
    } catch (error) {
      const code = error instanceof Error ? error.message : '';
      if (code === 'permission-required') {
        render([]);
        showUpdates([]);
        put(status, msg('allowGithub'));
        put(message, msg('allowGithub'));
        if (manual && !retry) {
          pendingAccess = Date.now() + 60000;
          await client.request('ui.request-permissions',{
            componentId:'backend',runtime:['http-request'],httpOrigins:origins,secretRead:[],
          }).catch(() => { pendingAccess = 0; put(message, msg('noGithub')); });
        }
      } else {
        if (code === 'release-forbidden') {
          put(status,msg('listDenied'));
          put(message,msg('listDenied'));
        }
        else showWarning(code);
      }
    } finally {
      checking = false;
      lock(working);
      check.removeAttribute('aria-busy');
    }
  }
  checkUpdates.onclick=check.onclick=()=>{ pendingAccess=0; void refresh(true); };
  client.onPermissionsChanged(()=>{
    if (pendingAccess>Date.now()) {
      pendingAccess = 0;
      setTimeout(()=>void refresh(true,true),0);
    }
  });
  function resetSelection() {
    installer?.reset();
    if (!working && label.dataset.state !== 'saved') put(label, '');
  }
  picker.onchange = () => { cancelLaunch(); selected = picker.value; label.dataset.state = ''; resetSelection(); lock(false); };
  function checkIfVisible() {
    if (!panel.hidden && panel.open && !checkedOnce && !working) void refresh(false);
  }
  // Only change the default on a world transition. Discovery polls must not
  // reopen the section or hide an installation awaiting confirmation.
  panel.querySelector('summary')!.addEventListener('click',()=>{
    if (!found) collapsed=panel.open;
  });
  panel.ontoggle=()=>{
    if (!panel.open) cancelLaunch();
    checkIfVisible();
  };
  function show(detected:boolean, running:boolean, discovering=false) {
    if (found!==detected && !working && !installer?.visible) panel.open=!detected&&!collapsed;
    found=detected;
    panel.hidden=running;
    if (!discovering) checkIfVisible();
  }
  function lock(value:boolean) {
    working=value;
    checkUpdates.disabled=importButton.disabled=saveUpdate.disabled=check.disabled=value || checking;
    save.disabled=launch.disabled=platform.disabled=value||checking;
    picker.disabled=value||checking||!versions.length;
    installer?.enable(!picker.disabled);
  }
  function remote(item:Update):Download {
    return {...item,read:progress=>readUpdate(client,item,progress)};
  }
  async function saveAsset(file:Download,name:string,progress:(percent:number)=>void,ready:()=>void) {
    const reference=prepared.get(file.digest) ?? await prepare(client,file,progress);
    prepared.set(file.digest,reference);
    ready();
    await client.request('ui.asset-download',{reference,name});
    for (;;) {
      const {status}=await client.request('ui.asset-download-status') as {status:string};
      if (status==='ready' || status==='idle') return status;
      if (status!=='pending') { prepared.delete(file.digest); throw Error('save-failed'); }
      await new Promise(resolve=>setTimeout(resolve,250));
    }
  }
  async function updatePanel(asFile:boolean) {
    const item=available.find(u=>u.kind==='panel');
    if (!item || working || checking) return;
    lock(true);
    put(outcome,msg('preparing'));
    try {
      if (asFile) {
        const state=await saveAsset(remote(item),'Rinko-'+item.version+'.rtw',()=>{},()=>put(outcome,msg('confirmSave')));
        put(outcome,msg(state==='ready'?'savedUpdate':'downloadCancelled'));
      } else {
        await importUpdate(client,item);
        imported=item.digest;
        importButton.hidden=true;
        put(outcome,msg('importedUpdate',{version:item.version}));
      }
    } catch (error) {
      if (error instanceof Error && error.message==='import-permission') {
        put(outcome,msg('importPermission'));
        await client.request('ui.request-permissions',{
          componentId:'backend',runtime:['artifact-import'],httpOrigins:[],secretRead:[],
        }).catch(()=>{});
      } else put(outcome,msg('updateFailed'));
    } finally { lock(false); }
  }
  importButton.onclick=()=>void updatePanel(false);
  saveUpdate.onclick=()=>void updatePanel(true);
  async function download() {
    if(working || checking)return;
    installer?.reset();
    cancelLaunch();
    const linux=platform.value==='linux';
    const suffix=document.documentElement.style.colorScheme==='dark'?'_dark':'';
    const name='Rinko-Setup'+(linux?'-Linux':'')+(version()?'-'+version():'')+suffix+(linux?'.jar':'.exe');
    lock(true);
    label.dataset.state='';
    put(label, msg('preparing'));
    meter.hidden = false;
    meter.value = 0;
    const latest=available.find(item=>item.kind===(linux?'linux':'windows'));
    try {
      let file:Download;
      let fallback=false;
      if (latest) {
        try {
          const data=await readUpdate(client,latest,n=>{meter.value=n;});
          file={...latest,read:async()=>data};
        } catch {
          fallback=true;
          file=await embeddedInstaller(linux);
        }
      } else file=await embeddedInstaller(linux);
      const result=await saveAsset(file,name,n=>{meter.value=n;},()=>{
        meter.hidden=true;
        put(label,msg('confirmSave'));
      });
      if (result==='idle') put(label,msg('downloadCancelled'));
      else {
        label.dataset.state='saved';
        put(label,()=> (fallback?t('embeddedFallback')+' ':'')+t(linux?'savedLinux':'savedWindows',{name}));
      }
    } catch (error) {
      label.dataset.state = 'error';
      const code = (error as {code?:string})?.code;
      if (code === 'permission-denied' || code === 'forbidden') {
        put(label, msg('assetPermission'));
        await client.request('ui.request-permissions', {
          componentId:'panel', runtime:['asset-read','asset-import'], httpOrigins:[], secretRead:[],
        }).catch(() => {});
        return;
      }
      put(label,msg('installerFailed'));
    } finally {
      meter.hidden = true;
      lock(false);
    }
  }
  save.onclick=()=>void download();
  void refresh(false);
  return show;
}
