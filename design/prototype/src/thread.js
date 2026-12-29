/* ---------- simulated runs (about 20 updates per second) ---------- */
const runs=new Map(), views=new Map();
const emit=(th,ev)=>{const v=views.get(th.id);v&&v.on(ev);};
function startRun(th,script){
  const R={th,q:script.slice(),cur:null,t:0};runs.set(th.id,R);th.state='working';th.since=th.since&&th.resume?th.since:now();th.resume=false;
  emit(th,{k:'state'});threadMoved(th);return R;
}
function resumeRun(th){if(!runs.has(th.id)){const R={th,q:(th.rest||[{end:1}]),cur:null,t:0};runs.set(th.id,R)}th.state='working'}
function stopRun(th,quiet){const R=runs.get(th.id);if(!R)return;runs.delete(th.id);th.rest=R.q;finishWork(th);const l=th.items[th.items.length-1];if(l&&l.streaming){l.streaming=false;emit(th,{k:'item',it:l})}
  if(!quiet){add(th,NOTE('stop','You stopped this run'));th.state='recent';th.t=now();th.second='Stopped';emit(th,{k:'state'});threadMoved(th)}}
function add(th,it){th.items.push(it);emit(th,{k:'add',it})}
function workOf(th){let w=th.items[th.items.length-1];if(!w||w.type!=='work'||!w.running){w=W(0,[],{running:true,since:now(),files:0});add(th,w)}return w}
function finishWork(th){const w=[...th.items].reverse().find(i=>i.type==='work');if(w&&w.running){w.running=false;w.dur=Math.max(1,Math.round((now()-w.since)/1000));w.steps.forEach(s=>s.live=false);emit(th,{k:'item',it:w})}}
function tick(){
  for(const R of [...runs.values()]){const th=R.th;
    if(!R.cur){const a=R.q.shift();if(!a){runs.delete(th.id);continue}
      R.cur=a;R.t=now();
      if(a.step){const w=workOf(th),s={id:nid(),...a.step,live:true};if(a.stream){s.full=s.out;s.out=''}w.steps.push(s);if(s.k==='edit')w.files=(w.files||0)+1;R.s=s;emit(th,{k:'step',it:w,s});touchRow(th)}
      else if(a.say){finishWork(th);const it=A('',{streaming:true});add(th,it);R.it=it;R.src=a.say;R.pos=0;touchRow(th)}
      else if(a.ask){finishWork(th);th.req=a.ask;th.rest=R.q;th.state='needs';th.t=now();th.unread=topScreen().th!==th;runs.delete(th.id);emit(th,{k:'state'});threadMoved(th)}
      else if(a.end){runs.delete(th.id);finishWork(th);th.state='recent';th.t=now();th.second='Done';const last=th.items[th.items.length-1];if(last)last.t=now();if(topScreen().th!==th)th.unread=true;
        emit(th,{k:'state'});last&&emit(th,{k:'item',it:last});
        if(th.queue.length){const q=th.queue.shift();emit(th,{k:'queue'});sendMessage(th,q.text,{now:true})}else threadMoved(th)}
      continue}
    const a=R.cur,dt=now()-R.t;
    if(a.step){const s=R.s;if(s.full){const L=s.full.split('\n'),n=Math.min(L.length,Math.ceil(dt/a.dur*L.length)),o=L.slice(0,n).join('\n');if(o!==s.out){s.out=o;emit(th,{k:'out',s})}}
      if(dt>=a.dur){s.live=false;if(s.full){s.out=s.full;s.full=null}R.cur=null;emit(th,{k:'step',it:workOf(th),s})}}
    else if(a.waitOpen){if(topScreen().th===th)R.cur=null}
    else if(a.say){R.pos+=5+Math.floor(Math.random()*10);while(R.pos<R.src.length&&/\w/.test(R.src[R.pos]))R.pos++;R.it.md=R.src.slice(0,R.pos);if(R.pos>=R.src.length){R.it.md=R.src;R.it.streaming=false;R.cur=null}emit(th,{k:'stream',it:R.it})}
    else R.cur=null;
  }
}
setInterval(tick,50);
function answerRequest(th,a){
  const r=th.req;if(!r)return;th.req=null;th.unread=false;
  const text=r.kind==='command'?(a.ok?'Allowed ':'Denied ')+'`'+r.cmd+'`':r.kind==='files'?(a.ok?'Allowed':'Denied')+` changes to ${r.files.length} files`:null;
  if(r.kind==='questions')add(th,{id:nid(),type:'answers',pairs:r.qs.map((q,i)=>[q.q,a.list[i]])});
  else add(th,NOTE(a.ok?'check':'x',text));
  if(a.ok===false){startRun(th,[{say:a.tell?`Understood. ${a.tell.length>60?'I will follow that':'“'+a.tell+'”'}. I stopped before changing anything.`:'I did not run it. The change is ready on the branch. Tell me how you would like to check it.'},{end:1}])}
  else startRun(th,th.rest||th.script||[{end:1}]);
}
let replyN=0;
function followScript(text){const r=REPLY[replyN++%REPLY.length];return[{step:{k:'think',l:'Reading the request'},dur:900},{step:{k:'read',l:'src/session/store.ts',m:'146 lines'},dur:900},{step:{k:'edit',l:'src/session/store.ts',add:9,del:2},dur:1100},{step:{k:'run',l:'pnpm test',m:'1.8s',out:OUT_VITEST},dur:2200,stream:1},{say:r},{end:1}]}
// The id is made once and kept for every retry, as the app must.
function sendMessage(th,text,o={}){
  const it=U(text,{t:now(),st:'sending',att:o.att});add(th,it);const net=settings.net;
  const deliver=()=>{it.st='sent';emit(th,{k:'item',it});setTimeout(()=>{it.st='';emit(th,{k:'item',it})},1600);
    if(o.steer&&runs.has(th.id)){const R=runs.get(th.id);R.q.unshift({step:{k:'think',l:'Taking in your message'},dur:1200});return}
    if(th.state==='needs'&&th.req)return;
    startRun(th,o.script||followScript(text))};
  it.deliver=deliver;
  if(net==='lost'){setTimeout(()=>{it.st='failed';emit(th,{k:'item',it})},1400)}
  else if(net==='slow'){setTimeout(()=>{it.st='retrying';emit(th,{k:'item',it})},1200);setTimeout(deliver,4200)}
  else setTimeout(deliver,420);
  return it;
}

