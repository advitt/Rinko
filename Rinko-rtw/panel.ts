import { localizePanel, msg, option, put, resolve, t, type Label } from './i18n';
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
type Choice = { id: string; label: Label };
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
const errors = new Map<string, Label>();

const friendly: Record<string, Label> = {
  'unreachable': msg('openWorld'),
  'unexpected-http-status': msg('portBusy'),
  'unsupported-version': msg('unsupportedMod'),
  'invalid-response': msg('badReply'),
  'busy': msg('busy'),
};

function report(source: string, error: Label) {
  if (error) errors.set(source, error);
  else errors.delete(source);
  put(errorsView, () => [...new Set([...errors.values()].flatMap(label=>resolve(label).split('\n'))
    .map(line=>line==='unavailable' ? t('serviceUnavailable') : line))].join('\n'));
  errorsView.hidden = errors.size === 0;
}

function state(text: Label, kind = '') {
  put(status, text);
  status.dataset.state = kind;
}

function options(field: HTMLSelectElement, items: Choice[], value: string, placeholder: Label) {
  const valid = items.some(item => item.id === value);
  const rows = items.map(item => option(item.label, item.id));
  if (!valid) rows.unshift(option(placeholder, ''));
  field.replaceChildren(...rows);
  field.value = valid ? value : '';
}

function describe(name: string, id: string, names: string[]) {
  return names.filter(n => n === name).length > 1 ? name + ' · ' + id.slice(-6) : name;
}

