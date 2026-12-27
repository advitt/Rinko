import { listReleases, origins, readJar, type Offer } from './releases';
import { minecraftRequest } from './minecraft-client';
import { encodeBytes, type Client, type AssetRef } from '@rintawa/bridge';

// The shell owns the file save. Pass only resolved colors to the Windows installer.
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

type Download = Pick<Offer,'size' | 'digest'> & { read: (progress: (n:number) => void) => Promise<Uint8Array> };

async function installerFile(): Promise<Download> {
  const modulePath = './windows-installer.js';
  const file = (await import(modulePath)).default as {size:number; digest:string; base64:string};
  return {
    size:file.size, digest:file.digest,
    read:async () => {
      const bytes = Uint8Array.from(atob(file.base64), c => c.charCodeAt(0));
      if (bytes[0] !== 0x4d || bytes[1] !== 0x5a) throw Error('bad-payload');
      return bytes;
    },
  };
}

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
  const save = document.getElementById('save-installer') as HTMLButtonElement;
  const note = document.getElementById('open-note')!;
  const openLabel = open.querySelector('span')!;
  const openTitle = openLabel.textContent;
  const jar = document.getElementById('download-jar') as HTMLButtonElement;
  const label = document.getElementById('download-notice')!;
  const meter = document.getElementById('download-progress') as HTMLProgressElement;
  const more = document.getElementById('show-install') as HTMLButtonElement;
  const check = document.getElementById('check-releases') as HTMLButtonElement;
  const message = document.getElementById('release-note')!;
  let versions: Offer[] = [];
  let checking = false, pendingAccess = 0, unavailable = false;
  let permissionPending: { version: string; until: number } | undefined;
  let working = false, expanded = false, found = false;
  const prepared = new Map<string,AssetRef>();
  function render(entries: Offer[]) {
    const prior = picker.value;
    versions = entries;
    setupVersion.hidden = !!entries.length;
    releaseLabel.hidden = !entries.length;
    picker.replaceChildren();
    for (const offer of entries) {
      const version = offer.version.replace(/^0\.2\.83-/, '');
      picker.add(new Option('1.21.1  ·  ' + version + '  ·  ' + offer.channel, offer.version));
    }
    if (entries.some(v => v.version === prior)) picker.value = prior;
    sizes();
  }
  async function refresh(manual: boolean, retry = false) {
    if (working || checking) return;
    checking = true;
    unavailable = false;
    permissionPending = undefined;
    lock(false);
    check.setAttribute('aria-busy','true');
    message.textContent = 'Проверяю релизы…';
    try {
      const entries = await listReleases(client);
      render(entries);
      message.textContent = entries.length ? '' : 'На GitHub пока нет совместимых версий Rinko.';
    } catch (error) {
      render([]);
      const code = error instanceof Error ? error.message : '';
      if (code === 'permission-required') {
        message.textContent = 'Нажмите «GitHub» и разрешите доступ к релизам.';
        if (manual && !retry) {
          pendingAccess = Date.now() + 60000;
          await client.request('ui.request-permissions',{
            componentId:'backend',runtime:['http-request'],httpOrigins:origins,secretRead:[],
          }).catch(() => { pendingAccess = 0; message.textContent = 'Нет доступа к GitHub. Повторите запрос.'; });
        }
      } else {
        message.textContent = code === 'release-limit' ? 'Лимит GitHub. Повторите проверку позже.'
          : 'GitHub недоступен. Проверьте подключение и нажмите «GitHub».';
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
    permissionPending = undefined;
    note.dataset.state = '';
    note.textContent = '';
    const release = versions[picker.selectedIndex];
    document.getElementById('jar-size')!.textContent = release
      ? 'JAR · ' + (release.size / 1048576).toFixed(1).replace('.', ',') + ' МБ' : '';
    if (!working && label.dataset.state !== 'saved') label.textContent = '';
  }
  picker.onchange = () => { unavailable = false; label.dataset.state = ''; sizes(); lock(false); };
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
    save.disabled = more.disabled = working = value;
    open.hidden = unavailable || !versions.length;
    open.disabled = picker.disabled = jar.disabled = value || checking || !versions.length;
  }

  async function launch(mayRequest: boolean) {
    if (working || checking || picker.selectedIndex < 0) return;
    const {version} = versions[picker.selectedIndex];
    permissionPending = undefined;
    lock(true);
    note.dataset.state = '';
    note.textContent = '';
    label.textContent = '';
    openLabel.textContent = 'Открываю…';
    try {
      const palette = colors();
      const request = (check_only: boolean) =>
        minecraftRequest<{opening?: boolean; opened?: boolean; error?: string}>(client, {
          port:18765, open_installer:{version, colors:palette, check_only},
        });
      let result = await request(false);
      const deadline = Date.now() + 65000;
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
        unavailable = true;
        note.textContent = 'Скачайте установщик для выбранной версии.';
      } else if (result.error === 'permission-required') {
        unavailable = true;
        note.textContent = 'Скачайте установщик и запустите его в Windows.';
      } else throw Error('offline');
    } catch {
      permissionPending = undefined;
      unavailable = true;
      note.textContent = 'Скачайте установщик и запустите его в Windows.';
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

  async function download(installer: boolean) {
    const offer = versions[picker.selectedIndex];
    if (working || (!installer && (checking || !offer))) return;
    const version = offer?.version;
    const dark = document.documentElement.style.colorScheme === 'dark';
    const name = installer
      ? 'Rinko-Setup' + (version ? '-' + version : '') + (dark ? '_dark' : '') + '.exe'
      : 'rinko-' + version + '.jar';
    permissionPending = undefined;
    note.textContent = '';
    note.dataset.state = '';
    lock(true);
    label.dataset.state = '';
    label.textContent = installer ? 'Подготовка установщика…' : 'Загрузка из GitHub…';
    meter.hidden = false;
    meter.value = 0;
    let key = '';
    try {
      const file: Download = installer ? await installerFile() : {
        size:offer.size, digest:offer.digest, read:progress => readJar(client, offer, progress),
      };
      key = file.digest;
      const reference = prepared.get(key) ?? await prepare(client, file, n => { meter.value = n; });
      prepared.set(key,reference);
      meter.hidden = true;
      label.textContent = 'Подтвердите сохранение файла в Ринтаве.';
      await client.request('ui.asset-download', {reference, name});
      for (;;) {
        const {status} = await client.request('ui.asset-download-status') as {status: string};
        if (status === 'pending') {
          await new Promise(resolve => setTimeout(resolve, 250));
          continue;
        }
        if (status === 'idle') label.textContent = 'Скачивание отменено.';
        else if (status === 'ready') {
          label.dataset.state = installer ? 'saved' : '';
          label.textContent = installer ? 'Запустите ' + name + ' в Windows и выберите сборку.'
            : 'Замените Rinko в папке mods. Используйте byakushiki-0.2.5.jar и Fabric API для 1.21.1. Уберите старую базу tungstenbot.';
        } else {
          prepared.delete(key);
          label.textContent = 'Сохранение отменено или файл недоступен. Можно скачать ещё раз.';
        }
        break;
      }
    } catch (error) {
      label.dataset.state = 'error';
      if (error instanceof Error && error.message==='permission-required') {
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
      if (reason === 'unreachable')
        label.textContent = 'GitHub недоступен. Проверьте подключение и повторите скачивание.';
      else if (reason === 'bad-payload' || reason === 'invalid-response')
        label.textContent = installer ? 'Установщик не прошёл проверку. Обновите расширение Rinko.'
          : 'Файл не прошёл проверку. Обновите список версий.';
      else if (reason === 'release-limit')
        label.textContent = 'Лимит GitHub. Повторите скачивание позже.';
      else if (!prepared.has(key))
        label.textContent = installer ? 'Не удалось подготовить установщик. Обновите расширение Rinko.'
          : 'Не удалось получить JAR. Обновите список версий и повторите скачивание.';
      else label.textContent = 'Не удалось сохранить файл. Проверьте разрешения панели и повторите скачивание.';
    } finally {
      meter.hidden = true;
      lock(false);
      if (found && !panel.hidden) expanded = true;
    }
  }
  save.onclick = () => void download(true);
  jar.onclick = () => void download(false);
  return show;
}
