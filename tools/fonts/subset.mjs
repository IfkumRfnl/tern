// Dependency-free TrueType subsetter for the bundled code font.
//   node tools/fonts/subset.mjs <in.ttf> <out.ttf>
// Keeps the glyphs a code view and a terminal need, renumbers them, and drops layout tables (no ligatures wanted).
import fs from 'node:fs';

const RANGES = [
  [0x20, 0x7e], [0xa0, 0x24f], [0x2b0, 0x2ff], [0x300, 0x36f], [0x370, 0x3ff], [0x400, 0x52f], // Latin, Greek, Cyrillic
  [0x1e00, 0x1eff], [0x2000, 0x206f], [0x2070, 0x209f], [0x20a0, 0x20c0], [0x2100, 0x218b], // extended, punctuation, currency, letterlike
  [0x2190, 0x21ff], [0x2200, 0x22ff], [0x2300, 0x23ff], [0x2500, 0x259f], [0x25a0, 0x25ff], // arrows, math, technical, box, shapes
  [0x2600, 0x26ff], [0x2700, 0x27bf], [0x27e8, 0x27eb], [0x2800, 0x28ff], // symbols, dingbats, brackets, braille
  [0xe0a0, 0xe0a3], [0xe0b0, 0xe0b3], [0xfb01, 0xfb02], [0xfffd, 0xfffd], // powerline, fi fl, replacement
];

const buf = fs.readFileSync(process.argv[2]);
const tables = new Map();
for (let i = 0; i < buf.readUInt16BE(4); i++) {
  const o = 12 + i * 16;
  tables.set(buf.toString('latin1', o, o + 4), buf.subarray(buf.readUInt32BE(o + 8), buf.readUInt32BE(o + 8) + buf.readUInt32BE(o + 12)));
}
const t = (n) => tables.get(n);

function readCmap() {
  const c = t('cmap');
  let best = null;
  for (let i = 0; i < c.readUInt16BE(2); i++) {
    const sub = c.subarray(c.readUInt32BE(4 + i * 8 + 4));
    if (sub.readUInt16BE(0) === 12) best = sub;
  }
  if (!best) throw new Error('no format 12 cmap');
  const map = new Map();
  for (let i = 0; i < best.readUInt32BE(12); i++) {
    const o = 16 + i * 12;
    const [s, e, g] = [best.readUInt32BE(o), best.readUInt32BE(o + 4), best.readUInt32BE(o + 8)];
    for (let ch = s; ch <= e; ch++) map.set(ch, g + ch - s);
  }
  return map;
}

const longLoca = t('head').readInt16BE(50) === 1;
const loca = (g) => (longLoca ? t('loca').readUInt32BE(g * 4) : t('loca').readUInt16BE(g * 2) * 2);
const glyph = (g) => t('glyf').subarray(loca(g), loca(g + 1));

function* components(data) {
  if (data.length === 0 || data.readInt16BE(0) >= 0) return;
  let o = 10;
  for (;;) {
    const flags = data.readUInt16BE(o);
    yield { at: o + 2, gid: data.readUInt16BE(o + 2), flags };
    o += 4 + (flags & 1 ? 4 : 2) + (flags & 8 ? 2 : flags & 0x40 ? 4 : flags & 0x80 ? 8 : 0);
    if (!(flags & 0x20)) return;
  }
}

const cmap = readCmap();
const chars = [...cmap.keys()].filter((ch) => RANGES.some(([a, b]) => ch >= a && ch <= b)).sort((a, b) => a - b);
const keep = new Set([0]);
const queue = [0, ...chars.map((ch) => cmap.get(ch))];
while (queue.length) {
  const g = queue.pop();
  keep.add(g);
  for (const c of components(glyph(g))) if (!keep.has(c.gid)) queue.push(c.gid);
}
const order = [...keep].sort((a, b) => a - b);
const renum = new Map(order.map((g, i) => [g, i]));

// glyf and loca
const parts = [];
const newLoca = Buffer.alloc((order.length + 1) * 4);
let pos = 0;
order.forEach((g, i) => {
  newLoca.writeUInt32BE(pos, i * 4);
  let d = Buffer.from(glyph(g));
  for (const c of components(d)) d.writeUInt16BE(renum.get(c.gid), c.at);
  if (d.length % 4) d = Buffer.concat([d, Buffer.alloc(4 - (d.length % 4))]);
  parts.push(d);
  pos += d.length;
});
newLoca.writeUInt32BE(pos, order.length * 4);

