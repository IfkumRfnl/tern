/* Everything here is invented. */
const T0=Date.now(),MIN=6e4,HR=36e5,DAY=864e5;
const ENVS={
  studio:{id:'studio',name:'Studio',icon:'monitor',route:'LAN',ms:4,on:true,show:true},
  laptop:{id:'laptop',name:'Travel laptop',icon:'laptop',route:'Tailnet',ms:38,on:true,show:true},
  cloud:{id:'cloud',name:'Build box',icon:'cloud',route:'Tunnel',ms:71,on:true,show:true},
  mini:{id:'mini',name:'Attic server',icon:'server',route:'',ms:0,on:false,show:true,seen:'yesterday'}
};
const PROJ={
  harbor:{id:'harbor',name:'harbor-api',g:'h',av:1,env:'studio',path:'~/work/harbor-api'},
  tide:{id:'tide',name:'tidepool',g:'t',av:6,env:'studio',path:'~/work/tidepool'},
  quarry:{id:'quarry',name:'quarry',g:'q',av:3,env:'cloud',path:'/srv/quarry'},
  lumen:{id:'lumen',name:'lumen-web',g:'l',av:5,env:'laptop',path:'~/code/lumen-web'},
  atlas:{id:'atlas',name:'atlas-docs',g:'a',av:2,env:'laptop',path:'~/code/atlas-docs'},
  kiln:{id:'kiln',name:'kiln-cli',g:'k',av:4,env:'mini',path:'~/src/kiln-cli'}
};
const PROV={claude:{name:'Claude',icon:'pl_claude'},codex:{name:'Codex',icon:'pl_codex'},gemini:{name:'Gemini',icon:'pl_gemini'},local:{name:'Local',icon:'pl_local'}};
const E4=[['low','Low'],['medium','Medium'],['high','High'],['max','Max']],E3=E4.slice(0,3);
const MODELS=[
  {id:'opus',name:'Opus 5.5',p:'claude',eff:E4,tog:['fast','ultra'],fav:true,def:true},
  {id:'sonnet',name:'Sonnet 5.5',p:'claude',eff:E4,tog:['fast'],fav:true},
  {id:'fable',name:'Fable 5.2',p:'claude',eff:E4,tog:['fast','ultra']},
  {id:'haiku',name:'Haiku 5.5',p:'claude',eff:E3,tog:[]},
  {id:'opusw',name:'Opus 5.5',p:'claude',inst:'Work account',eff:E4,tog:['fast','ultra']},
  {id:'opus5',name:'Opus 5',p:'claude',eff:E3,tog:['fast'],hidden:true},
  {id:'sonnet5',name:'Sonnet 5',p:'claude',eff:E3,tog:[],hidden:true},
  {id:'sol',name:'GPT-6.2 Sol',p:'codex',eff:[['low','Low'],['medium','Medium'],['high','High'],['max','Extra']],tog:['fast'],sel:{k:'verb',l:'Verbosity',o:[['low','Low'],['med','Medium'],['high','High']]},fav:true},
  {id:'astra',name:'GPT-6 Astra',p:'codex',eff:E3,tog:['fast']},
  {id:'mini6',name:'GPT-6 Mini',p:'codex',eff:E3,tog:[]},
  {id:'nano6',name:'GPT-6 Nano',p:'codex',eff:[],tog:[],hidden:true},
  {id:'gpro',name:'Gemini 4 Pro',p:'gemini',eff:E3,tog:[]},
  {id:'gflash',name:'Gemini 4 Flash',p:'gemini',eff:E3,tog:[]},
  {id:'gold',name:'Gemini 3 Pro',p:'gemini',eff:E3,tog:[],hidden:true},
  {id:'qwen',name:'Qwen 4 Coder 32B',p:'local',eff:[],tog:[]},
  {id:'dev',name:'Devstral 3',p:'local',eff:[],tog:[]}
];
const model=id=>MODELS.find(m=>m.id===id);
const TOG={fast:{l:'Fast',icon:'bolt'},ultra:{l:'Ultracode',icon:'stack'}};
const ACCESS=[{v:'ask',l:'Ask'},{v:'edits',l:'Edits'},{v:'auto',l:'Auto'},{v:'full',l:'Full'}];
const ACCESS_SUB={ask:'Asks before every command and edit',edits:'Edits files freely, asks before commands',auto:'Asks only when something looks risky',full:'Runs everything without asking'};
const defaults=store.get('def',{m:'opus',eff:'high',fast:false,ultra:false,verb:'med',access:'edits'});
const newSel=o=>({...defaults,...o});
let recents=[{m:'astra',eff:'medium'},{m:'gpro',eff:'high',fast:false},{m:'fable',eff:'max'},{m:'qwen'},{m:'haiku',eff:'low'}];
const effName=(m,v)=>{const e=m.eff.find(x=>x[0]===v);return e?e[1]:''};
const settings=Object.assign({theme:'system',text:1,code:1,follow:'queue',net:'good',scopes:['threads','prs','issues','flows'],notify:true},store.get('set',{}));
const saveSettings=()=>store.set('set',settings);

