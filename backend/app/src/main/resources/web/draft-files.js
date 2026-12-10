'use strict';
(()=>{
 const input=$('attachment'),tray=node('section',undefined,'draft-files');
 tray.setAttribute('aria-label','Выбранные вложения');tray.hidden=true;
 $('composer').insertBefore(tray,$('composer').querySelector('.compose-row'));
 let entries=[];
 const locked=()=>sending||!!pending;
 function sync(){const transfer=new DataTransfer();for(const x of entries)transfer.items.add(x.file);input.files=transfer.files;}
 function dispose(){for(const x of entries)if(x.url)URL.revokeObjectURL(x.url);entries=[];}
 function render(){
  tray.replaceChildren();tray.hidden=!entries.length;$('file-name').textContent='';
  if(!entries.length)return;
  tray.append(node('strong','Вложения · '+entries.length+' / 20'));
  const list=node('div',undefined,'draft-file-list');
  for(const entry of entries){
   const card=node('div',undefined,'draft-file-card');
   if(entry.url){const img=node('img');img.src=entry.url;img.alt=entry.file.name;card.append(img);}
   else card.append(node('span','Файл','draft-file-symbol'));
   const name=node('span',entry.file.name,'draft-file-name');name.title=entry.file.name;
   const remove=btn('×',()=>{
    if(locked())return;if(entry.url)URL.revokeObjectURL(entry.url);
    entries=entries.filter(x=>x!==entry);sync();render();updateComposer();
   },'draft-file-remove');remove.setAttribute('aria-label','Удалить вложение: '+entry.file.name);remove.disabled=locked();
   card.append(name,remove);list.append(card);
  }
  tray.append(list);
 }
 window.mangoAddDraftFiles=files=>{
  if(locked())throw Error('Сначала повторите отправку текущего сообщения');
  if(recording||voiceFile)throw Error('Сначала отправьте или отмените запись');
  if(entries.length+files.length>20)throw Error('Можно прикрепить до 20 файлов');
  if(files.some(f=>!f.size||f.size>100*1024*1024))throw Error('Каждый файл должен быть непустым и не больше 100 МБ');
  entries.push(...files.map(file=>({file,url:/^image\/(png|jpeg|gif|webp)$/i.test(file.type)?URL.createObjectURL(file):null})));
  sync();render();updateComposer();
 };
 window.mangoClearDraftFiles=()=>{dispose();input.value='';render();};
 window.mangoRefreshDraftFiles=render;
 input.onchange=()=>{const added=[...input.files];try{window.mangoAddDraftFiles(added);}catch(e){sync();toast(e.message);}updateComposer();};
 const original=updateComposer;
 updateComposer=()=>{if(!input.files.length&&entries.length){dispose();render();}else if(entries.length)render();original();};
 window.addEventListener('pagehide',dispose);
})();
