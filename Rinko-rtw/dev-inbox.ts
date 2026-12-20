import type { Client } from '@rintawa/bridge';
import { BridgeError } from '@rintawa/bridge';
import { DomainClient, DomainError } from '@rintawa/domain';
import { ExecutionAdmissionUnknown, ExecutionClient, type ExecutionOperation } from '../references/rtwKit-e4912ac/web/domain/src/execution';
import profile from './dev-profile.json';

export type Prompt = { id: string; text: string };
type Receipt = {
  event: string;
  conversation: string;
  entryId: string;
  messageId: string;
  phase: 'append' | 'committed' | 'execution';
  operation?: ExecutionOperation;
  admission?: string;
};

export function createDevInbox(client: Client, chats: DomainClient) {
  const characters = new DomainClient(client, 'rintawa/character/v2');
  const workflow = new DomainClient(client, 'rintawa/roleplay/v2');
  const execution = new ExecutionClient(client);

  return async function receive(
    conversation: string, prompt: Prompt, signal: AbortSignal,
    receipt: Receipt | undefined, checkpoint: (receipt: Receipt | undefined) => Promise<void>,
    actorId?: string,
  ) {
    if (receipt && (receipt.event !== prompt.id || receipt.conversation !== conversation)) {
      throw new Error('Ожидается подтверждение предыдущего /rin.');
    }
    if (!receipt) {
      const { conversation: basis } = await chats.request<{
        conversation: { revision: string; lastEntryId: string | null };
      }>('recent', { conversationId: conversation }, signal);
      const { playerId } = await workflow.request<{ playerId: string }>('get-roles', {}, signal);
      const { items } = await characters.request<{ items: { actorId: string; name: string }[] }>(
        'get-actors', { itemIds: [playerId] }, signal,
      );
      const player = items.find(item => item.actorId === playerId);
      if (!player) throw new Error('Не найден персонаж игрока в Rintawa.');
      const [messageId, entryId] = await chats.allocate(2);
      signal.throwIfAborted();
      receipt = { event: prompt.id, conversation, messageId, entryId, phase: 'append' };
      await checkpoint(receipt);
      const operation = await chats.begin('begin-attributed-append', {
        conversationId: conversation, messageId, entryId,
        expectedConversationRevision: basis.revision, expectedLastEntryId: basis.lastEntryId,
        text: prompt.text, attachments: [],
        attribution: { kind: 'player', actorId: playerId, name: player.name, generatedBy: null },
      }).catch(async error => {
        if ((error instanceof DomainError || error instanceof BridgeError) && error.outcome === 'not-started') {
          await checkpoint(undefined);
        }
        throw error;
      });
      const result = await chats.wait(operation, signal);
      if (result.status === 'failed') {
        await checkpoint(undefined);
        throw new Error(`Chat отклонил /rin: ${result.reason}`);
      }
      if (result.status === 'committed') {
        receipt = { ...receipt, phase: 'committed' };
        await checkpoint(receipt);
      }
    }
    if (receipt.phase === 'append') {
      try {
        const saved = await chats.request<{ role: string; text: string; attribution: { kind: string } | null }>('get-message', {
          conversationId: conversation, entryId: receipt.entryId,
          messageId: receipt.messageId, expectedRevision: '0',
        }, signal);
        if (saved.role !== 'user' || saved.text !== prompt.text || saved.attribution?.kind !== 'player') {
          throw new Error('Сохранённая реплика не соответствует событию /rin.');
        }
      } catch (error) {
        if (error instanceof DomainError && error.code === 'not-found') {
          throw new Error('Запись /rin ещё не подтверждена; повторная отправка отключена.');
        }
        throw error;
      }
      receipt = { ...receipt, phase: 'committed' };
      await checkpoint(receipt);
    }
    let operation = receipt.operation;
    if (receipt.admission) operation = await execution.recover(receipt.admission);
    if (receipt.phase !== 'execution') {
      const config = await chats.request<{
        profileId: string; inputSchema: string; config: Record<string, unknown>;
      }>('get-execution', {}, signal);
      signal.throwIfAborted();
      receipt = { ...receipt, phase: 'execution' };
      await checkpoint(receipt);
      const profileId = actorId && config.profileId === profile.stockProfileId ? profile.profileId : config.profileId;
      operation = await execution.begin(profileId, config.inputSchema, {
        config: profileId===profile.profileId ? {...config.config,characterExpressions:true} : config.config,
        request: {
          conversationId: conversation, trigger: { kind: 'message', messageId: receipt.messageId },
          ...(profileId === profile.profileId && actorId ? { minecraftActor: actorId } : {}),
        },
      }, () => signal.aborted).catch(async error => {
        if (error instanceof ExecutionAdmissionUnknown) {
          await checkpoint({ ...receipt!, admission: error.operation });
        }
        throw error;
      });
    }
    // A lost admission acknowledgement must never start a second run.
    if (!operation) return;
    try {
      await checkpoint({ ...receipt, admission: undefined, operation });
      const result = await execution.observe(operation, signal);
      if (result.status !== 'completed') throw new Error(result.error?.code ?? result.status);
    } finally {
      if (signal.aborted) await execution.cancel(operation).catch(() => {});
      await execution.release(operation).catch(() => {});
      await checkpoint({ ...receipt, admission: undefined, operation: undefined });
    }
  };
}

