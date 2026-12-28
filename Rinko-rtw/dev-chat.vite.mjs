import {readFileSync} from 'node:fs';
import { fileURLToPath } from 'node:url';
import react from '../references/rtwKit-fc5566e/node_modules/@vitejs/plugin-react/dist/index.js';

const profile = JSON.parse(readFileSync(new URL('./dev-profile.json', import.meta.url), 'utf8'));
const chat = new URL('../references/rtwKit-fc5566e/packages/chat/', import.meta.url);
const entry = fileURLToPath(new URL('src/main.tsx', chat)).replaceAll('\\', '/');
const marker = '  const selectedConversation = conversation ?? rows.find(row => row.id === selected)?.conversation ?? null;';

export default {
  root: fileURLToPath(chat),
  base: './',
  build: {
    outDir: fileURLToPath(new URL('./build/dev/chat-web/', import.meta.url)),
    emptyOutDir: true,
    sourcemap: false,
  },
  plugins: [{
    name: 'rinko-chat-presence',
    enforce: 'pre',
    transform(source, id) {
      if (id !== entry) return;
      if (!source.includes(marker)) throw new Error('Dev Chat entry changed; update the Minecraft presence hook.');
      // Only a freshly submitted player message can trigger tools. Never replay on regeneration.
      function patch(before, after) {
        if (source.split(before).length !== 2) throw new Error('Chat hook changed: ' + before);
        source = source.replace(before, after);
      }
      patch('recovery?: ExecutionReference, resume?: Resume, requestedSubject?:string) => {',
            'recovery?: ExecutionReference, resume?: Resume, requestedSubject?:string, fromComposer = false) => {');
      patch('await sendTurn(selected,ids[0]);','await generate(selected,ids[0],undefined,undefined,nextSpeaker?.actorId,true);');
      patch("      const bindings: ReplyBindings =", `      let minecraftActor: string | undefined;
      if (!requestedSubject && fromComposer && userMessageId && bridge.current &&
          (config.profileId === '${profile.stockProfileId}' || config.profileId === '${profile.profileId}')) {
        const client = bridge.current;
        try {
          const providers = await client.request('runtime-context.selected-providers',
            {id:'dev.rinko.minecraft.inbox',version:1}) as import('@rintawa/bridge').Caller[];
          if (providers.length === 1) {
            const payload = new TextEncoder().encode(JSON.stringify({view:minecraftView.current, resolve:id}));
            const replies = await client.queryPeer('rinko/minecraft/chat-view/v1', payload, providers[0], AbortSignal.timeout(2500));
            if (replies.length === 1) minecraftActor = JSON.parse(new TextDecoder().decode(replies[0])).actorId;
          }
        } catch { /* Without a live Minecraft connection the normal chat remains available. */ }
      }
      const bindings: ReplyBindings =`);
      patch('execution.current.begin(config.profileId, config.inputSchema, {',
            "execution.current.begin(minecraftActor ? '" + profile.profileId + "' : config.profileId, config.inputSchema, {");
      patch('config: resume||requestedSubject ? { ...config.config, maxOutputs: 1 } : config.config,',
            'config: minecraftActor ? {...config.config,characterExpressions:true} : resume||requestedSubject ? { ...config.config, maxOutputs: 1 } : config.config,');
      patch('request: { conversationId: id, trigger: userMessageId',
            'request: { ...(minecraftActor ? {minecraftActor} : {}), conversationId: id, trigger: userMessageId');
      return source.replace(marker, `${marker}
  const minecraftView = useRef(crypto.randomUUID());
  const minecraftTitle = selectedConversation?.title;
  useEffect(() => {
    const client = bridge.current;
    if (!ready || !client) return;
    const controller = new AbortController();
    const send = async (selection: { conversation: string; title: string; character: string } | null, focus = false) => {
      const providers = await client.request('runtime-context.selected-providers', {
        id: 'dev.rinko.minecraft.inbox', version: 1,
      }) as import('@rintawa/bridge').Caller[];
      if (providers.length !== 1 || controller.signal.aborted) return;
      const body = new TextEncoder().encode(JSON.stringify({ view: minecraftView.current, selection, focus }));
      await client.queryPeer('rinko/minecraft/chat-view/v1', body, providers[0], AbortSignal.any([controller.signal, AbortSignal.timeout(3000)]));
    };
    const selection = selected && minecraftTitle
      ? { conversation: selected, title: minecraftTitle, character: '' } : null;
    const heartbeat = () => void send(selection).catch(() => {});
    const focus = () => void send(selection, true).catch(() => {});
    const timer = setInterval(heartbeat, 4000);
    heartbeat();
    window.addEventListener('focusin', focus);
    window.addEventListener('pointerdown', focus);
    return () => {
      controller.abort();
      clearInterval(timer);
      window.removeEventListener('focusin', focus);
      window.removeEventListener('pointerdown', focus);
    };
  }, [ready, selected, minecraftTitle]);`);
    },
  }, react()],
};
