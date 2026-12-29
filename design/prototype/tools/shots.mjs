// All main states. node shots.mjs [outdir] [width] [themes] [name regex]
import {launch,sleep,ROOT} from './cdp.mjs';import path from 'node:path';import fs from 'node:fs';
const out=process.argv[2]&&process.argv[2]!=='-'?process.argv[2]:path.join(ROOT,'shots'),w=+(process.argv[3]||393),h=w===360?780:873,themes=(process.argv[4]||'dark,light').split(','),only=process.argv[5];
fs.mkdirSync(out,{recursive:true});const P=await launch();
const jump=ms=>P.ev(`const r=Date.now;Date.now=()=>r()+${ms};return 1`);
const streamTo=async ms=>{for(let i=0;i<60;i++){await jump(6000);await sleep(80);if(await P.ev(`return document.querySelector('.strip .sstep')?.textContent==='Writing the reply'`))break}await sleep(ms)};
try{for(const theme of themes){const o={theme,w,h,dpr:2};const S=n=>P.shot(path.join(out,`${theme}-${w===393?'':w+'-'}${n}.png`));
const st={
 async '01-inbox'(){await P.open({...o,wait:3300})},
 async '02-inbox-scrolled'(){await P.open({...o,wait:3300});await P.ev(`document.querySelector('.ilist').scrollTop=9999;return 1`);await P.tap('[data-sec=snoozed]');await sleep(700);await P.ev(`document.querySelector('.ilist').scrollTop=700;return 1`);await sleep(300)},
 async '03-inbox-swipe'(){await P.open({...o,wait:3300});const r=await P.at('.rw[data-id=parser]');await P.swipe(r.x-60,r.y,r.x+60,r.y,10,14,false);await sleep(100)},
 async '04-inbox-menu'(){await P.open({...o,wait:3300});await P.hold('.rw[data-id=queue] .rt');await sleep(300)},
 async '05-scope-menu'(){await P.open({...o,wait:3300});await P.hold('.scopeb');await sleep(300)},
 async '06-search-empty'(){await P.open({...o,wait:3300});await P.tap('#q');await sleep(300)},
 async '07-search'(){await P.open({...o,wait:3300});await P.tap('#q');await P.type('set');await sleep(600)},
 async '08-approval'(){await P.open({...o,hash:'thread=flaky'})},
 async '09-approval-long'(){await P.open({...o,hash:'thread=hooks'});await sleep(350);await P.tap('.req [data-r=allow]');for(let i=0;i<14;i++){await jump(3000);await sleep(90)}await sleep(400)},
 async '10-approval-files'(){await P.open({...o,hash:'thread=hooks'})},
 async '11-question'(){await P.open({...o,hash:'thread=retry'})},
 async '12-question-multi'(){await P.open({...o,hash:'thread=retry'});await sleep(300);await P.tap('[data-o="0"]');await sleep(600);await P.tap('[data-o="1"]');await sleep(700);await P.tap('[data-o="0"]');await sleep(60);await P.tap('[data-o="2"]');await sleep(150)},
 async '13-streaming'(){await P.open({...o,hash:'thread=queue'});await streamTo(2300)},
 async '14-reply'(){await P.open({...o,hash:'thread=queue'});await streamTo(16000);await P.ev(`const s=document.querySelector('.tsc');s.scrollTop=s.scrollHeight*.36;return 1`);await sleep(300)},
 async '15-work-open'(){await P.open({...o,hash:'thread=flaky'});await P.ev(`document.querySelector('.tsc').scrollTop=0;return 1`);await P.tap('[data-act=work]');await sleep(300);await P.tap('[data-act=step]',1);await sleep(400)},
 async '16-running-queued'(){await P.open({...o,hash:'thread=parser'});await P.tap('textarea');await P.type('Also check the error messages for spelling.');await P.tap('.send');await sleep(250);await P.type('Then summarise it for the changelog');await sleep(200)},
 async '17-send-menu'(){await P.open({...o,hash:'thread=parser'});await P.tap('textarea');await P.type('Skip the benchmark');await P.hold('.send');await sleep(300)},
 async '18-effort-menu'(){await P.open({...o,hash:'thread=build'});await P.tap('[data-c=eff]');await sleep(300)},
 async '19-slash'(){await P.open({...o,hash:'thread=build'});await P.tap('textarea');await P.type('/');await sleep(300)},
 async '20-mention'(){await P.open({...o,hash:'thread=build'});await P.tap('textarea');await P.type('Compare with @q');await sleep(300)},
 async '21-run-settings'(){await P.open({...o,hash:'thread=build'});await P.tap('[data-c=model]');await sleep(700)},
 async '22-run-settings-full'(){await P.open({...o,hash:'thread=parser'});await P.tap('[data-c=model]');await sleep(700)},
 async '23-all-models'(){await P.open({...o,hash:'thread=build'});await P.tap('[data-c=model]');await sleep(700);await P.tap('[data-r=all]');await sleep(700)},
 async '24-send-states'(){await P.open({...o,hash:'thread=deps'})},
 async '25-workspace'(){await P.open({...o,hash:'thread=queue'});await P.tap('[data-t=ws]');await sleep(700)},
 async '26-changes'(){await P.open({...o,hash:'thread=queue'});await P.tap('[data-t=ws]');await sleep(700);await P.tap('[data-w=changes]');await sleep(500)},
 async '27-attach'(){await P.open({...o,hash:'thread=build'});await P.tap('[data-c=att]');await sleep(300);await P.tap('.mi',0);await sleep(200);await P.tap('[data-c=att]');await sleep(300);await P.tap('.mi',2);await P.tap('textarea');await P.type('Use these two. The first is the screen we have now, the second is the measurement. Keep the order of the columns and drop the last one, nobody reads it.');await sleep(500)},
 async '28-message-menu'(){await P.open({...o,hash:'thread=build'});await P.hold('.md[data-msg]');await sleep(300)},
 async '29-code-viewer'(){await P.open({...o,hash:'thread=queue'});await streamTo(9000);await P.ev(`const n=document.querySelector('[data-act=expand]');n.click();return 1`);await sleep(500)},
 async '30-pull-requests'(){await P.open({...o,hash:'scope=prs',wait:3200})},
 async '31-pull-request'(){await P.open({...o,hash:'scope=prs'});await P.tap('[data-n="4"]');await sleep(500)},
 async '32-environments'(){await P.open({...o,wait:3300});await P.tap('[data-a=envs]');await sleep(700)},
 async '33-usage-limits'(){await P.open({...o,hash:'screen=usage',wait:2400})},
 async '34-usage-cost'(){await P.open({...o,hash:'screen=usage',wait:2400});await P.tap('.cfoot [data-v=cost]');await sleep(400)},
 async '35-settings'(){await P.open({...o,hash:'screen=settings'})},
 async '36-new-thread'(){await P.open({...o,hash:'screen=new'})},
 async '37-sign-in'(){await P.open({...o,hash:'screen=signin'})},
 async '38-sign-in-code'(){await P.open({...o,hash:'screen=signin'});await P.tap('#si-email');await P.type('mira@example.com');await P.tap('[data-g=code]');await sleep(300);await P.type('418');await sleep(200)},
 async '39-toast'(){await P.open({...o,wait:3300});const r=await P.at('.rw[data-id=gloss]');await P.swipe(r.x-70,r.y,r.x+70,r.y,8);await sleep(700)},
 async '40-back-gesture'(){await P.open({...o,hash:'thread=build',wait:900});await P.swipe(4,400,190,410,12,16,false);await sleep(80)},
 async '41-jump'(){await P.open({...o,hash:'thread=queue'});await streamTo(7000);await P.swipe(200,300,200,640,8,16);await sleep(900)},
};
for(const[n,f]of Object.entries(st)){if(only&&!n.match(only))continue;try{await f();await S(n)}catch(e){console.log('FAIL',theme,n,e.message)}await P.touch('touchCancel').catch(()=>{})}}
}finally{console.log('errors',P.errors,'net',P.requests.filter(r=>!r.startsWith('file:')&&r!=='about:blank'));await P.close()}
