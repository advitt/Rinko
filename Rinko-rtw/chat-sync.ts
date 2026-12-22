import { traits, reaction, type Expression } from './motion';
import type { Client } from '@rintawa/bridge';
import { DomainClient } from '@rintawa/domain';
import type { createDevInbox as makeDevInbox, createReactions as makeReactions, Gesture, Prompt, Receipt } from './dev-inbox';
import { minecraftRequest } from './minecraft-client';

type Conversation = { title: string; characterId: string | null };
declare const RINTAWA_DEV: boolean;
declare const createDevInbox: typeof makeDevInbox;
declare const createReactions: typeof makeReactions;
type Entry = { entryId: string; messageId: string; attribution?: { name: string; actorId?: string } | null; message: { role: string; text: string; revision?:string } };
export type ChatLink = { conversation: string; player: string; port: number; actorId?: string; botId?: string; remember?: boolean; reactions?: boolean; motion?: string; sessionId?: string };
type Binding = ChatLink & { cursor: string; inboxHead: string; receipt?: Receipt };

export async function createChatSync(client: Client, reportError: (error: string) => void) {
  const chats = new DomainClient(client, 'rintawa/chat/v1');
  const characters = new DomainClient(client, 'rintawa/character/v1');
  const receive = RINTAWA_DEV ? createDevInbox(client, chats) : undefined;
  const saved = await client.getState();
  const [savedBot, savedActor, savedMotion] = (saved.executor ?? '').split('/');
  const receipt = RINTAWA_DEV && saved.receipt ? JSON.parse(saved.receipt) as Receipt : undefined;
  if (receipt && saved.run) receipt.operation = JSON.parse(saved.run);
  if (receipt && saved.admission) receipt.admission = saved.admission;
  let previous: Binding | null = saved.conversation && saved.player && saved.port
    ? { conversation: saved.conversation, player: saved.player, port: Number(saved.port),
      cursor: saved.cursor ?? '', inboxHead: saved.inboxHead ?? '',
      botId: savedBot, actorId: savedActor, motion:savedMotion, receipt }
    : null;
  let session: {
    binding: Binding; character: string; abort: AbortController; echoes: Map<string, string>;
    react?: ReturnType<typeof makeReactions>;
    timer?: ReturnType<typeof setTimeout>; work?: Promise<void>;
  } | null = null;

  async function save(binding: Binding) {
    const { operation, admission, ...receipt } = binding.receipt ?? {};
    await client.setState({
      conversation: binding.conversation, player: binding.player, port: String(binding.port),
      cursor: binding.cursor, inboxHead: binding.inboxHead,
      // ViewState allows eight keys, including the in-flight receipt and operation.
      ...(RINTAWA_DEV && binding.botId && binding.actorId
        ? { executor: [binding.botId,binding.actorId,binding.motion].filter(Boolean).join('/') } : {}),
      ...(binding.receipt ? { receipt: JSON.stringify(receipt) } : {}),
      ...(operation ? { run: JSON.stringify(operation) } : {}),
      ...(admission ? { admission } : {}),
    });
    previous = { ...binding };
  }

  async function inbox(binding: Binding) {
    const response = await minecraftRequest<{ messages?: Prompt[]; gesture?: Gesture; error?: string }>(client, {
      port: binding.port, inbox: binding.player,
      inbox_binding: { conversation: binding.conversation, head: binding.inboxHead, session:binding.sessionId },
    });
    if (!Array.isArray(response.messages)) throw new Error(`Нет связи с очередью Minecraft${response.error ? ` (${response.error})` : ''}.`);
    return {prompts:response.messages, gesture:response.gesture};
  }

  async function signal(binding: Binding, role: 'start' | 'stop'): Promise<void> {
    const reply = await minecraftRequest<{ delivered?: boolean; error?: string }>(client, {
      port: binding.port, chat: { conversationId: binding.conversation, player: binding.player, role, botId: binding.botId, remember: binding.remember,
        sessionId:binding.sessionId, actorId:binding.actorId, motion:role==='start' ? traits(binding.motion) : undefined },
    });
    if (reply.error === 'player-offline') throw new Error('Игрок вышел из мира. Обнови список игроков.');
    // The mod returns 422 before opening the session if it cannot save a companion.
    // Retry once without saving, never after a timeout or an ambiguous delivery.
    if (role === 'start' && binding.remember && reply.error === 'binding-unavailable') {
      binding.remember = false;
      return signal(binding, role);
    }
    if (!reply.delivered) throw new Error('Не удалось подключить чат Rinko. Проверь связь и повтори попытку.');
  }

  async function poll(current: NonNullable<typeof session>) {
    const binding = current.binding;
    const errors: string[] = [];
    // A provider can take longer than the 20 s lease. Renew during long
    // execution.observe calls without starting a second consumer of /rin.
    const keepAlive=binding.sessionId ? setInterval(()=>{
      if (session===current) void inbox(binding).catch(()=>{});
    },8000) : undefined;
    try {
      const {prompts, gesture} = await inbox(binding);
      if (receive && session === current) {
        const head = prompts.findIndex(prompt => prompt.id === binding.inboxHead);
        const prompt = binding.receipt
          ? prompts.find(prompt => prompt.id === binding.receipt?.event)
          : prompts[head + 1];
        if (current.react && gesture) {
          await current.react(gesture,binding,current.abort.signal,!!prompt || !!binding.receipt);
        }
        if (prompt) {
          await receive(binding.conversation, prompt, current.abort.signal, binding.receipt, async receipt => {
            await save({ ...binding, receipt });
            binding.receipt = receipt;
            if (receipt) current.echoes.set(receipt.messageId, prompt.id);
          }, binding.actorId);
          await save({ ...binding, inboxHead: prompt.id, receipt: undefined });
          binding.inboxHead = prompt.id;
          binding.receipt = undefined;
        } else if (binding.receipt) {
          throw new Error('Неподтверждённое событие /rin исчезло из очереди Minecraft.');
        }
      }
    } catch (error) {
      errors.push(message(error));
    }
    finally { clearInterval(keepAlive); }
    if (session !== current) return;
    try {
      const page = await chats.request<{ items: Entry[] }>(
        'page', { conversationId: binding.conversation, after: binding.cursor || null }, AbortSignal.timeout(4000),
      );
      let savedCursor = binding.cursor;
      for (const entry of page.items) {
        if (session !== current) return;
        if ((entry.message.role === 'assistant' || entry.message.role === 'user') && entry.message.text.trim()) {
          const mine=entry.message.role==='assistant' && binding.actorId && entry.attribution?.actorId===binding.actorId;
          let expression:Expression|undefined;
          if (mine && entry.message.revision) {
            const detail=await chats.request<{expression?:Expression}>('get-message',{
              conversationId:binding.conversation,entryId:entry.entryId,messageId:entry.messageId,
              expectedRevision:entry.message.revision,
            },AbortSignal.timeout(2000)).catch(()=>undefined);
            if (session!==current) return;
            expression=detail?.expression;
          }
          const response = await minecraftRequest<{ delivered?: boolean; error?: string }>(client, {
            port: binding.port,
            chat: {
              conversationId: binding.conversation, messageId: entry.messageId,
              sessionId:binding.sessionId, actorId:entry.attribution?.actorId,
              cue:mine ? reaction(entry.message.text,expression) : undefined,
              role: entry.message.role, botId: binding.botId, promptId: current.echoes.get(entry.messageId),
              player: binding.player, character: entry.attribution?.name || (entry.message.role === 'user'
                ? binding.player : current.character), text: entry.message.text,
            },
          });
          if (!response.delivered) {
            throw new Error(response.error === 'player-offline'
              ? `Игрок ${binding.player} не в мире Minecraft.`
              : `Не удалось отправить реплику в Minecraft${response.error ? ` (${response.error})` : ''}.`);
          }
          current.echoes.delete(entry.messageId);
          binding.cursor = entry.entryId;
          await save(binding);
          savedCursor = binding.cursor;
        }
        binding.cursor = entry.entryId;
      }
      if (savedCursor !== binding.cursor) await save(binding);
    } catch (error) {
      errors.push(message(error));
    }
    if (session === current) {
      reportError(errors.join('\n'));
      currentSchedule(current);
    }
  }

  return {
    get lastActor() { return previous?.actorId; },
    matchingActor(link: ChatLink) {
      return previous && previous.conversation === link.conversation && previous.player === link.player
        && previous.port === link.port && previous.botId === link.botId ? previous.actorId : undefined;
    },
    async start(link: ChatLink) {
      const recent = await chats.request<{ conversation: Conversation & { lastEntryId?: string | null }; head: string | null }>(
        'recent', { conversationId: link.conversation }, AbortSignal.timeout(4000),
      );
      const itemId = recent.conversation.characterId;
      if (!RINTAWA_DEV && !itemId) throw new Error('В выбранном диалоге нет персонажа.');
      const character = RINTAWA_DEV ? 'Assistant' : (await characters.request<{ card: { name: string } }>(
        'get', { itemId }, AbortSignal.timeout(4000),
      )).card.name;
      const saved = previous?.conversation === link.conversation && previous.player === link.player && previous.port === link.port
        ? previous : null;
      const binding: Binding = {
        sessionId:RINTAWA_DEV && link.actorId ? crypto.randomUUID() : undefined,
        ...link, cursor: (RINTAWA_DEV ? recent.conversation.lastEntryId : recent.head) ?? '',
        inboxHead: saved?.inboxHead ?? '',
        receipt: saved?.receipt,
      };
      if (binding.actorId && !binding.motion && saved && saved.botId === binding.botId && saved.actorId === binding.actorId)
        binding.motion = saved.motion;
      if (!binding.receipt) {
        const queue = await minecraftRequest<{ messages?: Prompt[]; error?: string }>(client, {
          port: link.port, inbox: link.player,
        });
        if (!Array.isArray(queue.messages)) throw new Error('Не удалось открыть очередь Minecraft.');
        binding.inboxHead = queue.messages.at(-1)?.id ?? '';
      }
      // The panel has no live session to stop yet. A failed handshake must
      // release the queue and keep the last working chat and actor intact.
      let started = false;
      try {
        await inbox(binding);
        await signal(binding, 'start');
        started = true;
        await save(binding);
      } catch (error) {
        if (started) await signal(binding, 'stop').catch(() => {});
        await minecraftRequest(client, {port: binding.port, clear_inbox: true}).catch(() => {});
        throw error;
      }
      const current = { binding, character, react: RINTAWA_DEV && link.reactions ? createReactions(client,chats) : undefined, abort: new AbortController(), echoes: new Map<string, string>() };
      session = current;
      currentSchedule(current);
      return { title: recent.conversation.title, character, remembered: binding.remember };
    },
    async stop() {
      const current = session;
      session = null;
      if (current) {
        clearTimeout(current.timer);
        current.abort.abort();
        await current.work;
        await signal(current.binding, 'stop').catch(() => {});
        await minecraftRequest(client, { port: current.binding.port, clear_inbox: true }).catch(() => {});
      }
    },
  };

  function currentSchedule(current: NonNullable<typeof session>) {
    current.timer = setTimeout(() => { current.work = poll(current); }, 2000);
  }
}

function message(error: unknown) {
  return error instanceof Error ? error.message : 'Связь с Minecraft прервалась.';
}
