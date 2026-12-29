import { msg, put, resolve, t, type Label } from './i18n';
import type { Client } from '@rintawa/bridge';
import { minecraftRequest } from './minecraft-client';
import type { ChatLink } from './chat-sync';

type Tool = {
  name: string;
  description: string;
  enabled: boolean;
  inputSchema: { required: string[]; properties: Record<string, unknown> };
};
type Operation = { operationId: string; state: keyof typeof states; tool?:string; botId?:string; reason?: string; transferred?: number; dropped?: number;
  resource?: {item:string; target:number; current:number};
  progress?: { done:number; total:number; placed:number; transferred:number; dropped:number;
    bridgeStock?: {required:number;available:number} } };
type Action = { name: string; operationId?: string; response?: { result?: unknown; error?: string }; error?: string };
type Target = ChatLink & { botId: string; sessionId: string };
type Watch = {operationId:string; name:string; bridge:boolean; supplies?:string[]};
type Session = { target: Target; approval: object; last: string; watch:Map<string,Watch>; reported:Set<string>;
  update?: Promise<void>; closing?: boolean; timer?: ReturnType<typeof setTimeout> };

const states = { running: msg('running'), completed: msg('completed'), cancelled: msg('cancelled'), failed: msg('failed'), unknown: msg('unknown') };
const labels: Record<string, Label> = {
  go_to: msg('goTo'), collect_item: msg('collect'), give_item: msg('give'), get_bot_state: msg('botState'),
  follow_player: msg('follow'),
  perform_steps: msg('sequence'),
  drop_item: msg('drop'),
  bring_item: msg('bring'),
};
const errors: Record<string, Label> = {
  'bot-busy': msg('botBusy'),
  'bot-not-found': msg('botGone'),
  'unknown-item': msg('unknownItem'),
  'recipient-unavailable': msg('noRecipient'),
  'recipient-inventory-full': msg('inventoryFull'),
  'not-enough-items': msg('notEnough'),
  'operation-not-found': msg('notTracked'),
  'tool-outcome-unknown': msg('unknownResult'),
  'control-disabled': msg('controlDenied'),
  'cannot-aim': msg('aimError'),
  'inventory-busy': msg('inventoryBusy'),
  'drop-refused': msg('dropRefused'),
  'no-gap': msg('noGap'),
  'no-landing': msg('noLanding'),
  'bridge-incomplete': msg('incompleteBridge'),
  'path-blocked': msg('blockedPath'),
};

// Only a known terminal state can produce a second message. Never copy raw
// server error strings, step text or item labels into a character's speech.
export function taskReply(job: Watch, result: Operation) {
  if (result.operationId!==job.operationId || result.tool!==job.name ||
      (result.state!=='completed' && result.state!=='failed')) return;
  const placed=result.progress?.placed;
  const pieces:string[]=[];
  const p=result.progress;
  if (job.name==='perform_steps' && !job.bridge && job.supplies?.length && p &&
      p.total===job.supplies.length && Number.isInteger(p.done) && p.done>0 && p.done<=p.total) {
    const finished=job.supplies.slice(0,p.done);
    if (p.transferred===2 && finished.includes('axe') && finished.includes('pickaxe'))
      pieces.push(t('toolsDelivered'));
    if (finished.includes('furnace')) pieces.push(t('furnaceReady'));
    if (finished.includes('bed')) pieces.push(t('bedReady'));
    if (finished.includes('beds')) pieces.push(t('bedsReady'));
  }
  if (result.state==='completed') {
    const resource=result.resource;
    if (job.name==='collect_item' && resource?.item==='minecraft:cobblestone' &&
        Number.isSafeInteger(resource.current) && resource.current>=resource.target && resource.target>0)
      return t('cobbleReady',{n:resource.current});
    const n=result.dropped;
    if (job.name==='bring_item' && typeof n==='number' && Number.isSafeInteger(n) && n>0 && n<=64)
      return t('jobTossed',{n});
    if (!pieces.length) pieces.push(t(job.bridge ? 'bridgeReady' : job.name==='collect_item' ? 'gathered'
      : job.name==='go_to' ? 'arrived' : 'jobDone'));
  } else {
    pieces.push(job.supplies?.[p?.done??-1]?.startsWith('bed') ? t('bedFailed') : t('jobFailed'));
    const reason=result.reason;
    if (reason==='timeout') pieces.push(t('jobTimeout'));
    else if (reason && Object.hasOwn(errors,reason)) pieces.push(resolve(errors[reason]));
  }
  if (typeof placed==='number' && Number.isSafeInteger(placed) && placed>0)
    pieces.push(t('jobBlocks',{n:placed}));
  return pieces.join(' ');
}

