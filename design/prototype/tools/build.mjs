// Builds design/prototype/index.html from src. No dependencies: tools/toolchain/node/node.exe design/prototype/tools/build.mjs
import fs from 'node:fs';import path from 'node:path';import {fileURLToPath} from 'node:url';
const here=path.dirname(fileURLToPath(import.meta.url)),root=path.join(here,'..'),src=f=>fs.readFileSync(path.join(root,'src',f),'utf8');
const font=f=>fs.readFileSync(path.join(root,'../../assets/fonts',f)).toString('base64');
const css=[src('tokens.css').replaceAll('/*LIGHT*/',()=>src('light.css').trimEnd()),src('base.css'),src('app.css')].join('\n');
const js=['icons.js','core.js','data.js','markdown.js','inbox.js','thread.js','composer.js','screens.js','main.js'].map(src).join('\n');
const favicon='data:image/svg+xml;base64,'+Buffer.from(fs.readFileSync(path.join(root,'../../assets/icon.svg'),'utf8').replace('currentColor','#4C7DFF').replace('stroke-width="1"','stroke-width="1.8"')).toString('base64');
const html=`<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover,interactive-widget=resizes-content">
<meta name="theme-color" content="#0A0A0B"><meta name="color-scheme" content="dark light"><meta name="referrer" content="no-referrer">
<title>Tern Code prototype</title><link rel="icon" href="${favicon}">
<style>
${css}
@font-face{font-family:"Geist";font-weight:100 900;font-display:block;src:url(data:font/ttf;base64,${font('Geist-Variable.ttf')}) format("truetype")}
@font-face{font-family:"Iosevka";font-weight:100 500;font-display:block;size-adjust:108%;src:url(data:font/ttf;base64,${font('IosevkaFixed-Regular-subset.ttf')}) format("truetype")}
@font-face{font-family:"Iosevka";font-weight:600 900;font-display:block;size-adjust:108%;src:url(data:font/ttf;base64,${font('IosevkaFixed-SemiBold-subset.ttf')}) format("truetype")}
</style></head>
<body><div id="stage"><div id="device">
<div id="statusbar"><span>9:41</span><i></i></div>
<div id="screens"></div><div id="edge"></div><div id="overlays"></div><div id="toast"></div><div id="gesture"></div>
</div></div>
<script>(()=>{"use strict";
${js.replaceAll('</script','<\\/script')}
})()</script></body></html>
`;
fs.writeFileSync(path.join(root,'index.html'),html);
console.log('index.html',(Buffer.byteLength(html)/1024/1024).toFixed(3),'MB',/https?:\/\/(?!www\.w3\.org)/.test(html.replace(/base64,[A-Za-z0-9+/=]+/g,''))?'WARNING: has a URL':'no URLs');
