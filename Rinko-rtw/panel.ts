import { chooseExecutor } from './executor.mjs';
import { connectPanel } from '@rintawa/bridge';
import { DomainClient } from '@rintawa/domain';
import { createChatSync } from './chat-sync';
import { createActions } from './tools';
import { minecraftRequest } from './minecraft-client';

declare const RINTAWA_DEV: boolean;

type Bot = { id: string; name: string; boundConversation?: string };
type Game = { bots: Bot[]; players: string[]; controlEnabled: boolean };
type Chat = { conversation: string; title: string; character: string };

const motion = document.querySelector<HTMLSelectElement>('#motion')!;
const reactions = document.querySelector<HTMLInputElement>('#reactions')!;
const remember = document.querySelector<HTMLInputElement>('#remember')!;
const port = document.querySelector<HTMLInputElement>('#port')!;
const toggle = document.querySelector<HTMLButtonElement>('#toggle')!;
const status = document.querySelector<HTMLParagraphElement>('#status')!;
const detail = document.querySelector<HTMLParagraphElement>('#connection-detail')!;
const errorsView = document.querySelector<HTMLDivElement>('#errors')!;
const settings = document.querySelector<HTMLDetailsElement>('#settings')!;
const player = document.querySelector<HTMLInputElement>('#player')!;
const peers = document.querySelector<HTMLDataListElement>('#players')!;
const bots = document.querySelector<HTMLSelectElement>('#bots')!;
const conversations = document.querySelector<HTMLSelectElement>('#conversation')!;
const executor = document.querySelector<HTMLSelectElement>('#executor')!;
const errors = new Map<string, string>();

const friendly: Record<string, string> = {
  'no-open-chat': 'Открой диалог с персонажем в Chat и попробуй снова.',
  'multiple-open-chats': 'Открыто несколько диалогов. Нажми на нужный чат или выбери его в настройках.',
  'unreachable': 'Minecraft не отвечает. Проверь, что мир Minecraft открыт и мод запущен.',
  'unexpected-http-status': 'На этом порту отвечает другой сервис или устаревший мод Minecraft.',
  'unsupported-version': 'Версия мода Minecraft не поддерживается.',
};

function report(source: string, error: string) {
  if (error) errors.set(source, error);
  else errors.delete(source);
  errorsView.textContent = [...errors.values()].join('\n');
  errorsView.hidden = errors.size === 0;
}

