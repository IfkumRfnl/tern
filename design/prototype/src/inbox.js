/* ---------- inbox ---------- */
let scope='threads',openSec={snoozed:false,settled:false},settledShown=6,prBanner=true;
const inboxEl=el(`<section class="screen inbox" aria-label="Inbox">
  <header class="ihead">
    <button class="envpill tap" data-a="envs" aria-label="Environments"><span class="mark">${tern(22,false,1.7)}</span><span class="title-m htitle">Tern Code</span><span class="envdots"></span></button>
    <span class="grow"></span>
    <button class="usechip tap" data-a="usage" aria-label="Usage, 5 hour limit 62 percent used"><span class="ter">5h</span><b>62%</b><span class="ubar"><i style="transform:scaleX(.62)"></i></span></button>
    <button class="ib" data-a="settings" aria-label="Settings">${icon('gear',22)}</button>
  </header>
  <div class="sync" aria-hidden="true"><i></i></div>
  <div class="ibody"><div class="scroll ilist"></div>
    <div class="spanel" hidden><div class="scroll sres"></div><div class="hs sfilters"></div></div>
  </div>
  <div class="cmdband" data-dock><div class="cmd">
    <button class="scopeb" data-a="scope" aria-label="Scope: Threads"><span class="sic"></span><span class="sdots"></span></button>
    <label class="sfield">${icon('search',20)}<input id="q" type="text" enterkeyhint="go" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="Search or jump" aria-label="Search or jump"></label>
    <button class="newb tap" data-a="new" aria-label="New thread">${icon('compose',22)}</button>
    <button class="closeb ib" data-a="closesearch" aria-label="Close search" hidden>${icon('x',20)}</button>
  </div></div></section>`);
const list=$('.ilist',inboxEl),cmd=$('.cmd',inboxEl),qInput=$('#q',inboxEl);

function drawHeader(){
  $('.htitle',inboxEl).textContent=scope==='threads'?'Tern Code':SCOPES[scope].l;
  $('.mark',inboxEl).hidden=scope!=='threads';
  const E=Object.values(ENVS);$('.envdots',inboxEl).innerHTML=E.map(e=>`<i class="envdot${e.on?'':' off'}" style="--e:var(--env-${e.id})"></i>`).join('');
  $('.envpill',inboxEl).setAttribute('aria-label',`Environments, ${E.filter(e=>e.on).length} of ${E.length} connected`);
  const ss=settings.scopes;$('.sic',inboxEl).innerHTML=icon(SCOPES[scope].icon,22);
  $('.sdots',inboxEl).innerHTML=ss.length>1?ss.map(s=>`<i class="${s===scope?'on':''}"></i>`).join(''):'';
  $('.scopeb',inboxEl).setAttribute('aria-label','Scope: '+SCOPES[scope].l);
}
const provMark=th=>icon(PROV[model(th.sel.m).p].icon,14,'ter');
const prChip=pr=>pr?`<span class="prchip ${pr.s}">${icon(pr.s==='merged'?'merged':'pr',14)}${pr.n}</span>`:'';
const fits=c=>c.length*7.82<=Math.min(device.clientWidth,600)-112;
function secondLine(th){
  if(th.state==='needs'){const r=th.req;if(!r)return esc(th.second||'');
    if(r.kind==='command')return `<span class="mono cmdl"><s>$</s> ${esc(r.cmd)}</span>`;
    if(r.kind==='files'){const a=r.files.reduce((x,f)=>x+f[1],0),d=r.files.reduce((x,f)=>x+f[2],0);return `Wants to edit ${r.files.length} files ${pm(a,d)}`}
    return `Asks: ${esc(r.qs[0].q)}`}
  if(th.state==='working'){const st=curStep(th);return st?stepLine(st):'Starting'}
  return esc(th.second||'Done');
}
function curStep(th){const w=[...th.items].reverse().find(i=>i.type==='work');const last=th.items[th.items.length-1];
  if(last&&last.type==='prose'&&last.streaming)return{k:'say'};return w&&w.steps.length?w.steps[w.steps.length-1]:null}
