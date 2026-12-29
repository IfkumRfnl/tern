// Minimal DevTools-protocol driver for Edge headless. One browser, throwaway profile.
import {spawn} from 'node:child_process';import fs from 'node:fs';import path from 'node:path';import os from 'node:os';import {fileURLToPath,pathToFileURL} from 'node:url';
export const ROOT=path.join(path.dirname(fileURLToPath(import.meta.url)),'..');
export const URL_=pathToFileURL(path.join(ROOT,'index.html')).href;
export const sleep=ms=>new Promise(r=>setTimeout(r,ms));
export async function launch(){
  const prof=fs.mkdtempSync(path.join(process.env.TERN_SCRATCH||os.tmpdir(),'edge-')),exe='C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
  const p=spawn(exe,['--headless=new','--remote-debugging-port=0','--user-data-dir='+prof,'--no-first-run','--no-default-browser-check','--disable-extensions','--disable-background-networking','--disable-sync','--hide-scrollbars','--touch-events=enabled','about:blank'],{stdio:'ignore'});
  let port;for(let i=0;i<100&&!port;i++){await sleep(100);try{port=fs.readFileSync(path.join(prof,'DevToolsActivePort'),'utf8').split('\n')[0]}catch{}}
  const t=(await (await fetch(`http://127.0.0.1:${port}/json`)).json()).find(x=>x.type==='page');
  const ws=new WebSocket(t.webSocketDebuggerUrl);await new Promise(r=>ws.onopen=r);
  let id=0;const pend=new Map(),errors=[],requests=[];
  ws.onmessage=m=>{const d=JSON.parse(m.data);if(d.id){const q=pend.get(d.id);pend.delete(d.id);d.error?q[1](new Error(d.error.message)):q[0](d.result)}
    else if(d.method==='Runtime.exceptionThrown')errors.push(d.params.exceptionDetails.exception?.description||d.params.exceptionDetails.text);
    else if(d.method==='Runtime.consoleAPICalled'&&['error','warning','assert'].includes(d.params.type))errors.push('console.'+d.params.type+' '+d.params.args.map(a=>a.value||a.description).join(' '));
    else if(d.method==='Log.entryAdded'&&d.params.entry.level==='error')errors.push('log '+d.params.entry.text);
    else if(d.method==='Network.requestWillBeSent'&&!d.params.request.url.startsWith('data:'))requests.push(d.params.request.url)};
  const send=(method,params={})=>new Promise((a,b)=>{const i=++id;pend.set(i,[a,b]);ws.send(JSON.stringify({id:i,method,params}))});
  for(const x of ['Runtime','Page','Log','Network'])await send(x+'.enable');
  const ev=async s=>{const r=await send('Runtime.evaluate',{expression:`(()=>{${s.includes('return')?s:'return '+s}})()`,returnByValue:true,awaitPromise:true});if(r.exceptionDetails)throw new Error(r.exceptionDetails.exception?.description||r.exceptionDetails.text);return r.result.value};
  const P={send,ev,errors,requests,w:393,h:873,
    async open(o={}){P.w=o.w||393;P.h=o.h||873;await send('Emulation.setDeviceMetricsOverride',{width:P.w,height:P.h,deviceScaleFactor:o.dpr||2,mobile:o.mobile!==false});await send('Emulation.setTouchEmulationEnabled',{enabled:o.mobile!==false,maxTouchPoints:1});
      await send('Emulation.setEmulatedMedia',{features:[{name:'prefers-color-scheme',value:o.theme||'dark'},{name:'prefers-reduced-motion',value:o.reduce?'reduce':'no-preference'}]});
      if(P.ns)await send('Page.removeScriptToEvaluateOnNewDocument',{identifier:P.ns});P.ns=o.keep?null:(await send('Page.addScriptToEvaluateOnNewDocument',{source:'try{localStorage.clear()}catch(e){}'})).identifier;await send('Page.navigate',{url:'about:blank'});await sleep(80);await send('Page.navigate',{url:URL_+(o.hash?'#'+o.hash:'')});await sleep(o.wait||700);await ev('document.fonts.ready.then(()=>1)')},
    async shot(name){const r=await send('Page.captureScreenshot',{format:'png'});fs.writeFileSync(path.isAbsolute(name)?name:path.join(ROOT,'shots',name),Buffer.from(r.data,'base64'))},
    async at(sel,i=0){const r=await ev(`const n=[...document.querySelectorAll(${JSON.stringify(sel)})].filter(n=>{const r=n.getBoundingClientRect();return r.width&&r.height})[${i}];if(!n)return null;const r=n.getBoundingClientRect();return {x:r.left+r.width/2,y:r.top+r.height/2,l:r.left,t:r.top,w:r.width,h:r.height}`);if(!r)throw new Error('no element '+sel);return r},
    async touch(type,x,y){await send('Input.dispatchTouchEvent',{type,touchPoints:type==='touchEnd'||type==='touchCancel'?[]:[{x,y,id:1}]})},
    async tapXY(x,y,hold=0){await P.touch('touchStart',x,y);if(hold)await sleep(hold);await P.touch('touchEnd');await sleep(60)},
    async tap(sel,i=0,hold=0){const r=await P.at(sel,i);await P.tapXY(r.x,r.y,hold)},
    async hold(sel,i=0){await P.tap(sel,i,620)},
    async swipe(x1,y1,x2,y2,steps=10,dt=14,end=true){await P.touch('touchStart',x1,y1);for(let k=1;k<=steps;k++){await P.touch('touchMove',x1+(x2-x1)*k/steps,y1+(y2-y1)*k/steps);await sleep(dt)}if(end){await P.touch('touchEnd');await sleep(60)}},
    async mouse(type,x,y,b='left'){await send('Input.dispatchMouseEvent',{type,x,y,button:b,buttons:type==='mouseReleased'?0:1,clickCount:1})},
    async click(sel,i=0){const r=await P.at(sel,i);await P.mouse('mousePressed',r.x,r.y);await P.mouse('mouseReleased',r.x,r.y);await sleep(60)},
    async type(t){await send('Input.insertText',{text:t});await sleep(60)},
    async close(){try{await send('Browser.close')}catch{}ws.close();await sleep(600);try{p.kill()}catch{};for(let i=0;i<5;i++){try{fs.rmSync(prof,{recursive:true,force:true});break}catch{await sleep(400)}}}};
  return P;
}
