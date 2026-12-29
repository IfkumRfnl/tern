// First look: a handful of states into the scratch folder. node quick.mjs <outdir> [theme] [width]
import {launch,sleep} from './cdp.mjs';import path from 'node:path';
const out=process.argv[2],theme=process.argv[3]||'dark',w=+(process.argv[4]||393),h=w===360?780:873;
const P=await launch(),S=n=>P.shot(path.join(out,`${theme}-${w}-${n}.png`));
try{
  const o={theme,w,h,dpr:1.5};
  await P.open({...o,wait:3400});await S('inbox');
  await P.open({...o,hash:'thread=flaky'});await S('approve');
  await P.open({...o,hash:'thread=queue',wait:26000});await S('stream');await sleep(3500);await S('done');
  await P.open({...o,hash:'thread=retry'});await S('question');
  await P.tap('[data-c=model]');await sleep(700);await S('runset');
  await P.tap('[data-r=all]');await sleep(700);await S('allmodels');
  await P.open({...o,hash:'scope=prs'});await S('prs');
  await P.open({...o,hash:'screen=usage',wait:2400});await S('usage');await P.tap('.cfoot [data-v=cost]');await sleep(300);await S('cost');
  await P.open({...o,hash:'screen=settings'});await S('settings');
  await P.open({...o,hash:'screen=signin'});await S('signin');
  await P.open({...o,hash:'screen=new'});await S('new');
  await P.open(o);await P.tap('[data-a=envs]');await sleep(700);await S('envs');
  await P.open(o);await P.tap('#q');await P.type('up');await sleep(500);await S('search');
}catch(e){console.log(e)}
console.log('errors',P.errors,'requests',P.requests.filter(r=>!r.startsWith('file:')&&r!=='about:blank'));await P.close();