function stepLine(s){if(s.k==='say')return 'Writing the reply';if(s.k==='run')return `<span class="mono"><s>$</s> ${esc(s.l)}</span>`;const b=s.l.split('/').pop();return {read:'Reading ',edit:'Editing ',search:'Searching ',think:'',web:'Opening '}[s.k]+esc(s.k==='read'||s.k==='edit'?b:s.l)}
function rowHtml(th){
  const p=PROJ[th.p],wk=th.state==='working',nd=th.state==='needs';
  let acts='';
  if(nd&&th.req&&th.req.kind!=='questions'){const whole=th.req.kind==='command'&&fits(th.req.cmd);
    acts=th.answered?`<div class="racts"><span class="label-m ter row-h">${icon(th.answered==='Allowed'?'check':'x',16)}&nbsp;${th.answered}</span></div>`:
    `<div class="racts"><button class="btn sm" data-a="deny">Deny</button><button class="btn sm ${whole?'primary':''} guardable" data-a="${whole?'allow':'review'}">${whole?'Allow':'Review'}</button></div>`}
  return `<div class="rw" data-k="${th.id}" data-id="${th.id}"><div class="sw l">${icon('check',22)}<b>Settle</b></div><div class="sw r"><b>Snooze</b>${icon('clock',22)}</div>
  <div class="rowc tap${th.unread?' unread':''}" role="button" tabindex="0" aria-label="${esc(th.title)}">
    <div class="rowm">${avatar(p,ENVS[p.env].on?p.env:'')}
    <span class="rt body-m one">${th.pinned?icon('pin',14,'ter'):''}${esc(th.title)}</span>
    <span class="rx label-s">${wk?`<span data-el="${th.since}">${elapsed(now()-th.since)}</span><span class="fly">${tern(16,true,1.6)}</span>`:`<span data-ago="${th.t}">${ago(th.t)}</span>${th.unread?'<i class="ud"></i>':''}`}</span>
    <span class="rs label-m one${th.bad?' bad':''}" data-second="${th.id}">${secondLine(th)}</span>
    <span class="rm">${prChip(th.pr)}${provMark(th)}</span></div>${acts}</div></div>`;
}
function emptyState(){return `<div class="empty">${tern(44,false,1.2)}<p class="title-m">All settled</p><p class="label-m ter">New work shows up here.</p></div>`}
function threadsHtml(){
  const vis=THREADS.filter(t=>ENVS[PROJ[t.p].env].show),by=s=>vis.filter(t=>t.state===s);
  const n=by('needs'),w=by('working'),r=by('recent').sort((a,b)=>(b.pinned?1:0)-(a.pinned?1:0)||b.t-a.t),z=by('snoozed'),s=by('settled');
  const sh=(k,l,c,live)=>`<h2 class="ish label-s" data-k="h-${k}">${l}<span>${c}</span></h2>`;
  const fold=(k,l,c)=>c?`<button class="fold tap label-l" data-k="h-${k}" data-a="fold" data-sec="${k}" aria-expanded="${openSec[k]}">${l}<span class="ter">${c}</span><span class="grow"></span>${icon('down',18,'chev')}</button>`:'';
  let h='';
  if(n.length)h+=sh('needs','Needs you',n.length)+`<div class="ncard" data-k="ncard">${n.map(rowHtml).join('')}</div>`;
  if(w.length)h+=sh('working','Working',w.length)+w.map(rowHtml).join('');
  if(r.length)h+=sh('recent','Recent','')+r.map(rowHtml).join('');
  if(!n.length&&!w.length&&!r.length)h+=emptyState();
  h+=`<div class="folds" data-k="folds">`+fold('snoozed','Snoozed',z.length)+(openSec.snoozed?z.map(rowHtml).join(''):'')+fold('settled','Settled',settledTotal)+(openSec.settled?s.slice(0,settledShown).map(rowHtml).join('')+`<button class="loadm tap label-l" data-a="loadm" data-k="loadm">Load older</button>`:'')+`</div>`;
  return h;
}
const ckIcon={pass:`<span class="ck ok">${icon('check',14)}Passed</span>`,fail:`<span class="ck bad">${icon('x',14)}2 failed</span>`,run:`<span class="ck run"><i></i>Running</span>`,none:`<span class="ck">No checks</span>`};
function prRow(p){return `<div class="prw tap" role="button" tabindex="0" data-a="pr" data-n="${p.n}" data-k="pr${p.n}">
  <span class="prs ${p.s}">${icon(p.s==='merged'?'merged':'pr',20)}</span>
  <span class="rt body-m one">${esc(p.title)}</span><span class="rx label-s">${pm(p.add,p.del)}</span>
  <span class="rs label-m one">${p.repo} <span class="ter">#${p.n}</span>${p.s==='draft'?' · Draft':''}</span><span class="rm label-s">${p.s==='merged'?`<span class="ck">Merged</span>`:ckIcon[p.ck]}</span></div>`}
