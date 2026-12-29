import type { Client } from '@rintawa/bridge';
import { minecraftRequest } from './minecraft-client';

export type Offer = {
  id: number; version: string; channel: 'dev' | 'main'; size: number; digest: string;
};
export type Update = Pick<Offer,'id'|'version'|'size'|'digest'> & {kind:'panel'|'windows'|'linux'};
type Reply = {
  updates?: Update[]; imported?: string;
  warning?: string; retryAt?: number;
  ticket?: number; pending?: boolean; chunk?: string; entries?: Offer[]; received?: number; error?: string;
};
export const origins = ['https://api.github.com', 'https://github.com', 'https://release-assets.githubusercontent.com', 'https://maven.fabricmc.net'];

async function ask(client: Client, github: Record<string, unknown>) {
  const result = await minecraftRequest<Reply>(client, {port:0, github});
  if (result.error) throw new Error(result.error);
  return result;
}

async function wait(client: Client, id?: number, progress?: (n:number) => void, manual = false) {
  try {
    return await requestRelease(client, id, progress, manual);
  } catch (error) {
    // Retry a transient transport failure once. Never repeat a denied or rate-limited request.
    if (!(error instanceof Error) || error.message !== 'unreachable') throw error;
    await new Promise(resolve => setTimeout(resolve, 1000));
    progress?.(0);
    return requestRelease(client, id, progress, manual);
  }
}

async function requestRelease(client: Client, id?: number, progress?: (n:number) => void, manual = false) {
  const initial = await ask(client, id === undefined ? {op:'list',manual} : {op:'update',id});
  if (id === undefined && initial.entries) return {ticket:0, result:initial};
  const {ticket} = initial;
  if (!ticket) throw Error('unreachable');
  const until = Date.now()+100_000;
  for (;;) {
    await new Promise(resolve=>setTimeout(resolve,160));
    const result = await ask(client,{op:'poll',ticket,offset:0});
    if (!result.pending) return {ticket,result};
    if (Date.now()>until) throw Error('unreachable');
    progress?.(result.received || 0);
  }
}

export async function listReleases(client:Client, manual = false) {
  const {result} = await wait(client, undefined, undefined, manual);
  if (!Array.isArray(result.entries)) throw Error('invalid-response');
  const entries = result.entries.filter(x => Number.isSafeInteger(x.id) &&
    (x.id>0 || (x.id===0 && !!result.warning && x.version==='0.2.83-hug.12')) &&
    (x.channel==='dev' || x.channel==='main') && /^[0-9][a-zA-Z0-9.+-]{0,47}$/.test(x.version) &&
    Number.isSafeInteger(x.size) && x.size>0 && x.size<=12*1024*1024 && /^sha256:[0-9a-f]{64}$/.test(x.digest));
  const updates=(result.updates ?? []).filter(u=>['panel','windows','linux'].includes(u.kind) &&
    Number.isSafeInteger(u.id) && u.id>0 && /^\d+\.\d+\.\d+$/.test(u.version) &&
    Number.isSafeInteger(u.size) && u.size>0 && u.size<=12*1024*1024 && /^sha256:[a-f0-9]{64}$/.test(u.digest));
  return {entries, updates, warning:result.warning, retryAt:result.retryAt};
}

// The backend verifies the complete file and retains ownership of its ticket.
// Import only the exact panel the user chose, without switching the active world.
export async function importUpdate(client:Client,asset:Update) {
  if (asset.kind!=='panel') throw Error('bad-payload');
  const {ticket}=await wait(client,asset.id);
  const {imported}=await ask(client,{op:'import',ticket});
  if (imported!==asset.digest) throw Error('bad-payload');
}

export async function readUpdate(client:Client, asset:Update, progress:(n:number)=>void) {
  const bytes = new Uint8Array(asset.size);
  const {ticket,result} = await wait(client,asset.id,n=>progress(Math.floor(35*n/asset.size)));
  for (let offset=0; offset<asset.size;) {
    const {chunk} = offset===0 ? result : await ask(client,{op:'poll',ticket,offset});
    if (!chunk || chunk.length%2 || offset+chunk.length/2>asset.size || !/^[a-f0-9]+$/.test(chunk))
      throw Error('bad-payload');
    for (let i=0;i<chunk.length;i+=2) bytes[offset++] = parseInt(chunk.slice(i,i+2),16);
    progress(35+Math.floor(30*offset/asset.size));
  }
  if (asset.kind==='windows' ? bytes[0]!==77 || bytes[1]!==90 :
    bytes[0]!==80 || bytes[1]!==75 || bytes[2]!==3 || bytes[3]!==4) throw Error('bad-payload');
  return bytes;
}