export type { Receipt };

export type Gesture = { source: string; id: string; botId: string; conversationId: string; kind: 'petted' | 'petting_rejected' };
const eventsPoint = 'rintawa/events/v1';
const observation = {
  petted: 'Игрок мягко гладит тебя по голове.',
  petting_rejected: 'Игрок слишком резко гладил тебя по голове. Тебе это не понравилось.',
};

export function createReactions(client: Client, chats: DomainClient) {
  const execution = new ExecutionClient(client);
  let seen = '';
  let next = 0;
  async function events(request: object, signal: AbortSignal) {
    const replies = await client.query(eventsPoint, new TextEncoder().encode(JSON.stringify(request)), signal);
    if (replies.length !== 1) throw new Error('Для реакций нужен один компонент External Events в мире Rintawa.');
    const reply = JSON.parse(new TextDecoder().decode(replies[0]));
    if (reply.ok !== true) throw new Error('External Events — ' + (reply.error?.code ?? 'ошибка ответа'));
    return reply.value;
  }
  return async (gesture: Gesture, link: { conversation: string; botId?: string; actorId?: string },
                signal: AbortSignal, busy: boolean) => {
    const recipient = link.actorId;
    if (!recipient || !link.botId || gesture.botId !== link.botId || gesture.conversationId !== link.conversation
        || !gesture.id || gesture.id === seen || !Object.hasOwn(observation, gesture.kind)) return;
    // The game repeats its latest observation. Never retry a paid turn on an ambiguous acknowledgement.
    seen = gesture.id;
    if (busy || performance.now() < next) return;
    signal.throwIfAborted();
    const source = gesture.source;
    const type = 'minecraft.' + gesture.kind;
    const subscription = await events({op:'subscribe', source, recipient, types:[type]}, signal);
    if (!subscription.subscribed) throw new Error('Нет подписки на события Minecraft.');
    try {
      const result = await events({op:'publish', event:{
        source, recipient, type, actor:'player', importance:0.8, ttlMs:60000,
        payload:{description:observation[gesture.kind]},
      }}, signal);
      if (result.status !== 'accepted') throw new Error('External Events — ' + result.status);
      const {conversation} = await chats.request<{conversation:{revision:string;lastEntryId:string|null}}>(
        'recent', {conversationId:link.conversation}, signal);
      const cfg = await chats.request<{profileId:string;inputSchema:string;config:{context:{binding:string}[]}}>(
        'get-execution', {}, signal);
      if (cfg.profileId !== profile.stockProfileId && cfg.profileId !== profile.profileId)
        throw new Error('Для реакции нужен профиль Text Roleplay + Minecraft.');
      signal.throwIfAborted();
      next = performance.now() + 20000;
      const operation = await execution.begin(profile.profileId,cfg.inputSchema,{
        config:{...cfg.config,characterExpressions:true,maxOutputs:1,allowUnattributed:false,context:[...cfg.config.context.filter(c => c.binding !== "events"),{
          binding:'events',phase:'output',required:true,budgetBytes:8192,
          projection:{capture:false,subjects:true,contextRefs:false,relatedRefs:false,history:false},
        }]},
        request:{conversationId:link.conversation,minecraftReaction:recipient,trigger:{
          kind:'continue',expectedRevision:conversation.revision,expectedHead:conversation.lastEntryId,
        }},
      },()=>signal.aborted);
      try {
        const run = await execution.observe(operation,signal);
        if (run.status !== 'completed') throw new Error(run.error?.code ?? run.status);
      } finally {
        if (signal.aborted) await execution.cancel(operation).catch(()=>{});
        await execution.release(operation).catch(()=>{});
      }
    } finally {
      await events({op:'unsubscribe',source,recipient},AbortSignal.timeout(2500)).catch(()=>{});
    }
  };
}