/* ---------- transcript rendering ---------- */
const STEP={run:'term',read:'file',edit:'pencil',search:'search',think:'think',web:'globe'};
function workLabel(w){const n=w.steps.length,f=w.files||new Set(w.steps.filter(s=>s.k==='edit').map(s=>s.l)).size;
  return `${n} step${n===1?'':'s'}${f?` · ${f} file${f===1?'':'s'}`:''}`}
function workHead(w){
  if(w.running){const s=w.steps[w.steps.length-1];return `<span class="wic">${tern(16,true,1.6)}</span><span class="label-m one grow wlive">${s?stepLine(s):'Starting'}</span><span class="label-s ter">${w.steps.length}</span>${icon('right',16,'chev')}`}
  return `<span class="wic">${icon('right',16,'chev')}</span><span class="label-m grow one">Worked ${elapsed(w.dur*1000)} <span class="ter">· ${workLabel(w)}</span></span>`}
function stepHtml(s){const right=s.k==='edit'?pm(s.add||0,s.del||0):`<span class="label-s ${s.bad?'dng':'ter'}">${s.bad||s.m||''}</span>`;
  const mono=s.k==='run'||s.k==='read'||s.k==='edit';
  return `<div class="st" data-s="${s.id}"><button class="sth tap" data-act="step" aria-expanded="false"><span class="sti">${icon(STEP[s.k]||'box',16)}</span><span class="one grow ${mono?'mono':''}">${esc(s.l)}</span>${s.live?'<span class="pulse"></span>':right}</button></div>`}
function stepDetail(s){
  if(s.k==='run')return `<pre class="out code-s">${esc(s.out||'Waiting for output')}</pre>`;
  if(s.k==='edit')return `<div class="stx"><figure class="cb diff"><div class="hs dwrap"><div class="dbody">${diffHtml(s.diff||'@@ -12,5 +12,7 @@\n   const id = req.params.id;\n-  return store.put(id, body);\n+  const held = await store.lock(id, who);\n+  if (!held) throw new Conflict("doc.locked");\n+  return store.put(id, body);\n }')}</div></div></figure></div>`;
  if(s.k==='think')return `<p class="stn label-m sec">The queue keeps a single cursor, so the first failure decides when everything else moves. Ordering only matters inside one document.</p>`;
  return `<p class="stn label-m sec">${s.k==='search'?'Matches in':'Read'} <code>${esc(s.l)}</code>${s.m?', '+esc(s.m):''}</p>`}