function prsHtml(){const g=k=>PRS.filter(p=>p.who===k);
  return (prBanner?`<div class="banner label-m" data-k="banner">${icon('warn',18)}<span class="grow">3 repositories could not be read</span><button class="bbtn" data-a="prwhy">Why</button><button class="ib" data-a="prx" aria-label="Dismiss">${icon('x',18)}</button></div>`:'')+
  `<h2 class="ish label-s" data-k="h1">Review requested<span>2</span></h2>${g('review').map(prRow).join('')}<h2 class="ish label-s" data-k="h2">Yours<span>${g('mine').length}</span></h2>${g('mine').map(prRow).join('')}<h2 class="ish label-s" data-k="h3">Merged this week</h2>${g('done').map(prRow).join('')}`}
const issuesHtml=()=>`<h2 class="ish label-s">Open<span>${ISSUES.length}</span></h2>`+ISSUES.map(i=>`<div class="prw tap" role="button" tabindex="0" data-a="stub"><span class="prs open">${icon('issue',20)}</span><span class="rt body-m one">${esc(i.title)}</span><span class="rx label-s" data-ago="${i.t}">${ago(i.t)}</span><span class="rs label-m one">${i.repo} <span class="ter">#${i.n}</span></span><span class="rm label-s ter">${i.lab}</span></div>`).join('');
const flowsHtml=()=>`<h2 class="ish label-s">All<span>${FLOWS.length}</span></h2>`+FLOWS.map(i=>`<div class="prw tap" role="button" tabindex="0" data-a="stub"><span class="prs ${i.st}">${icon('flow',20)}</span><span class="rt body-m one">${esc(i.title)}</span><span class="rx label-s"></span><span class="rs label-m one${i.st==='warn'?' wrn':''}">${esc(i.sub)}</span><span class="rm label-s ter">${PROJ[i.p].name}</span></div>`).join('');

let fingerDown=false,pendingRender=false;
function renderInbox(o={}){
  if(fingerDown&&!o.force){pendingRender=true;return}
  pendingRender=false;
  const html={threads:threadsHtml,prs:prsHtml,issues:issuesHtml,flows:flowsHtml}[scope]();
  const top=list.scrollTop,nodes=()=>$$('[data-k]',list).filter(n=>n.dataset.k!=='ncard'&&n.dataset.k!=='folds');
  const mutate=()=>{list.innerHTML=html;list.scrollTop=top};
  if(o.flip)flip(nodes,mutate);else mutate();
  drawHeader();
}
// a working row changes its second line in place, nothing else moves
function touchRow(th){$$(`[data-second="${th.id}"]`,list).forEach(n=>{const h=secondLine(th);if(n._h!==h){n._h=h;n.innerHTML=h;fadeIn(n,150)}})}
function threadMoved(th){if(scope==='threads')renderInbox({flip:topScreen().node===inboxEl})}
function setScope(s){if(s===scope)return;const a=settings.scopes,dir=a.indexOf(s)>a.indexOf(scope)?1:-1;scope=s;list.scrollTop=0;renderInbox({force:true});if(!reduced())list.animate([{opacity:0,transform:`translateX(${dir*20}px)`},{opacity:1,transform:'none'}],{duration:150,easing:EASE})}
function syncLine(ms=1800,done){const s=$('.sync',inboxEl);s.classList.add('on');setTimeout(()=>{s.classList.remove('on');done&&done()},ms)}

