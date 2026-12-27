import { minecraftRequest } from './minecraft-client';
import { encodeBytes, type Client, type AssetRef } from '@rintawa/bridge';

type Payload = { name: string; size: number; digest: string; parts: string[]; theme?: { start: number; central: number; length: number } };
type Release = { minecraft: string; version: string; zip: Payload; jar: Payload };

// The shell owns the file save. Pass only resolved colors to the offline installer.
function colors(): string {
  const ctx = document.createElement('canvas').getContext('2d');
  if (!ctx || !crypto.subtle) return '';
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

async function checksum(data: Uint8Array) {
  const digest = await crypto.subtle.digest('SHA-256', new Uint8Array(data));
  return 'sha256:' + Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2,'0')).join('');
}

async function themedKit(data: Uint8Array, file: Payload, theme: string) {
  const spec = file.theme!;
  if (await checksum(data) !== file.digest || theme.length !== spec.length) throw Error('bad-payload');
  const entry = new DataView(data.buffer);
  const offset = spec.start + 30 + 'Rinko.theme'.length;
  if (entry.getUint32(spec.start,true)!==0x04034b50 || entry.getUint32(spec.central,true)!==0x02014b50 ||
      new TextDecoder().decode(data.slice(offset-11, offset+4))!=='Rinko.themeR1|A') throw Error('bad-payload');
  let crc = -1;
  for (const byte of new TextEncoder().encode(theme)) {
    crc ^= byte;
    for (let i=0; i<8; i++) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
  }
  data.set(new TextEncoder().encode(theme), offset);
  entry.setUint32(spec.start+14, ~crc, true);
  entry.setUint32(spec.central+16, ~crc, true);
  return checksum(data);
}

async function prepare(client: Client, file: Payload, theme: string, progress: (n: number) => void) {
  const handle = await client.request('asset-store.begin-upload', {
    name: null, mediaType: 'application/octet-stream', expectedSize: String(file.size),
  });
  let finished = false;
  let written = 0;
  try {
    const data = new Uint8Array(file.size);
    for (const key of file.parts) {
      if (!/^[a-f0-9]{64}$/.test(key)) throw Error('bad-payload');
      const url = './payload-' + key + '.js';
      const chunk = atob((await import(url)).default);
      for (let i=0; i<chunk.length; i++) data[written++] = chunk.charCodeAt(i);
    }
    if (written!==file.size) throw Error('bad-payload');
    const expected = theme ? await themedKit(data,file,theme) : file.digest;
    for (let i=0; i<data.length; i+=32768) {
      const bytes=data.subarray(i,i+32768);
      await client.request('asset-store.append-upload', { handle, bytes: encodeBytes(bytes) });
      progress(Math.floor((i+bytes.length)*100/file.size));
    }
    const reference = await client.request('asset-store.finish-upload', { handle }) as AssetRef;
    finished = true;
    if (reference.digest !== expected || Number(reference.size) !== file.size || written !== file.size)
      throw Error('bad-payload');
    return reference;
  } finally {
    if (!finished) await client.request('asset-store.cancel-upload', { handle }).catch(() => {});
  }
}

