// Minimal client for the isolated server, used by seed.mjs. Node 26 built-ins only.
const FORM = 'application/x-www-form-urlencoded';

export class SandboxClient {
  constructor(base) {
    const url = new URL(base);
    if (url.hostname !== '127.0.0.1' || !['4783', '4784', '4785'].includes(url.port)) throw new Error('only the isolated servers on 127.0.0.1:4783, 4784 and 4785');
    this.base = base;
    this.next = 0;
    this.open = new Map();
  }

  async pair(credential) {
    const body = new URLSearchParams({
      grant_type: 'urn:ietf:params:oauth:grant-type:token-exchange', subject_token: credential,
      subject_token_type: 'urn:t3:params:oauth:token-type:environment-bootstrap',
      requested_token_type: 'urn:ietf:params:oauth:token-type:access_token', client_label: 'tern-seed',
    });
    const res = await fetch(`${this.base}/oauth/token`, { method: 'POST', headers: { 'content-type': FORM }, body });
    if (!res.ok) throw new Error(`token exchange: ${res.status} ${await res.text()}`);
    this.bearer = (await res.json()).access_token;
  }

  async connect() {
    const res = await fetch(`${this.base}/api/auth/websocket-ticket/rpc`, { method: 'POST', headers: { authorization: `Bearer ${this.bearer}` } });
    if (!res.ok) throw new Error(`ticket: ${res.status} ${await res.text()}`);
    const { ticket } = await res.json();
    const url = `${this.base.replace('http', 'ws')}/ws?wsTicket=${encodeURIComponent(ticket)}&orchestrationProtocol=2&clientCapabilities=settingsSecretReferences%2ChttpUsageLimitSources&frameParts=1`;
    this.ws = new WebSocket(url);
    let parts = '';
    this.ws.onmessage = ({ data }) => {
      if (data.startsWith('\u001e')) return void (parts += data.slice(1));
      const whole = parts + data;
      parts = '';
      this.receive(JSON.parse(whole));
    };
    await new Promise((ok, fail) => { this.ws.onopen = ok; this.ws.onerror = (e) => fail(new Error(`socket: ${e.message ?? 'error'}`)); });
    this.ping = setInterval(() => this.send({ _tag: 'Ping' }), 5000);
  }

  send(m) { this.ws.send(JSON.stringify(m)); }

  receive(m) {
    const req = m.requestId === undefined ? undefined : this.open.get(String(m.requestId));
    if (m._tag === 'Chunk') {
      this.send({ _tag: 'Ack', requestId: m.requestId });
      for (const v of m.values) req?.onValue?.(v);
    } else if (m._tag === 'Exit') {
      this.open.delete(String(m.requestId));
      if (m.exit._tag === 'Success') req?.ok(m.exit.value);
      else req?.fail(new Error(JSON.stringify(m.exit.cause).slice(0, 600)));
    }
  }

  call(tag, payload, onValue) {
    const id = String(this.next++);
    const done = new Promise((ok, fail) => this.open.set(id, { ok, fail, onValue }));
    this.send({ _tag: 'Request', id, tag, payload, headers: [] });
    return { id, done };
  }

  request(tag, payload) { return this.call(tag, payload).done; }

  interrupt(id) { this.send({ _tag: 'Interrupt', requestId: id }); }

  close() { clearInterval(this.ping); this.ws.close(); }
}
