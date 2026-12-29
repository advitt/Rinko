import { t } from './i18n';
import { traits, reaction, type Expression } from './motion';
import type { Client } from '@rintawa/bridge';
import { DomainClient, DomainError } from '@rintawa/domain';
import type { createDevInbox as makeDevInbox, createReactions as makeReactions, Gesture, Prompt, Receipt } from './dev-inbox';
import { minecraftRequest } from './minecraft-client';

type Conversation = { title: string; characterId: string | null };
declare const RINTAWA_DEV: boolean;
declare const createDevInbox: typeof makeDevInbox;
declare const createReactions: typeof makeReactions;
type Entry = { entryId: string; messageId: string; attribution?: { name: string; actorId?: string } | null; message: { role: string; text: string; revision?:string } };
type Recent = { conversation: Conversation & {lastEntryId?: string | null}; head: string | null; items?: Entry[]; older?: string | null };
type Archived = { id:string; name:string; mine:boolean; text:string };
export type ChatLink = { conversation: string; player: string; port: number; actorId?: string; actorName?:string; botId?: string; remember?: boolean; reactions?: boolean; motion?: string; sessionId?: string; serverId?: string; replaceBot?: string; replaceChat?: string };
type TaskReply = {text:string; ids?:string[]; attempts:number};
type Binding = ChatLink & { gestureAck?:string; cursor: string; inboxHead: string; receipt?: Receipt };

class StaleSession extends Error {
  constructor() { super(t('staleSession')); }
}

