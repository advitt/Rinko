import { setupDownloads } from './downloads';
import { chooseExecutor } from './executor.mjs';
import { connectPanel } from '@rintawa/bridge';
import { DomainClient } from '@rintawa/domain';
import { createChatSync } from './chat-sync';
import { createActions } from './tools';
import { minecraftRequest } from './minecraft-client';

declare const RINTAWA_DEV: boolean;

type Bot = { id: string; name: string; boundConversation?: string };
type Game = { bots: Bot[]; players: string[]; controlEnabled: boolean; savedBot?: Bot; serverId?:string; modVersion?:string };
type Row = { id: string; conversation: { title: string; characterId?: string | null } };
type Actor = { actorId: string; name: string };
type Choice = { id: string; label: string };
type Discovery = { status?: Game; error?: string };
type Recent = { items: { attribution?: { kind: string; actorId: string } | null }[] };

const element = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const port = element<HTMLInputElement>('port');
const player = element<HTMLSelectElement>('player');
const bots = element<HTMLSelectElement>('bots');
const conversations = element<HTMLSelectElement>('conversation');
const executor = element<HTMLSelectElement>('executor');
const motion = element<HTMLSelectElement>('motion');
const reactions = element<HTMLInputElement>('reactions');
const remember = element<HTMLInputElement>('remember');
const toggle = element<HTMLButtonElement>('toggle');
const refresh = element<HTMLButtonElement>('refresh');
const status = element('status');
const detail = element('connection-detail');
const errorsView = element('errors');
const hint = element('hint');
const errors = new Map<string, string>();

const friendly: Record<string, string> = {
  'unreachable': 'Откройте мир Minecraft с модом Rinko и нажмите «Обновить». Проверьте порт в дополнительных настройках.',
  'unexpected-http-status': 'Порт занят другой программой или установлена устаревшая версия Rinko.',
  'unsupported-version': 'Версия Rinko не поддерживается. Обновите мод в Minecraft.',
  'invalid-response': 'Не удалось прочитать ответ Rinko. Проверьте версию мода.',
  'busy': 'Мост занят. Повторите попытку через несколько секунд.',
};

function report(source: string, error: string) {
  if (error) errors.set(source, error);
  else errors.delete(source);
  errorsView.textContent = [...new Set(errors.values())].join('\n');
  errorsView.hidden = errors.size === 0;
}

function state(text: string, kind = '') {
  status.textContent = text;
  status.dataset.state = kind;
}

function options(field: HTMLSelectElement, items: Choice[], value: string, placeholder: string) {
  const valid = items.some(item => item.id === value);
  const rows = items.map(item => new Option(item.label, item.id));
  if (!valid) rows.unshift(new Option(placeholder, ''));
  field.replaceChildren(...rows);
  field.value = valid ? value : '';
}

function describe(name: string, id: string, names: string[]) {
  return names.filter(n => n === name).length > 1 ? name + ' · ' + id.slice(-6) : name;
}

function summary(rows: [string, string][]) {
  detail.replaceChildren(...rows.map(([key, text]) => {
    const row = document.createElement('p');
    const value = document.createElement('strong');
    value.textContent = text;
    row.append(key, value);
    return row;
  }));
}