async function startPanel() {
  const client = await connectPanel((theme, palette) => {
    const root = document.documentElement;
    root.style.colorScheme = theme.mode;
    for (const key of ['background', 'surface', 'raised', 'text', 'muted', 'accent', 'on-accent', 'error', 'border'] as const) {
      root.style.setProperty(`--${key}`, palette[key]);
    }
  });
  port.value = client.initialState.port || (RINTAWA_DEV ? '8765' : port.value);
  const sync = await createChatSync(client, error => report('chat', error));
  const actions = createActions(client, error => report('tools', error), error => report('poll', error));
  const chats = new DomainClient(client, 'rintawa/chat/v1');
  const characters = new DomainClient(client, 'rintawa/character/v2');
  document.querySelector<HTMLElement>('#reactions-setting')!.hidden = !RINTAWA_DEV;
  document.querySelector<HTMLElement>('#motion-setting')!.hidden = !RINTAWA_DEV;
  document.querySelector<HTMLElement>('#executor-setting')!.hidden = !RINTAWA_DEV;
  const workflow = new DomainClient(client, 'rintawa/roleplay/v2');
  const scenes = new DomainClient(client, 'rintawa/scenes/v2');
  type Actor = { actorId: string; name: string };
  async function cast(conversation?: string) {
    const signal = AbortSignal.timeout(6000);
    const {playerId,narratorId} = await workflow.request<{playerId:string;narratorId:string}>('get-roles',{},signal);
    const actors: Actor[] = [];
    if (conversation) {
      const {items} = await scenes.request<{items:string[]}>('get-context-members',{itemId:conversation},signal);
      for (let i=0;i<items.length;i+=64) {
        const page = await characters.request<{items:Actor[]}>('get-actors',{itemIds:items.slice(i,i+64)},signal);
        actors.push(...page.items);
      }
    } else {
      type Page = { items: {id:string;profile:{name:string}}[]; next:string|null };
      let after: string|null = null;
      do {
        const page: Page = await characters.request('list',after ? {after} : {},signal);
        for (const item of page.items) actors.push({actorId:item.id,name:item.profile.name});
        if (after === page.next) break;
        after = page.next;
      } while (after);
    }
    return {actors:actors.filter(a => a.actorId !== playerId),narratorId};
  }

  function actorLabel(actor: Actor, narratorId: string, actors: Actor[]) {
    if (actor.actorId === narratorId) return actor.name + ' · рассказчик';
    const duplicates = actors.filter(a => a.name === actor.name && a.actorId !== narratorId);
    return duplicates.length > 1 ? actor.name + ' · ' + actor.actorId.slice(-6) : actor.name;
  }

  function choices(actors: Actor[], narratorId: string) {
    const prior = executor.value;
    executor.replaceChildren(new Option('Автоматически', 'auto'), new Option('Только переписка', ''),
      ...actors.map(a => new Option(actorLabel(a,narratorId,actors),a.actorId)));
    executor.value = prior === '' || actors.some(a => a.actorId === prior) ? prior : 'auto';
  }
  let running = false;
  let busy = false;
  let waitingPermission = false;
  let loading = false;
  toggle.disabled = false;
  status.textContent = 'Готов к подключению';

  function gameChoices(game: Game) {
    const prior = bots.value;
    bots.replaceChildren(new Option('Автоматически', ''), ...game.bots.map(bot => new Option(bot.name, bot.id)));
    if (game.bots.some(bot => bot.id === prior)) bots.value = prior;
    peers.replaceChildren(...game.players.map(name => new Option(name, name)));
  }

  async function requestGame(target: number) {
    const reply = await minecraftRequest<{ status?: Game; error?: string }>(client, { port: target });
    if (reply.error === 'permission-required') {
      waitingPermission = true;
      await client.request('ui.request-permissions', {
        componentId: 'backend', runtime: ['http-request'],
        httpOrigins: [`http://127.0.0.1:${target}`], secretRead: [],
      });
      return null;
    }
    if (!reply.status) throw new Error(friendly[reply.error ?? ''] ?? 'Не удалось проверить подключение к Minecraft.');
    gameChoices(reply.status);
    return reply.status;
  }

  async function start() {
    if (!port.reportValidity() || !player.reportValidity()) return;
    busy = toggle.disabled = true;
    waitingPermission = false;
    for (const source of [...errors.keys()]) report(source, '');
    status.textContent = 'Подключаемся…';
    detail.hidden = true;
    try {
      const target = port.valueAsNumber;
      const manualBot = bots.value;
      const game = await requestGame(target);
      if (!game) {
        status.textContent = 'Подтверди доступ к Minecraft';
        return;
      }
      if (!game.players?.length) throw new Error('Не найден игрок. Войди в мир Minecraft и проверь версию мода.');
      const nickname = player.value.trim() || (game.players.length === 1 ? game.players[0] : '');
      if (!nickname || !game.players.some(name => name.toLowerCase() === nickname.toLowerCase())) {
        settings.open = true;
        throw new Error(nickname ? `Игрок ${nickname} не в мире Minecraft.` : 'На сервере несколько игроков. Выбери ник в настройках.');
      }
      const bot = manualBot ? game.bots.find(bot => bot.id === manualBot)
        : game.bots.find(bot => bot.boundConversation) ?? (game.bots.length === 1 ? game.bots[0] : null);
      if (!bot) {
        if (game.bots.length) settings.open = true;
        throw new Error(game.bots.length ? 'Выбери бота в настройках.' : 'В Minecraft нет бота. Сначала заспавнь его.');
      }
      let conversation = conversations.value;
      if (!conversation && bot.boundConversation && !remember.checked) {
        conversation = bot.boundConversation;
      }
      if (!conversation && RINTAWA_DEV) {
        const reply = await minecraftRequest<{ chat?: Chat }>(client, { port: target, active_chat: true });
        conversation = reply.chat?.conversation ?? '';
        if (!conversation) {
          const page = await chats.request<ConversationPage>('list', {}, AbortSignal.timeout(4000));
          if (page.items.length === 1 && !page.next) {
            conversation = page.items[0].id;
          } else {
            settings.open = true;
            throw new Error('Открой нужный Chat или выбери диалог в настройках Minecraft.');
          }
        }
      }
      if (!conversation) {
        const reply = await minecraftRequest<{ chat?: Chat; error?: string }>(client, { port: target, active_chat: true });
        if (!reply.chat) throw new Error(friendly[reply.error ?? ''] ?? 'Не удалось найти открытый диалог.');
        conversation = reply.chat.conversation;
      }
      const targetLink = { port: target, player: nickname, conversation, botId: bot.id, remember: remember.checked };
      let actorId: string | undefined;
      let actorName: string | undefined;
      if (RINTAWA_DEV && executor.value !== '') {
        const selection = executor.value;
        const {actors,narratorId} = await cast(conversation);
        let actor = actors.find(a => a.actorId === selection);
        if (selection === 'auto') {
          const page = await chats.request<{items:{attribution?:{kind:string;actorId:string}|null}[]}>(
            'recent',{conversationId:conversation},AbortSignal.timeout(4000));
          const recent = page.items.slice().reverse().flatMap(row =>
            row.attribution?.kind === 'actor' ? [row.attribution.actorId] : []);
          actor = chooseExecutor(actors,{botName:bot.name,narratorId,previous:sync.matchingActor(targetLink),recent});
        }
        if (!actor) {
          settings.open = true;
          choices(actors,narratorId);
          throw new Error(actors.length ? 'Выбери исполнителя из участников этого диалога.' :
            'В сцене нет персонажей. Добавь персонажа или выбери «Только переписка».');
        }
        actorId = actor.actorId;
        actorName = actorLabel(actor,narratorId,actors);
      }
      if (RINTAWA_DEV && reactions.checked && !actorId) throw new Error('Для реакции на поглаживание выбери исполнителя Rintawa.');
      const link = { ...targetLink, actorId, motion:actorId ? motion.value : undefined, reactions: RINTAWA_DEV && reactions.checked };
      await actions.start(link);
      const chat = await sync.start(link);
      running = true;
      toggle.textContent = 'Остановить';
      toggle.classList.add('secondary');
      status.textContent = 'Подключено';
      status.dataset.connected = 'true';
      detail.textContent = `${RINTAWA_DEV ? '' : `${chat.character} · `}${chat.title} → ${nickname} (${bot.name})`;
      if (RINTAWA_DEV) {
        detail.textContent += link.actorId
          ? ` · Исполнитель: ${actorName ?? link.actorId}`
          : ' · Только переписка: исполнитель не выбран';
      }
      if (remember.checked || bot.boundConversation === conversation) detail.textContent += ' · Привязан к миру';
      if (link.reactions) detail.textContent += ' · Реакции включены';
      remember.checked = false;
      detail.hidden = false;
      if (!game.controlEnabled) report('control', 'Чат работает. На сетевом сервере управление ботом включает оператор командой /rin-tools enable.');
      for (const field of [port, player, bots, conversations, executor, motion, remember, reactions]) field.disabled = true;
      settings.open = false;
    } catch (error) {
      await Promise.allSettled([sync.stop(), actions.stop()]);
      status.textContent = 'Не подключено';
      report('connection', message(error));
    } finally {
      busy = toggle.disabled = false;
    }
  }

  toggle.addEventListener('click', async () => {
    if (busy) return;
    if (!running) {
      await start();
      return;
    }
    busy = toggle.disabled = true;
    status.textContent = 'Останавливаем…';
    const results = await Promise.allSettled([sync.stop(), actions.stop()]);
    for (const source of [...errors.keys()]) report(source, '');
    const failure = results.find(result => result.status === 'rejected');
    if (failure?.status === 'rejected') report('connection', message(failure.reason));
    running = false;
    status.textContent = 'Остановлено';
    delete status.dataset.connected;
    detail.hidden = true;
    toggle.textContent = 'Запустить';
    toggle.classList.remove('secondary');
    motion.value='';
    for (const field of [port, player, bots, conversations, executor, motion, remember, reactions]) field.disabled = false;
    busy = toggle.disabled = false;
  });

  client.onPermissionsChanged(() => {
    if (waitingPermission && !running && !busy) void start();
  });

  settings.addEventListener('toggle', async () => {
    if (!settings.open || running || loading || busy) return;
    loading = true;
    const selected = conversations.value;
    try {
      const options = [new Option('Открытый чат', '')];
      let after: string | null = null;
      do {
        const page: ConversationPage = await chats.request('list', after ? { after } : {}, AbortSignal.timeout(4000));
        for (const row of page.items) if (RINTAWA_DEV || row.conversation.characterId) options.push(new Option(row.conversation.title, row.id));
        if (after && after === page.next) break;
        after = page.next;
      } while (after);
      conversations.replaceChildren(...options);
      conversations.value = options.some(option => option.value === selected) ? selected : '';
      if (RINTAWA_DEV) {
        const {actors,narratorId} = await cast(conversations.value || undefined);
        if (!busy && !running) choices(actors,narratorId);
      }
    } catch {
      report('settings', 'Не удалось загрузить диалоги или персонажей. Проверь настройку ролей в мире.');
    } finally {
      loading = false;
    }
  });
}

function message(error: unknown) {
  return error instanceof Error ? error.message : 'Не удалось подключиться к Minecraft.';
}

void startPanel().catch(error => {
  status.textContent = 'Не подключено';
  report('connection', message(error));
});

type ConversationPage = {
  items: { id: string; conversation: { characterId?: string | null; title: string } }[];
  next: string | null;
};