/* actions */
function allowReq(th,label){
  th.answered=label;renderInbox({force:true});
  setTimeout(()=>{th.answered=null;answerRequest(th,label==='Allowed'?{ok:true}:{ok:false})},650);
}
function settle(th){const was=th.state;stopRun(th,true);th.state='settled';settledTotal++;const t=th.t;renderInbox({flip:1,force:true});toast('Settled',[{label:'Undo',run(){th.state=was==='needs'||was==='working'?was:'recent';th.t=t;settledTotal--;if(was==='working')resumeRun(th);renderInbox({flip:1})}}])}
function snooze(th,when='Until tomorrow, 9:00 AM',quiet){const was=th.state,sec=th.second;th.state='snoozed';th.second=when;renderInbox({flip:1,force:true});
  toast(when.replace('Until','Snoozed until'),[{label:'Change',run(b){snoozeMenu(th,rectOf(b))}},{label:'Undo',run(){th.state=was;th.second=sec;renderInbox({flip:1})}}])}
function snoozeMenu(th,r){openMenu(r,[['In 2 hours','Until 2 hours from now'],['This evening','Until tonight, 7:00 PM'],['Tomorrow morning','Until tomorrow, 9:00 AM'],['Monday','Until Monday, 9:00 AM']].map(x=>({icon:'clock',label:x[0],run(){th.second=x[1];th.state='snoozed';renderInbox({flip:1});toast(x[0])}})),{up:true})}
function rowMenu(th,x,y){openMenu({left:x-20,top:y,width:40,height:0},[
  {icon:'pin',label:th.pinned?'Unpin':'Pin',run(){th.pinned=!th.pinned;renderInbox({flip:1})}},
  {icon:'dot',label:th.unread?'Mark read':'Mark unread',run(){th.unread=!th.unread;renderInbox()}},
  {icon:'clock',label:'Snooze',run(){snooze(th)}},
  th.state==='settled'?{icon:'undo',label:'Move to recent',run(){th.state='recent';settledTotal--;renderInbox({flip:1})}}:{icon:'check',label:'Settle',run(){settle(th)}},
  {icon:'link',label:'Copy link',run(){copyText('tern://thread/'+th.id)}},'-',
  {icon:'archive',label:'Archive',run(){const s=th.state;th.state='archived';renderInbox({flip:1});toast('Archived',[{label:'Undo',run(){th.state=s;renderInbox({flip:1})}}])}},
  {icon:'trash',label:'Delete',danger:true,run(){const s=th.state;th.state='deleted';renderInbox({flip:1});toast('Deleted',[{label:'Undo',run(){th.state=s;renderInbox({flip:1})}}])}}
 ],{head:esc(th.title).slice(0,34)})}
function scopeMenu(){openMenu(rectOf($('.scopeb',inboxEl)),settings.scopes.map(s=>({icon:SCOPES[s].icon,label:SCOPES[s].l,sel:s===scope,run(){setScope(s)}})),{up:true})}

