// Plays a session into T3's real state machine and writes the golden file.
// One line per step: a letter, a space, then raw JSON without line breaks.
//   S {"threadId":...} or S {}   a new subscription; the one before has ended
//   V <value>                    one stream value, exactly as on the wire
//   L <value>                    the same on the subscription before the newest: too late, must change nothing
//   H <page>                     a history page
//   W "<anchor id>" <page>       a work page for the item with that id
//   C {"cursor":n,"view":{...}}  what must be true now; the view is a difference, see view.mjs `delta`
//   # text                       what comes next
import { writeFileSync } from 'node:fs';
import { abbreviate, delta } from '../lib/view.mjs';
import { ShellSession, ThreadSession } from '../lib/sessions.mjs';

export class Recorder {
  #lines = [];
  #previous = {};
  #since = 0;
  checks = 0;
  values = 0;

  constructor(session, threadId) {
    this.session = session;
    this.threadId = threadId;
  }

  static async thread(threadId) { return new Recorder(new ThreadSession(threadId), threadId).#start(); }

  static async shell() { return new Recorder(new ShellSession(), null).#start(); }

  async #start() {
    await this.session.open();
    this.#subscribed();
    return this;
  }

  #subscribed() { this.#lines.push(`S ${JSON.stringify(this.threadId === null ? {} : { threadId: this.threadId })}`); }

  /** T3 subscribed again by itself. */
  adoptSubscription() { this.#subscribed(); }

  note(text) { this.#lines.push(`# ${text}`); return this; }

  async resubscribe() {
    await this.session.resubscribe();
    this.#subscribed();
  }

  async value(raw, { check = false } = {}) {
    this.#line('V', raw);
    await this.session.receive(raw);
    this.values++;
    this.#since++;
    if (check || raw === '{"kind":"synchronized"}' || this.#since >= 50) this.check();
  }

  async values_(raws, options) { for (const raw of raws) await this.value(raw, options); }

  async late(raw) {
    this.#line('L', raw);
    await this.session.receive(raw, this.session.subscriptions() - 2);
    this.check();
  }

  async history(page) {
    this.#line('H', page);
    const result = await this.session.history(page);
    this.check();
    return result;
  }

  async work(anchor, page) {
    this.#line(`W ${JSON.stringify(anchor)}`, page);
    const result = await this.session.history(page, anchor);
    this.check();
    return result;
  }

  #line(letter, raw) {
    if (/[\r\n]/.test(raw)) throw new Error('a value with a line break');
    this.#lines.push(`${letter} ${raw}`);
  }

  check() {
    if (this.session.error() !== null && !this.allowError) throw new Error(`T3 reports: ${this.session.error()}`);
    const view = abbreviate(this.session.view());
    this.#lines.push(`C ${JSON.stringify({ cursor: this.session.cursor(), view: delta(this.#previous, view) })}`);
    this.#previous = view;
    this.#since = 0;
    this.checks++;
  }

  async finish(file) {
    this.check();
    await this.session.close();
    writeFileSync(file, this.#lines.join('\n') + '\n');
    return { values: this.values, checks: this.checks };
  }
}
