// Use world IDs for identity. A narrator and a character can share a display name.
export function chooseExecutor(actors, { botName, narratorId, previous, recent }) {
  const name = s => s.trim().normalize('NFKC').toLowerCase();
  const matches = actors.filter(a => name(a.name) === name(botName));
  const candidates = matches.length ? matches : actors;
  if (candidates.length === 1) return candidates[0];
  const saved = candidates.find(a => a.actorId === previous);
  const last = recent.find(id => candidates.some(a => a.actorId === id));
  // Older panels could save the wrong one of two identically labelled profiles.
  const speaker = candidates.find(a => a.actorId === last);
  if (saved && (!speaker || name(saved.name) !== name(speaker.name))) return saved;
  if (speaker) return speaker;
  const companions = candidates.filter(a => a.actorId !== narratorId);
  return companions.length === 1 ? companions[0] : undefined;
}
