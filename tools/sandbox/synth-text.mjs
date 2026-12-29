// Deterministic filler text for the fake agent. No real names, paths or content.
const WORDS =
  'tern flies over the harbour while a small boat drifts past quiet markers and the tide pulls weed along stone walls near bright buoys under pale cloud before evening rain settles on wooden piers with slow steady sound'.split(' ');
const IDENT = ['tide', 'harbour', 'buoy', 'mast', 'keel', 'reef', 'gull', 'wake', 'sail', 'pier'];

export function rng(seed) {
  let s = seed >>> 0 || 1;
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = s;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const pick = (r, list) => list[Math.floor(r() * list.length)];

export function sentence(r, words = 12) {
  const out = [];
  for (let i = 0; i < words; i++) out.push(pick(r, WORDS));
  const text = out.join(' ');
  return text[0].toUpperCase() + text.slice(1) + '.';
}

export function paragraph(r, sentences = 4) {
  return Array.from({ length: sentences }, () => sentence(r, 8 + Math.floor(r() * 10))).join(' ');
}

export function codeBlock(r, lines = 8) {
  const body = Array.from(
    { length: lines },
    (_, i) => `  const ${pick(r, IDENT)}${i} = ${pick(r, IDENT)}(${Math.floor(r() * 1000)}); // ${pick(r, WORDS)}`,
  );
  return ['```ts', `export function ${pick(r, IDENT)}() {`, ...body, '}', '```'].join('\n');
}

/** Markdown with headings, lists, a table and code, at least `bytes` long. */
export function markdown(r, bytes) {
  const parts = [];
  let size = 0;
  while (size < bytes) {
    const roll = r();
    let part;
    if (roll < 0.15) part = `## ${sentence(r, 4).slice(0, -1)}`;
    else if (roll < 0.35) part = Array.from({ length: 4 }, () => `- **${pick(r, WORDS)}** ${sentence(r, 7)}`).join('\n');
    else if (roll < 0.5) part = codeBlock(r, 4 + Math.floor(r() * 10));
    else if (roll < 0.57) part = `| Name | Value |\n| --- | --- |\n| \`${pick(r, IDENT)}\` | ${Math.floor(r() * 99)} |`;
    else if (roll < 0.62) part = `Überprüfung: naïve façade, 海鸥, 🐦 ${sentence(r, 5)}`;
    else part = paragraph(r, 2 + Math.floor(r() * 4));
    parts.push(part);
    size += part.length + 2;
  }
  return parts.join('\n\n');
}

export function outputLines(r, count) {
  return Array.from({ length: count }, (_, i) => `[${String(i + 1).padStart(4, '0')}] ok ${pick(r, IDENT)}.${pick(r, IDENT)} ${Math.floor(r() * 900)}ms`);
}
