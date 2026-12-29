/* ---------- markdown: split into blocks so a streaming reply only re-renders its last block ---------- */
function mdBlocks(src){
  const L=src.split('\n'),out=[];let i=0;
  while(i<L.length){const l=L[i];
    if(!l.trim()){i++;continue}
    if(l.startsWith('```')){let j=i+1;while(j<L.length&&!L[j].startsWith('```'))j++;out.push({k:'code',info:l.slice(3).trim(),s:L.slice(i+1,j).join('\n'),open:j>=L.length});i=j+1;continue}
    if(l.startsWith('|')){let j=i;while(j<L.length&&L[j].startsWith('|'))j++;out.push({k:'table',s:L.slice(i,j).join('\n')});i=j;continue}
    if(/^#{1,4} /.test(l)){out.push({k:'h',s:l.replace(/^#+ /,'')});i++;continue}
    if(/^(-|\d+\.) /.test(l)){let j=i;while(j<L.length&&(/^(-|\d+\.) /.test(L[j])||/^ {2,}\S/.test(L[j])))j++;out.push({k:'list',s:L.slice(i,j).join('\n')});i=j;continue}
    let j=i;while(j<L.length&&L[j].trim()&&!/^(```|\||#{1,4} |- |\d+\. )/.test(L[j]))j++;if(j===i)j++;out.push({k:'p',s:L.slice(i,j).join(' ')});i=j}
  return out;
}
const inl=s=>esc(s).replace(/`([^`]+)`/g,'<code>$1</code>').replace(/\*\*([^*]+)\*\*/g,'<b>$1</b>').replace(/(^|[^*])\*([^*]+)\*/g,'$1<em>$2</em>').replace(/`([^`]*)$/,'<code>$1</code>').replace(/\*\*([^*]*)$/,'<b>$1</b>');
const KW=/^(val|var|fun|class|internal|private|override|suspend|return|while|true|false|when|is|if|else|for|in|launch|null|object|const|let|export|function|throw|new|import|from|as|of|void|this)$/;
function hl(code){
  return code.replace(/(\/\/[^\n]*)|("(?:[^"\\\n]|\\.)*"?)|(\b\d[\d_.]*\b)|([A-Za-z_]\w*)(\s*\()?|([^A-Za-z_"\d/]+|.)/g,(m,c,s,n,w,p,o)=>{
    if(c)return `<i class="c">${esc(c)}</i>`;if(s)return `<i class="s">${esc(s)}</i>`;if(n)return `<i class="n">${n}</i>`;
    if(w){const tail=p||'';return (KW.test(w)?`<i class="k">${w}</i>`:p&&p[0]==='('?`<i class="f">${w}</i>`:w)+tail}
    return esc(o)});
}
function diffHtml(src){
  const rows=[];let a=0,b=0;const L=src.split('\n');
  for(let i=0;i<L.length;i++){const l=L[i];
    if(l.startsWith('@@')){const m=l.match(/-(\d+).*?\+(\d+)/);if(m){a=+m[1];b=+m[2]}rows.push(`<div class="dl hunk"><u></u><u></u><s></s><span>${esc(l.replace(/^@@[^@]*@@ ?/,'')||l)}</span></div>`);continue}
    if(l[0]==='-'){let j=i,k;while(j<L.length&&L[j][0]==='-')j++;k=j;while(k<L.length&&L[k][0]==='+')k++;
      const D=L.slice(i,j),Ad=L.slice(j,k);const pair=D.map((d,x)=>Ad[x]!=null?words(d.slice(1),Ad[x].slice(1)):[esc(d.slice(1)),null]);
      D.forEach((d,x)=>rows.push(`<div class="dl del"><u>${a++}</u><u></u><s>−</s><span>${pair[x][0]}</span></div>`));
      Ad.forEach((d,x)=>rows.push(`<div class="dl add"><u></u><u>${b++}</u><s>+</s><span>${pair[x]&&pair[x][1]!=null?pair[x][1]:esc(d.slice(1))}</span></div>`));
      i=k-1;continue}
    if(l[0]==='+'){rows.push(`<div class="dl add"><u></u><u>${b++}</u><s>+</s><span>${esc(l.slice(1))}</span></div>`);continue}
    rows.push(`<div class="dl"><u>${a++}</u><u>${b++}</u><s></s><span>${esc(l.slice(1))}</span></div>`)}
  return rows.join('');
}
function words(x,y){
  const tx=x.match(/\s+|\w+|./g)||[],ty=y.match(/\s+|\w+|./g)||[];let p=0;while(p<tx.length&&p<ty.length&&tx[p]===ty[p])p++;
  let q=0;while(q<tx.length-p&&q<ty.length-p&&tx[tx.length-1-q]===ty[ty.length-1-q])q++;
  const same=tx.slice(0,p).join('').trim().length+tx.slice(tx.length-q).join('').trim().length;
  if(same<Math.max(x.trim().length,y.trim().length)*.3)return[esc(x),esc(y)];
  const w=t=>esc(t.slice(0,p).join(''))+(t.length-q>p?`<mark>${esc(t.slice(p,t.length-q).join(''))}</mark>`:'')+esc(t.slice(t.length-q).join(''));
  return[w(tx),w(ty)];
}
function diffCount(s){let a=0,d=0;s.split('\n').forEach(l=>{if(l[0]==='+')a++;else if(l[0]==='-')d++});return[a,d]}
const pm=(a,d)=>`<span class="pm">${a||!d?`<b class="a">+${a}</b>`:''}${d?`<b class="d">−${d}</b>`:''}</span>`;
function blockHtml(b){
  if(b.k==='p')return `<p>${inl(b.s)}</p>`;
  if(b.k==='h')return `<h3>${inl(b.s)}</h3>`;
  if(b.k==='list'){const ord=/^\d/.test(b.s),it=b.s.split(/\n(?=-|\d+\. )/);return `<${ord?'ol':'ul'}>${it.map((x,i)=>`<li><span>${ord?i+1+'.':'•'}</span><div>${inl(x.replace(/^(-|\d+\.)\s?/,''))}</div></li>`).join('')}</${ord?'ol':'ul'}>`}
  if(b.k==='table'){const R=b.s.split('\n').map(r=>r.replace(/^\||\|$/g,'').split('|').map(c=>c.trim()));const al=(R[1]||[]).map(c=>/:$/.test(c));
    const body=R.slice(2);return `<div class="tbl hs"><table><thead><tr>${R[0].map((c,i)=>`<th class="${al[i]?'r':''}">${inl(c)}</th>`).join('')}</tr></thead><tbody>${body.map(r=>`<tr>${r.map((c,i)=>`<td class="${al[i]?'r':''}">${inl(c)}</td>`).join('')}</tr>`).join('')}</tbody></table></div>`}
  if(b.k==='code'){
    const isD=b.info.startsWith('diff'),path=(b.info.match(/path=(\S+)/)||[])[1],n=b.s.split('\n').length;
    if(isD){const[a,d]=diffCount(b.s);return `<figure class="cb diff" data-long="${n>16}"><figcaption>${icon('file',16)}<span class="one grow mono" dir="rtl"><bdi>${esc(path||'')}</bdi></span>${pm(a,d)}<button class="ib" data-act="codecopy" aria-label="Copy diff">${icon('copy',18)}</button></figcaption><div class="hs dwrap"><div class="dbody">${diffHtml(b.s)}</div></div></figure>`}
    const long=n>17;
    return `<figure class="cb${long?' clip':''}"><figcaption><span class="grow">${esc(b.info||'text')}</span><button class="ib" data-act="wrap" aria-label="Wrap lines">${icon('wrap',18)}</button><button class="ib" data-act="codecopy" aria-label="Copy code">${icon('copy',18)}</button></figcaption><div class="hs"><pre>${hl(b.s)}</pre></div>${long?`<button class="more tap" data-act="expand">${icon('expand',16)}${b.open?`${n} lines so far`:`Show all ${n} lines`}</button>`:''}</figure>`}
  return '';
}