/* ---------- transcript pieces ---------- */
const U=(text,o={})=>({id:nid(),type:'user',text,...o});
const A=(md,o={})=>({id:nid(),type:'prose',md,...o});
const W=(dur,steps,o={})=>({id:nid(),type:'work',dur,steps:steps.map(s=>({id:nid(),...s})),...o});
const NOTE=(ic,text)=>({id:nid(),type:'note',ic,text});
const OUT_TEST=`$ ./gradlew :sync:test --console=plain
> Task :sync:compileKotlin
> Task :sync:testClasses
> Task :sync:test

SyncQueueTest
  ✓ keeps order inside one lane              (12 ms)
  ✓ drains lanes independently               (31 ms)
  ✓ resumes after process death              (84 ms)
  ✓ drops nothing on a 503                   (19 ms)

BUILD SUCCESSFUL in 11s
24 actionable tasks: 6 executed, 18 up-to-date`;
const OUT_VITEST=`$ pnpm test --filter upload

 RUN  v3.2.4  ~/work/harbor-api

 ✓ test/upload/limits.test.ts     (6)   41ms
 ✓ test/upload/multipart.test.ts  (9)  213ms
 ✓ test/upload/resume.test.ts     (4)  102ms

 Test Files  3 passed (3)
      Tests  19 passed (19)
   Duration  1.84s`;
const CODE_QUEUE='```kotlin\ninternal class LaneQueue(\n    private val store: QueueStore,\n    private val clock: Clock,\n) {\n    private val lanes = ConcurrentHashMap<LaneId, Mutex>()\n\n    // One writer per lane. Lanes never wait for each other.\n    suspend fun enqueue(op: PendingOp): Ticket =\n        lane(op.lane).withLock {\n            val seq = store.append(op, at = clock.now())\n            Ticket(op.id, seq)\n        }\n\n    suspend fun drain(lane: LaneId, send: suspend (PendingOp) -> Ack) {\n        while (true) {\n            val next = store.head(lane) ?: return\n            when (val ack = send(next)) {\n                is Ack.Accepted -> store.remove(next.id)\n                is Ack.Retry -> delay(ack.after)\n                is Ack.Rejected -> store.park(next.id, ack.reason)\n            }\n        }\n    }\n}\n```';
const DIFF_QUEUE='```diff path=sync/src/main/kotlin/SyncWorker.kt\n@@ -41,12 +41,15 @@ class SyncWorker\n     override suspend fun doWork(): Result {\n-        val ops = queue.all()\n-        for (op in ops) {\n-            val ack = api.send(op)\n-            if (!ack.ok) return Result.retry()\n-            queue.remove(op)\n+        val lanes = queue.lanes()\n+        coroutineScope {\n+            for (lane in lanes) launch {\n+                queue.drain(lane) { op -> api.send(op) }\n+            }\n         }\n+        if (queue.hasParked()) notifier.showParked()\n         return Result.success()\n     }\n```';
const MD_PLAN=`The queue is one long list today, so a single upload that keeps failing blocks every edit behind it. I split it into **lanes**, one per document.

### What changes

1. Each operation belongs to a lane. Order is kept *inside* a lane and nowhere else.
2. A lane drains on its own coroutine. A \`503\` in one lane only delays that lane.
3. Rejected operations are parked with a reason instead of being retried forever.

${CODE_QUEUE}

The worker becomes short, because \`LaneQueue\` now owns retries:

${DIFF_QUEUE}

I measured both versions with 400 queued operations and one endpoint returning errors:

| Case | Before | After | Change |
|---|---:|---:|---:|
| All healthy | 3.8 s | 1.1 s | −71% |
| One lane failing | 61.0 s | 1.2 s | −98% |
| Airplane mode, resume | 4.4 s | 1.3 s | −70% |
| Peak memory | 38 MB | 41 MB | +8% |

Two things you may want to decide later:

- Parked operations have no screen yet. They only raise a notification.
- The old table is still written for one release, so a rollback loses nothing.`;

