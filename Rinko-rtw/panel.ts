import { connectPanel } from '@rintawa/bridge';
import { DomainClient } from '@rintawa/domain';
import { createChatSync } from './chat-sync';
import { createActions } from './tools';
import { minecraftRequest } from './minecraft-client';

declare const RINTAWA_DEV: boolean;

type Bot = { id: string; name: string; boundConversation?: string };
type Game = { bots: Bot[]; players: string[]; controlEnabled: boolean };
type Chat = { conversation: string; title: string; character: string };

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
  document.querySelector<HTMLElement>('#executor-setting')!.hidden = !RINTAWA_DEV;
  const restore = 'previous';
  function offerPrevious() {
    if (!RINTAWA_DEV) return;
    executor.querySelector('option[value="previous"]')?.remove();
    if (sync.lastActor) {
      executor.add(new Option('Прежний исполнитель для той же привязки', restore), 0);
      executor.value = restore;
    } else {
      executor.value = '';
    }
  }
  offerPrevious();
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
      let actorId = RINTAWA_DEV ? executor.value || undefined : undefined;
      let actorName = executor.selectedOptions[0]?.text;
      if (actorId === restore) {
        actorId = sync.matchingActor(targetLink);
        if (actorId) {
          const { items } = await characters.request<{ items: { actorId: string; name: string }[] }>(
            'get-actors', { itemIds: [actorId] }, AbortSignal.timeout(4000),
          );
          actorName = items.find(item => item.actorId === actorId)?.name;
        }
        if (!actorId || !actorName) {
          settings.open = true;
          throw new Error('Привязка изменилась или персонаж недоступен. Выбери исполнителя или только переписку.');
        }
      }
      if (RINTAWA_DEV && reactions.checked && !actorId) throw new Error('Для реакции на поглаживание выбери исполнителя Rintawa.');
      const link = { ...targetLink, actorId, reactions: RINTAWA_DEV && reactions.checked };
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
      for (const field of [port, player, bots, conversations, executor, remember, reactions]) field.disabled = true;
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
    for (const field of [port, player, bots, conversations, executor, remember, reactions]) field.disabled = false;
    offerPrevious();
    busy = toggle.disabled = false;
  });

  client.onPermissionsChanged(() => {
    if (waitingPermission && !running && !busy) void start();
  });

  settings.addEventListener('toggle', async () => {
    if (!settings.open || running || loading) return;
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
        const selectedActor = executor.value;
        const actors = [new Option('Только переписка', '')];
        if (sync.lastActor) actors.unshift(new Option('Прежний исполнитель для той же привязки', restore));
        type ActorPage = { items: { id: string; profile: { name: string } }[]; next: string | null };
        let cursor: string | null = null;
        do {
          const page: ActorPage = await characters.request('list', cursor ? { after: cursor } : {}, AbortSignal.timeout(4000));
          for (const actor of page.items) actors.push(new Option(actor.profile.name, actor.id));
          if (cursor && cursor === page.next) break;
          cursor = page.next;
        } while (cursor);
        executor.replaceChildren(...actors);
        executor.value = actors.some(option => option.value === selectedActor) ? selectedActor : '';
      }
    } catch {
      report('settings', 'Не удалось загрузить список диалогов. Для автоматического выбора открой нужный чат.');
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
