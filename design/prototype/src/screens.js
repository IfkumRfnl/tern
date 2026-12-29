/* ---------- workspace sheet and changes ---------- */
function openWorkspace(th){
  const p=PROJ[th.p],[a,d]=th.diff,has=a+d>0,nf=has?Math.max(1,new Set(th.items.flatMap(i=>i.steps||[]).filter(s=>s.k==='edit').map(s=>s.l)).size):0;
  openSheet(api=>{
    const L=(ic,l,r,k)=>`<button class="li tap" data-w="${k}">${icon(ic,20)}<span class="body-m grow one">${l}</span><span class="label-m ter row-h wr">${r}</span></button>`;
    const n=el(`<div class="scroll wsheet"><div class="sh"><div class="grow"><h2 class="title-m one">${p.name}</h2><p class="label-m sec one mono wb">${icon('branch',14)}${th.branch||'main'}</p></div></div>
    <button class="wcard tap" data-w="changes"><span class="row-h"><span class="body-m grow" style="font-weight:500">Changes</span>${has?pm(a,d):''}</span><span class="label-m sec">${has?`${nf} file${nf===1?'':'s'}, not committed`:'No changes yet'}</span>${has?`<span class="dbar"><i style="flex:${a}"></i><i class="x" style="flex:${Math.max(d,1)}"></i></span>`:''}</button>
    ${L('folder','Files','','x')}${L('term','Terminal',th.bg?`<i class="live"></i><span class="mono">${th.bg}</span>`:'','x')}${L('globe','Browser',th.bg?'localhost:5173':'','x')}${L('phone','Devices','','x')}${L('branch','Git',has?'2 ahead':'Up to date','x')}${L('pr','Pull request',th.pr?`<span class="prchip ${th.pr.s}">#${th.pr.n} ${th.pr.s}</span>`:'None','pr')}${L('agents','Agents','','x')}${L('layers','Background work',th.bg?'1':'','x')}<div style="height:calc(8px + var(--sab))"></div></div>`);
    n.addEventListener('click',e=>{const b=e.target.closest('[data-w]');if(!b)return;if(b.dataset.w==='changes'&&has)api.close(()=>openChanges(th));else if(b.dataset.w==='pr'&&th.pr&&PRS.some(x=>x.n===th.pr.n))api.close(()=>openPR(PRS.find(x=>x.n===th.pr.n)));else if(b.dataset.w!=='changes')toast('This tool comes in wave 2')});
    return n},{label:'Workspace'});
}
function openChanges(th,req){
  const D=req?[req.diff,'```diff path=src/billing/dispatch.ts\n@@ -58,6 +58,8 @@ export async function dispatch(evt)\n   const subs = await registry.matching(evt.topic);\n-  await Promise.all(subs.map((s) => deliver(s, evt)));\n+  const unique = dedupe(subs, (s) => s.id);\n+  await Promise.all(unique.map((s) => deliver(s, evt)));\n }\n```','```diff path=docs/webhooks.md\n@@ -20,3 +20,5 @@\n ## Topics\n+\n+Old names keep working until March.\n```']:[DIFF_QUEUE,'```diff path=sync/src/main/kotlin/QueueStore.kt\n@@ -18,5 +18,6 @@ interface QueueStore\n-    suspend fun all(): List<PendingOp>\n+    suspend fun lanes(): List<LaneId>\n+    suspend fun head(lane: LaneId): PendingOp?\n     suspend fun remove(id: OpId)\n```'];
  const n=el(`<section class="screen changes"><div class="scroll grow csc"><div class="md">${D.map(s=>mdBlocks(s).map(blockHtml).join('')).join('')}</div></div></section>`);
  const bar=makeBar('Changes',`<span style="padding-right:12px">${pm(...D.map(s=>diffCount(s.replace(/```.*/g,''))).reduce((x,y)=>[x[0]+y[0],x[1]+y[1]]))}</span>`);n.prepend(bar);lineOnScroll($('.csc',n),bar);
  n.addEventListener('click',e=>{const b=e.target.closest('[data-act=codecopy]');if(b)copyText('diff')});
  if(req){const f=el(`<div class="cfoot" data-dock><button class="btn guardable">Deny</button><button class="btn primary guardable">Allow</button></div>`);const[x,y]=$$('button',f);x.onclick=()=>{pop();answerRequest(th,{ok:false})};y.onclick=()=>{pop();answerRequest(th,{ok:true})};n.append(f);guardButtons(f)}
  pushScreen(n);
}

/* ---------- environments ---------- */
function openEnvs(){
  openSheet(api=>{
    const n=el(`<div class="scroll"><div class="sh"><h2 class="title-m grow">Environments</h2></div><div class="envs"></div><button class="li tap addenv" data-e="add">${icon('plus',20)}<span class="body-m">Add an environment</span></button><div style="height:calc(12px + var(--sab))"></div></div>`);
    function draw(){$('.envs',n).innerHTML=Object.values(ENVS).map(e=>`<div class="envr" data-env="${e.id}"><span class="eic" style="--e:var(--env-${e.id})">${icon(e.icon,20)}</span><span class="grow"><span class="body-m one" style="display:block">${e.name}</span><span class="label-m ${e.on?'sec':'ter'} one est" style="display:block">${e.busy?'Connecting':e.on?`${e.route} · <span data-ms>${e.ms} ms</span>`:'Offline, seen '+e.seen}</span></span></div>`).join('');
      $$('.envr',n).forEach(r=>{const e=ENVS[r.dataset.env];if(e.on)r.append(toggle(e.show,v=>{e.show=v;renderInbox()},`Show ${e.name} in the inbox`));else{const b=el(`<button class="btn sm" ${e.busy?'disabled':''}>${e.busy?'…':'Reconnect'}</button>`);b.onclick=()=>{e.busy=true;draw();setTimeout(()=>{e.busy=false;e.on=true;e.route='Tunnel';e.ms=118;draw();renderInbox();syncLine(1400)},1500)};r.append(b)}})}
    draw();const t=setInterval(()=>{if(!n.isConnected)return clearInterval(t);$$('[data-ms]',n).forEach(s=>{const e=ENVS[s.closest('.envr').dataset.env];s.textContent=Math.max(2,e.ms+Math.round((Math.random()-.5)*e.ms*.3))+' ms'})},1600);
    $('[data-e=add]',n).onclick=()=>toast('Pairing comes with the app');
    return n},{label:'Environments'});
}

/* ---------- usage ---------- */
const LIM=[{p:'claude',plan:'Max',w:[['5 hours',62,48,'Resets 4:10 PM'],['Week, all models',41,57,'Resets Thursday'],['Week, Opus',78,57,'Resets Thursday']]},{p:'codex',plan:'Pro',w:[['5 hours',18,48,'Resets 5:30 PM'],['Week',33,71,'Resets Tuesday']]},{p:'gemini',plan:'Advanced',w:[['Day',9,58,'Resets midnight']]}];
const DAYS=30,SER=(()=>{let s=7;const r=()=>(s=(s*16807)%2147483647)/2147483647;return Array.from({length:90},(_,i)=>{const wk=(i%7===2||i%7===3)?.25:1;return[wk*(5+r()*9),wk*(2+r()*5),wk*(.4+r()*2)]})})();
function openUsage(){
  let tab='limits',range=30;
  const n=el(`<section class="screen usage"><div class="scroll grow usc"></div><div class="cfoot col" data-dock></div></section>`),bar=makeBar('Usage'),sc=$('.usc',n),foot=$('.cfoot',n);n.prepend(bar);lineOnScroll(sc,bar);
  const sync=el('<div class="sync on"><i></i></div>');bar.after(sync);setTimeout(()=>sync.classList.remove('on'),1400);
  const PN=['claude','codex','gemini'],money=v=>'$'+v.toFixed(2),toks=v=>v>=1000?(v/1000).toFixed(1)+'B':Math.round(v)+'M';
  function limits(){sc.innerHTML=LIM.map(l=>`<h2 class="gh label-s">${PROV[l.p].name} ${l.plan}</h2><div class="card lim">${l.w.map(w=>{const hot=w[1]>w[2]+8;return `<div class="lw"><div class="row-h"><span class="body-m grow">${w[0]}</span><span class="title-m ${hot?'wrn':''}">${w[1]}%</span></div><div class="meter ${hot?'hot':''}" role="img" aria-label="${w[1]} percent used, ${w[2]} percent of the window has passed"><i style="transform:scaleX(${w[1]/100})"></i><u style="left:${w[2]}%"></u></div><div class="row-h label-m"><span class="${hot?'wrn':'ter'} grow">${hot?`${w[1]-w[2]}% ahead of pace`:'On pace'}</span><span class="ter">${w[3]}</span></div></div>`}).join('')}</div>`).join('')+`<p class="label-m ter legend2"><u></u>marks how much of the window has passed</p>`}
  function chart(){
    const tok=tab==='tokens',S=SER.slice(90-range).map(d=>d.map(v=>tok?v*6.4:v)),grp=range===90?7:1,B=[];for(let i=0;i<S.length;i+=grp){const c=S.slice(i,i+grp);B.push(c[0].map((_,k)=>c.reduce((x,y)=>x+y[k],0)))}
    const tot=[0,1,2].map(k=>B.reduce((x,y)=>x+y[k],0)),sum=tot[0]+tot[1]+tot[2],max=Math.max(...B.map(b=>b[0]+b[1]+b[2])),f=tok?toks:money;
    const nice=(m=>{const p=10**Math.floor(Math.log10(m));return [1,1.5,2,2.5,3,4,5,6,8,10].map(x=>x*p).find(x=>x>=m)})(max),W=361,H=168,L=0,top=14,bw=(W-L-40)/B.length,y=v=>H-(v/nice)*(H-top);
    const end=new Date(2026,10,30),lab=i=>{const d=new Date(end);d.setDate(d.getDate()-(B.length-1-i)*grp);return d.toLocaleDateString('en-US',{month:'short',day:'numeric'})};
    let g='';[0,.5,1].forEach(t=>{g+=`<line x1="0" x2="${W-40}" y1="${y(nice*t)}" y2="${y(nice*t)}" stroke="var(--stroke-subtle)"/><text x="${W}" y="${y(nice*t)+4}" text-anchor="end">${tok?toks(nice*t):'$'+(nice*t)}</text>`});
    const w=Math.max(3,Math.min(18,bw*.66));
    B.forEach((b,i)=>{let acc=0;const x=i*bw+(bw-w)/2;b.forEach((v,k)=>{const y1=y(acc+v),h=y(acc)-y1-(k<2?1.5:0);acc+=v;if(h>.4)g+=`<rect x="${x.toFixed(1)}" y="${y1.toFixed(1)}" width="${w.toFixed(1)}" height="${h.toFixed(1)}" rx="${Math.min(1.5,w/4)}" fill="var(--chart-${k+1})"/>`});
      g+=`<rect class="hit" data-b="${i}" x="${(i*bw).toFixed(1)}" y="0" width="${bw.toFixed(1)}" height="${H}" fill="transparent"/>`});
    [0,Math.floor((B.length-1)/2),B.length-1].forEach((i,j)=>{g+=`<text x="${(j===0?0:j===2?W-40:i*bw+bw/2).toFixed(1)}" y="${H+18}" text-anchor="${['start','middle','end'][j]}">${lab(i)}</text>`});
    sc.innerHTML=`<div class="ubig"><div class="label-m sec ulabel">Last ${range} days</div><div class="uval">${f(sum)}</div></div><svg class="uchart" viewBox="0 0 ${W} ${H+24}" role="img" aria-label="${tok?'Tokens':'Cost'} per ${grp===7?'week':'day'}">${g}</svg>
    <div class="card" style="margin-top:20px">${PN.map((p,k)=>`<div class="li"><i class="key" style="background:var(--chart-${k+1})"></i><span class="body-m grow">${PROV[p].name}</span><span class="label-m ter" style="width:44px;text-align:right">${Math.round(tot[k]/sum*100)}%</span><span class="body-m" style="width:84px;text-align:right;font-weight:500">${f(tot[k])}</span></div>`).join('')}</div>
    <h2 class="gh label-s">By project</h2><div class="card">${[['tide',.38],['harbor',.31],['quarry',.2],['lumen',.11]].map(([p,s])=>`<div class="li">${avatar(PROJ[p],'','s')}<span class="body-m grow">${PROJ[p].name}</span><span class="body-m" style="font-weight:500">${f(sum*s)}</span></div>`).join('')}</div><div style="height:16px"></div>`;
    const show=i=>{const b=B[i];$('.ulabel',sc).textContent=(grp===7?'Week of ':'')+lab(i);$('.uval',sc).textContent=f(b[0]+b[1]+b[2]);$$('.uchart .sel',sc).forEach(x=>x.classList.remove('sel'))};
    const sv=$('.uchart',sc),rst=()=>{$('.ulabel',sc).textContent=`Last ${range} days`;$('.uval',sc).textContent=f(sum);sv.style.setProperty('--x','-99')};
    sv.addEventListener('pointerdown',e=>{sv.setPointerCapture(e.pointerId);mv(e)});const mv=e=>{const r=sv.getBoundingClientRect(),i=Math.floor((e.clientX-r.left)/r.width*W/bw);if(i>=0&&i<B.length)show(i)};
    sv.addEventListener('pointermove',e=>{if(e.buttons)mv(e)});['pointerup','pointercancel'].forEach(t=>sv.addEventListener(t,rst));
  }
  function draw(){sc.scrollTop=0;tab==='limits'?limits():chart();rangeSeg.hidden=tab==='limits';if(sc.isConnected)fadeIn(sc)}
  const rangeSeg=segmented([{v:7,l:'7 days'},{v:30,l:'30 days'},{v:90,l:'90 days'}],30,v=>{range=v;draw()},{label:'Range'});
  foot.append(rangeSeg,segmented([{v:'limits',l:'Limits'},{v:'cost',l:'Cost'},{v:'tokens',l:'Tokens'}],'limits',v=>{tab=v;draw()},{label:'Metric'}));
  draw();pushScreen(n);
}

/* ---------- pull request ---------- */
function openPR(p){
  const linked=THREADS.find(t=>t.pr&&t.pr.n===p.n)||(p.n===214?thread('flaky'):null);
  const ck=p.ck==='fail'?[['build','ok','1m 12s'],['unit','bad','2 failed'],['lint','ok','18s'],['e2e','bad','Timed out']]:p.ck==='run'?[['build','ok','58s'],['unit','run','Running'],['lint','ok','16s']]:p.ck==='none'?[]:[['build','ok','1m 04s'],['unit','ok','48s'],['lint','ok','17s']];
  const n=el(`<section class="screen prd"><div class="scroll grow psc"><div class="prt"><span class="prs ${p.s} row-h label-m">${icon(p.s==='merged'?'merged':'pr',16)}&nbsp;${{open:'Open',merged:'Merged',draft:'Draft'}[p.s]}</span><h2 class="title-l">${esc(p.title)}</h2><p class="label-m sec">${p.repo} #${p.n} · ${pm(p.add,p.del)}</p></div>
  <p class="body-l prb">${PRBODY[p.n]}</p>
  ${ck.length?`<h3 class="gh label-s">Checks</h3><div class="card">${ck.map(c=>`<div class="li"><span class="ckd ${c[1]}">${c[1]==='ok'?icon('check',16,'',2.2):c[1]==='bad'?icon('x',16,'',2.2):'<i></i>'}</span><span class="body-m grow mono" style="font-size:14px">${c[0]}</span><span class="label-m ${c[1]==='bad'?'dng':'ter'}">${c[2]}</span></div>`).join('')}</div>`:''}
  ${linked?`<h3 class="gh label-s">Linked thread</h3><div class="card"><button class="li tap" data-p="th">${avatar(PROJ[linked.p],PROJ[linked.p].env)}<span class="body-m grow one">${esc(linked.title)}</span>${icon('right',18,'ter')}</button></div>`:''}<div style="height:20px"></div></div>
  <div class="cfoot" data-dock><button class="btn" data-p="open">${icon('globe',18)}Browser</button><button class="btn primary" data-p="start">${icon('compose',18)}Start a thread</button></div></section>`);
  const b=makeBar(`${p.repo} <span class="ter">#${p.n}</span>`);n.prepend(b);lineOnScroll($('.psc',n),b);
  n.addEventListener('click',e=>{const x=e.target.closest('[data-p]');if(!x)return;if(x.dataset.p==='th')openThread(linked);if(x.dataset.p==='open')toast('Opens in the browser');if(x.dataset.p==='start')openNewThread(p.p,`Look at #${p.n}. `)});
  pushScreen(n);
}

