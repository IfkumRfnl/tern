// Desktop frame, large text and the costs the page itself can measure. node extra.mjs [outdir]
import {launch,sleep,ROOT} from './cdp.mjs';import path from 'node:path';
const out=process.argv[2]||path.join(ROOT,'shots'),P=await launch();
for(const theme of ['dark','light']){await P.open({w:900,h:920,dpr:1,mobile:false,theme,wait:3300});await P.shot(path.join(out,theme+'-42-desktop-frame.png'))}
const big=`localStorage.setItem('tern.set',JSON.stringify({text:2,code:2}))`;
await P.open({w:360,h:780,keep:true});await P.ev(big+';return 1');
for(const[n,hash]of [['43-large-text-inbox',''],['44-large-text-approval','thread=flaky'],['45-large-text-run-settings','thread=parser']]){await P.open({w:360,h:780,keep:true,hash,wait:hash?900:3300});if(n.includes('run')){await P.tap('[data-c=model]');await sleep(700)}await P.shot(path.join(out,'dark-360-'+n+'.png'));console.log(n,'overflow',await P.ev('return document.documentElement.scrollWidth>innerWidth'))}
await P.open({w:393,h:873,wait:3500});
console.log('open thread, script ms',await P.ev("const r=[];for(let i=0;i<5;i++){const n=document.querySelector('.rw[data-id=flaky] .rowc'),t=performance.now();n.click();document.body.offsetHeight;r.push(+(performance.now()-t).toFixed(1));break}return r"));
await P.open({w:393,h:873,wait:3500});console.log('search keystroke ms',await P.ev("const q=document.querySelector('#q');q.focus();const t=performance.now();q.value='up';q.dispatchEvent(new Event('input'));document.body.offsetHeight;return +(performance.now()-t).toFixed(1)"));
console.log(P.errors);await P.close();
