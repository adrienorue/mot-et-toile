import {archive} from './zip.js';

const byId=id=>document.getElementById(id);
const count=byId('batch-count'), prepare=byId('batch-prepare'), save=byId('batch-save');
const reset=byId('batch-reset'), note=byId('batch-note'), stock=byId('batch-stock');
const key='mot-toile.downloads.v1';
let rows=[], pending=null, busy=false;
const memory={words:[],art:[]};
let persistent=true;
function history(){
  try{return JSON.parse(localStorage.getItem(key)) || memory}
  catch{persistent=false;return memory}
}
// The first credit field is the displayed term, including for older albums.
function termKey(item){
  return 'term:'+item.credit.split(' — ')[0].normalize('NFC').trim().toLocaleLowerCase('fr').replaceAll('’',"'");
}
function remember(entries,clear=false){
  const old=clear?{words:[],art:[]}:history();
  memory.words=[...new Set([...old.words,...entries.flatMap(x=>[x.word,termKey(x)])])];
  memory.art=[...new Set([...old.art,...entries.map(x=>x.artwork)])];
  try{localStorage.setItem(key,JSON.stringify(memory))}catch{persistent=false}
}
function available(){
  const old=history(), words=new Set(old.words), art=new Set(old.art);
  return rows.filter(x=>!words.has(x.word)&&!words.has(termKey(x))&&!art.has(x.artwork));
}
function discard(){
  if(pending)URL.revokeObjectURL(pending.url);
  pending=null;
  save.hidden=true;
  save.removeAttribute('href');
}
function refresh(){
  const n=available().length;
  stock.textContent=(n===0?'Aucun fond inédit disponible. Attends le prochain renouvellement ou efface l’historique des lots.':
    n===1?'Un fond inédit disponible.':n+' fonds disponibles sans répétition.')+
    (persistent?'':' Historique temporaire, perdu à la fermeture de cette page.');
  count.max=n;
  if(n&&Number(count.value)>n)count.value=n;
  prepare.disabled=busy||!n;
  reset.disabled=busy||!history().words.length;
  count.disabled=busy||!n;
}
async function build(){
  if(busy||!count.reportValidity())return;
  discard();
  const pool=available(), selected=[];
  for(let i=0;i<Number(count.value)&&pool.length;i++){
    const [item]=pool.splice(Math.floor(Math.random()*pool.length),1);
    selected.push(item);
    for(let j=pool.length-1;j>=0;j--)
      if(pool[j].word===item.word||termKey(pool[j])===termKey(item)||pool[j].artwork===item.artwork)pool.splice(j,1);
  }
  if(selected.length!==Number(count.value)){
    note.textContent='Il reste '+selected.length+' fonds distincts. Réduis la quantité.';
    refresh();return;
  }
  busy=true;refresh();
  const abort=new AbortController();
  try{
    const files=[],credits=[];
    let next=0,done=0;
    note.textContent='Préparation du lot…';
    async function worker(){
      while(next<selected.length&&!abort.signal.aborted){
        const i=next++,item=selected[i];
        const response=await fetch('album/'+item.file,{signal:abort.signal});
        if(!response.ok)throw Error();
        const blob=await response.blob();
        if(blob.type!=='image/jpeg'||!blob.size)throw Error();
        const name=String(i+1).padStart(3,'0')+'.jpg';
        files[i]=[name,blob];
        credits[i]=name+' '+item.credit;
        if(!abort.signal.aborted)note.textContent=(++done)+' sur '+selected.length;
      }
    }
    await Promise.all(Array.from({length:4},worker));
    files.push(['sources.txt',new Blob([credits.join('\n')])]);
    const zip=await archive(files);
    pending={selected,url:URL.createObjectURL(zip)};
    save.href=pending.url;
    save.download='mot-et-toile-'+selected.length+'.zip';
    save.hidden=false;
    note.textContent='Lot prêt ('+(zip.size/1048576).toFixed(1).replace('.',',')+' Mo).';
    save.focus();
  }catch{
    abort.abort();
    note.textContent='Téléchargement interrompu. Recharge la page et réessaie. Aucun fond de ce lot n’a été décompté.';
  }finally{busy=false;refresh()}
}
save.addEventListener('click',event=>{
  const pool=new Set(available());
  if(!pending||pending.selected.some(x=>!pool.has(x))){
    event.preventDefault();discard();refresh();
    note.textContent='La sélection a changé. Prépare un nouveau lot.';return;
  }
  remember(pending.selected);
  note.textContent='Téléchargement lancé. Tu peux préparer un autre lot.';
  const url=pending.url;
  pending=null;
  setTimeout(()=>URL.revokeObjectURL(url),120000);
  setTimeout(()=>{if(!pending)save.hidden=true},0);
  refresh();
});
prepare.onclick=build;
count.oninput=()=>{discard();note.textContent=''};
reset.onclick=()=>{
  if(!confirm('Autoriser de nouveau les mots et tableaux des lots précédents sur ce navigateur ?'))return;
  remember([],true);discard();refresh();note.textContent='Historique des lots effacé.';
};
window.addEventListener('storage',e=>{if(e.key===key&&rows.length)refresh()});
window.addEventListener('pageshow',()=>{if(rows.length)refresh()});
try{
  const response=await fetch('album/list.json',{cache:'no-cache'});
  const data=await response.json();
  if(!data.length||data.some(x=>!x.word||!x.artwork||!/^\d{4}-\d{2}-\d{2}-\d{2,3}\.jpg$/.test(x.file)))throw Error();
  rows=data;
  for(const a of document.querySelectorAll('a[href$="album.zip"],a[href$="daily.zip"]')){
    a.addEventListener('click',()=>{remember(a.href.endsWith('daily.zip')?rows.slice(0,20):rows);refresh()});
  }
  refresh();
  count.value=Math.min(20,available().length)||1;
}catch{
  stock.textContent='La sélection est indisponible. Réessaie dans quelques instants.';
}