// hmtx
const nh = t('hhea').readUInt16BE(34);
const hmtx = Buffer.alloc(order.length * 4);
order.forEach((g, i) => {
  hmtx.writeUInt16BE(t('hmtx').readUInt16BE(Math.min(g, nh - 1) * 4), i * 4);
  hmtx.writeInt16BE(g < nh ? t('hmtx').readInt16BE(g * 4 + 2) : t('hmtx').readInt16BE(nh * 4 + (g - nh) * 2), i * 4 + 2);
});

// cmap format 12 (Android reads it) for both Unicode encodings
const groups = [];
for (const ch of chars) {
  const g = renum.get(cmap.get(ch));
  const last = groups.at(-1);
  if (last && last.e + 1 === ch && last.g + (ch - last.s) === g) last.e = ch;
  else groups.push({ s: ch, e: ch, g });
}
const sub = Buffer.alloc(16 + groups.length * 12);
sub.writeUInt16BE(12, 0);
sub.writeUInt32BE(sub.length, 4);
sub.writeUInt32BE(groups.length, 12);
groups.forEach((r, i) => { sub.writeUInt32BE(r.s, 16 + i * 12); sub.writeUInt32BE(r.e, 20 + i * 12); sub.writeUInt32BE(r.g, 24 + i * 12); });
const ch = Buffer.alloc(20);
ch.writeUInt16BE(2, 2);
ch.writeUInt16BE(0, 4); ch.writeUInt16BE(4, 6); ch.writeUInt32BE(20, 8);
ch.writeUInt16BE(3, 12); ch.writeUInt16BE(10, 14); ch.writeUInt32BE(20, 16);

const head = Buffer.from(t('head')); head.writeInt16BE(1, 50); head.writeUInt32BE(0, 8);
const hhea = Buffer.from(t('hhea')); hhea.writeUInt16BE(order.length, 34);
const maxp = Buffer.from(t('maxp')); maxp.writeUInt16BE(order.length, 4);
const post = Buffer.from(t('post').subarray(0, 32)); post.writeUInt32BE(0x00030000, 0);
const os2 = Buffer.from(t('OS/2')); os2.writeUInt16BE(Math.min(0xffff, chars[0]), 64); os2.writeUInt16BE(Math.min(0xffff, chars.at(-1)), 66);

const out = { 'OS/2': os2, cmap: Buffer.concat([ch, sub]), glyf: Buffer.concat(parts), head, hhea, hmtx, loca: newLoca, maxp, name: t('name'), post };
const names = Object.keys(out).sort();
const n = names.length;
const pow = 2 ** Math.floor(Math.log2(n));
const dir = Buffer.alloc(12 + n * 16);
dir.writeUInt32BE(0x00010000, 0);
dir.writeUInt16BE(n, 4); dir.writeUInt16BE(pow * 16, 6); dir.writeUInt16BE(Math.log2(pow), 8); dir.writeUInt16BE((n - pow) * 16, 10);
const checksum = (b) => { let s = 0; for (let i = 0; i < b.length; i += 4) s = (s + ((b[i] << 24) | ((b[i + 1] ?? 0) << 16) | ((b[i + 2] ?? 0) << 8) | (b[i + 3] ?? 0))) >>> 0; return s; };
let offset = dir.length;
const body = [];
names.forEach((name, i) => {
  const d = out[name];
  const padded = d.length % 4 ? Buffer.concat([d, Buffer.alloc(4 - (d.length % 4))]) : d;
  dir.write(name, 12 + i * 16, 'latin1');
  dir.writeUInt32BE(checksum(d), 16 + i * 16);
  dir.writeUInt32BE(offset, 20 + i * 16);
  dir.writeUInt32BE(d.length, 24 + i * 16);
  if (name === 'head') out.headAt = offset;
  offset += padded.length;
  body.push(padded);
});
const file = Buffer.concat([dir, ...body]);
file.writeUInt32BE((0xb1b0afba - checksum(file)) >>> 0, out.headAt + 8);
fs.writeFileSync(process.argv[3], file);
const widths = new Set(chars.map((c) => hmtx.readUInt16BE(renum.get(cmap.get(c)) * 4)));
console.log(`${chars.length} characters, ${order.length} glyphs, ${file.length} bytes, advance widths ${[...widths]}`);