/* ---------- new thread ---------- */
let lastProj='tide';
function openNewThread(pid,text){
  let proj=pid||lastProj,tree=true,base='main';const th={id:'new',sel:newSel({}),draft:text||'',queue:[],items:[]};
  const n=el(`<section class="screen newt"><div class="scroll grow nsc"><div class="nhero"></div></div><div class="dock" data-dock><div class="nopt"></div></div></section>`);
  n.prepend(makeBar('New thread'));
  const comp=makeComposer({th,isNew:true,busy:()=>false,onSend(t,mode,att){
    const nt={id:nid(),title:t.length>44?t.slice(0,44).replace(/\s\S*$/,''):t||'New thread',p:proj,sel:th.sel,state:'working',t:now(),since:now(),diff:[0,0],branch:tree?'tern/'+t.toLowerCase().split(/\W+/).filter(Boolean).slice(0,3).join('-'):base,items:[],queue:[],draft:''};
    lastProj=proj;THREADS.push(nt);comp.setText('');dismiss(S.layer,()=>{openThread(nt);sendMessage(nt,t,{att})},{transform:'translateY(0)'})}});
  $('.dock',n).append(comp.node);
  function draw(){const p=PROJ[proj],e=ENVS[p.env];
    $('.nhero',n).innerHTML=`<h2 class="nh"><span>What should we build</span><span class="nhl">in&nbsp;<button class="nhp tap" data-o="proj" aria-label="Project ${p.name}, change"><span>${p.name}</span></button>?</span></h2><button class="nenv tap label-l" data-o="env" aria-label="Machine ${e.name}, change">${icon(e.icon,16)}on ${e.name}${icon('right',14)}</button>`;
    $('.nopt',n).innerHTML=`<button class="nctl tap" data-o="tree" role="switch" aria-checked="${tree}">${icon(tree?'fork':'folder',16)}${tree?'New worktree':'Current checkout'}</button><button class="nctl tap" data-o="base">${icon('branch',16)}<span class="one">${tree?'from ':''}${base}</span>${icon('right',14)}</button>`}
  function pickProject(){openSheet(api=>{
    const s=el(`<div class="nps"><div class="sh"><h2 class="title-m grow">Project</h2></div><div class="scroll npl"></div><label class="npf">${icon('search',20)}<input type="text" placeholder="Find a project" aria-label="Find a project" autocomplete="off" spellcheck="false"></label></div>`);
    const list=$('.npl',s),q=$('input',s);
    const rows=()=>{const f=q.value.trim().toLowerCase(),P=Object.values(PROJ).filter(p=>!f||(p.name+' '+ENVS[p.env].name).toLowerCase().includes(f));
      list.innerHTML=P.map(p=>{const e=ENVS[p.env];return`<button class="li tap npr" data-p="${p.id}" ${e.on?'':'disabled'}>${avatar(p,'','s')}<span class="grow"><span class="body-m one" style="display:block">${p.name}</span><span class="label-m ter one" style="display:block">${e.name}${e.on?'':', offline'} · ${p.path}</span></span>${p.id===proj?icon('check',20):''}</button>`}).join('')||'<p class="label-m ter npn">No project with that name</p>'};
    q.oninput=rows;list.onclick=e=>{const b=e.target.closest('[data-p]');if(!b||b.disabled)return;proj=b.dataset.p;draw();api.close()};
    rows();return s},{label:'Project'})}
  n.addEventListener('click',e=>{const b=e.target.closest('[data-o]');if(!b)return;const o=b.dataset.o;
    if(o==='proj')return pickProject();
    if(o==='tree'){tree=!tree;draw();return}
    if(o==='base')openMenu(rectOf(b),['main','release/2.4','lane-queue'].map(x=>({icon:'branch',label:x,sel:x===base,run(){base=x;draw()}})),{up:true});
    if(o==='env')openMenu(rectOf(b),Object.values(ENVS).map(x=>({icon:x.icon,label:x.name,sub:x.on?`${x.route} · ${x.ms} ms`:'Offline',sel:PROJ[proj].env===x.id,run(){if(x.id===PROJ[proj].env)return;const f=x.on&&Object.values(PROJ).find(p=>p.env===x.id);if(f){proj=f.id;draw()}else toast(`${x.name} is offline`)}})),{width:240})});
  draw();const S=pushScreen(n,{onMount(){comp.focus()}});comp.focus();
}

