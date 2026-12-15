import type { Client } from '../references/rtwKit/web/bridge/src/index';

export async function minecraftRequest<T>(client: Client, payload: Record<string, unknown>): Promise<T> {
  const bytes = new TextEncoder().encode(JSON.stringify(payload));
  const replies = await client.query('rinko/minecraft/status/v1', bytes, AbortSignal.timeout(4500));
  if (replies.length !== 1) throw new Error('Адаптер Minecraft недоступен.');
  return JSON.parse(new TextDecoder().decode(replies[0])) as T;
}
