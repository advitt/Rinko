import { listReleases, origins, readJar, type Offer } from './releases';
import { minecraftRequest } from './minecraft-client';
import { encodeBytes, type Client, type AssetRef } from '@rintawa/bridge';

type Payload = { remote?: Offer; name: string; size: number; digest: string; parts: string[] };
type Release = { channel?: Offer['channel']; minecraft: string; version: string; jar: Payload };

// The shell owns the file save. Pass only resolved colors to the offline installer.
function colors(): string {
  const ctx = document.createElement('canvas').getContext('2d');
  if (!ctx) return '';
  const root = document.documentElement;
  const style = getComputedStyle(root);
  const values = ['background','surface','text','muted','border','accent','on-accent',
                  'raised','positive','error','hover','selected'].map(key => {
    ctx.fillStyle = 'transparent';
    ctx.fillStyle = style.getPropertyValue('--rtw-' + key).trim();
    return ctx.fillStyle;
  });
  if (!values.every(value => /^#[0-9a-f]{6}$/i.test(value))) return '';
  return 'R1|' + (root.style.colorScheme === 'dark' ? 'D' : 'L') + values.map(v => '|' + v.slice(1)).join('');
}

async function prepare(client: Client, file: Payload, progress: (n: number) => void) {
  const handle = await client.request('asset-store.begin-upload', {
    name: null, mediaType: 'application/octet-stream', expectedSize: String(file.size),
  });
  let finished = false;
  let written = 0;
  try {
    const data = file.remote ? await readJar(client,file.remote,progress) : new Uint8Array(file.size);
    if (file.remote) written=data.length;
    for (const key of file.parts) {
      if (!/^[a-f0-9]{64}$/.test(key)) throw Error('bad-payload');
      const url = './payload-' + key + '.js';
      const chunk = atob((await import(url)).default);
      for (let i=0; i<chunk.length; i++) data[written++] = chunk.charCodeAt(i);
    }
    if (written!==file.size) throw Error('bad-payload');
    for (let i=0; i<data.length; i+=32768) {
      const bytes=data.subarray(i,i+32768);
      await client.request('asset-store.append-upload', { handle, bytes: encodeBytes(bytes) });
      const start = file.remote ? 65 : 0;
      progress(start+Math.floor((i+bytes.length)*(100-start)/file.size));
    }
    const reference = await client.request('asset-store.finish-upload', { handle }) as AssetRef;
    finished = true;
    if (reference.digest !== file.digest || Number(reference.size) !== file.size || written !== file.size)
      throw Error('bad-payload');
    return reference;
  } finally {
    if (!finished) await client.request('asset-store.cancel-upload', { handle }).catch(() => {});
  }
}

export function setupDownloads(client: Client) {
  const panel = document.getElementById('install')!;
  const picker = document.getElementById('release') as HTMLSelectElement;
  const open = document.getElementById('open-installer') as HTMLButtonElement;
  const note = document.getElementById('open-note')!;
  const openLabel = open.querySelector('span')!;
  const openTitle = openLabel.textContent;
  const jar = document.getElementById('download-jar') as HTMLButtonElement;
  const label = document.getElementById('download-notice')!;
  const meter = document.getElementById('download-progress') as HTMLProgressElement;
  const more = document.getElementById('show-install') as HTMLButtonElement;
  const bundled: Release[] = JSON.parse(panel.dataset.versions || '[]');
  const check = document.getElementById('check-releases') as HTMLButtonElement;
  const message = document.getElementById('release-note')!;
  let versions = bundled, checking = false, pendingAccess = 0, selected = false;
  if (!versions.length) return;
  let permissionPending: { version: string; until: number } | undefined;
  let working = false, expanded = false, found = false;
  const prepared = new Map<string,AssetRef>();
  function render(entries: Offer[]) {
    const prior = picker.value;
    const online: Release[] = entries.map(offer => {
      const local = bundled.find(v=>v.version===offer.version);
      // Avoid a second API call when the bundle already has this exact release.
      if (local && local.jar.digest===offer.digest && local.jar.size===offer.size)
        return {...local, channel:offer.channel};
      return {
        version:offer.version, channel:offer.channel, minecraft:bundled[0].minecraft,
        jar:{remote:offer, name:'rinko-'+offer.version+'.jar', parts:[], size:offer.size, digest:offer.digest},
      };
    });
    const rows = [...online,...bundled.filter(v=>!online.some(x=>x.version===v.version))];
    versions = rows;
    picker.replaceChildren();
    for (const [i,v] of rows.entries()) {
      const channel = v.channel;
      const source = channel ? '  ·  '+channel : online.length ? '  ·  Встроена' : i===0 ? '  ·  Новая' : '';
      picker.add(new Option(v.minecraft+'  ·  '+v.version.replace(/^0\.2\.83-/, '')+source,v.version));
    }
    if (selected && rows.some(v=>v.version===prior)) picker.value = prior;
    sizes();
  }
  async function refresh(manual: boolean, retry = false) {
    if (working || checking) return;
    checking = true;
    check.disabled = true;
    check.setAttribute('aria-busy','true');
    if (manual) message.textContent = 'Проверяю релизы…';
    try {
      const entries = await listReleases(client);
      if (!working && !permissionPending) render(entries);
      message.textContent = manual && !entries.length ? 'В GitHub пока нет совместимых JAR.' : '';
    } catch (error) {
      const code = error instanceof Error ? error.message : '';
      if (code==='permission-required' && manual && !retry) {
        pendingAccess = Date.now()+60000;
        message.textContent = 'Разрешите доступ к GitHub для проверки версий.';
        await client.request('ui.request-permissions',{
          componentId:'backend',runtime:['http-request'],httpOrigins:origins,secretRead:[],
        }).catch(()=>{ message.textContent='Нет доступа к GitHub.'; });
      } else if (manual || code!=='permission-required') {
        // Restore the embedded JARs if connectivity was lost after an earlier refresh.
        if (!working && !permissionPending && versions.some(v=>v.channel)) render([]);
        message.textContent = code==='release-limit' ? 'Лимит GitHub. Повторите проверку позже.'
          : 'GitHub недоступен. Можно выбрать встроенную версию.';
      }
    } finally {
      checking = false;
      check.disabled = working;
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
    permissionPending = undefined;
    note.dataset.state = '';
    note.textContent = '';
    const release = versions[picker.selectedIndex];
    const size = (file: Payload) => (file.size / 1048576).toFixed(1).replace('.', ',') + ' МБ';
    document.getElementById('jar-size')!.textContent = 'JAR · ' + size(release.jar);
    label.textContent = '';
  }
  picker.onchange = () => { selected = true; sizes(); };
  render([]);
  void refresh(false);

  function show(detected: boolean, running: boolean) {
    found = detected;
    panel.hidden = running || (found && !expanded && !working);
    more.hidden = running || !found;
    more.textContent = panel.hidden ? 'Установка мода' : 'Скрыть установку';
    more.setAttribute('aria-expanded', String(!panel.hidden));
  }
  more.onclick = () => { expanded = !expanded; show(found,false); };

  function lock(value: boolean) {
    check.disabled = value || checking;
    open.disabled = picker.disabled = jar.disabled = more.disabled = working = value;
  }

  async function launch(mayRequest: boolean) {
    if (working || picker.selectedIndex < 0) return;
    const {version,jar:payload} = versions[picker.selectedIndex];
    permissionPending = undefined;
    lock(true);
    note.dataset.state = '';
    note.textContent = '';
    openLabel.textContent = 'Открываю…';
    try {
      const palette = colors();
      const request = (check_only: boolean) =>
        minecraftRequest<{opening?: boolean; opened?: boolean; error?: string}>(client, {
          port:18765, open_installer:{version, colors:palette, check_only},
        });
      let result = await request(false);
      const deadline = Date.now() + (payload.remote ? 65000 : 15000);
      while (result.opening && Date.now() < deadline) {
        await new Promise(resolve => setTimeout(resolve, 250));
        result = await request(true);
      }
      if (result.opened) return;
      if (result.opening) {
        note.textContent = 'Запуск занимает больше времени. Проверьте окно Rinko на панели задач.';
      } else if (result.error === 'permission-required' && mayRequest) {
        // The shell acknowledges the prompt immediately. Only retry for this click
        // after a policy update, never during discovery or on a later panel visit.
        permissionPending = {version,until:Date.now()+60000};
        note.textContent = 'Разрешите доступ к локальному установщику на порту 18765.';
        openLabel.textContent = openTitle;
        lock(false);
        await client.request('ui.request-permissions', {
          componentId:'backend',runtime:['http-request'],httpOrigins:['http://127.0.0.1:18765'],secretRead:[],
        });
        return;
      } else if (result.error === 'installer-busy') {
        note.textContent = 'Закройте окно установки другой версии и повторите попытку.';
      } else if (result.error === 'installer-version') {
        note.textContent = 'Обновите установщик или выберите «Только мод».';
      } else if (result.error === 'permission-required') {
        note.textContent = 'Нет доступа к установщику. Можно скачать мод ниже.';
      } else throw Error('offline');
    } catch {
      permissionPending = undefined;
      note.dataset.state = 'error';
      note.textContent = 'Запустите Ринтаву через start-windows.cmd или выберите «Только мод».';
    } finally {
      openLabel.textContent = openTitle;
      lock(false);
      if (found && !panel.hidden) expanded=true;
    }
  }
  client.onPermissionsChanged(() => {
    const intent = permissionPending;
    permissionPending = undefined;
    if (intent && intent.until >= Date.now() && !document.hidden && !panel.hidden &&
        intent.version === versions[picker.selectedIndex]?.version) void launch(false);
  });
  open.onclick = () => void launch(true);

  async function download() {
    if (working) return;
    const file = versions[picker.selectedIndex]?.jar;
    if (!file) return;
    permissionPending = undefined;
    note.textContent = '';
    note.dataset.state = '';
    lock(true);
    label.dataset.state = '';
    label.textContent = file.remote ? 'Загрузка из GitHub…' : 'Подготовка файла…';
    meter.hidden = false;
    meter.value = 0;
    try {
      const key = file.digest;
      const reference = prepared.get(key) ?? await prepare(client, file, n => { meter.value = n; });
      prepared.set(key,reference);
      meter.hidden = true;
      label.textContent = 'Подтвердите сохранение файла в Ринтаве.';
      await client.request('ui.asset-download', {reference, name: file.name});
      for (;;) {
        const {status} = await client.request('ui.asset-download-status') as {status: string};
        if (status === 'pending') {
          await new Promise(resolve => setTimeout(resolve, 250));
          continue;
        }
        if (status === 'idle') label.textContent = 'Скачивание отменено.';
        else if (status === 'ready')
          label.textContent = 'Замените Rinko в папке mods. Используйте byakushiki-0.2.5.jar и Fabric API для 1.21.1. Уберите старую базу tungstenbot.';
        else {
          prepared.delete(key);
          label.textContent = 'Сохранение отменено или файл недоступен. Можно скачать ещё раз.';
        }
        break;
      }
    } catch (error) {
      label.dataset.state = 'error';
      if (file.remote && error instanceof Error && error.message==='permission-required') {
        label.textContent = 'Разрешите загрузку из GitHub и повторите скачивание.';
        await client.request('ui.request-permissions',{
          componentId:'backend',runtime:['http-request'],httpOrigins:origins,secretRead:[],
        }).catch(()=>{});
        return;
      }
      const code = (error as {code?:string})?.code;
      if (code === 'permission-denied' || code === 'forbidden') {
        label.textContent = 'Разрешите панели чтение и импорт ресурсов, затем повторите скачивание.';
        await client.request('ui.request-permissions', {
          componentId:'panel', runtime:['asset-read','asset-import'], httpOrigins:[], secretRead:[],
        }).catch(() => {});
        return;
      }
      const reason = error instanceof Error ? error.message : '';
      if (reason === 'bad-payload' || reason === 'invalid-response')
        label.textContent = 'Файл не прошёл проверку. Обновите список версий.';
      else if (reason === 'release-limit')
        label.textContent = 'Лимит GitHub. Повторите скачивание позже.';
      else if (file.remote)
        label.textContent = 'Не удалось получить JAR. Обновите список версий и повторите скачивание.';
      else label.textContent = 'Не удалось сохранить файл. Проверьте разрешения панели и повторите скачивание.';
    } finally {
      meter.hidden = true;
      lock(false);
      if (found && !panel.hidden) expanded = true;
    }
  }
  jar.onclick = () => void download();
  return show;
}
