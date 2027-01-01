// Drives T3's own session state machines (makeEnvironmentThreadState, makeEnvironmentShellState) over a fake
// socket. Nothing here decides what a value does; it only delivers values and reads the resulting state.
import { contracts, Effect, Option, Queue, Scope, Exit, Stream, SubscriptionRef, HttpClient, HttpClientResponse, threads, shell,
  ThreadHistoryController, ThreadSnapshotLoader, ShellSnapshotLoader, connectionModel, EnvironmentSupervisor, Persistence,
  projectionCodec, shellSnapshotCodec, decodeThreadItem, decodeShellItem } from './load.mjs';
import { shellView, threadView } from './view.mjs';

const METHODS = contracts.ORCHESTRATION_V2_WS_METHODS;
const TARGET = new connectionModel.PrimaryConnectionTarget({ environmentId: contracts.EnvironmentId.make('environment-oracle'),
  label: 'Oracle', httpBaseUrl: 'https://oracle.example.test', wsBaseUrl: 'wss://oracle.example.test' });
const PREPARED = { environmentId: TARGET.environmentId, label: TARGET.label, httpBaseUrl: TARGET.httpBaseUrl, socketUrl: TARGET.wsBaseUrl,
  httpAuthorization: null, target: TARGET };
const CONNECTED = { desired: true, network: 'online', phase: 'connected', stage: null, attempt: 1, generation: 1, lastFailure: null,
  retryAt: null, refusedRouteIds: [] };

/** Turns of the event loop that let every T3 fiber run until it waits. `TERN_ORACLE_TURNS` raises it to check that it is enough. */
const TURNS = Number(process.env.TERN_ORACLE_TURNS ?? 12);
async function settle() { for (let i = 0; i < TURNS; i++) await new Promise((resolve) => setImmediate(resolve)); }

const nothing = () => Effect.void;
const none = () => Effect.succeedNone;
const cacheStore = Persistence.EnvironmentCacheStore.of({ loadShell: none, saveShell: nothing, loadThread: none, saveThread: nothing,
  saveThreadIfNewer: () => Effect.succeed(false), removeThread: nothing, loadServerConfig: none, saveServerConfig: nothing, loadVcsRefs: none, saveVcsRefs: nothing, removeVcsRefs: nothing,
  clearVcsRefs: nothing, clear: nothing });

class Session {
  #scope = Effect.runSync(Scope.make());
  #queues = [];
  inputs = [];

  constructor(method, decode, config) {
    this.decode = decode;
    const client = { [method]: (input) => Stream.unwrap(Effect.sync(() => {
      const queue = Effect.runSync(Queue.unbounded());
      this.inputs.push(input);
      this.#queues.push(queue);
      return Stream.fromQueue(queue);
    })) };
    this.newSession = () => Option.some({ client, initialConfig: Effect.succeed(config), subscribeServerConfig: () => Stream.never,
      ready: Effect.void, probe: Effect.void, inboundFrames: Effect.succeed(0), awaitingReply: Effect.succeed(false), closed: Effect.never });
  }