inboxEl.addEventListener('click',e=>{
  const b=e.target.closest('[data-a]'),a=b&&b.dataset.a,rw=e.target.closest('.rw'),th=rw&&thread(rw.dataset.id);
  if(a==='allow'||a==='deny'){allowReq(th,a==='allow'?'Allowed':'Denied');return}
  if(a==='review'){openThread(th);return}
  if(a==='envs')return openEnvs();if(a==='usage')return openUsage();if(a==='settings')return openSettings();
  if(a==='new')return openNewThread();
  if(a==='scope'){const s=settings.scopes;setScope(s[(s.indexOf(scope)+1)%s.length]);return}
  if(a==='fold'){const k=b.dataset.sec;openSec[k]=!openSec[k];renderInbox({flip:1,force:true});if(openSec[k]){const n=$(`[data-sec="${k}"]`,list);list.scrollTo({top:list.scrollTop+n.getBoundingClientRect().top-list.getBoundingClientRect().top-8,behavior:reduced()?'auto':'smooth'})}return}
  if(a==='loadm'){settledShown+=20;if(settledShown>THREADS.filter(t=>t.state==='settled').length)toast('40 older threads stay on the server in this prototype');renderInbox();return}
  if(a==='prx'){prBanner=false;renderInbox({flip:1});return}
  if(a==='prwhy'){openMenu(rectOf(b),[{icon:'key',label:'kiln-cli',sub:'Attic server is offline'},{icon:'key',label:'harbor-infra',sub:'Needs access to private repositories'},{icon:'key',label:'lumen-native',sub:'Needs access to private repositories'}],{align:'end',width:300});return}
  if(a==='pr')return openPR(PRS.find(p=>p.n===+b.dataset.n));
  if(a==='stub')return toast('Detail screens come with the app');
  if(a==='closesearch')return goBack();
  if(rw)openThread(th);
});
inboxEl.addEventListener('keydown',e=>{if(e.key==='Enter'&&e.target.matches('[role=button]'))e.target.click()});
longPress(list,'.rowc',(n,x,y)=>{fingerDown=false;swipe=null;rowMenu(thread(n.closest('.rw').dataset.id),x,y)});
longPress(cmd,'.scopeb',scopeMenu);

/* swipe: right settles, left snoozes; starts outside the system back edges */
let swipe=null;
list.addEventListener('pointerdown',e=>{fingerDown=true;if(e.button||e.target.closest('button'))return;const rw=e.target.closest('.rw');if(!rw)return;const dr=device.getBoundingClientRect();if(e.clientX-dr.left<24||dr.right-e.clientX<24)return;swipe={rw,c:$('.rowc',rw),x:e.clientX,y:e.clientY,on:false,id:e.pointerId,dx:0,lx:e.clientX,lt:e.timeStamp,v:0}});
list.addEventListener('pointermove',e=>{const s=swipe;if(!s)return;const dx=e.clientX-s.x,dy=e.clientY-s.y;
  if(!s.on){if(Math.abs(dy)>10&&Math.abs(dy)>Math.abs(dx)){swipe=null;return}if(Math.abs(dx)<10)return;s.on=true;s.x=e.clientX;s.c.setPointerCapture(s.id);s.rw.classList.add('swiping');return}
  s.v=(e.clientX-s.lx)/Math.max(1,e.timeStamp-s.lt)*1000;s.lx=e.clientX;s.lt=e.timeStamp;s.dx=dx;
  s.c.style.transform=`translateX(${dx}px)`;s.rw.classList.toggle('right',dx>0);s.rw.classList.toggle('left',dx<0);
  const arm=Math.abs(dx)>88;if(arm!==s.arm){s.arm=arm;s.rw.classList.toggle('armed',arm);if(arm)buzz()}});
const swEnd=e=>{fingerDown=false;const s=swipe;swipe=null;if(!s||!s.on){if(pendingRender)setTimeout(()=>renderInbox({flip:1}),0);return}
  swallowClick();const th=thread(s.rw.dataset.id),go=e.type==='pointerup'&&(s.arm||Math.abs(s.v)>900&&Math.sign(s.v)===Math.sign(s.dx)&&Math.abs(s.dx)>40);
  if(go){const dir=Math.sign(s.dx);anim(s.c,{transform:`translateX(${dir*110}%)`},150).then(()=>dir>0?settle(th):snooze(th))}
  else{spring(s.dx,0,s.v,v=>s.c.style.transform=`translateX(${v}px)`,()=>{s.rw.className='rw';s.c.style.transform='';if(pendingRender)renderInbox({flip:1})})}};