const ST={sending:`<span class="ss ter">Sending</span>`,sent:`<span class="ss ter">${icon('check',14)}Sent</span>`,retrying:`<span class="ss wrn">${icon('refresh',14)}Not confirmed, retrying</span>`};
function itemHtml(it,ctx={}){
  if(it.type==='user'){
    const st=it.st==='failed'?`<div class="sfail"><span class="ss dng">${icon('warn',14)}Not delivered</span><span class="grow"></span><button class="tbtn" data-act="uedit">Edit</button><button class="tbtn" data-act="uretry">Retry</button></div>`:it.st?`<div class="sline">${ST[it.st]||''}</div>`:'';
    return `<div class="um" data-msg>${it.att?`<div class="uatt">${it.att.map(a=>attHtml(a,true)).join('')}</div>`:''}${it.text?`<div class="ut body-l">${esc(it.text)}</div>`:''}</div>${st}`}
  if(it.type==='work')return `<button class="wh tap" data-act="work" aria-expanded="${!!it.open}">${workHead(it)}</button>${it.open?`<div class="ws">${it.steps.map(stepHtml).join('')}</div>`:''}`;
  if(it.type==='note')return `<div class="note label-m">${icon(it.ic,16)}<span>${inl(it.text)}</span></div>`;
  if(it.type==='answers')return `<div class="um ans" data-msg>${it.pairs.map(p=>`<div class="label-m ter">${esc(p[0])}</div><div class="body-l">${esc(p[1])}</div>`).join('')}</div>`;
  if(it.type==='unsupported')return `<div class="uns label-m">${icon('box',18)}<span class="grow">Unsupported item<br><code>${esc(it.name)}</code></span></div>`;
  return '';
}
const actsHtml=t=>`<div class="acts"><button class="ib" data-act="copy" aria-label="Copy reply">${icon('copy',18)}</button><button class="ib" data-act="fork" aria-label="Fork from here">${icon('fork',18)}</button><span class="label-s ter">${clock(t)}</span></div>`;
function attHtml(a,small){return `<span class="att${a.k==='file'?' file':''}" data-att="${a.id}">${a.k==='file'?`${icon('file',18)}<span class="label-m one">${esc(a.name)}</span>`:`<svg viewBox="0 0 64 64" width="64" height="64"><rect width="64" height="64" fill="var(--av${a.c})"/><path d="M0 48 18 30l12 10 14-16 20 20v20H0Z" fill="var(--av${a.c}t)" opacity=".55"/><circle cx="20" cy="18" r="6" fill="var(--av${a.c}t)"/></svg>`}${small?'':`<button class="attx" data-x="${a.id}" aria-label="Remove">${icon('x',14)}</button>`}${a.up?'<span class="upl"></span>':''}</span>`}

