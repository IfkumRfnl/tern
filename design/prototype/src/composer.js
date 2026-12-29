/* ---------- composer ---------- */
const SLASH=[['review','Review the current changes'],['compact','Shorten the context'],['test','Run tests and fix failures'],['commit','Commit the changes'],['pr','Open a pull request'],['init','Write project notes']];
const MENT=[['SyncWorker.kt','sync/src/main/kotlin','file'],['LaneQueue.kt','sync/src/main/kotlin','file'],['QueueStore.kt','sync/src/main/kotlin','file'],['assemble.ts','src/upload','file'],['topics.ts','src/billing','file'],['webhooks.md','docs','file'],['Trim cold start on the worker','thread','threads'],['Tidy the build scripts','thread','threads'],['Sonnet 5.5','model','pl_claude'],['GPT-6.2 Sol','model','pl_codex']];
function makeComposer({th,onSend,busy,isNew}){
  const sel=th.sel;
  const node=el(`<div class="cwrap"><div class="pop" hidden></div><div class="ansbar" hidden><span class="label-m one grow"></span><button class="ib" aria-label="Cancel answer">${icon('x',18)}</button></div>
  <div class="comp"><div class="atts hs" hidden></div><textarea rows="1" aria-label="Message" placeholder="${isNew?'Ask anything':'Message'}" enterkeyhint="enter"></textarea>
  <div class="crow"><button class="ib" data-c="att" aria-label="Attach">${icon('plus',22)}</button><div class="chips hs"></div><button class="send" data-c="send" aria-label="Send">${icon('up',20,'',2.1)}</button></div></div></div>`);
  const ta=$('textarea',node),send=$('.send',node),pop=$('.pop',node),attsEl=$('.atts',node),ans=$('.ansbar',node);let atts=[],lp=false;
  const api={node,answering:null,th,
    refresh(){drawChips();drawSend()},
    setText(t,focus){ta.value=t;grow();drawSend();if(focus){ta.focus();ta.setSelectionRange(t.length,t.length)}},
    setAnswer(fn,label){if(!fn&&!api.answering)return;api.answering=fn;ans.hidden=!fn;ta.placeholder=fn?'Your answer':isNew?'Ask anything':'Message';if(fn){$('span',ans).textContent=label;ta.focus()}drawSend()},
    save(){th.draft=ta.value;if(!isNew)store.set('draft.'+th.id,ta.value)},focus(){ta.focus()},text:()=>ta.value};
  $('button',ans).onclick=()=>api.setAnswer(null);
  function grow(){ta.style.height='auto';const lh=parseFloat(getComputedStyle(ta).lineHeight),max=lh*6;ta.style.height=Math.min(ta.scrollHeight,max)+'px';ta.style.overflowY=ta.scrollHeight>max+1?'auto':'hidden'}
  function drawSend(){const has=ta.value.trim()||atts.length;send.classList.toggle('on',!!has);send.setAttribute('aria-disabled',!has);
    const q=busy&&busy()&&settings.follow==='queue'&&!api.answering;send.setAttribute('aria-label',q?'Queue message':'Send')}
  function drawChips(){const m=model(sel.m),ef=effName(m,sel.eff);
    const tg=m.tog.filter(t=>sel[t]).map(t=>icon(TOG[t].icon,14)).join('');
    const h=`<span class="mchip"><button class="mm tap" data-c="model" aria-label="Model ${m.name}">${icon(PROV[m.p].icon,16)}<span>${m.name}</span>${tg}</button>${ef?`<button class="me tap" data-c="eff" aria-label="Effort ${ef}">${ef}</button>`:''}</span>`+
    (sel.access!==defaults.access?`<button class="chip" data-c="access">${icon('shield',16)}${ACCESS.find(a=>a.v===sel.access).l}</button>`:'');const c=$('.chips',node);if(c._h!==h){c._h=h;c.innerHTML=h}}
  function drawAtts(){attsEl.hidden=!atts.length;attsEl.innerHTML=atts.map(a=>attHtml(a)).join('');drawSend()}
  function attach(k){const a={id:nid(),k,c:1+Math.floor(Math.random()*6),name:'bench-results.csv',up:true};atts.push(a);drawAtts();setTimeout(()=>{a.up=false;drawAtts()},1100)}
  attsEl.addEventListener('click',e=>{const b=e.target.closest('[data-x]');if(b){atts=atts.filter(a=>a.id!==b.dataset.x);drawAtts()}});
  function fire(mode){const t=ta.value.trim();if(!t&&!atts.length)return;const a=atts.length?atts.map(x=>({...x,up:false})):null;ta.value='';atts=[];drawAtts();grow();drawSend();hidePop();api.save();onSend(t,mode||settings.follow,a)}
  node.addEventListener('click',e=>{const b=e.target.closest('[data-c]');if(!b)return;const c=b.dataset.c;
    if(c==='send'){fire();return}
    if(c==='att')return openMenu(rectOf(b),[{icon:'image',label:'Photos',run(){attach('img')}},{icon:'camera',label:'Camera',run(){attach('img')}},{icon:'file',label:'Files',run(){attach('file')}},'-',{icon:'at',label:'Mention',run(){insert('@')}},{icon:'slash',label:'Command',run(){insert('/',true)}}],{up:true});
    if(c==='model')return openRunSettings(th,api,isNew);
    if(c==='eff'){const m=model(sel.m);return openMenu(rectOf(b),m.eff.map((x,i)=>({html:bars(i+1,m.eff.length,20),label:x[1],sel:sel.eff===x[0],run(){sel.eff=x[0];drawChips()}})).reverse(),{up:true,align:'center',width:176})}
    if(c==='access')return openMenu(rectOf(b),ACCESS.slice().reverse().map(a=>({icon:'shield',label:a.l,sub:ACCESS_SUB[a.v],sel:sel.access===a.v,run(){sel.access=a.v;drawChips()}})),{up:true,align:'center',width:300})});
  // keep the keyboard up when tapping controls around the field
  send.addEventListener('pointerdown',e=>e.preventDefault());
  longPress(node,'.send',n=>{if(!ta.value.trim()&&!atts.length)return;
    openMenu(rectOf(n),[{icon:'refresh',label:'Restart',sub:'Stops the run and sends this now',run(){fire('restart')}},{icon:'steer',label:'Steer',sub:'Joins the run at the next step',run(){fire('steer')}},{icon:'queue',label:'Queue',sub:'Sends when this run ends',run(){fire('queue')}}],{up:true,align:'end',width:300})},()=>busy&&busy());
  function insert(ch,start){const v=ta.value;ta.value=start?ch+v:v+(v&&!/\s$/.test(v)?' ':'')+ch;ta.focus();ta.setSelectionRange(start?1:ta.value.length,start?1:ta.value.length);onInput()}
  let tok=null;
  function hidePop(){pop.hidden=true;tok=null}
  function drawPop(){
    const c=ta.selectionStart,before=ta.value.slice(0,c),sm=before.match(/^\/(\w*)$/),am=before.match(/(?:^|\s)@([\w.\-]*)$/);
    if(!sm&&!am){hidePop();return}
    const q=(sm||am)[1].toLowerCase(),items=(sm?SLASH.filter(s=>s[0].startsWith(q)):MENT.filter(s=>s[0].toLowerCase().includes(q)).sort((a,b)=>a[0].toLowerCase().indexOf(q)-b[0].toLowerCase().indexOf(q))).slice(0,5);
    if(!items.length){hidePop();return}
    tok={start:c-(sm?sm[0].length:am[1].length+1),end:c,sm:!!sm,items};
    const was=pop.hidden;pop.hidden=false;
    // first item sits nearest the thumb
    pop.innerHTML=items.map((x,i)=>`<button class="pi tap${i===0?' best':''}" data-i="${i}">${sm?`<span class="sic2">${icon('slash',18)}</span><span class="body-m">${x[0]}</span><span class="label-m ter one grow">${x[1]}</span>`:`<span class="sic2">${icon(x[2],18)}</span><span class="body-m one">${x[0]}</span><span class="label-m ter one grow">${x[1]}</span>`}</button>`).join('');
    if(was)fadeIn(pop,150,8)}
  pop.addEventListener('pointerdown',e=>e.preventDefault());
  pop.addEventListener('click',e=>{const b=e.target.closest('[data-i]');if(!b||!tok)return;const x=tok.items[+b.dataset.i],ins=(tok.sm?'/':'@')+x[0]+' ';ta.value=ta.value.slice(0,tok.start)+ins+ta.value.slice(tok.end);const p=tok.start+ins.length;ta.focus();ta.setSelectionRange(p,p);hidePop();grow();drawSend()});
  function onInput(){grow();drawSend();drawPop();api.save()}
  ta.addEventListener('input',onInput);ta.addEventListener('blur',()=>setTimeout(()=>{if(document.activeElement!==ta)hidePop()},120));
  ta.addEventListener('keydown',e=>{if(e.key==='Enter'&&!e.shiftKey&&matchMedia('(pointer:fine)').matches){e.preventDefault();if(tok&&!pop.hidden){$('.pi',pop).click()}else fire()}if(e.key==='Escape')hidePop()});
  ta.value=th.draft||'';drawChips();drawSend();requestAnimationFrame(grow);
  return api;
}