  async start(make) {
    this.session = Effect.runSync(SubscriptionRef.make(this.newSession()));
    const supervisor = EnvironmentSupervisor.EnvironmentSupervisor.of({ target: TARGET, state: Effect.runSync(SubscriptionRef.make(CONNECTED)),
      session: this.session, prepared: Effect.runSync(SubscriptionRef.make(Option.some(PREPARED))),
      connect: Effect.void, disconnect: Effect.void, retryNow: Effect.void });
    this.state = await Effect.runPromise(make.pipe(Effect.provideService(EnvironmentSupervisor.EnvironmentSupervisor, supervisor),
      Effect.provideService(Persistence.EnvironmentCacheStore, cacheStore), Effect.provideService(Scope.Scope, this.#scope)));
    await settle();
    return this;
  }

  read() { return Effect.runSync(SubscriptionRef.get(this.state)); }

  /** A new socket: T3 starts a new attempt and asks for a new subscription. False when it parks (a deleted thread). */
  async resubscribe() {
    const before = this.#queues.length;
    Effect.runSync(SubscriptionRef.set(this.session, this.newSession()));
    for (let i = 0; i < 20 && this.#queues.length === before; i++) await settle();
    if (this.#queues.length === before) { this.parked = true; return false; }
    await settle();
    return true;
  }

  subscriptions() { return this.#queues.length; }

  /** Delivers one value on the newest subscription, or on an older one that has ended. */
  async receive(raw, subscription = this.#queues.length - 1) {
    if (this.parked) return;
    Effect.runSync(Queue.offer(this.#queues[subscription], this.decode(raw)));
    await settle();
  }

  /** Several values as one batch, as one Chunk would bring them. */
  async receiveAll(raws) {
    Effect.runSync(Queue.offerAll(this.#queues.at(-1), raws.map((raw) => this.decode(raw))));
    await settle();
  }

  async close() { await Effect.runPromise(Scope.close(this.#scope, Exit.void)); }
}

export class ThreadSession extends Session {
  #resume = { snapshot: undefined, owner: undefined };
  #pages = [];

  constructor(threadId) {
    super(METHODS.subscribeThread, decodeThreadItem, { threadSnapshotPagination: true });
    this.threadId = contracts.ThreadId.make(threadId);
  }

  async open() {
    this.controller = await Effect.runPromise(ThreadHistoryController.ThreadHistoryController.pipe(Effect.provide(ThreadHistoryController.layer)));
    const http = HttpClient.make((request) => Effect.sync(() => {
      const page = this.#pages.shift();
      return HttpClientResponse.fromWeb(request, page === undefined ? new Response('no page', { status: 500 })
        : new Response(page, { headers: { 'content-type': 'application/json' } }));
    }));
    return this.start(threads.makeEnvironmentThreadState(this.threadId, this.#resume).pipe(
      Effect.provideService(HttpClient.HttpClient, http),
      Effect.provideService(ThreadHistoryController.ThreadHistoryController, this.controller),
      Effect.provideService(ThreadSnapshotLoader.ThreadSnapshotLoader, { load: () => Effect.succeed({ _tag: 'unavailable' }) })));
  }

  /** T3 may ask for a second page when one page has no start of a turn; that request fails, the first page stays merged. */
  async history(page, workAnchorId) {
    this.#pages = [page];
    const result = await Effect.runPromise(this.controller.loadEarlier(TARGET.environmentId, this.threadId, undefined, workAnchorId));
    await settle();
    return result;
  }

  cursor() { return this.#resume.snapshot?.sequence ?? 0; }

  view() {
    const { status, data, history } = this.read();
    return threadView(status, Option.isSome(data) ? projectionCodec.encode(data.value) : null, history);
  }

  error() { return Option.getOrNull(this.read().error); }
}

export class ShellSession extends Session {
  constructor() {
    super(METHODS.subscribeShell, decodeShellItem, { shellResumeCompletionMarker: true, environment: { serverVersion: '1.0.0' } });
  }

  open() {
    return this.start(shell.makeEnvironmentShellState().pipe(
      Effect.provideService(threads.EnvironmentThreads, threads.EnvironmentThreads.of({ changes: () => Stream.empty,
        loadEarlier: () => Effect.succeed({ _tag: 'noop' }), forget: nothing })),
      Effect.provideService(ShellSnapshotLoader.ShellSnapshotLoader, { load: none })));
  }

  cursor() { return Option.match(this.read().snapshot, { onNone: () => 0, onSome: (s) => s.snapshotSequence }); }

  view() {
    const { status, snapshot } = this.read();
    return shellView(status, Option.isSome(snapshot) ? shellSnapshotCodec.encode(snapshot.value) : null);
  }

  error() { return Option.getOrNull(this.read().error); }
}