export function setupDownloads(client: Client) {
  const panel = document.getElementById('install')!;
  const picker = document.getElementById('release') as HTMLSelectElement;
  const kit = document.getElementById('download-kit') as HTMLButtonElement;
  const open = document.getElementById('open-installer') as HTMLButtonElement;
  const note = document.getElementById('open-note')!;
  const openLabel = open.querySelector('span')!;
  const openTitle = openLabel.textContent;
  const jar = document.getElementById('download-jar') as HTMLButtonElement;
  const label = document.getElementById('download-notice')!;
  const meter = document.getElementById('download-progress') as HTMLProgressElement;
  const more = document.getElementById('show-install') as HTMLButtonElement;
  const versions: Release[] = JSON.parse(panel.dataset.versions || '[]');
  if (!versions.length) return;
  let permissionPending: { version: string; until: number } | undefined;
  let working = false, expanded = false, found = false;
  const prepared = new Map<string,AssetRef>();
  for (const [i, v] of versions.entries()) {
    picker.add(new Option(v.minecraft + '  ·  ' + v.version.replace(/^0\.2\.83-/, '') + (i === 0 ? '  ·  Новая' : ''), v.version));
  }
  function sizes() {
    permissionPending = undefined;
    note.dataset.state = '';
    note.textContent = '';
    const release = versions[picker.selectedIndex];
    const size = (file: Payload) => (file.size / 1048576).toFixed(1).replace('.', ',') + ' МБ';
    document.getElementById('kit-size')!.textContent = 'ZIP · ' + size(release.zip);
    document.getElementById('jar-size')!.textContent = 'JAR · ' + size(release.jar);
    label.textContent = '';
  }
  picker.onchange = sizes;
  sizes();

  function show(detected: boolean, running: boolean) {
    found = detected;
    panel.hidden = running || (found && !expanded && !working);
    more.hidden = running || !found;
    more.textContent = panel.hidden ? 'Установка мода' : 'Скрыть установку';
    more.setAttribute('aria-expanded', String(!panel.hidden));
  }
  more.onclick = () => { expanded = !expanded; show(found,false); };

  function lock(value: boolean) {
    open.disabled = picker.disabled = kit.disabled = jar.disabled = more.disabled = working = value;
  }

  async function launch(mayRequest: boolean) {
    if (working || picker.selectedIndex < 0) return;
    const {version} = versions[picker.selectedIndex];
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
      const deadline = Date.now() + 15000;
      while (result.opening && Date.now() < deadline) {
        await new Promise(resolve => setTimeout(resolve, 250));
        result = await request(true);
      }
      if (result.opened) return;
      if (result.opening) {
        note.textContent = 'Запуск занимает больше времени. Проверь окно Rinko на панели задач.';
      } else if (result.error === 'permission-required' && mayRequest) {
        // The shell acknowledges the prompt immediately. Only retry for this click
        // after a policy update, never during discovery or on a later panel visit.
        permissionPending = {version,until:Date.now()+60000};
        note.textContent = 'Разреши доступ к локальному установщику на порту 18765.';
        openLabel.textContent = openTitle;
        lock(false);
        await client.request('ui.request-permissions', {
          componentId:'backend',runtime:['http-request'],httpOrigins:['http://127.0.0.1:18765'],secretRead:[],
        });
        return;
      } else if (result.error === 'installer-busy') {
        note.textContent = 'Закрой окно установки другой версии и повтори.';
      } else if (result.error === 'installer-version') {
        note.textContent = 'Для этой версии скачай комплект ZIP ниже.';
      } else if (result.error === 'permission-required') {
        note.textContent = 'Нет доступа к установщику. Можно скачать ZIP ниже.';
      } else throw Error('offline');
    } catch {
      permissionPending = undefined;
      note.dataset.state = 'error';
      note.textContent = 'Установщик не найден. Запусти комплект Windows через start-windows.cmd или скачай ZIP ниже.';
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

  async function download(kind: 'zip' | 'jar') {
    if (working) return;
    const file = versions[picker.selectedIndex][kind];
    permissionPending = undefined;
    note.textContent = '';
    note.dataset.state = '';
    lock(true);
    label.dataset.state = '';
    label.textContent = 'Подготовка файла…';
    meter.hidden = false;
    meter.value = 0;
    try {
      const palette = file.theme ? colors() : '';
      const key = file.digest + palette;
      const reference = prepared.get(key) ?? await prepare(client, file, palette, n => { meter.value = n; });
      prepared.set(key,reference);
      meter.hidden = true;
      label.textContent = 'Подтверди сохранение файла в Ринтаве.';
      await client.request('ui.asset-download', {reference, name: file.name});
      for (;;) {
        const {status} = await client.request('ui.asset-download-status') as {status: string};
        if (status === 'pending') {
          await new Promise(resolve => setTimeout(resolve, 250));
          continue;
        }
        if (status === 'idle') label.textContent = 'Скачивание отменено.';
        else if (status === 'ready') label.textContent = kind === 'zip'
          ? 'Распакуй ZIP целиком и открой Rinko-Setup.exe. Выбери готовую сборку или создай новую, затем войди в мир.'
          : 'Помести JAR в mods вместе с Byakushiki 0.2.5 и Fabric API для 1.21.1. Убери старую версию Ринко.';
        else {
          prepared.delete(key);
          label.textContent = 'Сохранение отменено или файл недоступен. Можно скачать ещё раз.';
        }
        break;
      }
    } catch (error) {
      label.dataset.state = 'error';
      const code = (error as {code?:string})?.code;
      if (code === 'permission-denied' || code === 'forbidden') {
        label.textContent = 'Разреши панели чтение и импорт ресурсов, затем повтори скачивание.';
        await client.request('ui.request-permissions', {
          componentId:'panel', runtime:['asset-read','asset-import'], httpOrigins:[], secretRead:[],
        }).catch(() => {});
        return;
      }
      label.textContent = error instanceof Error && error.message === 'bad-payload'
        ? 'Не совпала контрольная сумма. Установи расширение заново.'
        : 'Не удалось сохранить файл. Проверь разрешения панели и повтори скачивание.';
    } finally {
      meter.hidden = true;
      lock(false);
      if (found && !panel.hidden) expanded = true;
    }
  }
  kit.onclick = () => void download('zip');
  jar.onclick = () => void download('jar');
  return show;
}
