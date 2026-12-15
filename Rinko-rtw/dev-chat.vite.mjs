import { fileURLToPath } from 'node:url';
import react from '../references/rtwKit-dev/node_modules/@vitejs/plugin-react/dist/index.js';

const chat = new URL('../references/rtwKit-dev/packages/chat/', import.meta.url);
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
      await client.queryTo('rinko/minecraft/chat-view/v1', body, providers[0], AbortSignal.any([controller.signal, AbortSignal.timeout(3000)]));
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