addEventListener('pointerup',swEnd);addEventListener('pointercancel',swEnd);
list.addEventListener('scroll',()=>$('.ihead',inboxEl).classList.toggle('line',list.scrollTop>2),{passive:true});

/* horizontal swipe on the bar opens all scopes */
(function(){let s=null;cmd.addEventListener('pointerdown',e=>{if(cmd.classList.contains('open'))return;s={x:e.clientX,y:e.clientY}});cmd.addEventListener('pointermove',e=>{if(s&&Math.abs(e.clientX-s.x)>40&&Math.abs(e.clientY-s.y)<24){s=null;swallowT=performance.now()+300;qInput.blur();scopeMenu()}});['pointerup','pointercancel'].forEach(t=>cmd.addEventListener(t,()=>s=null))})();

/* ---------- search ---------- */
let searchL=null,sFilter=null,serverT=0;
const sres=$('.sres',inboxEl),spanel=$('.spanel',inboxEl);
const COMMANDS=[['Usage','chart',()=>openUsage(),'limits cost tokens'],['Settings','gear',()=>openSettings(),'preferences'],['Environments','monitor',()=>openEnvs(),'machines connect'],['Appearance','sun',()=>openSettings('look'),'theme dark light text size'],['New thread','compose',()=>openNewThread(),'start create'],['Archive','archive',()=>toast('Archive comes with the app'),''],['Scheduled tasks','cal',()=>toast('Scheduled tasks come with the app'),'cron'],['Pull requests','pr',()=>setScope('prs'),'review'],['Hidden models','eyeoff',()=>openSettings(),'model']];
const fold=s=>s.toLowerCase();
function score(text,q){const t=fold(text);if(!q)return 1;const i=t.indexOf(q);if(i===0)return 100;if(i>0)return (/\W/.test(t[i-1])?80:50)-i*.1;const ws=q.split(/s+/);return ws.length>1&&ws.every(w=>t.includes(w))?40:t.split(/W+/).map(w=>w[0]).join('').startsWith(q)&&q.length>1?30:0}
const mark=(t,q)=>{const i=q?fold(t).indexOf(q):-1;return i<0?esc(t):esc(t.slice(0,i))+'<mark>'+esc(t.slice(i,i+q.length))+'</mark>'+esc(t.slice(i+q.length))};
function searchResults(q,server){
  const R=[];
  THREADS.forEach(t=>{if(t.state==='deleted'||t.state==='archived')return;if(sFilter&&!(sFilter.p===t.p||sFilter.env===PROJ[t.p].env))return;const s=score(t.title,q);if(s)R.push({s:s+(t.state==='needs'?3:t.state==='working'?2:t.state==='recent'?1:0)+(q?0:t.state==='settled'?-5:0),k:'t',t})});
  if(!sFilter){COMMANDS.forEach(c=>{const s=q?Math.max(score(c[0],q),c[3].split(' ').some(w=>q.length>1&&w.startsWith(q))?60:0):0;if(s)R.push({s:s+2,k:'c',c})});
    Object.values(PROJ).forEach(p=>{const s=q?score(p.name,q):0;if(s>10)R.push({s:s-1,k:'p',p})})}
  R.sort((a,b)=>b.s-a.s);const out=R.slice(0,q?12:9);
  if(server&&q.length>2){const hit=THREADS.find(t=>!out.some(r=>r.t===t)&&t.items.some(i=>fold(i.text||i.md||'').includes(q)));if(hit)out.push({k:'m',t:hit})}
  return out;
}
function drawSearch(server){
  const q=fold(qInput.value.trim()),R=searchResults(q,server);
  $('.sfilters',inboxEl).innerHTML=[...Object.values(ENVS).filter(e=>e.on).map(e=>({t:e.name,k:'env',v:e.id,h:`<i class="envdot" style="--e:var(--env-${e.id})"></i>`})),...Object.values(PROJ).slice(0,5).map(p=>({t:p.name,k:'p',v:p.id,h:avatar(p,'','s')}))].map(f=>`<button class="chip${sFilter&&sFilter[f.k]===f.v?' on':''}" data-f="${f.k}:${f.v}">${f.h}${f.t}</button>`).join('');
  sres.innerHTML=R.length?R.map((r,i)=>{
    if(r.k==='c')return `<button class="sr-row tap${i===0&&q?' best':''}" data-i="${i}"><span class="sic2">${icon(r.c[1],20)}</span><span class="body-m one grow">${mark(r.c[0],q)}</span><span class="label-s ter">Command</span></button>`;
    if(r.k==='p')return `<button class="sr-row tap${i===0?' best':''}" data-i="${i}">${avatar(r.p,r.p.env)}<span class="body-m one grow">${mark(r.p.name,q)}</span><span class="label-s ter">Project</span></button>`;
    const p=PROJ[r.t.p];return `<button class="sr-row tap${i===0&&q?' best':''}" data-i="${i}">${avatar(p,ENVS[p.env].on?p.env:'')}<span class="grow"><span class="body-m one" style="display:block">${mark(r.t.title,q)}</span><span class="label-m ter one" style="display:block">${r.k==='m'?'Found in messages':p.name+' · '+({needs:'Needs you',working:'Working',recent:'Recent',snoozed:'Snoozed',settled:'Settled'}[r.t.state]||'')}</span></span><span class="label-s ter" ${r.t.state==='working'?`data-el="${r.t.since}"`:''}>${r.t.state==='working'?elapsed(now()-r.t.since):ago(r.t.t)}</span></button>`}).join(''):`<div class="nores label-l ter">Nothing matches “${esc(qInput.value)}”</div>`;
  sres._R=R;
}
function pick(r){const run=r.k==='c'?r.c[2]:r.k==='p'?()=>openNewThread(r.p.id):()=>openThread(r.t);dismiss(searchL,run)}
sres.addEventListener('click',e=>{const b=e.target.closest('[data-i]');if(b)pick(sres._R[+b.dataset.i])});
$('.sfilters',inboxEl).addEventListener('pointerdown',e=>{if(e.target.closest('[data-f]'))e.preventDefault()});
$('.sfilters',inboxEl).addEventListener('click',e=>{const b=e.target.closest('[data-f]');if(!b)return;const[k,v]=b.dataset.f.split(':');sFilter=sFilter&&sFilter[k]===v?null:{[k]:v};drawSearch();qInput.focus()});
function openSearch(){if(searchL)return;cmd.classList.add('open');spanel.hidden=false;$('.newb',cmd).hidden=true;$('.scopeb',cmd).hidden=true;$('.closeb',cmd).hidden=false;sFilter=null;drawSearch();fadeIn(spanel,150,12);
  searchL={close(){searchL=null;cmd.classList.remove('open');spanel.hidden=true;$('.newb',cmd).hidden=false;$('.scopeb',cmd).hidden=false;$('.closeb',cmd).hidden=true;qInput.value='';qInput.blur();fadeIn(list,150)}};pushLayer(searchL)}
qInput.addEventListener('focus',openSearch);
qInput.addEventListener('input',()=>{drawSearch();clearTimeout(serverT);serverT=setTimeout(()=>searchL&&drawSearch(true),350)});
qInput.addEventListener('keydown',e=>{if(e.key==='Enter'&&sres._R&&sres._R[0]&&qInput.value.trim()){e.preventDefault();pick(sres._R[0])}if(e.key==='Escape')goBack()});
$('.closeb',cmd).addEventListener('pointerdown',e=>e.preventDefault());
function onInboxShow(){renderInbox()}
window.onInboxShow=onInboxShow;