export async function createChatSync(client: Client, reportError: (error: string) => void, onStale?: () => void) {
  const chats = new DomainClient(client, 'rintawa/chat/v1');
  const characters = new DomainClient(client, 'rintawa/character/v1');
  const receive = RINTAWA_DEV ? createDevInbox(client, chats) : undefined;
  // The lifetime of Orbit's drawer is shorter than that of its world.
  const worldId = client.worldId ?? undefined;
  const restored = worldId ? await minecraftRequest<{state?:Record<string,string>}>(client,
    {port:1, read_panel:true}) : undefined;
  const saved = restored?.state ?? await client.getState();
  let blocked = false;
  let notice = '';
  const [savedBot, savedActor, savedMotion, savedServer, savedReactions] = (saved.executor ?? '').split('/');
  // Carry an explicit opt-out in the existing field, leaving space for delivery receipts.
  let reactionsEnabled = savedReactions !== 'off';
  const receipt = RINTAWA_DEV && saved.receipt ? JSON.parse(saved.receipt) as Receipt : undefined;
  if (receipt && saved.run) receipt.operation = JSON.parse(saved.run);
  if (receipt && saved.admission?.startsWith('{')) receipt.admission = JSON.parse(saved.admission);
  let previous: Binding | null = saved.conversation && saved.player && saved.port
    ? { conversation: saved.conversation, player: saved.player, port: Number(saved.port),
      cursor: saved.cursor ?? '', inboxHead: saved.inboxHead ?? '',
      botId:savedBot, actorId:savedActor || undefined, motion:savedMotion, serverId:savedServer, receipt }
    : null;
  let session: {
    binding: Binding; character: string; abort: AbortController; echoes: Map<string, string>;
    react?: ReturnType<typeof makeReactions>;
    pendingAck?: string;
    unavailablePolls?: number;
    receiptRetries?: number;
    observers: Set<Promise<void>>;
    results: Map<string,TaskReply>;
    timer?: ReturnType<typeof setTimeout>; work?: Promise<void>;
  } | null = null;

  async function save(binding: Binding) {
    const { operation, admission, ...receipt } = binding.receipt ?? {};
    const state = {
      conversation: binding.conversation, player: binding.player, port: String(binding.port),
      cursor: binding.cursor, inboxHead: binding.inboxHead,
      // ViewState allows eight keys, including the in-flight receipt and operation.
      ...(binding.botId
        ? { executor: [binding.botId,binding.actorId,binding.motion,binding.serverId].join('/') + (reactionsEnabled ? '' : '/off') } : {}),
      ...(binding.receipt ? { receipt: JSON.stringify(receipt) } : {}),
      ...(operation ? { run: JSON.stringify(operation) } : {}),
      ...(admission ? { admission: JSON.stringify(admission) } : {}),
    };
    if (worldId) {
      const reply = await minecraftRequest<{saved?:boolean}>(client, {port:binding.port, save_panel:state});
      if (!reply.saved) throw new Error(t('deliveryError'));
    }
    await client.setState(state);
    previous = { ...binding };
  }

  async function inbox(binding: Binding) {
    const response = await minecraftRequest<{ messages?: Prompt[]; gesture?: Gesture; error?: string;
      supportsHistory?:boolean; historyBefore?:string }>(client, {
      port: binding.port, inbox: binding.player,
      inbox_binding: { conversation: binding.conversation, head: binding.inboxHead, gesture:binding.gestureAck, session:binding.sessionId },
    });
    if (response.error==='stale-session') throw new StaleSession();
    if (!Array.isArray(response.messages)) throw new Error(t('queueConnection',{error:response.error ? ` (${response.error})` : ''}));
    return {prompts:response.messages, gesture:response.gesture, supportsHistory:response.supportsHistory,
      historyBefore:response.supportsHistory?response.historyBefore:undefined};
  }

  // The recent endpoint returns up to 32 entries in chronological order.
  // Keep older-page cursors separate from the live forward cursor and mailbox ACKs.
  async function restore(binding:Binding,page:Recent,before?:string,signal?:AbortSignal) {
    const batches:Archived[][]=[[]];
    const encoder=new TextEncoder();
    let size=0, echoedPrompt:string|undefined;
    for (const entry of page.items ?? []) {
      const {role,text}=entry.message;
      if ((role!=='user' && role!=='assistant') || !text.trim()) continue;
      const mine=role==='user';
      if (mine && binding.receipt?.messageId===entry.messageId) echoedPrompt=binding.receipt.event;
      const name=(entry.attribution?.name || (mine?binding.player:t('narratorName')))
        .replace(/[\x00-\x1f\x7f-\x9f]/g,' ').slice(0,256);
      const parts=splitReply(text);
      for (const [index,part] of parts.entries()) {
        const id=index===0?entry.messageId:await partId(entry.messageId,index);
        const row={id,mine,name,text:part};
        const bytes=encoder.encode(JSON.stringify(row)).length+1;
        if (size && size+bytes>44*1024) { batches.push([]); size=0; }
        batches.at(-1)!.push(row);
        size+=bytes;
      }
    }
    for (const [index,rows] of batches.entries()) {
      signal?.throwIfAborted();
      const result=await minecraftRequest<{delivered?:boolean;error?:string}>(client,{port:binding.port,chat:{
        role:'history',player:binding.player,sessionId:binding.sessionId,conversationId:binding.conversation,
        serverId:binding.serverId,archive:{before,older:page.older,index,last:index===batches.length-1,rows,echoedPrompt}
      }});
      if (result.error==='stale-session') throw new StaleSession();
      if (!result.delivered) throw new Error(t('deliveryError'));
    }
  }

  async function signal(binding: Binding, role: 'start' | 'stop'): Promise<void> {
    const reply = await minecraftRequest<{ delivered?: boolean; error?: string }>(client, {
      port: binding.port, chat: { conversationId: binding.conversation, player: binding.player, role, botId: binding.botId, remember: binding.remember,
        worldId, serverId:binding.serverId, replaceBot:binding.replaceBot, replaceChat:binding.replaceChat,
        sessionId:binding.sessionId, actorId:binding.actorId,
        contacts:role==='start' && !!binding.actorId && !!binding.reactions,
        motion:role==='start' ? traits(binding.motion) : undefined },
    });
    if (reply.error === 'player-offline') throw new Error(t('playerLeft'));
    // The mod returns 422 before opening the session if it cannot save a companion.
    // Retry once without saving, never after a timeout or an ambiguous delivery.
    if (role === 'start' && binding.remember && reply.error === 'binding-unavailable') {
      binding.remember = false;
      return signal(binding, role);
    }
    if (reply.error==='binding-changed') throw new Error(t('linkChanged'));
    if (reply.error==='pending-messages') throw new Error(t('pending'));
    if (role==='stop' && reply.error==='stale-session') return;
    if (role==='stop' && !reply.delivered) throw new Error(t('retryStop'));
    if (!reply.delivered) throw new Error(t('linkFailed'));
  }

  // No operation handle survived and replay would risk duplicating the user's
  // command. Acknowledge just this event, never discard the game's mailbox.
  function pendingFor(port:number, serverId?:string) {
    const receipt=previous?.receipt;
    if (session || !serverId || previous?.serverId!==serverId || previous.port!==port ||
        !receipt || receipt.conversation!==previous.conversation || receipt.phase!=='execution' ||
        receipt.operation || receipt.admission) return undefined;
    return previous;
  }

  async function skipEvent(binding:Binding) {
    const receipt=binding.receipt;
    if (!receipt) throw new Error(t('staleSession'));
    const {prompts}=await inbox({...binding,inboxHead:''});
    const index=prompts.findIndex(p=>p.id===receipt.event);
    if (index>0) throw new Error(t('queueChanged'));
    if (index===0 && binding.sessionId) {
      const after=await inbox({...binding,inboxHead:receipt.event});
      if (after.prompts.some(p=>p.id===receipt.event)) throw new Error(t('queueChanged'));
    }
    const inboxHead=index===0?receipt.event:binding.inboxHead;
    await save({...binding,inboxHead,receipt:undefined});
    binding.inboxHead=inboxHead;
    binding.receipt=undefined;
    blocked=false;
    notice='';
    reportError('');
  }

  async function acknowledgedInbox(current: NonNullable<typeof session>) {
    const head = current.binding.inboxHead;
    const response = await inbox(current.binding);
    if (current.pendingAck === head) {
      if (response.prompts.some(p => p.id === head)) throw new Error(t('queueChanged'));
      current.pendingAck = undefined;
    }
    return response;
  }

  function lost(current: NonNullable<typeof session>, error:unknown) {
    if (!(error instanceof StaleSession)) return false;
    if (session===current && !current.abort.signal.aborted) {
      current.abort.abort();
      reportError(error.message);
      onStale?.();
    }
    return true;
  }

  function watch(current:NonNullable<typeof session>, run:Promise<void|string>, prompt?:Prompt) {
    const task=run.then(refusal=>{
      if (refusal && session===current && !current.abort.signal.aborted) notice=refusal;
    }).catch(async error=>{
      if (session!==current || current.abort.signal.aborted) return;
      const binding=current.binding;
      if (prompt && message(error)==='invalid-character-reply') {
        notice=t('checkTask');
        await minecraftRequest(client,{port:binding.port,chat:{
          conversationId:binding.conversation, sessionId:binding.sessionId, player:binding.player,
          role:'assistant', character:'Rinko', messageId:prompt.id, text:notice
        }}).catch(()=>{});
      } else notice=message(error);
    }).finally(()=>current.observers.delete(task));
    current.observers.add(task);
  }

  function finishTask(sessionId:string, id:string, text:string) {
    const current=session;
    if (!RINTAWA_DEV || !current || current.binding.sessionId!==sessionId || current.abort.signal.aborted ||
        !current.binding.actorId || !current.binding.actorName || current.results.has(id)) return;
    current.results.set(id,{text,attempts:0});
  }

  // Append directly as the linked character, then use the ordinary forward
  // cursor to deliver it to Minecraft. No player turn or inference is started.
  async function appendResult(current:NonNullable<typeof session>) {
    const head=current.results.entries().next().value;
    if (!head) return;
    const [id,result]=head;
    const {conversation,actorId,actorName}=current.binding;
    const signal=current.abort.signal;
    // Always reuse both allocated IDs, including after an ambiguous reply.
    // A committed append must never turn into a second chat message.
    if (++result.attempts>3) {
      current.results.delete(id);
      notice=t('deliveryError');
      return;
    }
    if (result.ids) {
      const [messageId,entryId]=result.ids;
      try {
        const saved=await chats.request<{text:string;role:string;attribution?:{actorId:string}}>('get-message',{
          conversationId:conversation,messageId,entryId,expectedRevision:'0'
        },signal);
        current.results.delete(id);
        if (saved.role!=='assistant' || saved.attribution?.actorId!==actorId || saved.text!==result.text)
          throw new Error(t('wrongMessage'));
        return;
      } catch(error) {
        if (!(error instanceof DomainError && error.code==='not-found')) throw error;
      }
    }
    const {conversation:basis}=await chats.request<{conversation:{revision:string;lastEntryId:string|null}}>(
      'recent',{conversationId:conversation},signal);
    signal.throwIfAborted();
    result.ids ??= await chats.allocate(2);
    const [messageId,entryId]=result.ids;
    signal.throwIfAborted();
    const op=await chats.begin('begin-attributed-append',{
      conversationId:conversation,messageId,entryId,expectedConversationRevision:basis.revision,
      expectedLastEntryId:basis.lastEntryId,text:result.text,attachments:[],
      attribution:{kind:'actor',actorId,name:actorName,generatedBy:null}
    });
    const saved=await chats.wait(op,signal);
    if (saved.status==='committed') current.results.delete(id);
    else if (saved.status==='failed' && saved.reason!=='stale-context') {
      current.results.delete(id);
      notice=t('chatRejected',{reason:String(saved.reason)});
    }
  }

  async function poll(current: NonNullable<typeof session>) {
    const binding = current.binding;
    const errors: string[] = [];
    let backlog=false;
    // Renew during slow append/admission without starting a second consumer.
    const keepAlive=binding.sessionId ? setInterval(()=>{
      if (session===current) void inbox(binding).catch(error=>lost(current,error));
    },8000) : undefined;
    try {
      const {prompts, gesture, historyBefore} = await acknowledgedInbox(current);
      if (historyBefore && session===current && !prompts.length) {
        try {
          const page=await chats.request<Recent>('recent',
            {conversationId:binding.conversation,before:historyBefore},current.abort.signal);
          if (page.items && session===current) await restore(binding,page,historyBefore,current.abort.signal);
        } catch (error) {
          if (lost(current,error)) return;
          errors.push(message(error));
        }
      }
      if (receive && session === current && !blocked) {
        const head = prompts.findIndex(prompt => prompt.id === binding.inboxHead);
        const prompt = binding.receipt
          ? prompts.find(prompt => prompt.id === binding.receipt?.event)
          : prompts[head + 1];
        if (current.react && gesture) {
          // Consume each observation once, including during cooldown or an ambiguous paid turn.
          binding.gestureAck=gesture.id;
          watch(current,current.react(gesture,binding,current.abort.signal,
              !!prompt || !!binding.receipt || current.observers.size>0));
        }
        if (prompt) {
          const observe = await receive(binding.conversation, prompt, current.abort.signal, binding.receipt, async receipt => {
            await save({ ...binding, receipt });
            binding.receipt = receipt;
            if (receipt) current.echoes.set(receipt.messageId, prompt.id);
          }, binding.actorId);
          notice='';
          await save({ ...binding, inboxHead: prompt.id, receipt: undefined });
          current.receiptRetries=0;
          binding.inboxHead = prompt.id;
          binding.receipt = undefined;
          watch(current,observe(),prompt);
          // Persist first. A lost response may only repeat this ACK, never the execution.
          if (binding.sessionId) {
            if (binding.serverId) current.pendingAck = prompt.id;
            const after=await acknowledgedInbox(current);
            backlog=after.prompts.some(p=>p.id!==prompt.id);
          }
        } else if (binding.receipt) {
          // Without the source text we can inspect a saved run but must not start another.
          const receipt=binding.receipt;
          if (receipt.phase==='execution' && (receipt.operation || receipt.admission)) {
            const observe = await receive(binding.conversation,{id:receipt.event,text:''},current.abort.signal,receipt,
              async next=>{await save({...binding,receipt:next});binding.receipt=next;},binding.actorId);
            await save({...binding,receipt:undefined});
            current.receiptRetries=0;
            binding.receipt=undefined;
            watch(current,observe());
          } else {
            blocked=true;
            notice=t('checkResult');
          }
        } else if (current.results.size && !current.observers.size && session===current) {
          // A chat append changes the revision. Let the current character
          // reply finish first, or its publication would become stale.
          await appendResult(current);
        }
      }
    } catch (error) {
      if (lost(current,error)) return;
      if (binding.receipt && !current.abort.signal.aborted) {
        const receipt=binding.receipt;
        // On resume, append only reads the existing message and committed
        // has not started inference. Never repeat an uncertain admission.
        const recoverable=receipt.phase==='append' || receipt.phase==='committed'
          || !!receipt.operation || !!receipt.admission;
        if (recoverable && unavailable(error) && (current.receiptRetries??0)<3) {
          current.receiptRetries=(current.receiptRetries??0)+1;
          errors.push(message(error));
        } else {
          blocked=true;
          notice=isMissingProvider(error)?t('primaryProvider'):message(error)+' '+t('checkResult');
        }
      } else errors.push(message(error));
    }
    finally { clearInterval(keepAlive); }
    if (session !== current || current.abort.signal.aborted) return;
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
          const parts=splitReply(entry.message.text);
          for (let index=0;index<parts.length;index++) {
            if (session!==current) return;
            const messageId=index===0 ? entry.messageId : await partId(entry.messageId,index);
            const response = await minecraftRequest<{ delivered?: boolean; error?: string }>(client, {
              port: binding.port,
              chat: {
                conversationId: binding.conversation, messageId,
                ...(parts.length > 1 ? {speech:{id:entry.messageId, index, count:parts.length,
                  length:entry.message.text.length}} : {}),
                sessionId:binding.sessionId, actorId:entry.attribution?.actorId,
                cue:mine && index===0 ? reaction(entry.message.text,expression) : undefined,
                role: entry.message.role, botId: mine || !binding.actorId && !entry.attribution?.actorId ? binding.botId : undefined, promptId: current.echoes.get(entry.messageId),
                player: binding.player, character: entry.attribution?.name || (entry.message.role === 'user'
                  ? binding.player : t('narratorName')), text: parts[index],
              },
            });
            if (response.error==='stale-session') throw new StaleSession();
            if (!response.delivered) {
              throw new Error(response.error === 'player-offline'
                ? t('playerOffline',{player:binding.player})
                : t('sendError',{error:response.error ? ` (${response.error})` : ''}));
            }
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
      if (lost(current,error)) return;
      errors.push(message(error));
    }
    if (session === current && !current.abort.signal.aborted) {
      const failures=current.unavailablePolls=errors.includes(t('serviceUnavailable'))
        ? (current.unavailablePolls??0)+1 : 0;
      const visible=errors.filter(s=>s!==t('serviceUnavailable') || failures>1);
      reportError([...new Set([notice,...visible].filter(Boolean))].join('\n'));
      currentSchedule(current,failures?Math.min(2000,350*failures):backlog?0:350);
    }
  }

  return {
    finishTask,
    get reactionsEnabled() { return reactionsEnabled; },
    set reactionsEnabled(value: boolean) { reactionsEnabled = value; },
    get lastPort() { return previous?.port; },
    get blocked() { return blocked; },
    pendingChat(port:number,serverId?:string) {
      return pendingFor(port,serverId)?.conversation;
    },
    async skip(port:number,serverId?:string) {
      const current=session;
      if (current) {
        if (!blocked) return;
        await current.work;
        if (current!==session || !blocked) return;
        await skipEvent(current.binding);
        return;
      }
      const saved=pendingFor(port,serverId);
      if (!saved) throw new Error(t('staleSession'));
      // Minecraft permits acknowledgements only on the original route.
      // This temporary session never polls Chat, runs AI or saves a companion.
      const route:Binding={...saved,sessionId:crypto.randomUUID(),remember:false,
        replaceBot:undefined,replaceChat:undefined,reactions:false};
      await signal(route,'start');
      try {
        await skipEvent(route);
      } finally {
        try { await signal(route,'stop'); }
        finally { await minecraftRequest(client,{port:route.port,clear_inbox:true,clear_inbox_id:route.sessionId}); }
      }
    },
    get lastActor() { return previous?.actorId; },
    matchingActor(link: ChatLink) {
      return previous && previous.conversation === link.conversation && previous.player === link.player
        && previous.port === link.port && previous.botId === link.botId ? previous.actorId : undefined;
    },
    async start(link: ChatLink) {
      const recent = await chats.request<Recent>(
        'recent', { conversationId: link.conversation }, AbortSignal.timeout(4000),
      );
      const itemId = recent.conversation.characterId;
      if (!RINTAWA_DEV && !itemId) throw new Error(t('noCharacter'));
      const character = RINTAWA_DEV ? 'Assistant' : (await characters.request<{ card: { name: string } }>(
        'get', { itemId }, AbortSignal.timeout(4000),
      )).card.name;
      const saved = previous?.conversation === link.conversation && previous.player === link.player
        && previous.port === link.port && previous.botId === link.botId && previous.actorId === link.actorId
        && previous.serverId === link.serverId ? previous : null;
      if (!saved && previous?.receipt && previous.serverId===link.serverId)
        throw new Error(t('previousMessage'));
      const binding: Binding = {
        ...link, sessionId:crypto.randomUUID(),
        cursor: saved?.cursor ?? (RINTAWA_DEV ? recent.conversation.lastEntryId : recent.head) ?? '',
        inboxHead:saved?.inboxHead ?? '', receipt:saved?.receipt,
      };
      if (saved && !binding.motion) binding.motion=saved.motion;
      // Older bridges return an unscoped queue, so only skip the backlog on first connection.
      if (!saved && !link.serverId) {
        const queue = await minecraftRequest<{messages?:Prompt[]}>(client,{port:link.port,inbox:link.player});
        if (!Array.isArray(queue.messages)) throw new Error(t('queueOpenError'));
        binding.inboxHead=queue.messages.at(-1)?.id ?? '';
      }
      blocked=false;
      notice='';
      // The panel has no live session to stop yet. A failed handshake must
      // release the queue and keep the last working chat and actor intact.
      let started = false;
      try {
        await signal(binding, 'start');
        started = true;
        const inboxState=await inbox(binding);
        if (inboxState.supportsHistory && Array.isArray(recent.items)) {
          await restore(binding,recent);
          binding.cursor=recent.head ?? recent.conversation.lastEntryId ?? '';
        }
        await save(binding);
      } catch (error) {
        if (started) await signal(binding, 'stop').catch(() => {});
        await minecraftRequest(client, {port: binding.port, clear_inbox: true, clear_inbox_id:binding.sessionId}).catch(() => {});
        throw error;
      }
      const current = { binding, character, react: RINTAWA_DEV && link.reactions ? createReactions(client,chats) : undefined,
        abort: new AbortController(), echoes: new Map<string, string>(), observers:new Set<Promise<void>>(),
        results:new Map<string,TaskReply>() };
      if (binding.receipt) current.echoes.set(binding.receipt.messageId,binding.receipt.event);
      session = current;
      currentSchedule(current);
      return { title: recent.conversation.title, character, remembered: binding.remember, sessionId:binding.sessionId! };
    },
    async stop() {
      const current = session;
      session = null;
      if (current) {
        clearTimeout(current.timer);
        current.abort.abort();
        await current.work;
        await Promise.allSettled(current.observers);
        try {
          if (current.pendingAck) {
            try { await acknowledgedInbox(current); }
            catch (error) { if (!(error instanceof StaleSession)) throw error; }
          }
          await signal(current.binding, 'stop');
          const result=await minecraftRequest<{error?:string}>(client, {port:current.binding.port, clear_inbox:true, clear_inbox_id:current.binding.sessionId});
          if (result.error) throw new Error(t('queueCloseError'));
        } catch (error) {
          session=current; // Keep a handle for an explicit retry. Polling stays stopped.
          throw error;
        }
      }
    },
  };

  function currentSchedule(current: NonNullable<typeof session>,delay=0) {
    current.timer = setTimeout(() => (current.work = poll(current)), delay);
  }
}

