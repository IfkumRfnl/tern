// WebSocket frames (RFC 6455), just enough for scene-proxy.mjs: no extensions, Node built-ins only.

/** Cuts a byte stream into frames. `onFrame({ fin, opcode, payload, raw })`, payload unmasked. */
export class FrameReader {
  constructor(onFrame) {
    this.onFrame = onFrame;
    this.buf = Buffer.alloc(0);
  }
  push(chunk) {
    this.buf = this.buf.length === 0 ? chunk : Buffer.concat([this.buf, chunk]);
    for (;;) {
      const frame = this.next();
      if (frame === null) return;
      this.onFrame(frame);
    }
  }
  next() {
    const b = this.buf;
    if (b.length < 2) return null;
    const masked = (b[1] & 0x80) !== 0;
    let len = b[1] & 0x7f;
    let at = 2;
    if (len === 126) {
      if (b.length < 4) return null;
      len = b.readUInt16BE(2);
      at = 4;
    } else if (len === 127) {
      if (b.length < 10) return null;
      len = Number(b.readBigUInt64BE(2));
      at = 10;
    }
    const maskAt = at;
    if (masked) at += 4;
    if (b.length < at + len) return null;
    const payload = Buffer.from(b.subarray(at, at + len));
    if (masked) for (let i = 0; i < len; i++) payload[i] ^= b[maskAt + (i & 3)];
    const raw = b.subarray(0, at + len);
    this.buf = b.subarray(at + len);
    return { fin: (b[0] & 0x80) !== 0, opcode: b[0] & 0x0f, payload, raw };
  }
}

/** Joins fragmented data frames into messages; control frames go to `onControl` at once. */
export class MessageReader {
  constructor(onMessage, onControl) {
    this.parts = [];
    this.raws = [];
    this.opcode = 0;
    this.frames = new FrameReader((f) => this.frame(f));
    Object.assign(this, { onMessage, onControl });
  }
  push(chunk) { this.frames.push(chunk); }
  frame(f) {
    if (f.opcode >= 0x8) return this.onControl(f);
    if (f.opcode !== 0) this.opcode = f.opcode;
    this.parts.push(f.payload);
    this.raws.push(f.raw);
    if (!f.fin) return;
    const message = { opcode: this.opcode, data: Buffer.concat(this.parts), raw: Buffer.concat(this.raws) };
    this.parts = [];
    this.raws = [];
    this.onMessage(message);
  }
}

/** One unmasked frame, as a server sends it. */
export function frame(opcode, payload, fin = true) {
  const len = payload.length;
  const head = len < 126 ? Buffer.alloc(2) : len < 65536 ? Buffer.alloc(4) : Buffer.alloc(10);
  head[0] = (fin ? 0x80 : 0) | opcode;
  if (len < 126) head[1] = len;
  else if (len < 65536) {
    head[1] = 126;
    head.writeUInt16BE(len, 2);
  } else {
    head[1] = 127;
    head.writeBigUInt64BE(BigInt(len), 2);
  }
  return Buffer.concat([head, payload]);
}

export const textFrame = (text) => frame(0x1, Buffer.from(text, 'utf8'));
