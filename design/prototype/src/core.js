/* ---------- dom ---------- */
const $=(s,r=document)=>r.querySelector(s), $$=(s,r=document)=>[...r.querySelectorAll(s)];
const esc=s=>String(s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
const el=h=>{const t=document.createElement('template');t.innerHTML=h.trim();return t.content.firstElementChild};
const device=$('#device'), screensEl=$('#screens'), overlays=$('#overlays');
const reducedQ=matchMedia('(prefers-reduced-motion: reduce)'), reduced=()=>reducedQ.matches;
const clamp=(v,a,b)=>Math.max(a,Math.min(b,v));
const buzz=()=>{try{const u=navigator.userActivation;if(navigator.vibrate&&(!u||u.hasBeenActive))navigator.vibrate(8)}catch(e){}};
const store={get(k,d){try{const v=localStorage.getItem('tern.'+k);return v==null?d:JSON.parse(v)}catch(e){return d}},set(k,v){try{localStorage.setItem('tern.'+k,JSON.stringify(v))}catch(e){}}};
const EASE='cubic-bezier(.2,0,0,1)';
let uid=1;const nid=()=>'n'+(uid++);

/* ---------- motion ---------- */
// sheet: damping ratio 0.9, stiffness 400, mass 1. Interruptible: stop() hands back position and velocity.
function spring(from,to,v0,onUpdate,onDone){
  if(reduced()){onUpdate(to);onDone&&onDone();return{stop:()=>({x:to,v:0})}}
  const w=20,z=.9,wd=w*Math.sqrt(1-z*z),A=from-to,B=(v0+z*w*A)/wd,t0=performance.now();let raf=0,x=from,v=v0;
  const step=now=>{const t=Math.max(0,(now-t0)/1000),e=Math.exp(-z*w*t),c=Math.cos(wd*t),s=Math.sin(wd*t);
    x=to+e*(A*c+B*s);v=e*((B*wd-z*w*A)*c-(A*wd+z*w*B)*s);
    if(e*(Math.abs(A)+Math.abs(B))<.35){raf=0;x=to;v=0;onUpdate(to);onDone&&onDone();return}
    onUpdate(x);raf=requestAnimationFrame(step)};
  raf=requestAnimationFrame(step);
  return{stop(){if(raf)cancelAnimationFrame(raf);raf=0;return{x,v}}};
}
// Tween from wherever the element is now. A second call takes over from the current frame.
function anim(node,to,ms=220,ease=EASE){
  const cs=getComputedStyle(node),from={transform:cs.transform,opacity:cs.opacity};
  if(node._a)node._a.cancel();
  if('transform' in to)node.style.transform=to.transform;if('opacity' in to)node.style.opacity=to.opacity;
  if(reduced()||!ms)return Promise.resolve(true);
  const end={transform:to.transform??from.transform,opacity:to.opacity??from.opacity};
  const a=node._a=node.animate([from,end],{duration:ms,easing:ease});
  return a.finished.then(()=>{if(node._a===a)node._a=null;return true},()=>false);
}
function fadeIn(node,ms=150,y=0){if(reduced()||!node.isConnected)return;node.animate([{opacity:0,transform:`translateY(${y}px)`},{opacity:1,transform:'none'}],{duration:ms,easing:EASE})}
// FLIP: layout changes at once, the pieces travel by transform only.
function flip(nodes,mutate,after,ms=220){
  const key=n=>n.dataset.k,old=new Map(nodes().map(n=>[key(n),n.getBoundingClientRect().top]));
  mutate();after&&after();
  if(reduced())return;
  for(const n of nodes()){const o=old.get(key(n));
    if(o==null){n.animate([{opacity:0},{opacity:1}],{duration:150});continue}
    const d=o-n.getBoundingClientRect().top;if(Math.abs(d)>1&&Math.abs(d)<1200)n.animate([{transform:`translateY(${d}px)`},{transform:'none'}],{duration:ms,easing:EASE})}
}

/* ---------- history-backed layers ---------- */
const sid='s'+Math.random().toString(36).slice(2,8);const layers=[];let slots=0;
history.replaceState({sid,d:0},'');
function pushLayer(L){layers.push(L);const st={sid,d:layers.length};if(slots){slots--;history.replaceState(st,'')}else history.pushState(st,'')}
addEventListener('popstate',e=>{const d=e.state&&e.state.sid===sid?e.state.d:0;
  if(d>layers.length){history.go(layers.length-d);return}
  while(layers.length>d)layers.pop().close({})});
// Closes the top layer at once; if `then` opens another layer it takes over the same history entry.
function dismiss(L,then,opt={}){
  const i=layers.indexOf(L);if(i<0){then&&then();return}
  let n=0;while(layers.length>i){layers.pop().close(opt);n++}
  slots+=n;const before=slots;then&&then();
  if(slots>0){const k=slots;slots=0;history.go(-k)}
}
const goBack=()=>{if(layers.length)dismiss(layers[layers.length-1])};

/* ---------- screens ---------- */
const screens=[];
const dim=()=>{const d=document.createElement('div');d.className='dim';return d};
function rootScreen(node){screensEl.append(node);screens.push({node,dim:node.appendChild(dim())})}
const topScreen=()=>screens[screens.length-1];
function pushScreen(node,o={}){
  document.activeElement&&document.activeElement.blur();
  const prev=topScreen(),S={node,o,dim:node.appendChild(dim())};
  screens.push(S);prev.node.inert=true;screensEl.append(node);o.onMount&&o.onMount();
  node.style.transform='translateX(26%)';node.style.opacity='0';void node.offsetWidth;
  anim(node,{transform:'none',opacity:'1'},220).then(ok=>{if(ok&&screens.includes(S)&&topScreen()!==S)return;if(ok&&screens.includes(S)&&!S.drag)prev.node.classList.add('off')});
  const L=S.layer={close(opt={}){
    const i=screens.indexOf(S);if(i<0)return;const wasTop=i===screens.length-1;screens.splice(i,1);
    const under=topScreen();
    if(wasTop){under.node.classList.remove('off');under.node.inert=false;anim(under.dim,{opacity:'0'},150)}
    node.inert=true;o.onClose&&o.onClose();
    if(!wasTop){node.remove();return}
    anim(node,{transform:opt.transform||'translateX(26%)',opacity:'0'},200).then(()=>node.remove());
    const u=under.o&&under.o.onShow;u&&u();if(under===screens[0])window.onInboxShow&&onInboxShow();
  }};
  pushLayer(L);return S;
}
const pop=()=>{const S=topScreen();S.layer&&dismiss(S.layer)};
// Edge back: the top surface follows the finger and shrinks, the one below is live behind it.
(function edgeBack(){
  const edge=$('#edge');let d=null;
  edge.addEventListener('pointerdown',e=>{if(overlays.children.length)return;d={x:e.clientX,y:e.clientY,t:e.timeStamp,S:null,moved:false,lx:e.clientX,lt:e.timeStamp,v:0};edge.setPointerCapture(e.pointerId)});
  edge.addEventListener('pointermove',e=>{if(!d)return;const dx=e.clientX-d.x;
    if(!d.S){if(Math.abs(dx)<8)return;d.moved=true;const S=topScreen();if(!S.layer||dx<0)return;d.S=S;S.drag=true;S.under=screens[screens.length-2];S.node.classList.add('peek');S.under.node.classList.remove('off');if(S.node._a)S.node._a.cancel();if(S.under.node._a)S.under.node._a.cancel()}
    d.v=(e.clientX-d.lx)/Math.max(1,e.timeStamp-d.lt)*1000;d.lx=e.clientX;d.lt=e.timeStamp;
    const W=device.clientWidth,p=d.p=clamp(dx/W,0,1),S=d.S;
    S.node.style.transform=`translateX(${dx*.42}px) scale(${1-.1*Math.min(1,p*1.6)})`;
    S.under.dim.style.opacity=String(1-p)});
  const end=e=>{if(!d)return;const{S,p=0,v,moved}=d,ev=d;d=null;
    if(!S){if(!moved&&e.type==='pointerup'){edge.style.pointerEvents='none';const t=document.elementFromPoint(ev.x,ev.y);edge.style.pointerEvents='';t&&t.click&&t.click()}return}
    S.drag=false;
    if(e.type==='pointerup'&&(p>.32||v>550)){S.node.style.borderRadius='32px';dismiss(S.layer,null,{transform:`translateX(${device.clientWidth*.75}px) scale(.9)`})}
    else{anim(S.node,{transform:'none'},220).then(()=>S.node.classList.remove('peek'));anim(S.under.dim,{opacity:'0'},220).then(ok=>{if(ok&&screens.includes(S)&&topScreen()===S)S.under.node.classList.add('off')})}};
  edge.addEventListener('pointerup',end);edge.addEventListener('pointercancel',end);
})();

/* ---------- sheets ---------- */
// full:true gives two rests (half, full). build(api) returns the body node.
function openSheet(build,o={}){
  document.activeElement&&document.activeElement.blur();
  const wrap=el('<div class="layer" role="dialog" aria-modal="true"><div class="scrim"></div><div class="sheet"><div class="grab"></div></div></div>');
  const scrim=$('.scrim',wrap),sheet=$('.sheet',wrap);
  let y=0,H=0,half=0,sp=null,closed=false,rest='half';
  const set=v=>{y=v;sheet.style.transform=`translateY(${v}px)`;scrim.style.opacity=String(clamp(1-Math.max(0,v-half)/Math.max(1,H-half),0,1))};
  const to=(t,v=0,done)=>{const s=sp?sp.stop():{v:0};sp=spring(y,t,v||s.v||0,set,()=>{sp=null;done&&done()})};
  const api={sheet,wrap,
    measure(){H=sheet.offsetHeight;half=o.full?Math.max(0,H-api.halfHeight()):0},
    halfHeight(){const b=$('[data-half]',sheet);return b?b.offsetHeight+20:H},
    get rest(){return rest},
    go(r){rest=r;api.measure();api.onRest&&api.onRest(r);to(r==='full'?0:half)},
    refit(){api.measure();if(rest==='half'){to(half)}else set(0)},
    close(then){dismiss(L,then)}};
  const L={close(){if(closed)return;closed=true;wrap.style.pointerEvents='none';document.activeElement&&wrap.contains(document.activeElement)&&document.activeElement.blur();
    const s=sp?sp.stop():{v:0};removeEventListener('resize',onR);
    if(reduced()){wrap.remove();o.onClose&&o.onClose();return}
    sp=spring(y,H+12,Math.max(s.v||0,L.v||0),v=>{if(v>=H){wrap.remove()}set(v)},()=>wrap.remove());o.onClose&&o.onClose()}};
  api.layer=L;
  sheet.append(build(api));if(o.full)sheet.style.height='100%';
  wrap.setAttribute('aria-label',o.label||'Sheet');overlays.append(wrap);api.measure();set(H);to(half);
  const onR=()=>{if(!closed)api.refit()};addEventListener('resize',onR);
  scrim.addEventListener('click',()=>api.close());
  // drag: anywhere that is not scrollable content, or scrollable content already at its top
  let g=null;
  const start=(x,yy,t,target)=>{const sc=target.closest('.scroll');g={x,y0:yy,ly:yy,lt:t,v:0,on:false,sc,base:0}};
  const move=(x,yy,t,e)=>{if(!g)return;const dy=yy-g.y0;
    if(!g.on){if(Math.abs(dy)<8&&Math.abs(x-g.x)<8)return;
      if(Math.abs(x-g.x)>Math.abs(dy)){g=null;return}
      if(g.sc&&g.sc.scrollHeight>g.sc.clientHeight+1&&!(dy>0&&g.sc.scrollTop<=0)){g=null;return}
      if(e.cancelable)e.preventDefault();else if(g.sc&&e.type==='touchmove'){g=null;return}
      g.on=true;const s=sp?sp.stop():{};sp=null;g.base=y;g.y0=yy;wrap.classList.add('dragging')}
    if(e.cancelable)e.preventDefault();
    const v=(yy-g.ly)/Math.max(1,t-g.lt)*1000;g.v=g.v*.4+v*.6;g.ly=yy;g.lt=t;
    let n=g.base+(yy-g.y0);if(n<0)n*=.18;set(n)};
  const end=()=>{if(!g)return;const s=g;g=null;if(!s.on)return;wrap.classList.remove('dragging');swallowClick();
    const proj=y+s.v*.16;
    if(o.full){const mid=half/2;if(proj<mid&&half>0&&(rest==='full'||y<half-24)){if(rest!=='full'){rest='full';api.onRest&&api.onRest('full')}to(0,s.v);return}
      if(proj<half+(H-half)*.42){if(rest!=='half'){rest='half';api.onRest&&api.onRest('half');api.measure()}to(half,s.v);return}}
    else if(proj<H*.42){to(0,s.v);return}
    L.v=s.v;api.close()};
  sheet.addEventListener('touchstart',e=>{if(e.touches.length===1)start(e.touches[0].clientX,e.touches[0].clientY,e.timeStamp,e.target)},{passive:true});
  sheet.addEventListener('touchmove',e=>move(e.touches[0].clientX,e.touches[0].clientY,e.timeStamp,e),{passive:false});
  sheet.addEventListener('touchend',end);sheet.addEventListener('touchcancel',end);
  sheet.addEventListener('mousedown',e=>{if(e.target.closest('input'))return;start(e.clientX,e.clientY,e.timeStamp,e.target);const mm=ev=>move(ev.clientX,ev.clientY,ev.timeStamp,ev),mu=()=>{end();removeEventListener('mousemove',mm);removeEventListener('mouseup',mu)};addEventListener('mousemove',mm);addEventListener('mouseup',mu)});
  pushLayer(L);return api;
}
let swallowT=0;
function swallowClick(){swallowT=performance.now()+60}
addEventListener('click',e=>{if(performance.now()<swallowT){e.stopPropagation();e.preventDefault()}},true);

/* ---------- menus ---------- */
// items: {icon,label,sub,danger,sel,run} or '-'. Anchored to a rect; prefers opening toward the thumb-safe side.
function openMenu(anchor,items,o={}){
  const wrap=el('<div class="layer" role="menu"><div class="scrim" style="background:none;opacity:1"></div><div class="menu"></div></div>'),m=$('.menu',wrap);
  if(o.head)m.append(el(`<div class="label-s ter" style="padding:8px 12px 4px">${o.head}</div>`));
  items.forEach(it=>{if(it==='-'){m.append(el('<hr>'));return}
    const b=el(`<button class="mi tap${it.danger?' danger':''}${it.sel?' sel':''}" role="menuitem">${it.html||(it.icon?icon(it.icon,20):'')}<span class="grow">${it.label}${it.sub?`<small>${it.sub}</small>`:''}</span>${it.sel?icon('check',18):''}</button>`);
    b.onclick=()=>dismiss(L,it.run);m.append(b)});
  const dr=device.getBoundingClientRect(),a=anchor;overlays.append(wrap);
  if(o.width)m.style.width=o.width+'px';
  const mw=m.offsetWidth,mh=Math.min(m.offsetHeight,dr.height-24);m.style.maxHeight=dr.height-24+'px';
  const ax=a.left-dr.left,ay=a.top-dr.top,aw=a.width||0,ah=a.height||0;
  let left=o.align==='end'?ax+aw-mw:o.align==='center'?ax+aw/2-mw/2:ax;left=clamp(left,12,Math.max(12,dr.width-mw-12));
  const above=ay-mh-8,below=ay+ah+8,fitsA=above>=12,fitsB=below+mh<=dr.height-12;
  let up=o.up?fitsA||!fitsB:!fitsB;let top=up?Math.max(12,above):Math.min(below,dr.height-mh-12);
  m.style.left=left+'px';m.style.top=top+'px';
  if(!reduced())m.animate([{opacity:0,transform:`translateY(${up?8:-8}px)`},{opacity:1,transform:'none'}],{duration:150,easing:EASE});
  const L={close(){wrap.style.pointerEvents='none';o.onClose&&o.onClose();if(reduced()){wrap.remove();return}m.animate([{opacity:1},{opacity:0}],{duration:90,fill:'forwards'}).onfinish=()=>wrap.remove()}};
  $('.scrim',wrap).addEventListener('pointerdown',e=>{e.preventDefault();swallowT=performance.now()+400;dismiss(L)});
  wrap.addEventListener('contextmenu',e=>e.preventDefault());
  // a held finger that opened the menu must not also pick an item
  m.style.pointerEvents='none';setTimeout(()=>m.style.pointerEvents='',120);
  pushLayer(L);return L;
}
const rectOf=n=>n.getBoundingClientRect();

/* ---------- toast ---------- */
let toastT=0;
function toast(text,actions=[]){
  const box=$('#toast');box.textContent='';clearTimeout(toastT);
  const dock=$('[data-dock]',topScreen().node),dh=dock?dock.offsetHeight:0;
  box.style.bottom=`calc(${dh?dh+8+'px':'16px + var(--sab)'})`;
  const t=el(`<div class="toast label-l" role="status"><b>${text}</b></div>`);
  actions.forEach(a=>{const b=el(`<button>${a.label}</button>`);b.onclick=()=>{t.remove();a.run(b)};t.append(b)});
  if(!actions.length)$('b',t).style.paddingRight='14px';
  box.append(t);fadeIn(t,150,8);toastT=setTimeout(()=>{anim(t,{opacity:'0'},150).then(()=>t.remove())},actions.length?5000:2200);
}
function copyText(s){const ok=()=>toast('Copied');if(navigator.clipboard&&isSecureContext)navigator.clipboard.writeText(s).then(ok,ok);else{const a=document.createElement('textarea');a.value=s;a.style.cssText='position:fixed;opacity:0';document.body.append(a);a.select();try{document.execCommand('copy')}catch(e){}a.remove();ok()}}

/* ---------- long press (touch, pen, mouse hold, right click) ---------- */
/* [when]: a press it turns down stays a tap. */
function longPress(root,sel,fn,when){
  let st=null;
  const fire=()=>{if(!st)return;const s=st;st=null;clearTimeout(s.t);s.n.classList.remove('held');lpDone=performance.now();buzz();
    const up=()=>{swallowT=performance.now()+80;removeEventListener('pointerup',up,true);removeEventListener('pointercancel',up,true)};addEventListener('pointerup',up,true);addEventListener('pointercancel',up,true);
    fn(s.n,s.x,s.y,s.e)};
  let lpDone=0;
  root.addEventListener('pointerdown',e=>{if(e.button)return;const n=e.target.closest(sel);if(!n||!root.contains(n)||when&&!when(n))return;st={n,x:e.clientX,y:e.clientY,e,t:setTimeout(fire,420)};});
  root.addEventListener('pointermove',e=>{if(st&&Math.hypot(e.clientX-st.x,e.clientY-st.y)>10){clearTimeout(st.t);st=null}});
  const stop=()=>{if(st){clearTimeout(st.t);st=null}};
  root.addEventListener('pointerup',stop);root.addEventListener('pointercancel',stop);root.addEventListener('scroll',stop,true);
  root.addEventListener('contextmenu',e=>{const n=e.target.closest(sel);if(!n||when&&!when(n))return;e.preventDefault();if(st){st.x=e.clientX;st.y=e.clientY;fire()}else if(performance.now()-lpDone>600&&e.pointerType!=='touch')fn(n,e.clientX,e.clientY,e)});
}

/* ---------- controls ---------- */
function segmented(opts,value,onPick,o={}){
  const n=el(`<div class="seg" role="radiogroup" aria-label="${o.label||''}"><span class="thumb"></span></div>`),th=$('.thumb',n);
  opts.forEach(p=>{const b=el(`<button role="radio" data-v="${p.v}">${p.html||''}${esc(p.l)}</button>`);b.onclick=()=>{set(p.v);onPick(p.v)};n.append(b)});
  function set(v){const i=opts.findIndex(p=>p.v===v);$$('button',n).forEach((b,j)=>b.setAttribute('aria-checked',j===i));th.style.width=`calc((100% - 6px)/${opts.length})`;th.style.transform=`translateX(${i*100}%)`}
  set(value);n.set=set;return n;
}
function toggle(on,onPick,label){const b=el(`<button class="switch" role="switch" aria-label="${label}" aria-checked="${on}"><span></span></button>`);b.onclick=()=>{const v=b.getAttribute('aria-checked')!=='true';b.setAttribute('aria-checked',v);onPick(v)};return b}
const avatar=(p,env,s='')=>`<span class="av ${s} av${p.av}" aria-hidden="true">${p.g}${env?`<i style="--e:var(--env-${env})"></i>`:''}</span>`;
function makeBar(title,right=''){const b=el(`<div class="bar"><button class="ib" aria-label="Back">${icon('back',22)}</button><h1 class="title-m one">${title}</h1>${right}</div>`);$('.ib',b).onclick=pop;return b}
function lineOnScroll(sc,bar){sc.addEventListener('scroll',()=>bar.classList.toggle('line',sc.scrollTop>2),{passive:true})}

/* ---------- time ---------- */
const now=()=>Date.now();
const elapsed=ms=>{const s=Math.max(0,Math.floor(ms/1000)),h=Math.floor(s/3600),m=Math.floor(s/60)%60;return h?`${h}h ${String(m).padStart(2,'0')}m`:m?`${m}m ${String(s%60).padStart(2,'0')}s`:`${s}s`};
const ago=ts=>{const m=Math.floor((now()-ts)/6e4);return m<1?'now':m<60?m+'m':m<1440?Math.floor(m/60)+'h':m<43200?Math.floor(m/1440)+'d':Math.floor(m/43200)+'mo'};
const clock=ts=>new Date(ts).toLocaleTimeString('en-US',{hour:'numeric',minute:'2-digit'});
setInterval(()=>{$$('[data-el]').forEach(n=>{const t=elapsed(now()-+n.dataset.el);if(n.textContent!==t)n.textContent=t});$$('[data-ago]').forEach(n=>{const t=ago(+n.dataset.ago);if(n.textContent!==t)n.textContent=t})},1000);
