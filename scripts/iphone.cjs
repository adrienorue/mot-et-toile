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
 const day=new Date().toISOString().slice(0,10);
 const previous=fs.existsSync('previous/list.json')?read('previous/list.json'):[];
 const same=previous[0]?.day===day;
 const keep=previous.slice(0,same?200:180);
 const recent=new Set(previous.map(x=>x.word));
 const fresh=words.filter(w=>!recent.has(w.id));
 const entries=[];
 const seen=new Set(fs.existsSync('previous/history.json')?read('previous/history.json'):[]);
 const candidates=Array.from({length:200-keep.length},()=>take(artworks));
 const images=new Map();
 let cursor=0;
 async function preload(){
   while(cursor<candidates.length){
     const a=candidates[cursor++];
     try{
       const u=new URL(a.imageUrl);
       if(u.protocol!=='https:'||!['images.metmuseum.org','openaccess-cdn.clevelandart.org'].includes(u.hostname))continue;
       const res=await fetch(u,{signal:AbortSignal.timeout(12000),redirect:'error'});
       if(!res.ok)continue;
       const data=Buffer.from(await res.arrayBuffer());
       if(data.length<12000000)images.set(a.id,await sharp(data).resize(1100,760,{fit:'inside'}).png().toBuffer());
     }catch{}
   }
 }
 await Promise.all(Array.from({length:5},preload));
 fs.mkdirSync('web/album',{recursive:true});
 for(let i=1;i<=200-keep.length;i++){
 let a=candidates[i-1],pic=images.get(a.id);
 if(!pic){if(!local.length)local.push(...read(assets+'artworks.json').artworks.filter(a=>a.assetPath));a=take(local);pic=await sharp(assets+a.assetPath).resize(1100,760,{fit:'inside'}).png().toBuffer()}
 const w=take(fresh.filter(w=>!seen.has(w.id+'/'+a.id)));
 if(!w)throw Error('Plus de combinaison disponible');
 fresh.splice(fresh.indexOf(w),1);
 seen.add(w.id+'/'+a.id);
 let {width,height}=await sharp(pic).metadata(),y=0,txt='';
 function group(s,size,n,color,style='normal'){for(let line of lines(s,n)){y+=size*1.22;txt+='<text x="585" y="'+y+'" text-anchor="middle" font-family="DejaVu Serif" font-size="'+size+'" fill="'+color+'" font-style="'+style+'">'+esc(line)+'</text>'}y+=18}
 group(w.kind,31,43,'#795738');group(w.term,68,22,'#251f19');group(w.definition,43,37,'#251f19');group(a.title+' · '+a.artist,31,50,'#615f5b','italic');
 let scale=Math.min(1,670/y),h=Math.ceil(y*scale+84),top=2140-h;
 let panel=Buffer.from('<svg xmlns="http://www.w3.org/2000/svg" width="1170" height="'+h+'"><rect x="60" width="1050" height="'+h+'" fill="#faf7ef"/><g transform="translate(585 34) scale('+scale+') translate(-585 0)">'+txt+'</g></svg>');
 let name=String(i).padStart(2,'0')+'.jpg';
 await sharp({create:{width:1170,height:2532,channels:3,background:'#20231f'}}).composite([{input:pic,left:Math.floor((1170-width)/2),top:Math.max(635,top-height-36)},{input:panel,left:0,top}]).jpeg({quality:92}).toFile('web/album/'+day+'-'+name);
 entries.push({day,file:day+'-'+name,word:w.id,credit:[w.term,w.attribution,w.license,w.sourceUrl,a.title,a.artist,a.sourceUrl].filter(Boolean).join(' — ')})
 }
 for(const x of keep){
   if(!/^\d{4}-\d{2}-\d{2}-\d{2,3}\.jpg$/.test(x.file))throw Error('Nom incorrect');
   fs.copyFileSync('previous/'+x.file,'web/album/'+x.file);entries.push(x)
 }
 fs.writeFileSync('web/album/history.json',JSON.stringify([...seen]));
 fs.writeFileSync('web/album/list.json',JSON.stringify(entries));
 entries.slice(0,20).forEach((x,i)=>{
   let name=String(i+1).padStart(2,'0')+'.jpg';
   fs.copyFileSync('web/album/'+x.file,'web/daily/'+name);refs.push(name+' — '+x.credit)
 });
 fs.writeFileSync('web/daily/sources.txt',refs.join('\n'));fs.copyFileSync('web/daily/01.jpg','web/daily.jpg')
}
run().catch(e=>{console.error(e);process.exit(1)})
