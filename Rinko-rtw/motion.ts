// Only send presentation data. Never forward the character card or extra dialogue.
const presets = {
  calm: [.16,.24,.27,.76],
  energetic: [.94,.12,.93,.84],
  shy: [.36,.95,.32,.16],
  balanced: [.5,.5,.5,.5],
};

export function traits(name?: string) {
  if (!name || !Object.hasOwn(presets,name)) return undefined;
  const [energy,shyness,expressiveness,confidence] = presets[name as keyof typeof presets];
  return {energy,shyness,expressiveness,confidence};
}

export type Expression = {emotion?:string; intensity?:number; face?:{expression?:string;gaze?:string}; attention?:{target?:string}};

export function reaction(text: string, expression?: Expression) {
  const tag=(expression?.emotion || expression?.face?.expression || '').toLowerCase();
  const mood = ['joy','happy','happiness','smile','gentle_smile','amused','delighted'].includes(tag) ? 'happy'
    : ['anger','angry','annoyed','furious','irritated'].includes(tag) ? 'angry'
    : ['fear','fearful','scared','afraid','frightened','nervous'].includes(tag) ? 'fear' : undefined;
  const target=expression?.face?.gaze || expression?.attention?.target;
  const focus=['away','averted','down','look_away'].includes(target ?? '') ? 'away' : 'player';
  if (mood || tag==='neutral' || focus==='away') {
    const intensity=Math.min(1,Math.max(0,expression?.intensity ?? .8));
    if (!intensity) return undefined;
    return {emotion:mood ?? 'neutral',intensity,durationMs:Math.round(1800+2400*intensity),focus};
  }
  const aside = (text.match(/\*[^*\n]{1,120}\*|\([^()\n]{1,120}\)/gu) ?? []).join(' ').toLowerCase();
  const emotion = /😨|😱|😰/u.test(text) || /испуг|вздрог|дрожит|flinch|trembl/.test(aside) ? 'fear'
    : /😠|😡|🤬/u.test(text) || /сердит|злится|нахмур|рычит|frown|angr/.test(aside) ? 'angry'
    : /😊|😄|😂|🥰|😁/u.test(text) || /улыб|сме[её]т|засме|хихик|smil|laugh/.test(aside) ? 'happy'
    : undefined;
  if (!emotion) return undefined;
  const strong = /!|😱|🤬|😂/u.test(text);
  return {emotion,intensity:strong ? 1 : .7,durationMs:strong ? 4200 : 3000,focus:'player'};
}