async function startPanel() {
  const client = await connectPanel((theme, palette) => {
    const root = document.documentElement;
    root.style.colorScheme = theme.mode;
    for (const key of ['background', 'surface', 'raised', 'text', 'muted', 'accent', 'on-accent', 'error', 'border'] as const) {
      root.style.setProperty('--' + key, palette[key]);
    }
  });
  const showInstall = RINTAWA_DEV ? setupDownloads(client) : undefined;
  const skip=element<HTMLButtonElement>('skip');
  const sync = await createChatSync(client, error => {
    report('chat',error);
    skip.hidden=!sync.blocked;
  });
  skip.onclick=async()=>{
    skip.disabled=true;
    try { await sync.skip(); }
    catch (error) { report('chat',message(error)); }
    finally { skip.disabled=false; }
  };
  const actions = createActions(client, error => report('tools', error), error => report('poll', error));
  const chats = new DomainClient(client, 'rintawa/chat/v1');
  const characters = new DomainClient(client, 'rintawa/character/v2');
  const workflow = new DomainClient(client, 'rintawa/roleplay/v2');
  const scenes = new DomainClient(client, 'rintawa/scenes/v2');
  port.value = String(sync.lastPort || client.initialState.port || (RINTAWA_DEV ? '8765' : '8767'));
  for (const id of ['executor-setting','motion-setting','reactions-setting']) element(id).hidden = !RINTAWA_DEV;

  let busy = false, running = false, permission = false, permissionsChanged = false;
  let game: Game | undefined;
  let rows: Row[] = [];
  let active = '';
  let actorRequest = 0;
  let actorLoading = false;
  let autoActor: Actor | undefined;
  let manualChat = '', manualBot = '', manualPlayer = '';
  let replacement = '';
  let savedBot:Bot|undefined;
  let stoppingFailed=false;
  let discovery=0, misses=0, editedAt=-Infinity;
  let reactionPair='';
  function reactionKey() {
    return [port.value,game?.serverId,conversations.value,bots.value,player.value,selectedActor()].join('/');
  }

  async function listChats() {
    const items: Row[] = [];
    const seen = new Set<string>();
    let after: string | null = null;
    do {
      const page: { items: Row[]; next: string | null } = await chats.request('list',
        after ? { after } : {}, AbortSignal.timeout(4500));
      for (const row of page.items) if (RINTAWA_DEV || row.conversation.characterId) items.push(row);
      after = page.next;
      if (after && seen.has(after)) throw new Error('Чат вернул повторяющуюся страницу диалогов.');
      if (after) seen.add(after);
    } while (after);
    return items;
  }

  async function cast(conversation: string) {
    const signal = AbortSignal.timeout(6000);
    const [{ playerId, narratorId }, { items }] = await Promise.all([
      workflow.request<{playerId: string; narratorId: string}>('get-roles', {}, signal),
      scenes.request<{items: string[]}>('get-context-members', {itemId: conversation}, signal),
    ]);
    const actors: Actor[] = [];
    for (let i = 0; i < items.length; i += 64) {
      const page = await characters.request<{items: Actor[]}>('get-actors', {itemIds: items.slice(i, i + 64)}, signal);
      actors.push(...page.items.filter(a => a.actorId !== playerId));
    }
    const recent = actors.length > 1
      ? await chats.request<Recent>('recent', {conversationId: conversation}, signal).catch(() => undefined)
      : undefined;
    const speakers = (recent?.items ?? []).slice().reverse().flatMap(row =>
      row.attribution?.kind === 'actor' ? [row.attribution.actorId] : []);
    return { actors, narratorId, speakers };
  }

  function selectedActor() {
    return executor.value === 'auto' ? autoActor?.actorId : executor.value || undefined;
  }

  function render() {
    if (!actorLoading && reactionPair!==reactionKey()) reactions.checked=false;
    const bot = game?.bots.find(b => b.id === bots.value);
    const picking = busy || running;
    const chatOnly = RINTAWA_DEV && executor.value === '';
    const ready = !!(game && bot && player.value && conversations.value && (!RINTAWA_DEV || chatOnly || selectedActor()));
    const empty = !game?.players.length || !game.bots.length || !rows.length;
    refresh.hidden = running;
    refresh.disabled = picking;
    element('setup').hidden = running;
    detail.hidden = !running;
    conversations.disabled = picking || !rows.length;
    bots.disabled = picking || !game?.bots.length;
    player.disabled = picking || !game?.players.length;
    executor.disabled = picking || actorLoading || !conversations.value;
    motion.disabled = reactions.disabled = picking || chatOnly;
    port.disabled = remember.disabled = picking;
    toggle.disabled = busy || actorLoading || (!running && !permission && !empty && !ready);
    toggle.classList.toggle('secondary', running);
    toggle.textContent = stoppingFailed ? 'Повторить отключение' : running ? 'Отключить' : permission ? 'Разрешить доступ к Minecraft' :
      !game ? 'Проверить подключение' : empty ? 'Проверить ещё раз' : 'Подключить';
    element('world-info').hidden = running || permission;
    element('world-info').dataset.found = String(!!game);
    element('world-label').textContent = game
      ? 'Мир найден' + (game.modVersion ? ' · Ринко ' + game.modVersion : '')
      : permission ? ''
      : 'Жду запуска мира на порту ' + port.value + '. Оставьте панель открытой, и Rinko найдёт игру автоматически.';
    showInstall?.(!!game, running);
    element('pair-fields').hidden = !game;
    for (const id of ['motion-setting','reactions-setting']) element(id).hidden = !RINTAWA_DEV || !game;
    if (!game) element('remember-setting').hidden = true;
    if (busy || running) return;
    let message = '';
    if (permission || !game) message = '';
    else if (!game.players.length) message = 'Войдите в мир Minecraft. Игрок появится в списке автоматически.';
    else if (!game.bots.length) message = 'Создайте бота командой /bot spawn Rinko. Он появится здесь автоматически.';
    else if (!rows.length) message = 'Создайте диалог в Chat и нажмите «Обновить».';
    else if (!conversations.value) message = 'Выберите чат Ринтавы для подключения.';
    else if (!bot) message = 'Выберите бота в Minecraft.';
    else if (!player.value) message = 'Выберите своего игрока.';
    else if (actorLoading) message = 'Загрузка участников…';
    else if (RINTAWA_DEV && !chatOnly && !selectedActor()) message = 'Выберите персонажа или режим «Только переписка».';
    else if (replacement && remember.checked && savedBot) {
      const old=rows.find(row=>row.id===savedBot?.boundConversation)?.conversation.title || savedBot.boundConversation;
      message='Привязка '+savedBot.name+' / '+old+' будет заменена на '+bot.name+' / '+rows.find(row=>row.id===conversations.value)?.conversation.title+'.';
    }
    else if (chatOnly) message = 'Только переписка. Игровые задания и реакции отключены.';
    else if (bot.boundConversation === conversations.value) message = 'Бот и чат уже сохранены. Отвязать — /rin-unbind.';
    hint.textContent = message;
    state(ready ? 'Готово к подключению' : permission ? 'Нужен доступ' : game ? 'Настройка подключения' : 'Ожидание мира',
          ready ? 'online' : !game && !permission ? 'waiting' : '');
  }

  async function loadActors(prior = 'auto') {
    const ticket = ++actorRequest;
    autoActor = undefined;
    const conversation = conversations.value;
    report('actors', '');
    actorLoading = RINTAWA_DEV && !!conversation;
    executor.replaceChildren(new Option(actorLoading ? 'Загрузка…' : 'Выберите чат', 'auto'));
    render();
    if (!actorLoading) return;
    try {
      const {actors, narratorId, speakers} = await cast(conversation);
      if (ticket !== actorRequest) return;
      const bot = game?.bots.find(b => b.id === bots.value);
      const link = {conversation, player: player.value, port: port.valueAsNumber, botId: bot?.id};
      autoActor = chooseExecutor(actors, {botName: bot?.name ?? '', narratorId,
        previous: sync.matchingActor(link), recent: speakers});
      const names = actors.map(a => a.name);
      const label = (a: Actor) => a.actorId === narratorId ? a.name + ' · рассказчик' : describe(a.name, a.actorId, names);
      executor.replaceChildren(new Option(autoActor ? label(autoActor) + ' · авто' : 'Выберите персонажа', 'auto'),
        ...actors.map(a => new Option(label(a), a.actorId)), new Option('Только переписка', ''));
      executor.value = prior === '' || actors.some(a => a.actorId === prior) ? prior : 'auto';
      if (!actors.length && prior !== '') report('actors', 'В сцене нет персонажей. Добавьте участника или выберите «Только переписка».');
    } catch {
      if (ticket !== actorRequest) return;
      executor.replaceChildren(new Option('Нет данных о сцене', 'auto'), new Option('Только переписка', ''));
      if (prior === '') executor.value = '';
      else report('actors', 'Не удалось загрузить участников. Проверьте роли в Ринтаве или выберите «Только переписка».');
    } finally {
      if (ticket === actorRequest) { actorLoading = false; render(); }
    }
  }

  // An explicit choice wins. A saved world link must still point to a listed chat.
  function choosePair() {
    const available = game?.bots ?? [];
    const exists = (id?: string) => rows.some(row => row.id === id);
    const bound = available.filter(b => b.boundConversation && exists(b.boundConversation));
    const suggested = manualChat || active;
    const matches = suggested ? bound.filter(b => b.boundConversation === suggested) : [];
    const bot = manualBot ? available.find(b => b.id === manualBot)
      : matches.length === 1 ? matches[0]
      : available.length === 1 ? available[0] : !manualChat && bound.length === 1 ? bound[0] : undefined;
    const chat = manualChat || (exists(bot?.boundConversation) ? bot?.boundConversation : '')
      || (exists(active) ? active : '') || (rows.length === 1 ? rows[0].id : '');
    const titles = rows.map(r => r.conversation.title || 'Без названия');
    options(conversations, rows.map(({id, conversation: c}) => ({
      id, label: describe(c.title || 'Без названия', id, titles) + (id === active ? ' · открыт' : ''),
    })), chat, rows.length ? 'Выберите чат' : 'Нет чатов');
    options(bots, available.map(b => ({id: b.id, label: b.name})), bot?.id ?? '',
      permission ? 'Нужен доступ к игре' : !game ? 'Нет связи' : available.length ? 'Выберите бота' : 'Нет ботов');
    // A Minecraft save has one companion. Never carry consent to replace it to another pair.
    const saved = savedBot = game?.savedBot ?? available.find(b => b.boundConversation);
    const same = !!saved && saved.id === bots.value && saved.boundConversation === conversations.value;
    const conflict = saved && !same ? [saved.id, saved.boundConversation, bots.value, conversations.value].join('/') : '';
    if (replacement !== conflict) remember.checked = !conflict;
    replacement = conflict;
    element('remember-setting').hidden = same;
    element('remember-title').textContent = conflict ? 'Заменить привязку в этом мире' : 'Запомнить бота и чат';
    const names = game?.players ?? [];
    options(player, names.map(id => ({id, label: id})), manualPlayer || (names.length === 1 ? names[0] : ''), 'Выберите игрока');
    element('player-setting').hidden = names.length < 2;
  }

  async function discover(connect: boolean, probed?: Discovery) {
    if (busy || running || !port.reportValidity()) return;
    busy = true;
    discovery++;
    const requestAccess = connect && permission;
    const target = port.valueAsNumber;
    const before = {server:game?.serverId, chat: conversations.value, bot: bots.value, player: player.value, actor: selectedActor(), mode: executor.value};
    ++actorRequest;
    actorLoading = false;
    errors.clear();
    report('connection', '');
    hint.textContent = '';
    state(connect ? 'Подключение…' : 'Поиск чатов и ботов…', 'busy');
    render();
    try {
      const [list, focused, reply] = await Promise.all([
        listChats().catch(() => {
          report('chats', 'Не удалось прочитать список чатов. Проверьте, что Chat включён в этом мире.');
          return [] as Row[];
        }),
        minecraftRequest<{chat?: {conversation: string; title: string}}>(client, {port: target, active_chat: true})
          .catch(() => undefined),
        probed ?? minecraftRequest<Discovery>(client, {port: target}).catch((error: unknown) => ({error: message(error)} as Discovery)),
      ]);
      rows = list;
      active = focused?.chat?.conversation ?? '';
      if (errors.has('chats') && focused?.chat) {
        rows = [{id: active, conversation: {title: focused.chat.title}}];
        report('chats', '');
      }
      permission = reply.error === 'permission-required';
      game = reply.status;
      if (game?.serverId && before.bot && game.serverId!==before.server) {
        manualBot='';
        remember.checked=false;
        reactions.checked=false;
      }
      if (!game && !permission && reply.error !== 'unreachable') report('game', friendly[reply.error ?? ''] || reply.error || 'Мод Rinko не ответил.');
      if (game && !game.bots.some(b => b.id === manualBot)) manualBot = '';
      if (game && !game.players.includes(manualPlayer)) manualPlayer = '';
      if (!rows.some(row => row.id === manualChat)) manualChat = '';
      choosePair();
      const changed = (before.bot && before.server!==game?.serverId) || (before.chat && before.chat !== conversations.value)
        || (before.bot && before.bot !== bots.value) || (before.player && before.player !== player.value);
      await loadActors(before.mode === '' || !changed ? before.mode : 'auto');
      if (!connect) return;
      // Granting loopback access reveals the bots. Let the player review
      // that choice before opening a session or replacing a world binding.
      if (requestAccess && permission) {
        await client.request('ui.request-permissions', {
          componentId: 'backend', runtime: ['http-request'],
          httpOrigins: ['http://127.0.0.1:' + target], secretRead: [],
        });
        return;
      }
      if (!game || requestAccess || !before.bot || !before.chat || !before.player) return;
      const bot = game.bots.find(b => b.id === bots.value);
      const conversation = conversations.value;
      const actorId = RINTAWA_DEV ? selectedActor() : undefined;
      if (changed || (before.actor && before.actor !== actorId)) {
        report('connection', 'Список изменился. Проверьте новый выбор и нажмите «Подключить» ещё раз.');
        return;
      }
      if (!bot || !conversation || !player.value || (RINTAWA_DEV && executor.value !== '' && !actorId)) return;
      const link = {port: target, conversation, botId: bot.id, player: player.value, actorId,
        motion: actorId ? motion.value : undefined, remember: remember.checked && bot.boundConversation !== conversation,
        serverId:game.serverId, replaceBot:replacement ? savedBot?.id : undefined,
        replaceChat:replacement ? savedBot?.boundConversation : undefined,
        reactions: !!actorId && reactions.checked};
      const chat = await sync.start(link);
      if (!RINTAWA_DEV || actorId) await actions.start(link);
      running = true;
      state('Подключено', 'online');
      const info: [string, string][] = [['Чат', chat.title], ['Бот', bot.name], ['Игрок', link.player]];
      if (RINTAWA_DEV) info.splice(1, 0, ['Персонаж', actorId ?
        executor.selectedOptions[0].text.replace(/ · авто$/, '') : 'Только переписка']);
      if (chat.remembered || bot.boundConversation === conversation) info.push(['Привязка', 'Сохранена в мире']);
      else if (link.remember) info.push(['Привязка', 'Только на этот сеанс']);
      if (link.reactions) info.push(['Реакции на действия игрока', 'Включены']);
      summary(info);
      report('actors', '');
      element<HTMLDetailsElement>('settings').open = false;
      if (actorId && !game.controlEnabled) report('control', 'Чат работает. Управление ботом выключено на сервере.');
    } catch (error) {
      if (connect) await Promise.allSettled([sync.stop(), actions.stop()]);
      report('connection', message(error));
    } finally {
      busy = false;
      render();
      if (permissionsChanged) {
        permissionsChanged = false;
        void discover(false);
      }
    }
  }

  async function stop() {
    busy = true;
    render();
    state('Отключение…', 'busy');
    const results = await Promise.allSettled([sync.stop(), actions.stop()]);
    busy = false;
    const failure = results.find(result => result.status === 'rejected');
    stoppingFailed=failure?.status==='rejected';
    if (failure?.status === 'rejected') {
      state('Отключение не подтверждено','error');
      report('connection',message(failure.reason));
      render();
      return;
    }
    running=false;
    skip.hidden=true;
    reactions.checked=false;
    reactionPair='';
    motion.value='';
    await discover(false);
  }

  toggle.onclick = () => { if (!busy) void (running ? stop() : discover(true)); };
  refresh.onclick = () => void discover(false);
  client.onPermissionsChanged(() => {
    if (running) return;
    if (busy) { permissionsChanged = true; return; }
    void discover(false);
  });
  conversations.onchange = () => {
    manualChat = conversations.value;
    report('connection', '');
    choosePair();
    void loadActors(executor.value === '' ? '' : 'auto');
  };
  bots.onchange = () => {
    manualBot = bots.value;
    report('connection', '');
    const chat = conversations.value;
    choosePair();
    void loadActors(chat === conversations.value || executor.value === '' ? executor.value : 'auto');
  };
  player.onchange = () => { manualPlayer = player.value; report('connection', ''); void loadActors(executor.value); };
  executor.onchange = () => {
    report('connection', '');
    if (executor.value === '') report('actors', '');
    render();
  };
  remember.onchange = render;
  reactions.onchange = () => { reactionPair=reactions.checked ? reactionKey() : ''; };

  port.oninput = () => {
    discovery++;
    editedAt=performance.now();
    permission = false;
    reactions.checked=false;
    report('game', '');
    report('connection', '');
    manualBot = manualPlayer = '';
    game = undefined;
    choosePair();
    render();
  };
  port.onkeydown = event => { if (event.key === 'Enter') void discover(false); };
  await discover(false);
  // Probe only the chosen loopback port. A status change can update the
  // picker, but can never start a chat, approve tools or replace a companion.
  let checking = false;
  const watch = window.setInterval(async () => {
    if (checking || busy || running || permission || actorLoading || document.hidden ||
        !port.validity.valid || performance.now()-editedAt < 1000) return;
    const generation = discovery;
    const target = port.valueAsNumber;
    checking = true;
    try {
      const reply = await minecraftRequest<Discovery>(client, {port:target});
      if (generation !== discovery || busy || running || actorLoading || port.valueAsNumber !== target) return;
      // Transient failures are common during world load. Keep a valid
      // selection until the mod confirms that the old server is gone.
      if (reply.error === 'busy') return;
      if (game && reply.error === 'unreachable') {
        if (++misses < 2) return;
      }
      misses = 0;
      if (reply.error === 'permission-required' || JSON.stringify(game) !== JSON.stringify(reply.status)) {
        await discover(false, reply);
      }
    } catch { /* The world backend may still be starting. */ }
    finally { checking = false; }
  }, 3000);
  window.addEventListener('pagehide', () => window.clearInterval(watch), {once:true});
}

function message(error: unknown) {
  return error instanceof Error ? error.message : 'Не удалось подключиться к Minecraft.';
}

void startPanel().catch(error => {
  state('Панель недоступна', 'error');
  report('connection', message(error));
  refresh.disabled = false;
  refresh.onclick = () => location.reload();
});