const REPLY=[
`Done. I kept the change small:

- The check now runs **before** the write, so a rejected request leaves no partial row.
- The old name still works for one release and logs a warning.

\`\`\`ts
export function assertWritable(doc: Doc, who: Actor): void {
  if (doc.lockedBy && doc.lockedBy !== who.id) {
    throw new Conflict("doc.locked", { by: doc.lockedBy });
  }
}
\`\`\`

All 19 tests pass. Nothing else in the module calls it directly.`,
`I looked at the three places this could live. \`session/store.ts\` is the right one, since both the HTTP handler and the worker already go through it.

The change is four lines, and the existing tests cover it. I added one for the empty case, which was missing.`];

/* ---------- threads ---------- */
const THREADS=[
{id:'flaky',title:'Fix flaky upload test',p:'harbor',sel:newSel({access:'ask'}),state:'needs',t:T0-20e3,diff:[14,6],branch:'fix/upload-flake',unread:true,
 req:{kind:'command',cmd:'pnpm test --filter upload',cwd:'harbor-api',why:'Run the upload tests to confirm the fix'},
 items:[U('The multipart upload test fails about one run in eight on CI. Find out why and fix it, please don’t just add a retry.',{t:T0-9*MIN}),
 W(94,[{k:'think',l:'Looking for shared state between tests'},{k:'run',l:'pnpm test --filter upload --repeat 20',m:'48s',out:` ✓ 17 runs passed
 ✗ 3 runs failed

 FAIL  test/upload/multipart.test.ts > assembles parts in order
 AssertionError: expected part 2 to arrive before part 3
   at assemble (src/upload/assemble.ts:38:11)`,bad:'exit 1'},{k:'read',l:'src/upload/assemble.ts',m:'112 lines'},{k:'read',l:'test/upload/multipart.test.ts',m:'204 lines'},{k:'edit',l:'src/upload/assemble.ts',add:14,del:6}],{files:1}),
 A(`The test is right and the code is wrong. \`assemble()\` trusts arrival order, and parts are uploaded in parallel, so part 3 sometimes lands first.

I sort by part number before joining, and reject a gap instead of silently producing a short file:

\`\`\`ts
const ordered = parts.toSorted((a, b) => a.number - b.number);
for (const [i, part] of ordered.entries()) {
  if (part.number !== i + 1) throw new MissingPart(i + 1);
}
return concat(ordered.map((p) => p.body));
\`\`\`

I would like to run the upload tests to confirm it.`)],
 script:[{step:{k:'run',l:'pnpm test --filter upload',out:OUT_VITEST,m:'1.8s'},dur:2600,stream:1},{step:{k:'run',l:'pnpm test --filter upload --repeat 40',m:'74s',out:' ✓ 40 runs passed\n ✗ 0 runs failed'},dur:2200,stream:1},{say:`All 19 upload tests pass, and 40 repeated runs passed with no failure. Before the fix, 3 in 20 failed.

\`\`\`diff path=src/upload/assemble.ts
@@ -31,11 +31,12 @@ export function assemble(parts: Part[])
-  return concat(parts.map((p) => p.body));
+  const ordered = parts.toSorted((a, b) => a.number - b.number);
+  for (const [i, part] of ordered.entries()) {
+    if (part.number !== i + 1) throw new MissingPart(i + 1);
+  }
+  return concat(ordered.map((p) => p.body));
 }
\`\`\`

I left the test untouched.`},{end:1}]},
{id:'retry',title:'Add retry to the sync job',p:'tide',sel:newSel({m:'sol',eff:'high'}),state:'needs',t:T0-2*MIN,diff:[0,0],branch:'retry-backoff',
 req:{kind:'questions',qs:[
  {q:'Should the old endpoint keep working?',d:'Two older clients still call /v1/sync.',o:[['Keep it for one release','Logs a warning on every call'],['Remove it now','Older clients get a 410'],['Keep it for good','No change for anyone']]},
  {q:'How long should a retry wait at most?',d:'Waiting longer saves battery. Waiting less feels faster.',o:[['30 seconds',''],['2 minutes','Recommended'],['10 minutes','']]},
  {q:'Which failures should be retried?',multi:true,o:[['Timeouts',''],['5xx responses',''],['429 with Retry-After',''],['DNS failures','']]}]},
 items:[U('Add retry with backoff to the sync job. Keep it simple.',{t:T0-6*MIN}),
 W(41,[{k:'search',l:'SyncWorker, RetryPolicy',m:'9 matches'},{k:'read',l:'sync/SyncWorker.kt',m:'188 lines'},{k:'read',l:'api/Routes.kt',m:'96 lines'}]),
 A('I know where this goes. Three choices change the shape of it, so I would rather ask than guess.')],
 script:[{step:{k:'edit',l:'sync/SyncWorker.kt',add:38,del:9},dur:1600},{step:{k:'edit',l:'sync/RetryPolicy.kt',add:52,del:0},dur:1600},{step:{k:'run',l:'./gradlew :sync:test',out:OUT_TEST,m:'11s'},dur:2400,stream:1},{say:'Retry is in. Delays double from 1 second, with random jitter, up to the limit you chose. `/v1/sync` behaves the way you picked, and each listed failure has a test.'},{end:1}]},
{id:'hooks',title:'Rename the billing webhooks',p:'harbor',sel:newSel({m:'sonnet',eff:'medium',access:'ask'}),state:'needs',t:T0-11*MIN,diff:[48,12],branch:'billing-names',
 req:{kind:'files',why:'Rename the webhook topics and keep aliases',files:[['src/billing/topics.ts',22,8],['src/billing/dispatch.ts',19,4],['docs/webhooks.md',7,0]],
  diff:'```diff path=src/billing/topics.ts\n@@ -1,7 +1,9 @@\n export const topics = {\n-  invoicePaid: "invoice_paid",\n-  invoiceFailed: "invoice_failed",\n+  invoicePaid: "billing.invoice.paid",\n+  invoiceFailed: "billing.invoice.failed",\n+  // Old names stay subscribed until March.\n+  aliases: ["invoice_paid", "invoice_failed"],\n } as const;\n```'},
 items:[U('Rename the billing webhook topics to the dotted style and keep the old names working until March.',{t:T0-16*MIN}),W(63,[{k:'search',l:'invoice_paid',m:'14 matches'},{k:'read',l:'src/billing/topics.ts',m:'31 lines'},{k:'read',l:'src/billing/dispatch.ts',m:'140 lines'}]),A('Old names stay as aliases on the same subscription, so each event is delivered once. The change touches three files.')],
 script:[{step:{k:'edit',l:'src/billing/topics.ts',add:22,del:8},dur:700},{step:{k:'edit',l:'src/billing/dispatch.ts',add:19,del:4},dur:700},{step:{k:'edit',l:'docs/webhooks.md',add:7,del:0},dur:700},{ask:{kind:'command',cmd:'psql "$STAGING_URL" -v ON_ERROR_STOP=1 --single-transaction -f migrations/0042_webhook_topic_aliases.sql -c "select count(*) from webhook_topic where alias_of is not null"',cwd:'harbor-api',why:'Apply the alias migration on staging'}},{step:{k:'run',l:'psql "$STAGING_URL" -f migrations/0042…',out:'BEGIN\nCREATE TABLE\nINSERT 0 2\nCOMMIT\n count\n-------\n     2',m:'0.9s'},dur:1800,stream:1},{say:'The topics are renamed and both aliases are live on staging. Nothing was sent to production.'},{end:1}]},
{id:'queue',title:'Rework the sync queue into lanes',p:'tide',sel:newSel({}),state:'working',t:T0,since:T0-134e3,diff:[164,52],branch:'lane-queue',pr:null,bg:'pnpm dev',
 items:[U('Uploads block edits when one of them keeps failing. Rework the sync queue so one bad operation can’t hold up everything else. Measure it before and after.',{t:T0-135e3}),
 W(74,[{k:'think',l:'Tracing how operations leave the queue'},{k:'read',l:'sync/SyncQueue.kt',m:'241 lines'},{k:'read',l:'sync/SyncWorker.kt',m:'188 lines'},{k:'search',l:'queue.all()',m:'6 matches'},{k:'run',l:'./gradlew :sync:bench',m:'41s',out:'SyncBench.allHealthy      3.8 s\nSyncBench.oneFailing     61.0 s\nSyncBench.resume          4.4 s'}]),
 A('I have the baseline. One failing upload holds the whole queue for 61 seconds, because the worker stops at the first error. I will give each document its own lane.'),
 {id:nid(),type:'unsupported',name:'canvas.snapshot.v2'},
 W(0,[{k:'edit',l:'sync/LaneQueue.kt',add:96,del:0},{k:'edit',l:'sync/SyncWorker.kt',add:41,del:38}],{running:true,since:T0-58e3,files:2})],
 script:[{step:{k:'edit',l:'sync/QueueStore.kt',add:27,del:14},dur:4200},{step:{k:'run',l:'./gradlew :sync:test',out:OUT_TEST,m:'11s'},dur:5200,stream:1},{waitOpen:1},{step:{k:'run',l:'./gradlew :sync:bench',out:'SyncBench.allHealthy      1.1 s\nSyncBench.oneFailing      1.2 s\nSyncBench.resume          1.3 s',m:'38s'},dur:3000,stream:1},{say:MD_PLAN},{end:1}]},
{id:'parser',title:'Review the parser change',p:'quarry',sel:newSel({m:'sol',eff:'max',verb:'low',access:'full'}),state:'working',t:T0,since:T0-63e3,diff:[0,0],branch:'main',pr:{n:88,s:'open'},
 items:[U('Review #88. I care about error recovery and allocation, not style.',{t:T0-65e3}),W(0,[{k:'read',l:'crates/parse/src/recover.rs',m:'318 lines'},{k:'search',l:'Vec::with_capacity',m:'21 matches'}],{running:true,since:T0-63e3})],
 script:[{step:{k:'run',l:'cargo test -p quarry-parse',out:'running 214 tests\ntest result: ok. 213 passed; 0 failed; 1 ignored',m:'22s'},dur:9000,stream:1},{step:{k:'think',l:'Comparing recovery paths'},dur:8000},{step:{k:'run',l:'cargo bench --bench recover',m:'31s',out:'recover/deep  time: [812 us 819 us 826 us]'},dur:9000,stream:1},{step:{k:'read',l:'crates/parse/src/token.rs',m:'402 lines'},dur:6000},{waitOpen:1},{say:'Two findings, both in `recover.rs`.\n\n1. **Line 148** drops the pending trivia when recovery starts inside a string. The next span is off by its length.\n2. **Line 203** allocates a new `Vec` for each retry. Reusing the buffer saves about 9% on the deep benchmark.\n\nThe rest is sound.'},{end:1}]},
{id:'onboard',title:'Write the onboarding copy',p:'atlas',sel:newSel({m:'sonnet',eff:'medium'}),state:'working',t:T0,since:T0-21e3,diff:[0,0],branch:'copy',
 items:[U('Plan the onboarding copy. Three screens, no more than 40 words each.',{t:T0-22e3}),W(0,[{k:'read',l:'guides/tone.md',m:'58 lines'}],{running:true,since:T0-21e3})],
 script:[{step:{k:'think',l:'Thinking'},dur:7000},{step:{k:'read',l:'guides/glossary.md',m:'120 lines'},dur:5000},{step:{k:'think',l:'Drafting three screens'},dur:9000},{waitOpen:1},{say:'Here is a plan for the three screens.\n\n1. **Connect a machine.** What it is for, and that your files stay on it.\n2. **Start a thread.** One sentence, then the composer.\n3. **Stay in control.** What asks for permission, and how to change that.'},{end:1}]},
{id:'build',title:'Tidy the build scripts',p:'lumen',sel:newSel({}),state:'recent',t:T0-5*HR,second:'Done. 4 scripts became 1',pr:{n:7,s:'open'},diff:[61,188],branch:'one-build',unread:true,items:[U('We have four build scripts that do nearly the same thing. Make it one.',{t:T0-6*HR}),W(212,[{k:'read',l:'scripts/build.mjs',m:'88 lines'},{k:'read',l:'scripts/build-prod.mjs',m:'91 lines'},{k:'edit',l:'scripts/build.mjs',add:61,del:24},{k:'run',l:'git rm scripts/build-*.mjs',m:'0.1s'},{k:'run',l:'pnpm build',m:'9s',out:'✓ built in 8.71s'}],{files:4}),A('Four scripts became one. `--prod`, `--watch` and `--analyze` are flags now. Output is byte for byte the same for the production build. I opened #7.',{t:T0-5*HR})]},
{id:'deps',title:'Update dependency pins',p:'harbor',sel:newSel({m:'haiku',eff:'low'}),state:'recent',t:T0-26*HR,second:'Not delivered. Open to retry',bad:true,diff:[31,31],branch:'pins',items:[U('Update the pins, but leave the database driver where it is.',{t:T0-28*HR}),W(38,[{k:'run',l:'pnpm outdated',m:'3s',out:'12 packages can be updated'},{k:'edit',l:'package.json',add:31,del:31}],{files:2}),A('Twelve packages are updated. The driver stays at 4.1.',{t:T0-27*HR}),U('Great. Please also run the full suite against Node 26.',{t:T0-26*HR,st:'retrying'}),U('And open a PR when it is green.',{t:T0-26*HR,st:'failed'})]},
{id:'colors',title:'Chart colours that work for everyone',p:'lumen',sel:newSel({m:'gpro',eff:'high'}),state:'recent',t:T0-2*DAY,second:'Picked 6 hues, checked 3 kinds of colour vision',pr:{n:5,s:'merged'},diff:[84,40],branch:'chart-hues'},
{id:'cold',title:'Trim cold start on the worker',p:'quarry',sel:newSel({m:'astra',eff:'medium'}),state:'recent',t:T0-3*DAY,second:'412 ms to 170 ms',pr:{n:81,s:'merged'},diff:[120,96],branch:'cold-start'},
{id:'i18n',title:'Move strings out of the settings screen',p:'lumen',sel:newSel({}),state:'recent',t:T0-4*DAY,second:'Done. 63 strings',pr:{n:4,s:'open'},diff:[190,171],branch:'strings'},
{id:'gloss',title:'Glossary links in the API guide',p:'atlas',sel:newSel({m:'sonnet',eff:'low'}),state:'recent',t:T0-6*DAY,second:'Done',diff:[22,3],branch:'glossary'},
{id:'kilnargs',title:'Argument parsing for kiln bake',p:'kiln',sel:newSel({m:'qwen'}),state:'recent',t:T0-8*DAY,second:'Attic server is offline',diff:[40,12],branch:'args'},
{id:'cdn',title:'Compare CDN cache headers',p:'lumen',sel:newSel({m:'haiku',eff:'medium'}),state:'snoozed',t:T0-3*DAY,second:'Until tomorrow, 9:00 AM',diff:[0,0],branch:'main'},
...['Fix time zone in the weekly report','Add a health check route','Explain the lexer tables','Dark mode for the status page','Speed up image thumbnails','Shrink the Docker image','Document the retry rules','Remove the old feature flags'].map((title,i)=>({id:'s'+i,title,p:['harbor','harbor','quarry','lumen','harbor','quarry','atlas','lumen'][i],sel:newSel({m:['opus','sonnet','sol','gpro'][i%4]}),state:'settled',t:T0-(9+i*3)*DAY,second:['Merged','Done','Answered','Merged'][i%4],pr:i%4===0?{n:60-i,s:'merged'}:null,diff:[12*i+4,3*i],branch:'main'}))
];
let settledTotal=48;
THREADS.forEach(th=>{if(!th.items)th.items=[U(th.title+', please. Keep the change small and tell me what you left out.',{t:th.t-9*MIN}),W(96,[{k:'search',l:'related files',m:'12 matches'},{k:'read',l:'README.md',m:'64 lines'},{k:'edit',l:'src/main',add:th.diff?th.diff[0]:4,del:th.diff?th.diff[1]:1}],{files:1}),A(REPLY[1],{t:th.t})];th.queue=[];th.draft=store.get('draft.'+th.id,'')});
const thread=id=>THREADS.find(t=>t.id===id);