export function createActions(client: Client, reportError: (error: string) => void, reportPoll: (error: string) => void,
                              onFinish: (sessionId:string, id:string, text:string)=>void) {
  const journal = document.querySelector<HTMLUListElement>('#operations')!;
  const activity = document.querySelector<HTMLElement>('#activity')!;
  const operations = new Map<string, { name: string; value: Operation }>();
  let session: Session | null = null;

  async function toolRequest<T>(target: Target, name?: string, args: Record<string, unknown> = {}) {
    const response = await minecraftRequest<{ tools?: Tool[]; result?: T; error?: string }>(client, {
      port:target.port, tools: name ? { sessionId:target.sessionId, name, arguments: args } : {},
    });
    if (response.error) throw new Error(resolve(errors[response.error] ?? response.error));
    return response;
  }

  function remember(name: string, value: Operation) {
    operations.set(value.operationId, { name, value });
    if (operations.size > 12) {
      const first = operations.keys().next().value;
      if (first) operations.delete(first);
    }
  }

  function render() {
    journal.replaceChildren();
    activity.hidden = operations.size === 0;
    for (const { name, value } of [...operations.values()].reverse()) {
      const row = document.createElement('li');
      const description = document.createElement('span');
      const stock=value.progress?.bridgeStock;
      put(description, () => [
        resolve(labels[name] ?? name), resolve(states[value.state]),
        value.progress ? `${value.progress.done}/${value.progress.total}` : '',
        value.progress?.placed ? t('blocksPlaced',{n:value.progress.placed}) : '',
        value.progress?.transferred ? t('transferred',{n:value.progress.transferred}) : '',
        value.progress?.dropped ? t('dropped',{n:value.progress.dropped}) : '',
        value.transferred === undefined ? '' : t('transferred',{n:value.transferred}),
        value.dropped === undefined ? '' : t('dropped',{n:value.dropped}),
        value.reason==='not-enough-items' && stock && stock.required>stock.available
          ? t('bridgeStock',{...stock,missing:stock.required-stock.available})
          : value.reason ? resolve(errors[value.reason] ?? value.reason) : ''
      ].filter(Boolean).join(' · '));
      row.append(description);
      if (session && ['running', 'unknown'].includes(value.state)) {
        const target = session.target;
        const cancel = document.createElement('button');
        cancel.type = 'button';
        put(cancel,msg('cancel'));
        cancel.className = 'secondary';
        cancel.addEventListener('click', async () => {
          cancel.disabled = true;
          try {
            const response = await toolRequest<Operation>(target, 'cancel_task', { operationId: value.operationId });
            if (response.result) remember(name, response.result);
            render();
          } catch (error) {
            reportError(message(error));
            cancel.disabled = false;
          }
        });
        row.append(cancel);
      }
      journal.append(row);
    }
  }

  async function publish(current: Session) {
    const update = sendApproval(current);
    current.update = update;
    try { await update; }
    finally { if (current.update === update) current.update = undefined; }
  }

  async function sendApproval(current: Session) {
    const response = await minecraftRequest<{ lastAction?: Action | null; watch?:Watch[]; error?: string }>(client, {
      port: current.target.port, action_approval: current.approval,
    });
    if (response.error || !Object.hasOwn(response, 'lastAction')) throw new Error(t('toolDenied'));
    if (session !== current || current.closing) return;
    // The backend keeps the last 32 operations of the current grant. A fast
    // subsequent command may have replaced lastAction before our first poll.
    const watches = new Map((response.watch ?? []).map(job=>[job.operationId,job] as const));
    for (const id of current.reported) if (!watches.has(id)) current.reported.delete(id);
    current.watch=watches;
    if (!response.lastAction) return;
    const action = response.lastAction;
    const fingerprint = JSON.stringify(action);
    if (current.last === fingerprint) return;
    current.last = fingerprint;
    const error = action.error ?? action.response?.error;
    if (action.operationId && operation(action.response?.result)) {
      remember(action.name, action.response.result);
    } else if (action.operationId && error === 'tool-outcome-unknown') {
      remember(action.name, { operationId: action.operationId, state: 'unknown' });
    }
    reportError(error ? `${resolve(labels[action.name] ?? action.name)} · ${resolve(errors[error] ?? error)}` : '');
  }

  async function poll(current: Session) {
    try {
      if (current.closing) return;
      await publish(current);
      if (session!==current || current.closing) return;
      for (const [id,job] of current.watch) {
        if (!current.reported.has(id) && !operations.has(id))
          remember(job.name,{operationId:id,state:'unknown'});
      }
      for (const { name, value } of [...operations.values()]) {
        if (session !== current || current.closing) return;
        if (!['running', 'unknown'].includes(value.state)) continue;
        const response = await toolRequest<Operation>(current.target, 'task_status', { operationId: value.operationId });
        if (session!==current || current.closing) return;
        if (operation(response.result) && response.result.operationId===value.operationId &&
            operations.get(value.operationId)?.value === value) remember(name, response.result);
      }
      for (const [id,job] of current.watch) {
        const result=operations.get(id)?.value;
        if (!result || current.reported.has(id) || result.botId!==current.target.botId ||
            result.tool!==job.name || result.state==='running' || result.state==='unknown') continue;
        current.reported.add(id);
        const line=taskReply(job,result);
        if (line) onFinish(current.target.sessionId,id,line);
      }
      if (session === current) reportPoll('');
    } catch (error) {
      if (session === current) reportPoll(message(error));
    } finally {
      if (session === current && !current.closing) {
        render();
        const watching=[...current.watch.keys()].some(id=>!current.reported.has(id));
        current.timer = setTimeout(() => void poll(current), watching ? 500 : 1250);
      }
    }
  }

  return {
    async start(target: Target) {
      operations.clear();
      const response = await toolRequest(target);
      const tools = response.tools?.filter(tool => tool.enabled && tool.inputSchema.required.includes('botId'));
      if (!tools?.length) throw new Error(t('noTools'));
      const current: Session = {
        target, last: '', watch:new Map(),reported:new Set(),
        approval: { id: target.sessionId, conversation: target.conversation, player: target.player,
          bot: target.botId, tools: tools.map(modelTool), actorId: target.actorId },
      };
      session = current;
      try {
        if (!current.closing) await publish(current);
      } catch (error) {
        session = null;
        throw error;
      }
      if (current.closing || session!==current) return;
      const active: Session = current;
      active.timer = setTimeout(() => void poll(active), 1250);
      render();
    },
    async stop() {
      const current = session;
      if (!current) return;
      current.closing=true;
      clearTimeout(current.timer);
      current.timer=undefined;
      await current.update?.catch(() => {});
      const {port,sessionId} = current.target;
      // Stop at the owner even when the first status poll has not run yet.
      const clear = minecraftRequest<{error?:string}>(client,{port,clear_actions:true,clear_action_id:sessionId});
      const close = minecraftRequest<{error?:string;operations?:(Operation & {tool:string})[]}>(client,{
        port,tools:{sessionId,closeSession:true},
      });
      const [grant, jobs] = await Promise.all([clear,close]);
      if (grant.error || jobs.error && jobs.error!=='stale-session') throw new Error(t('stopError'));
      if (!jobs.error) {
        if (!Array.isArray(jobs.operations) || jobs.operations.some(job=>!operation(job) ||
            ['running','unknown'].includes(job.state))) throw new Error(t('stopError'));
        for (const job of jobs.operations) remember(job.tool,job);
      }
      session=null;
      render();
    },
  };
}

function modelTool(tool: Tool) {
  const fields = tool.inputSchema.required;
  const required = fields.filter(key => !['botId', 'operationId', 'player'].includes(key));
  return {
    name: tool.name, description: tool.description,
    startsOperation: fields.includes('operationId'), bindsRecipient: fields.includes('player'),
    inputSchema: { type: 'object', required, additionalProperties: false,
      properties: Object.fromEntries(required.map(key => [key, tool.inputSchema.properties[key]])) },
  };
}

function operation(value: unknown): value is Operation {
  return !!value && typeof value === 'object' && 'operationId' in value && 'state' in value
    && typeof value.operationId === 'string' && typeof value.state === 'string' && Object.hasOwn(states, value.state);
}

function message(error: unknown) {
  return error instanceof Error ? error.message : t('statusError');
}
