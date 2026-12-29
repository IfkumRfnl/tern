/* ---------- start ---------- */
applyTheme();
rootScreen(inboxEl);
renderInbox();
// cached list first, then the hairline while the server catches up
setTimeout(()=>syncLine(1900,()=>{const t=thread('gloss');t.t=now()-40e3;t.second='Done. 22 links added';t.unread=true;threadMoved(t)}),500);
['queue','parser','onboard'].forEach(id=>{const t=thread(id),R={th:t,q:t.script.slice(),cur:null,t:0};runs.set(id,R)});
// the jump button sits above a dock whose height changes
const dockRO=new ResizeObserver(es=>es.forEach(e=>{const s=e.target.closest('.screen');s&&s.style.setProperty('--dockh',e.target.offsetHeight+'px')}));
new MutationObserver(ms=>ms.forEach(m=>m.addedNodes.forEach(n=>{const d=n.querySelector&&n.querySelector('[data-dock]');d&&dockRO.observe(d)}))).observe(screensEl,{childList:true});
addEventListener('contextmenu',e=>{if(!e.target.closest('input,textarea,.seltext,.vpre'))e.preventDefault()});
// shots and tests may open a state directly: #thread=queue, #screen=usage
(function(){const h=location.hash.slice(1);if(!h)return;const[k,v]=h.split('=');history.replaceState({sid,d:0},'',location.pathname+location.search);
  if(k==='thread')openThread(thread(v));if(k==='screen')({usage:openUsage,settings:openSettings,signin:openSignIn,new:openNewThread})[v]();if(k==='scope')setScope(v)})();