/* ---------- run settings ---------- */
function openRunSettings(th,composer,isNew){
  const sel=th.sel;let q='',prov='all',showHidden={};
  const changed=()=>{composer.refresh()};
  openSheet(api=>{
    const body=el(`<div class="rsheet"><div class="rhalf" data-half></div><div class="rall" hidden></div></div>`),half=$('.rhalf',body),all=$('.rall',body);
    const choose=(id,memo)=>{const before=model(sel.m),m=model(id);if(before.id!==id){recents=[{m:before.id,eff:sel.eff,fast:sel.fast,ultra:sel.ultra},...recents.filter(r=>r.m!==before.id&&r.m!==id)].slice(0,5)}
      sel.m=id;if(memo)Object.assign(sel,memo);if(m.eff.length&&!m.eff.some(e=>e[0]===sel.eff))sel.eff=m.eff[m.eff.length-1][0];m.tog.includes('fast')||(sel.fast=false);m.tog.includes('ultra')||(sel.ultra=false);
      sel.note=!isNew&&before.p!==m.p?`${PROV[m.p].name} starts a fresh session and reads this thread first.`:'';changed()};
    const tiles=()=>{const f=MODELS.filter(m=>m.fav&&!m.hidden).map(m=>({m:m.id})),out=f.slice(0,5);for(const r of recents){if(out.length>=5)break;if(!out.some(x=>x.m===r.m)&&!model(r.m).hidden)out.push(r)}if(!out.some(x=>x.m===sel.m))out[Math.min(out.length,4)]={m:sel.m,eff:sel.eff};return out};
    let shown=tiles();
    function drawHalf(){
      const m=model(sel.m);
      half.innerHTML=`<div class="sh"><h2 class="title-m grow">${isNew?'New thread':'This thread'}</h2><button class="ib" data-r="more" aria-label="More">${icon('more',22)}</button></div>
      <div class="rsec"><div class="tiles">${shown.map(x=>{const mm=model(x.m),on=x.m===sel.m,e=on?effName(mm,sel.eff):x.eff?effName(mm,x.eff):'';return `<button class="tile tap${on?' on':''}" data-m="${x.m}" aria-pressed="${on}"><span class="row-h">${icon(PROV[mm.p].icon,16)}<span class="grow"></span>${mm.fav?`<span class="tst">${starIcon(true).replace(/20/g,'12')}</span>`:`<span class="label-s">${e}</span>`}</span><span class="label-l one">${mm.name}</span></button>`}).join('')}<button class="tile tap all" data-r="all"><span class="row-h">${icon('cube',16)}<span class="grow"></span>${icon('right',16)}</span><span class="label-l">All models</span></button></div>${sel.note?`<p class="label-m rnote">${icon('info',16)}<span>${sel.note}</span></p>`:''}</div>
      <div class="rsec ln" data-x="eff"></div><div class="rsec ln" data-x="sel"></div><div class="rsec ln" data-x="tog"><div class="lab"></div><div class="togs"></div></div><div class="rsec ln" data-x="acc"><div class="lab label-m">Access</div></div>`;
      const X=k=>$(`[data-x=${k}]`,half);
      if(m.eff.length){X('eff').append(el('<div class="lab label-m">Effort</div>'),segmented(m.eff.map((e,i)=>({v:e[0],l:e[1]})),sel.eff,v=>{sel.eff=v;changed()},{label:'Effort'}))}else X('eff').remove();
      if(m.sel){X('sel').append(el(`<div class="lab label-m">${m.sel.l}</div>`),segmented(m.sel.o.map(o=>({v:o[0],l:o[1]})),sel[m.sel.k],v=>{sel[m.sel.k]=v;changed()},{label:m.sel.l}))}else X('sel').remove();
      if(m.tog.length)m.tog.forEach(t=>{const b=el(`<button class="pilltog" role="switch" aria-checked="${!!sel[t]}">${icon(TOG[t].icon,18)}${TOG[t].l}</button>`);b.onclick=()=>{sel[t]=!sel[t];b.setAttribute('aria-checked',sel[t]);changed()};$('.togs',X('tog')).append(b)});else X('tog').remove();
      X('acc').append(segmented(ACCESS,sel.access,v=>{sel.access=v;changed()},{label:'Access'}));
    }
    function drawAll(){
      const ql=q.toLowerCase(),match=m=>!ql||(m.name+' '+PROV[m.p].name+' '+(m.inst||'')).toLowerCase().includes(ql);
      const row=m=>`<div class="mr tap${m.id===sel.m?' on':''}" data-m="${m.id}" role="button" tabindex="0">${icon(PROV[m.p].icon,18)}<span class="body-m one">${m.name}</span><span class="label-s ter grow one">${[m.inst,m.def?'default':''].filter(Boolean).join(' · ')}</span>${m.id===sel.m?icon('check',18,'cur'):''}<button class="ib st${m.fav?' on':''}" data-star="${m.id}" aria-label="Favourite" aria-pressed="${!!m.fav}">${starIcon(m.fav)}</button></div>`;
      const ps=Object.keys(PROV).filter(p=>prov==='all'||p===prov);
      $('.mlist',all).innerHTML=ps.map(p=>{const ms=MODELS.filter(m=>m.p===p&&match(m)),vis=ms.filter(m=>!m.hidden||ql),hid=ql?[]:ms.filter(m=>m.hidden);if(!vis.length&&!hid.length)return '';
        return `<h3 class="lh label-s">${PROV[p].name}</h3>${vis.map(row).join('')}${hid.length?`<button class="mr hid tap" data-hid="${p}" aria-expanded="${!!showHidden[p]}">${icon('eyeoff',18)}<span class="label-l grow">Hidden <span class="ter">${hid.length}</span></span>${icon('down',18,'chev')}</button>${showHidden[p]?hid.map(row).join(''):''}`:''}`}).join('')||`<div class="nores label-l ter">No model matches “${esc(q)}”</div>`;
      $$('[data-p]',all).forEach(b=>b.classList.toggle('on',b.dataset.p===prov));
    }
    all.innerHTML=`<div class="sh"><button class="ib" data-r="half" aria-label="Back to run settings" style="margin-left:-12px">${icon('back',22)}</button><h2 class="title-m grow">All models</h2></div><div class="pchips hs"><button class="chip" data-p="all">All</button>${Object.keys(PROV).map(p=>`<button class="chip" data-p="${p}">${icon(PROV[p].icon,16)}${PROV[p].name}</button>`).join('')}</div><div class="mlist scroll"></div><div class="mfind"><label>${icon('search',20)}<input placeholder="Find a model" aria-label="Find a model" autocomplete="off" spellcheck="false" enterkeyhint="done"></label></div>`;
    api.onRest=r=>{const f=r==='full';if(f){drawAll();all.hidden=false;fadeIn(all);half.style.visibility='hidden';half.inert=true}else{all.hidden=true;$('input',all).blur();q='';$('input',all).value='';shown=tiles();drawHalf();half.style.visibility='';half.inert=false;fadeIn(half)}};
    $('input',all).addEventListener('input',e=>{q=e.target.value.trim();drawAll();$('.mlist',all).scrollTop=0});
    $('input',all).addEventListener('keydown',e=>{if(e.key==='Enter'&&q){const r=$('.mr[data-m]',all);r&&r.click()}});
    longPress(all,'.mr[data-m]',(n,x,y)=>{const m=model(n.dataset.m);openMenu({left:x-20,top:y,width:40,height:0},[{icon:'star',label:m.fav?'Remove favourite':'Add favourite',run(){m.fav=!m.fav;drawAll()}},{icon:m.hidden?'eye':'eyeoff',label:m.hidden?'Show in lists':'Hide from lists',run(){m.hidden=!m.hidden;drawAll();toast(m.hidden?'Hidden':'Shown',[{label:'Undo',run(){m.hidden=!m.hidden;drawAll()}}])}}],{head:m.name})});
    body.addEventListener('click',e=>{const s=e.target.closest('[data-star]');if(s){const m=model(s.dataset.star);m.fav=!m.fav;drawAll();buzz();return}
      const b=e.target.closest('[data-r],[data-m],[data-p],[data-hid]');if(!b)return;
      if(b.dataset.r==='all')return api.go('full');if(b.dataset.r==='half')return api.go('half');
      if(b.dataset.r==='more')return openMenu(rectOf(b),[{icon:'check',label:'Use as default for new threads',run(){Object.assign(defaults,{m:sel.m,eff:sel.eff,fast:sel.fast,ultra:sel.ultra,access:sel.access});store.set('def',defaults);composer.refresh();toast('Saved as the default')}},{icon:'undo',label:'Reset to default',run(){Object.assign(sel,defaults,{note:''});shown=tiles();drawHalf();api.refit();changed()}}],{align:'end'});
      if(b.dataset.p){prov=b.dataset.p;drawAll();$('.mlist',all).scrollTop=0;return}
      if(b.dataset.hid){showHidden[b.dataset.hid]=!showHidden[b.dataset.hid];drawAll();return}
      if(b.dataset.m){const x=shown.find(s=>s.m===b.dataset.m),full=api.rest==='full';choose(b.dataset.m,!full&&x&&x.eff?{eff:x.eff,fast:!!x.fast,ultra:!!x.ultra}:null);if(full){api.go('half')}else{drawHalf();api.refit()}}});
    drawHalf();return body;
  },{full:true,label:'Run settings'});
}