const PRS=[
 {n:88,repo:'quarry',p:'quarry',title:'Recover inside nested strings',s:'open',ck:'pass',add:214,del:96,who:'review',t:T0-4*HR},
 {n:214,repo:'harbor-api',p:'harbor',title:'Reject gaps in multipart uploads',s:'open',ck:'run',add:14,del:6,who:'mine',t:T0-9*MIN},
 {n:7,repo:'lumen-web',p:'lumen',title:'One build script instead of four',s:'open',ck:'pass',add:61,del:188,who:'mine',t:T0-5*HR},
 {n:4,repo:'lumen-web',p:'lumen',title:'Move strings out of the settings screen',s:'open',ck:'fail',add:190,del:171,who:'mine',t:T0-4*DAY},
 {n:31,repo:'atlas-docs',p:'atlas',title:'Explain how lanes keep order, with diagrams',s:'draft',ck:'none',add:340,del:12,who:'mine',t:T0-2*DAY},
 {n:211,repo:'harbor-api',p:'harbor',title:'Health check reports queue depth',s:'open',ck:'pass',add:47,del:9,who:'review',t:T0-DAY},
 {n:5,repo:'lumen-web',p:'lumen',title:'Chart colours that work for everyone',s:'merged',ck:'pass',add:84,del:40,who:'done',t:T0-2*DAY},
 {n:81,repo:'quarry',p:'quarry',title:'Trim cold start on the worker',s:'merged',ck:'pass',add:120,del:96,who:'done',t:T0-3*DAY}];