/* ---------- settings ---------- */
function applyTheme(){const r=document.documentElement;if(settings.theme==='system')r.removeAttribute('data-theme');else r.dataset.theme=settings.theme;
  r.toggleAttribute('data-big',settings.text===2);r.style.setProperty('--fs',[.94,1,1.125][settings.text]);r.style.setProperty('--cfs',[.93,1,1.1][settings.code]);
  requestAnimationFrame(()=>{$('meta[name=theme-color]').content=getComputedStyle(r).getPropertyValue('--bg-base').trim()})}
matchMedia('(prefers-color-scheme: light)').addEventListener('change',applyTheme);
function openSettings(focus){
  const n=el(`<section class="screen settings"><div class="scroll grow ssc"></div></section>`),sc=$('.ssc',n),bar=makeBar('Settings');n.prepend(bar);lineOnScroll(sc,bar);
  const G=(t,...rows)=>{const c=el('<div class="card"></div>');rows.forEach(r=>c.append(r));sc.append(el(`<h2 class="gh label-s">${t}</h2>`),c);return c};
  const R=(ic,l,r='',run)=>{const x=el(`<${run?'button':'div'} class="li${run?' tap':''}">${icon(ic,20)}<span class="body-m grow">${l}</span>${r?`<span class="label-m ter">${r}</span>`:''}${run?icon('right',16,'ter'):''}</${run?'button':'div'}>`);if(run)x.onclick=run;return x};
  const Sg=(ic,l,seg,inl)=>{const x=el(`<div class="li segli${inl?' inl':''}">${icon(ic,20)}<span class="body-m grow">${l}</span></div>`);const w=el('<div class="segw"></div>');w.append(seg);x.append(w);return x};
  const Tg=(ic,l,sub,on,f)=>{const x=el(`<div class="li">${icon(ic,20)}<span class="grow body-m">${l}${sub?`<span class="label-m ter" style="display:block">${sub}</span>`:''}</span></div>`);x.append(toggle(on,f,l));return x};
  sc.append(el(`<div class="acct"><span class="av av6" style="width:48px;height:48px;border-radius:14px;font-size:18px">M</span><span class="grow"><span class="title-m one" style="display:block">Mira Okafor</span><span class="label-m sec">mira@example.com</span></span></div>`));
  const look=G('Appearance',Sg('sun','Theme',segmented([{v:'system',l:'System'},{v:'dark',l:'Dark'},{v:'light',l:'Light'}],settings.theme,v=>{settings.theme=v;saveSettings();applyTheme()},{label:'Theme'}),1),Sg('textsize','Text size',segmented([{v:0,l:'Small'},{v:1,l:'Default'},{v:2,l:'Large'}],settings.text,v=>{settings.text=v;saveSettings();applyTheme()},{label:'Text size'}),1),Sg('term','Code size',segmented([{v:0,l:'12'},{v:1,l:'13'},{v:2,l:'14'}],settings.code,v=>{settings.code=v;saveSettings();applyTheme()},{label:'Code size'}),1));
  G('Threads',Sg('queue','Sending during a run',segmented([{v:'queue',l:'Queue'},{v:'steer',l:'Steer'}],settings.follow,v=>{settings.follow=v;saveSettings()},{label:'Sending during a run'})),Tg('bell','Notify when needed','',settings.notify,v=>{settings.notify=v;saveSettings()}));
  G('Inbox scopes',...Object.keys(SCOPES).map(k=>Tg(SCOPES[k].icon,SCOPES[k].l,k==='threads'?'Always on':'',settings.scopes.includes(k),v=>{const all=Object.keys(SCOPES);settings.scopes=all.filter(s=>s==='threads'||(s===k?v:settings.scopes.includes(s)));if(!settings.scopes.includes(scope))scope='threads';saveSettings();renderInbox()})));
  $$('.switch',sc).forEach(s=>{if(s.getAttribute('aria-label')==='Threads'){s.disabled=true;s.style.opacity=.5}});
  G('More',R('cube','Hidden models',String(MODELS.filter(m=>m.hidden).length),()=>toast('The full list comes with the app')),R('archive','Archive','',()=>toast('Archive comes with the app')),R('cal','Scheduled tasks','2',()=>toast('Scheduled tasks come with the app')),R('monitor','Environments',String(Object.keys(ENVS).length),openEnvs));
  G('Prototype',Sg('globe','Simulated connection',segmented([{v:'good',l:'Good'},{v:'slow',l:'Slow'},{v:'lost',l:'Lost'}],settings.net,v=>{settings.net=v;saveSettings()},{label:'Simulated connection'}),0),R('undo','Reset the prototype','',()=>{try{Object.keys(localStorage).filter(k=>k.startsWith('tern.')).forEach(k=>localStorage.removeItem(k))}catch(e){}history.replaceState(null,'');location.reload()}));
  G('Account',R('logout','Sign out','',openSignIn));
  sc.append(el(`<div class="about">${tern(28,false,1.4)}<p class="label-m">Tern Code 0.1 prototype</p><p class="label-m ter">Unofficial client for T3 Code. Not affiliated with, endorsed by, or maintained by T3 Tools, Inc.</p></div>`));
  pushScreen(n);if(focus==='look')requestAnimationFrame(()=>{const c=look;c.classList.add('flash')});
}