function isMissingProvider(error: unknown) {
  return error instanceof Error && error.message === 'primary-provider-required';
}

function unavailable(error:unknown) {
  return error instanceof Error && error.message==='unavailable';
}

function message(error: unknown) {
  if (unavailable(error)) return t('serviceUnavailable');
  if (isMissingProvider(error)) return t('primaryProvider');
  if (error instanceof Error && error.message==='output-token-limit') return t('outputTokenLimit');
  if (error instanceof Error && ['provider-cooldown','http-status-429'].includes(error.message)) return t('providerBusy');
  return error instanceof Error ? error.message : t('connectionLost');
}

// The game limits UTF-16 units, while the WASM adapter limits the JSON body in bytes.
function splitReply(text:string) {
  const parts:string[]=[];
  let start=0, units=0, bytes=0;
  for (const ch of text) {
    const cp=ch.codePointAt(0)!;
    const n=cp<32 ? 6 : cp===34 || cp===92 ? 2 : cp<128 ? 1 : cp<2048 ? 2 : cp<65536 ? 3 : 4;
    if (units+ch.length>32768 || bytes+n>40000) {
      parts.push(text.slice(start,start+units));
      start+=units;
      units=bytes=0;
    }
    bytes+=n;
    units+=ch.length;
  }
  parts.push(text.slice(start));
  return parts;
}

async function partId(message:string,index:number) {
  const hash=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(message+'/'+index));
  const hex=Array.from(new Uint8Array(hash),v=>v.toString(16).padStart(2,'0')).join('');
  return [hex.slice(0,8),hex.slice(8,12),'8'+hex.slice(13,16),'a'+hex.slice(17,20),hex.slice(20,32)].join('-');
}
