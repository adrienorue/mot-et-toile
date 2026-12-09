const fs=require('fs'), sharp=require('sharp'), {execFileSync}=require('child_process');
const read=p=>JSON.parse(fs.readFileSync(p)), assets='app/src/main/assets/';
const {words,artworks}=read('catalog/latest.json');
const local=read(assets+'artworks.json').artworks.filter(a=>a.assetPath);
let seed=Number(new Date().toISOString().slice(0,10).replaceAll('-',''));
function take(list){seed=(Math.imul(seed,1664525)+1013904223)>>>0;return list.splice(seed%list.length,1)[0]}
const esc=s=>s.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;');
function lines(s,n){let out=[''];for(let w of s.split(/\s+/)){let i=out.length-1;if(out[i]&&out[i].length+w.length>=n)out.push(w);else out[i]=(out[i]+' '+w).trim()}return out}
async function run(){
 fs.mkdirSync('web/daily',{recursive:true});let refs=[];
 for(let i=1;i<=12;i++){
 let w=take(words),a=take(artworks),pic;
 try{
 if(!/^https:\/\/(images.metmuseum.org|openaccess-cdn.clevelandart.org)\//.test(a.imageUrl))throw Error();
 pic=await sharp(execFileSync('curl',['-fsS','--max-time','10','--max-filesize','12000000',a.imageUrl],{maxBuffer:13000000})).resize(1100,760,{fit:'inside'}).png().toBuffer()
 }catch{a=take(local);pic=await sharp(assets+a.assetPath).resize(1100,760,{fit:'inside'}).png().toBuffer()}
 let {width,height}=await sharp(pic).metadata(),y=0,txt='';
 function group(s,size,n,color,style='normal'){for(let line of lines(s,n)){y+=size*1.22;txt+='<text x="585" y="'+y+'" text-anchor="middle" font-family="DejaVu Serif" font-size="'+size+'" fill="'+color+'" font-style="'+style+'">'+esc(line)+'</text>'}y+=18}
 group(w.kind,31,43,'#795738');group(w.term,68,22,'#251f19');group(w.definition,43,37,'#251f19');group(a.title+' · '+a.artist,31,50,'#615f5b','italic');
 let scale=Math.min(1,670/y),h=Math.ceil(y*scale+84),top=2140-h;
 let panel=Buffer.from('<svg xmlns="http://www.w3.org/2000/svg" width="1170" height="'+h+'"><rect x="60" width="1050" height="'+h+'" fill="#faf7ef"/><g transform="translate(585 34) scale('+scale+') translate(-585 0)">'+txt+'</g></svg>');
 let name=String(i).padStart(2,'0')+'.jpg';
 await sharp({create:{width:1170,height:2532,channels:3,background:'#20231f'}}).composite([{input:pic,left:Math.floor((1170-width)/2),top:Math.max(635,top-height-36)},{input:panel,left:0,top}]).jpeg({quality:92}).toFile('web/daily/'+name);
 refs.push([name,w.term,w.attribution,w.license,w.sourceUrl,a.title,a.artist,a.sourceUrl].filter(Boolean).join(' — '))
 }
 fs.writeFileSync('web/daily/sources.txt',refs.join('\n'));fs.copyFileSync('web/daily/01.jpg','web/daily.jpg')
}
run().catch(e=>{console.error(e);process.exit(1)})