/* ---------- thread screen ---------- */
function openThread(th,o={}){
  th.unread=false;const p=PROJ[th.p];
  const node=el(`<section class="screen thread" aria-label="${esc(th.title)}">
    <div class="tbar"><button class="ib" data-t="back" aria-label="Back">${icon('back',22)}</button>
      <button class="ttl" data-t="title"><span class="title-m one">${esc(th.title)}</span><span class="label-m sec one tsub">${p.name}<i class="envdot${ENVS[p.env].on?'':' off'}" style="--e:var(--env-${p.env})"></i>${ENVS[p.env].name}</span></button>
      <button class="wchip tap" data-t="ws" aria-label="Workspace">${th.diff[0]+th.diff[1]?pm(th.diff[0],th.diff[1]):icon('branch',18)}</button>
      <button class="ib nar" data-t="more" aria-label="More">${icon('more',22)}</button></div>
    <div class="scroll tsc"><div class="tin"></div></div>
    <button class="jump tap" hidden aria-label="Jump to latest">${icon('arrdown',18)}<span class="label-m"></span></button>
    <div class="dock" data-dock><div class="qchips"></div><div class="reqslot"></div><div class="strip" hidden></div><div class="popslot"></div></div></section>`);
  const sc=$('.tsc',node),tin=$('.tin',node),tbar=$('.tbar',node),jump=$('.jump',node),strip=$('.strip',node),reqslot=$('.reqslot',node),qchips=$('.qchips',node);
  const E=new Map();let stick=true,missed=0,ready=false;
  const composer=makeComposer({th,onSend:(text,mode,att)=>{stick=true;
      if(composer.answering){const f=composer.answering;composer.setAnswer(null);f(text);return}
      const busy=runs.has(th.id);
      if(busy&&mode==='queue'){th.queue.push({id:nid(),text});drawQueue();return}
      if(busy&&mode==='restart'){stopRun(th,true);sendMessage(th,text,{att});return}
      sendMessage(th,text,{att,steer:busy})},
    busy:()=>runs.has(th.id)});
  $('.dock',node).append(composer.node);

  function build(it){const n=el(`<div class="it ${it.type}" data-id="${it.id}"></div>`);E.set(it.id,n);paint(it,n);return n}
  function isTurnEnd(it){if(it.type!=='prose'||it.streaming)return false;const i=th.items.indexOf(it),nx=th.items[i+1];return nx?nx.type==='user':!runs.has(th.id)}
  function paint(it,n){
    if(it.type==='prose'){const bl=mdBlocks(it.md);n._b=n._b||[];
      let body=n.firstElementChild;if(!body){body=el('<div class="md body-l" data-msg></div>');n.append(body)}
      bl.forEach((b,i)=>{const k=b.k+'|'+(b.info||'')+'|'+b.s+'|'+(b.open?1:0);if(n._b[i]===k)return;n._b[i]=k;let w=body.children[i];const sl=w&&$('.hs',w)?$('.hs',w).scrollLeft:0;
        // the wrapper node is never replaced, so a finger resting on it keeps its touch target
        if(!w){w=document.createElement('div');body.append(w)}w.className='b '+b.k;w.innerHTML=blockHtml(b);w._src=b.s;w._info=b.info;if(sl)$('.hs',w).scrollLeft=sl});
      [...body.children].forEach((w,i)=>w.classList.toggle('strm',!!it.streaming&&i===bl.length-1));
      while(body.children.length>bl.length)body.lastElementChild.remove();
      const a=$('.acts',n);if(isTurnEnd(it)){if(!a){const x=el(actsHtml(it.t||th.t));n.append(x);if(n.isConnected)fadeIn(x)}}else a&&a.remove();
      return}
    n.innerHTML=itemHtml(it);
  }
  function atEnd(){return sc.scrollHeight-sc.scrollTop-sc.clientHeight<40}
  function settleScroll(){if(stick&&!touching)sc.scrollTop=sc.scrollHeight;drawJump()}
  function drawJump(){const show=!stick&&!atEnd();if(jump.hidden===show){jump.hidden=!show;if(show)fadeIn(jump,150,6)}$('span',jump).textContent=missed||'';jump.classList.toggle('cnt',!!missed)}
  let lastTop=0,user=0,touching=false;
  const lift=()=>{touching=false};
  sc.addEventListener('touchstart',e=>{touching=true;['touchend','touchcancel'].forEach(t=>e.target.addEventListener(t,lift,{passive:true,once:true}))},{passive:true});['touchend','touchcancel'].forEach(t=>sc.addEventListener(t,lift,{passive:true}));
  ['touchstart','touchmove','wheel','pointerdown'].forEach(t=>sc.addEventListener(t,()=>{user=performance.now()},{passive:true}));
  sc.addEventListener('scroll',()=>{const y=sc.scrollTop,d=y-lastTop;lastTop=y;
    const byUser=performance.now()-user<1200;if(byUser){user=performance.now();stick=d<0?atEnd()&&!touching&&sc.scrollHeight-y-sc.clientHeight<4:atEnd();if(stick)missed=0;
      if(y<64||d<-6)tbar.classList.remove('hid');else if(d>6&&!atEnd())tbar.classList.add('hid')}
    tbar.classList.toggle('line',y>4);drawJump()},{passive:true});
  jump.onclick=()=>{stick=true;missed=0;user=0;sc.scrollTo({top:sc.scrollHeight,behavior:reduced()||sc.scrollHeight-sc.scrollTop>4000?'auto':'smooth'});jump.hidden=true};
  new ResizeObserver(()=>{if(stick&&!touching)sc.scrollTop=sc.scrollHeight}).observe(sc);

  function drawStrip(){const on=runs.has(th.id)&&!th.req;strip.hidden=!on;composer.refresh();if(!on){return}
    const s=curStep(th),txt=s?stepLine(s):'Starting';
    if(!strip.firstChild){strip.innerHTML=`<span class="sfly">${tern(18,true,1.6)}</span><span class="label-l stime" data-el="${th.since}">${elapsed(now()-th.since)}</span><span class="label-m sec one grow sstep"></span><button class="btn sm stopb" data-t="stop">${icon('stop',16)}Stop</button>`}
    $('.stime',strip).dataset.el=th.since;const n=$('.sstep',strip);if(n._h!==txt){n._h=txt;n.innerHTML=txt}}
  function drawQueue(){qchips.innerHTML=th.queue.map(q=>`<div class="qc" data-q="${q.id}">${icon('queue',16)}<span class="label-l one grow">${esc(q.text)}</span><button class="ib" data-t="qedit" aria-label="Edit queued message">${icon('pencil',18)}</button><button class="ib" data-t="qx" aria-label="Remove queued message">${icon('x',18)}</button></div>`).join('');settleScroll()}
  function drawReq(){reqslot.textContent='';composer.setAnswer(null);if(th.req){const c=requestCard(th,composer);reqslot.append(c);if(topScreen().node===node&&ready)fadeIn(c,150,10)}drawStrip();settleScroll()}
  const view={th,on(ev){
    if(ev.k==='add'){const n=build(ev.it);tin.append(n);fadeIn(n,150,4);const i=th.items.length-2,pr=th.items[i];if(pr&&pr.type==='prose')paint(pr,E.get(pr.id));if(!stick)missed++;else if(ev.it.type==='user')stick=true;drawStrip()}
    else if(ev.k==='item'){const n=E.get(ev.it.id);if(n){const keep=ev.it.type==='work'&&ev.it.open?$('.ws',n):null;if(ev.it.type==='work'){$('.wh',n).innerHTML=workHead(ev.it);if(keep)ev.it.steps.forEach(s=>{const x=$(`[data-s="${s.id}"]`,n);if(x&&!s.live&&$('.pulse',x))x.replaceWith(stepKeep(x,s))})}else paint(ev.it,n)}}
    else if(ev.k==='step'){const n=E.get(ev.it.id);if(n){const h=$('.wh',n),nh=workHead(ev.it);if(h._h!==nh){h._h=nh;h.innerHTML=nh}const ws=$('.ws',n);if(ws){const x=$(`[data-s="${ev.s.id}"]`,ws);if(x)x.replaceWith(stepKeep(x,ev.s));else{const s=el(stepHtml(ev.s));ws.append(s);fadeIn(s)}}}drawStrip()}
    else if(ev.k==='out'){const x=$(`[data-s="${ev.s.id}"] .out`,tin);if(x){const e=x.scrollHeight-x.scrollTop-x.clientHeight<24;x.textContent=ev.s.out;if(e)x.scrollTop=x.scrollHeight}}
    else if(ev.k==='stream'){const n=E.get(ev.it.id);n&&paint(ev.it,n);if(!ev.it.streaming)drawStrip()}
    else if(ev.k==='state'){drawReq()}
    else if(ev.k==='queue')drawQueue();
    settleScroll()}};
  function stepKeep(x,s){const open=$('.sd',x),n=el(stepHtml(s));if(open){$('.sth',n).setAttribute('aria-expanded','true');n.append(open);const o=$('.out',open);if(o&&s.out)o.textContent=s.out}return n}

  /* clicks inside the transcript */
  node.addEventListener('click',e=>{
    const tb=e.target.closest('[data-t]'),t=tb&&tb.dataset.t;
    if(t==='back')return pop();if(t==='ws')return openWorkspace(th);if(t==='stop')return stopRun(th);
    if(t==='title'){if(sc.scrollTop>10){stick=false;user=performance.now();sc.scrollTo({top:0,behavior:reduced()?'auto':'smooth'})}return}
    if(t==='more')return openMenu(rectOf(tb),[{icon:'pencil',label:'Rename',run(){toast('Rename comes with the app')}},{icon:'pin',label:th.pinned?'Unpin':'Pin',run(){th.pinned=!th.pinned;renderInbox()}},{icon:'clock',label:'Snooze',run(){pop();setTimeout(()=>snooze(th),240)}},{icon:'check',label:'Settle',run(){pop();setTimeout(()=>settle(th),240)}},{icon:'share',label:'Share',run(){toast('Share opens the system sheet')}},{icon:'link',label:'Copy link',run(){copyText('tern://thread/'+th.id)}},'-',{icon:'archive',label:'Archive',run(){th.state='archived';pop()}}],{align:'end'});
    if(t==='qx'||t==='qedit'){const id=tb.closest('.qc').dataset.q,i=th.queue.findIndex(q=>q.id===id),q=th.queue.splice(i,1)[0];drawQueue();if(t==='qedit')composer.setText(q.text,true);return}
    const b=e.target.closest('[data-act]');if(!b)return;const act=b.dataset.act,itn=b.closest('.it'),it=itn&&th.items.find(x=>x.id===itn.dataset.id);
    if(act==='work'){stick=false;user=0;anchored(()=>{it.open=!it.open;b.setAttribute('aria-expanded',it.open);if(it.open)itn.append(el(`<div class="ws">${it.steps.map(stepHtml).join('')}</div>`));else $('.ws',itn).remove()},itn);stick=atEnd();return}
    if(act==='step'){const x=b.closest('.st'),s=it.steps.find(q=>q.id===x.dataset.s),op=$('.sd',x);stick=false;anchored(()=>{if(op){op.remove();b.setAttribute('aria-expanded','false')}else{const d=el(`<div class="sd">${stepDetail(s)}</div>`);x.append(d);fadeIn(d);b.setAttribute('aria-expanded','true');if(s.live){const o=$('.out',d);if(o)o.scrollTop=o.scrollHeight}}},itn);stick=atEnd();return}
    const blk=b.closest('.b');
    if(act==='codecopy')return copyText(blk?blk._src:'');
    if(act==='wrap'){b.closest('.cb').classList.toggle('wrapped');b.classList.toggle('on');settleScroll();return}
    if(act==='expand')return openViewer(blk._info,blk._src);
    if(act==='copy')return copyText(it.md);
    if(act==='fork')return forkFrom(th,it);
    if(act==='uretry'){it.st='sending';paint(it,itn);settings.net==='lost'?setTimeout(()=>{it.st='failed';paint(it,itn)},1400):setTimeout(()=>{it.st='sent';paint(it,itn);th.bad=false;th.second='';startRun(th,followScript(it.text));setTimeout(()=>{it.st='';paint(it,itn)},1500)},600);return}
    if(act==='uedit'){th.items.splice(th.items.indexOf(it),1);E.delete(it.id);itn.remove();composer.setText(it.text,true);th.bad=false;th.second='Draft';return}
  });
  // keep the tapped row still while what follows it moves
  function anchored(mut,itn){const after=()=>{const L=[];let n=itn.nextElementSibling;while(n){L.push(n);n=n.nextElementSibling}return L};
    const L=after(),o=L.map(n=>n.getBoundingClientRect().top);mut();const y=sc.scrollTop;
    if(reduced())return;const ws=$('.ws',itn);ws&&fadeIn(ws);L.forEach((n,i)=>{const d=o[i]-n.getBoundingClientRect().top;if(Math.abs(d)>1&&Math.abs(d)<900)n.animate([{transform:`translateY(${d}px)`},{transform:'none'}],{duration:220,easing:EASE})})}
  longPress(tin,'[data-msg]',(n,x,y)=>{const itn=n.closest('.it'),it=th.items.find(q=>q.id===itn.dataset.id);if(!it)return;n.classList.add('held');
    openMenu({left:x-20,top:y,width:40,height:0},[{icon:'copy',label:'Copy',run(){copyText(it.md||it.text||'')}},{icon:'select',label:'Select text',run(){openSelect(it.md||it.text||'')}},{icon:'fork',label:'Fork from here',run(){forkFrom(th,it)}},{icon:'share',label:'Share',run(){toast('Share opens the system sheet')}},'-',{icon:'undo',label:'Roll back to here',sub:'Restores files to this point',danger:true,run(){rollBack(th,it,view)}}],{onClose(){n.classList.remove('held')}})});
  function rollBack(th,it){const i=th.items.indexOf(it),cut=th.items.splice(i+1);cut.forEach(c=>{const n=E.get(c.id);n&&(n.style.display='none')});stopRun(th,true);drawReq();toast(`Rolled back ${cut.length} item${cut.length===1?'':'s'}`,[{label:'Undo',run(){th.items.push(...cut);cut.forEach(c=>{const n=E.get(c.id);n&&(n.style.display='')});drawReq()}}])}

  th.items.forEach(it=>tin.append(build(it)));
  views.set(th.id,view);
  const S=pushScreen(node,{onMount(){drawQueue();drawReq();drawStrip();sc.scrollTop=sc.scrollHeight;lastTop=sc.scrollTop;tbar.classList.toggle('line',sc.scrollTop>4);ready=true},onShow(){settleScroll()},onClose(){views.delete(th.id);composer.save()}});
  S.th=th;S.composer=composer;
  return S;
}
function forkFrom(th,it){const i=th.items.indexOf(it),c={...th,id:nid(),title:th.title+' (fork)',items:th.items.slice(0,i+1).map(x=>({...x,id:nid(),running:false,streaming:false})),state:'recent',t:now(),second:'Forked',req:null,queue:[],draft:'',pr:null,script:null,rest:null,unread:false};THREADS.push(c);openThread(c);toast('Forked into a new thread')}
function openViewer(info,src){const n=el(`<section class="screen viewer"><div class="scroll vsc"><div class="hs"><pre class="vpre">${src.split('\n').map((l,i)=>`<span class="vl"><u>${i+1}</u><span>${hl(l)||' '}</span></span>`).join('')}</pre></div></div><div class="vbar" data-dock><button class="chip" data-v="wrap">${icon('wrap',16)}Wrap</button><button class="chip" data-v="copy">${icon('copy',16)}Copy</button></div></section>`);const b=makeBar(`${esc(info||'Code')} <span class="ter" style="font-weight:400">${src.split('\n').length} lines</span>`);n.prepend(b);lineOnScroll($('.vsc',n),b);$('[data-v=copy]',n).onclick=()=>copyText(src);$('[data-v=wrap]',n).onclick=e=>{n.classList.toggle('wrapped');e.currentTarget.classList.toggle('on')};pushScreen(n)}
function openSelect(text){const n=el(`<section class="screen"><div class="scroll grow"><div class="seltext body-l">${esc(text)}</div></div></section>`);n.prepend(makeBar('Select text'));pushScreen(n)}