const PRBODY={88:'Recovery inside a nested string keeps the pending trivia and reuses one buffer. The deep benchmark is 9% faster.',214:'Parts can arrive in any order. This sorts them by number before joining and rejects a gap, so a short file can no longer be stored.',7:'One script with three flags replaces four copies that had drifted apart. The production output is byte for byte the same.',4:'All 63 strings on the settings screen now come from the message catalog. Nothing changes on screen.',31:'Adds three diagrams that show how lanes keep order inside a document and nowhere else.',211:'The health check now returns the queue depth and the age of its oldest item.',5:'Six hues that stay apart for the three common kinds of colour vision, in both themes.',81:'The worker loads its grammar tables on first use. Cold start drops from 412 ms to 170 ms.'};
const ISSUES=[{n:209,repo:'harbor-api',p:'harbor',title:'Upload test fails one run in eight',t:T0-DAY,lab:'bug'},{n:92,repo:'quarry',p:'quarry',title:'Span is wrong after a recovered string',t:T0-2*DAY,lab:'bug'},{n:12,repo:'lumen-web',p:'lumen',title:'Settings should follow the system text size',t:T0-5*DAY,lab:'accessibility'},{n:30,repo:'atlas-docs',p:'atlas',title:'Glossary has no entry for lane',t:T0-7*DAY,lab:'docs'}];
const FLOWS=[{title:'Nightly benchmark',p:'quarry',sub:'Passed · 02:14 AM · 6m 40s',st:'ok'},{title:'Release notes draft',p:'lumen',sub:'Waiting for approval',st:'warn'},{title:'Dependency sweep',p:'harbor',sub:'Next run Monday, 8:00 AM',st:''}];
const SCOPES={threads:{l:'Threads',icon:'threads'},prs:{l:'Pull requests',icon:'pr'},issues:{l:'Issues',icon:'issue'},flows:{l:'Workflows',icon:'flow'}};