function summary(rows: [Label, Label][]) {
  detail.replaceChildren(...rows.map(([key, text]) => {
    const row = document.createElement('p');
    const value = document.createElement('strong');
    const title = document.createElement('span');
    put(title, key);
    put(value, text);
    row.append(title, value);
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
  }, () => {
    // The old server has revoked this session. Stop renewing its actions as well.
    void stop().then(()=>{ if (!stoppingFailed) report('connection',msg('staleSession')); });
  });
  skip.onclick=async()=>{
    if(busy)return;
    busy=true;
    ++discovery;
    render();
    try {
      await sync.skip(port.valueAsNumber,game?.serverId);
      report('connection','');
      report('chat','');
    } catch (error) {
      report('chat',message(error));
    } finally {
      busy=false;
      render();
    }
  };
  const actions = createActions(client, error => report('tools', error), error => report('poll', error),sync.finishTask);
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
  let castNames=new Map<string,string>();
  let manualChat = '', manualBot = '', manualPlayer = '';
  let replacement = '';
  let savedBot:Bot|undefined;
  let stoppingFailed=false;
  let discovery=0, misses=0, editedAt=-Infinity;

  async function listChats() {
    const items: Row[] = [];
    const seen = new Set<string>();
    let after: string | null = null;
    do {
      const page: { items: Row[]; next: string | null } = await chats.request('list',
        after ? { after } : {}, AbortSignal.timeout(4500));
      for (const row of page.items) if (RINTAWA_DEV || row.conversation.characterId) items.push(row);
      after = page.next;
      if (after && seen.has(after)) throw new Error(t('duplicatePage'));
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
    reactions.checked = !chatOnly && sync.reactionsEnabled;
    motion.disabled = reactions.disabled = picking || chatOnly;
    port.disabled = remember.disabled = picking;
    const pending=game && !running ? sync.pendingChat(port.valueAsNumber,game.serverId) : undefined;
    const title=pending && rows.find(row=>row.id===pending)?.conversation.title;
    report('previous',pending ? title ? msg('checkPrevious',{chat:title}) : msg('checkResult') : '');
    skip.hidden=running ? !sync.blocked : !pending;
    skip.disabled=busy;
    toggle.disabled = busy || actorLoading || !!pending || (!running && !permission && !empty && !ready);
    toggle.classList.toggle('secondary', running);
    put(toggle, stoppingFailed ? msg('retryDisconnect') : running ? msg('disconnect') : permission ? msg('allowMinecraft') :
      !game ? msg('checkConnection') : empty ? msg('checkAgain') : msg('connect'));
    element('world-info').hidden = running || permission || !game;
    element('world-info').dataset.found = String(!!game);
    const version=game?.modVersion;
    put(element('world-label'), game
      ? () => t('worldFound') + (version ? ' · Rinko ' + version : '')
      : '');
    showInstall?.(!!game, running, busy);
    element('pair-fields').hidden = !game;
    for (const id of ['motion-setting','reactions-setting']) element(id).hidden = !RINTAWA_DEV || !game;
    if (!game) element('remember-setting').hidden = true;
    if (busy || running) return;
    let message: Label = '';
    if (permission || !game) message = '';
    else if (!game.players.length) message = msg('joinWorld');
    else if (!game.bots.length) message = msg('spawnBot');
    else if (!rows.length) message = msg('createChat');
    else if (!conversations.value) message = msg('selectChatHint');
    else if (!bot) message = msg('selectBotHint');
    else if (!player.value) message = msg('selectPlayerHint');
    else if (actorLoading) message = msg('loadingActors');
    else if (RINTAWA_DEV && !chatOnly && !selectedActor()) message = msg('chooseMode');
    else if (replacement && remember.checked && savedBot) {
      const old=rows.find(row=>row.id===savedBot?.boundConversation)?.conversation.title || savedBot.boundConversation;
      const next=rows.find(row=>row.id===conversations.value)?.conversation.title;
      message=msg('replaceWarning',{before:savedBot.name+' / '+old,after:bot.name+' / '+next});
    }
    else if (chatOnly) message = msg('chatOnlyHint');
    else if (bot.boundConversation === conversations.value) message = msg('linkedHint');
    put(hint, message);
    state(ready ? msg('ready') : permission ? msg('accessNeeded') : game ? msg('settingUp') : msg('waiting'),
          ready ? 'online' : !game && !permission ? 'waiting' : '');
  }

  async function loadActors(prior = 'auto') {
    const ticket = ++actorRequest;
    autoActor = undefined;
    castNames.clear();
    const conversation = conversations.value;
    report('actors', '');
    actorLoading = RINTAWA_DEV && !!conversation;
    executor.replaceChildren(option(actorLoading ? msg('loading') : msg('selectChat'), 'auto'));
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
      castNames=new Map(actors.map(a=>[a.actorId,a.name]));
      const label = (a: Actor) => a.actorId === narratorId ? a.name + ' · ' + t('narrator') : describe(a.name, a.actorId, names);
      const suggested = autoActor;
      executor.replaceChildren(option(suggested ? () => label(suggested) + ' · ' + t('auto') : msg('chooseActor'), 'auto'),
        ...actors.map(a => option(() => label(a), a.actorId)), option(msg('chatOnly'), ''));
      executor.value = prior === '' || actors.some(a => a.actorId === prior) ? prior : 'auto';
      if (!actors.length && prior !== '') report('actors', msg('noCast'));
    } catch {
      if (ticket !== actorRequest) return;
      executor.replaceChildren(option(msg('noScene'), 'auto'), option(msg('chatOnly'), ''));
      if (prior === '') executor.value = '';
      else report('actors', msg('castError'));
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
    const titles = rows.map(r => r.conversation.title);
    options(conversations, rows.map(({id, conversation: c}) => ({
      id, label: () => describe(c.title || t('untitled'), id, titles.map(v => v || t('untitled'))) + (id === active ? ' · ' + t('openChat') : ''),
    })), chat, rows.length ? msg('selectChat') : msg('noChats'));
    options(bots, available.map(b => ({id: b.id, label: b.name})), bot?.id ?? '',
      permission ? msg('gamePermission') : !game ? msg('offline') : available.length ? msg('chooseBot') : msg('noBots'));
    // A Minecraft save has one companion. Never carry consent to replace it to another pair.
    const saved = savedBot = game?.savedBot ?? available.find(b => b.boundConversation);
    const same = !!saved && saved.id === bots.value && saved.boundConversation === conversations.value;
    const conflict = saved && !same ? [saved.id, saved.boundConversation, bots.value, conversations.value].join('/') : '';
    if (replacement !== conflict) remember.checked = !conflict;
    replacement = conflict;
    element('remember-setting').hidden = same;
    put(element('remember-title'), conflict ? msg('replaceLink') : msg('rememberLink'));
    const names = game?.players ?? [];
    options(player, names.map(id => ({id, label: id})), manualPlayer || (names.length === 1 ? names[0] : ''), msg('selectPlayer'));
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
    put(hint, '');
    state(connect ? msg('connecting') : msg('discovering'), 'busy');
    render();
    try {
      const [list, focused, reply] = await Promise.all([
        listChats().catch(() => {
          report('chats', msg('listError'));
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
      }
      if (!game && !permission && reply.error !== 'unreachable') report('game', friendly[reply.error ?? ''] || reply.error || msg('noReply'));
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
        report('connection', msg('listChanged'));
        return;
      }
      if (!bot || !conversation || !player.value || (RINTAWA_DEV && executor.value !== '' && !actorId)) return;
      const link = {port: target, conversation, botId: bot.id, player: player.value, actorId,
        actorName: actorId ? castNames.get(actorId) : undefined,
        motion: actorId ? motion.value : undefined, remember: remember.checked && bot.boundConversation !== conversation,
        serverId:game.serverId, replaceBot:replacement ? savedBot?.id : undefined,
        replaceChat:replacement ? savedBot?.boundConversation : undefined,
        reactions: !!actorId && reactions.checked};
      const chat = await sync.start(link);
      if (!RINTAWA_DEV || actorId) await actions.start({...link,sessionId:chat.sessionId});
      running = true;
      state(msg('connected'), 'online');
      const info: [Label, Label][] = [[msg('chat'), chat.title], [msg('bot'), bot.name], [msg('player'), link.player]];
      if (RINTAWA_DEV) info.splice(1, 0, [msg('actor'), actorId ?
        () => [...executor.options].find(o=>o.value===actorId)?.text ?? executor.selectedOptions[0].text : msg('chatOnly')]);
      if (chat.remembered || bot.boundConversation === conversation) info.push([msg('link'), msg('worldSaved')]);
      else if (link.remember) info.push([msg('link'), msg('sessionOnly')]);
      if (link.reactions) info.push([msg('reactions'), msg('enabled')]);
      summary(info);
      report('actors', '');
      element<HTMLDetailsElement>('settings').open = false;
      if (actorId && !game.controlEnabled) report('control', msg('controlOff'));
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
    state(msg('disconnecting'), 'busy');
    const results = await Promise.allSettled([sync.stop(), actions.stop()]);
    busy = false;
    const failure = results.find(result => result.status === 'rejected');
    stoppingFailed=failure?.status==='rejected';
    if (failure?.status === 'rejected') {
      state(msg('unconfirmed'),'error');
      report('connection',message(failure.reason));
      render();
      return;
    }
    running=false;
    skip.hidden=true;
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
  reactions.onchange = () => { sync.reactionsEnabled = reactions.checked; };

  port.oninput = () => {
    discovery++;
    editedAt=performance.now();
    permission = false;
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
  return error instanceof Error ? error.message : t('connectError');
}

localizePanel();
void startPanel().catch(error => {
  state(msg('unavailable'), 'error');
  report('connection', message(error));
  refresh.disabled = false;
  refresh.onclick = () => location.reload();
});
