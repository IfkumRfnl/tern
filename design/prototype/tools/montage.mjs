// Contact sheet for reviewing: node montage.mjs <dir> <outfile> <regex> [cols] [cellwidth]
import {launch,sleep} from './cdp.mjs';import fs from 'node:fs';import path from 'node:path';import {pathToFileURL} from 'node:url';
const [dir,out,re,cols='4',cw='393']=process.argv.slice(2);const f=fs.readdirSync(dir).filter(x=>x.endsWith('.png')&&x.match(re)).sort();
const html=path.join(dir,'_m.html');fs.writeFileSync(html,`<body style="margin:0;background:#777;display:grid;grid-template-columns:repeat(${cols},${cw}px);gap:10px;padding:10px;width:max-content">${f.map(x=>`<img src="${x}" style="width:${cw}px;display:block">`).join('')}`);
const P=await launch();const W=cols*(+cw+10)+10;
await P.send('Emulation.setDeviceMetricsOverride',{width:W,height:900,deviceScaleFactor:1,mobile:false});await P.send('Page.navigate',{url:pathToFileURL(html).href});await sleep(1200);
const H=await P.ev('document.documentElement.scrollHeight');const r=await P.send('Page.captureScreenshot',{format:'png',captureBeyondViewport:true,clip:{x:0,y:0,width:W,height:H,scale:1}});fs.writeFileSync(out,Buffer.from(r.data,'base64'));fs.rmSync(html);await P.close();console.log(f.length,W,H);
