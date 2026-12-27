import type { Client } from '@rintawa/bridge';
import { minecraftRequest } from './minecraft-client';
import type { ChatLink } from './chat-sync';

type Tool = {
  name: string;
  description: string;
  enabled: boolean;
  inputSchema: { required: string[]; properties: Record<string, unknown> };
};
type Operation = { operationId: string; state: keyof typeof states; reason?: string; transferred?: number; dropped?: number };
type Action = { name: string; operationId?: string; response?: { result?: unknown; error?: string }; error?: string };
type Target = ChatLink & { botId: string };
type Session = { target: Target; approval: object; last: string; update?: Promise<void>; closing?: boolean; timer?: ReturnType<typeof setTimeout> };

const states = { running: 'В работе', completed: 'Готово', cancelled: 'Отменено', failed: 'Ошибка', unknown: 'Проверяем результат' };
const labels: Record<string, string> = {
  go_to: 'Движение к цели', collect_item: 'Сбор предметов', give_item: 'Передача игроку', get_bot_state: 'Проверка состояния бота',
  follow_player: 'Следование за игроком',
  drop_item: 'Выброс предметов',
  bring_item: 'Сбор и бросок игроку',
};
const errors: Record<string, string> = {
  'bot-busy': 'Бот уже выполняет другую задачу.',
  'bot-not-found': 'Бот больше не в мире.',
  'unknown-item': 'Бот не умеет добывать указанный предмет.',
  'recipient-unavailable': 'Игрок недоступен или в другом измерении.',
  'recipient-inventory-full': 'В инвентаре игрока не хватило места.',
  'not-enough-items': 'У бота не хватает предметов.',
  'operation-not-found': 'Операция больше не отслеживается.',
  'tool-outcome-unknown': 'Minecraft не подтвердил результат. Проверяем статус.',
  'control-disabled': 'Сервер не разрешил действия бота.',
  'cannot-aim': 'Не удалось повернуться к игроку для броска.',
  'inventory-busy': 'Инвентарь занят.',
  'drop-refused': 'Предмет остался в инвентаре.',
};

export function createActions(client: Client, reportError: (error: string) => void, reportPoll: (error: string) => void) {
  const journal = document.querySelector<HTMLUListElement>('#operations')!;
  const activity = document.querySelector<HTMLElement>('#activity')!;
  const operations = new Map<string, { name: string; value: Operation }>();
  let session: Session | null = null;

  async function toolRequest<T>(port: number, name?: string, args: Record<string, unknown> = {}) {
    const response = await minecraftRequest<{ tools?: Tool[]; result?: T; error?: string }>(client, {
      port, tools: name ? { name, arguments: args } : {},
    });
    if (response.error) throw new Error(errors[response.error] ?? response.error);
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
      description.textContent = `${labels[name] ?? name} · ${states[value.state]}`
        + (value.transferred === undefined ? '' : ` · передано: ${value.transferred}`)
        + (value.dropped === undefined ? '' : ` · выброшено: ${value.dropped}`)
        + (value.reason ? ` · ${errors[value.reason] ?? value.reason}` : '');
      row.append(description);
      if (session && ['running', 'unknown'].includes(value.state)) {
        const target = session.target;
        const cancel = document.createElement('button');
        cancel.type = 'button';
        cancel.textContent = 'Отменить';
        cancel.className = 'secondary';
        cancel.addEventListener('click', async () => {
          cancel.disabled = true;
          try {
            const response = await toolRequest<Operation>(target.port, 'cancel_task', { operationId: value.operationId });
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
    const response = await minecraftRequest<{ lastAction?: Action | null; error?: string }>(client, {
      port: current.target.port, action_approval: current.approval,
    });
    if (response.error || !Object.hasOwn(response, 'lastAction')) throw new Error('Мост не подтвердил разрешение инструментов.');
    if (session !== current || !response.lastAction) return;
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
    reportError(error ? `${labels[action.name] ?? action.name}: ${errors[error] ?? error}` : '');
  }

  async function poll(current: Session) {
    try {
      if (!current.closing) await publish(current);
      for (const { name, value } of [...operations.values()]) {
        if (session !== current) return;
        if (!['running', 'unknown'].includes(value.state)) continue;
        const response = await toolRequest<Operation>(current.target.port, 'task_status', { operationId: value.operationId });
        if (response.result && operations.get(value.operationId)?.value === value) remember(name, response.result);
      }
      if (session === current) reportPoll('');
    } catch (error) {
      if (session === current) reportPoll(message(error));
    } finally {
      if (session === current && (!current.closing || current.timer!==undefined)) {
        render();
        current.timer = setTimeout(() => void poll(current), 2500);
      }
    }
  }

  return {
    async start(target: Target) {
      operations.clear();
      const response = await toolRequest(target.port);
      const tools = response.tools?.filter(tool => tool.enabled && tool.inputSchema.required.includes('botId'));
      if (!tools?.length) throw new Error('Minecraft не предоставил ни одного инструмента.');
      const current: Session = {
        target, last: '',
        approval: { id: crypto.randomUUID(), conversation: target.conversation, player: target.player,
          bot: target.botId, tools: tools.map(modelTool), actorId: target.actorId },
      };
      session = current;
      try {
        if (!current.closing) await publish(current);
      } catch (error) {
        session = null;
        throw error;
      }
      const active: Session = current;
      active.timer = setTimeout(() => void poll(active), 2500);
      render();
    },
    async stop() {
      const current = session;
      if (!current) return;
      current.closing=true;
      clearTimeout(current.timer);
      current.timer=undefined;
      await current.update?.catch(() => {});
      const clear=minecraftRequest<{error?:string}>(client,{port:current.target.port,clear_actions:true}).then(reply=>{
        if (reply.error) throw new Error(reply.error);
      });
      const results=await Promise.allSettled([clear,...[...operations.values()].map(async ({ name, value }) => {
        if (!['running', 'unknown'].includes(value.state)) return;
        const response = await toolRequest<Operation>(current.target.port, 'cancel_task', { operationId: value.operationId });
        if (!operation(response.result)) throw new Error('Статус задания неизвестен.');
        remember(name,response.result);
      })]);
      render();
      if (results.some(r=>r.status==='rejected') || [...operations.values()].some(o=>['running','unknown'].includes(o.value.state))) {
        current.timer=setTimeout(()=>void poll(current),2500);
        throw new Error('Мост не подтвердил остановку. Проверьте задания и повторите отключение.');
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
  return error instanceof Error ? error.message : 'Не удалось получить состояние Minecraft.';
}