/* ---------- approvals and questions ---------- */
function guardButtons(c){const g=$$('.guardable',c);g.forEach(b=>b.classList.add('guard'));setTimeout(()=>g.forEach(b=>b.classList.remove('guard')),250)}
function requestCard(th,composer){
  const r=th.req,p=PROJ[th.p];
  if(r.kind==='questions')return questionCard(th,composer);
  const c=el(`<div class="req" role="alertdialog" aria-label="Approval">
    <div class="rqh"><div class="grow"><h3 class="title-m">${r.kind==='command'?'Run this command?':`Change ${r.files.length} files?`}</h3><p class="label-m sec">${esc(r.why||'')}</p></div><button class="ib" data-r="more" aria-label="More choices">${icon('more',22)}</button></div>
    ${r.kind==='command'?`<div class="rqc scroll"><pre><s>$ </s>${esc(r.cmd)}</pre></div><p class="label-s ter rqw">in ${esc(r.cwd)} on ${ENVS[p.env].name}</p>`
    :`<div class="rqf">${r.files.map((f,i)=>`<button class="rf tap" data-r="file"><span class="mono one grow">${esc(f[0])}</span>${pm(f[1],f[2])}${icon('right',16,'chev')}</button>`).join('')}</div>`}
    <div class="rqb"><button class="btn guardable" data-r="deny">Deny</button><button class="btn primary guardable" data-r="allow">Allow</button></div></div>`);
  c.addEventListener('click',e=>{const b=e.target.closest('[data-r]');if(!b)return;const a=b.dataset.r;
    if(a==='allow')answerRequest(th,{ok:true});
    if(a==='deny')answerRequest(th,{ok:false});
    if(a==='file')openChanges(th,r);
    if(a==='more')openMenu(rectOf(b),[r.kind==='command'?{icon:'check',label:'Always allow in this thread',sub:esc(r.cmd.split(' ').slice(0,2).join(' ')),run(){answerRequest(th,{ok:true})}}:{icon:'check',label:'Allow all edits',sub:'Sets access to Edits',run(){th.sel.access='edits';composer.refresh();answerRequest(th,{ok:true})}},{icon:'copy',label:r.kind==='command'?'Copy command':'Copy diff',run(){copyText(r.cmd||r.diff)}},{icon:'think',label:'Deny and say why',run(){composer.setAnswer(t=>answerRequest(th,{ok:false,tell:t}),'Deny and say why')}}],{align:'end',up:true})});
  guardButtons(c);return c;
}
function questionCard(th,composer){
  const r=th.req;r.a=r.a||[];r.i=r.i||0;const c=el('<div class="req qcard" role="alertdialog" aria-label="Question"></div>');
  function draw(){
    const q=r.qs[r.i],n=r.qs.length,cur=r.a[r.i];
    c.innerHTML=`<div class="rqh">${r.i>0?`<button class="ib qb" data-r="prev" aria-label="Previous question">${icon('back',20)}</button>`:''}<div class="grow"><h3 class="title-m">${esc(q.q)}</h3>${q.d?`<p class="label-m sec">${esc(q.d)}</p>`:q.multi?'<p class="label-m sec">Choose any</p>':''}</div>${n>1?`<span class="label-s ter qn" aria-label="Question ${r.i+1} of ${n}">${r.i+1} of ${n}</span>`:''}</div>
    <div class="qos scroll">${q.o.map((o,i)=>{const on=q.multi?(cur||[]).includes(o[0]):cur===o[0];return `<button class="qo tap guardable${on?' on':''}" data-o="${i}" role="${q.multi?'checkbox':'radio'}" aria-checked="${on}"><span class="grow"><span class="body-m">${esc(o[0])}</span>${o[1]?`<small class="label-m ter">${esc(o[1])}</small>`:''}</span><span class="qk${q.multi?' sq':''}">${on?icon('check',16,'',2.4):''}</span></button>`}).join('')}
    <button class="qo tap guardable" data-o="other"><span class="grow body-m">${cur&&typeof cur==='string'&&!q.o.some(o=>o[0]===cur)?esc(cur):'Other'}</span>${icon('pencil',18,'ter')}</button></div>
    ${q.multi||r.i===n-1&&n>1?`<div class="rqb"><button class="btn primary guardable block" data-r="next" ${q.multi?((cur||[]).length?'':'disabled'):cur?'':'disabled'}>${r.i<n-1?'Next':n>1?`Send ${n} answers`:'Send answer'}</button></div>`:''}`;
  }
  const done=()=>answerRequest(th,{list:r.qs.map((q,i)=>[].concat(r.a[i]||'Skipped').join(', '))});
  const next=()=>{if(r.i<r.qs.length-1){r.i++;draw();guardButtons(c);$$('.rqh,.qos',c).forEach(n=>{if(!reduced())n.animate([{opacity:0,transform:'translateX(16px)'},{opacity:1,transform:'none'}],{duration:150,easing:EASE})})}else done()};
  c.addEventListener('click',e=>{const b=e.target.closest('[data-r],[data-o]');if(!b)return;const q=r.qs[r.i];
    if(b.dataset.r==='prev'){r.i--;draw();guardButtons(c);return}if(b.dataset.r==='next')return next();
    if(b.dataset.o==='other'){composer.setAnswer(t=>{r.a[r.i]=q.multi?[...(r.a[r.i]||[]),t]:t;if(r.i===r.qs.length-1&&r.qs.length===1)done();else if(r.i===r.qs.length-1)draw();else next()},q.q);return}
    const v=q.o[+b.dataset.o][0];
    if(q.multi){const s=r.a[r.i]||[];r.a[r.i]=s.includes(v)?s.filter(x=>x!==v):[...s,v];draw();return}
    r.a[r.i]=v;
    if(r.qs.length===1)return done();
    draw();if(r.i<r.qs.length-1)setTimeout(next,160)});
  draw();guardButtons(c);return c;
}