/* ---------- sign in ---------- */
function openSignIn(){
  let step='email',email='';
  const n=el(`<section class="screen signin"><div class="sitop">${[[22,30,20],[36,42,28],[70,36,24],[82,24,16],[14,52,14]].map((f,i)=>`<span style="left:${f[0]}%;top:${f[1]}%;opacity:${.45+f[2]/60}">${tern(f[2],true,1.1)}</span>`).join('')}<span class="simark">${tern(96,false,1.5)}</span></div><div class="sibody"></div><p class="label-m ter sifoot">Unofficial client for T3 Code. Not affiliated with, endorsed by, or maintained by T3 Tools, Inc.</p></section>`),b=$('.sibody',n);
  const done=btn=>{btn&&(btn.disabled=true,btn.textContent='Signing in');document.activeElement.blur();setTimeout(()=>{const root=screens[1]&&screens[1].layer;dismiss(root||S.layer);syncLine(1600);toast('Signed in')},700)};
  function draw(){
    if(step==='email')b.innerHTML=`<h1 class="title-l">Sign in to Tern Code</h1><p class="body-m sec">Use your T3 account. Your machines appear on their own.</p><label class="fld">${icon('mail',20)}<input type="email" id="si-email" placeholder="Email" autocomplete="off" inputmode="email" autocapitalize="off" value="${esc(email)}" aria-label="Email"></label><button class="btn primary block" data-g="code">Email me a code</button><button class="btn block quiet" data-g="pw">Use a password</button>`;
    if(step==='code')b.innerHTML=`<h1 class="title-l">Enter the code</h1><p class="body-m sec">Sent to ${esc(email)}</p><label class="otp"><input id="si-code" inputmode="numeric" maxlength="6" autocomplete="one-time-code" aria-label="Six digit code">${'<span></span>'.repeat(6)}</label><button class="btn block quiet" data-g="resend">Send a new code</button><button class="btn block quiet" data-g="email">Use another email</button>`;
    if(step==='pw')b.innerHTML=`<h1 class="title-l">Enter your password</h1><p class="body-m sec">${esc(email)}</p><label class="fld">${icon('key',20)}<input type="password" id="si-pw" placeholder="Password" autocomplete="off" aria-label="Password"></label><button class="btn primary block" data-g="in">Sign in</button><button class="btn block quiet" data-g="code">Email me a code instead</button>`;
    const i=$('input',b);
    if(step==='code'){i.addEventListener('input',()=>{i.value=i.value.replace(/\D/g,'');$$('.otp span',b).forEach((s,k)=>{s.textContent=i.value[k]||'';s.classList.toggle('cur',k===i.value.length)});if(i.value.length===6)done()});i.dispatchEvent(new Event('input'))}
    if(step!=='email'){fadeIn(b,150,8);i.focus()}
  }
  b.addEventListener('click',e=>{const x=e.target.closest('[data-g]');if(!x)return;const g=x.dataset.g;
    if(step==='email'){const v=$('input',b).value.trim();if(g!=='email'&&!/^\S+@\S+\.\S+$/.test(v)){const f=$('.fld',b);f.classList.add('err');if(!$('.ferr',b))f.after(el('<p class="label-m dng ferr">Enter a full email address</p>'));$('input',b).focus();return}email=v}
    if(g==='resend'){toast('New code sent');$('input',b).focus();return}if(g==='in'){done(x);return}step=g;draw()});
  b.addEventListener('keydown',e=>{if(e.key==='Enter'){const p=$('.btn.primary',b);p&&p.click()}});
  draw();const S=pushScreen(n);
}
