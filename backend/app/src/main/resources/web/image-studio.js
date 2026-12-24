'use strict';
// A private, server-backed library. Choosing a sticker only adds a draft attachment.
(() => {
 const MAX_FILE=10*1024*1024;
 let owner=null,state=null,redraw=null,refreshLibrary=null,ready=false,checkedAt=0,checking=null;
 const aiEntries=[];
 function setReady(value){ready=value;for(const entry of aiEntries)entry.hidden=!value;redraw?.();}
 function reset(){
  if(state?.preview)URL.revokeObjectURL(state.preview);
  owner=null;state=null;redraw=null;refreshLibrary=null;checkedAt=0;checking=null;setReady(false);
 }
 window.mangoClearImageStudio=reset;
 function current(){
  if(owner!==me?.id){reset();owner=me?.id;state={file:null,preview:null,title:'',prompt:'',busy:false,generating:false,error:'',notice:'',request:null};}
  return state;
 }
 window.mangoCheckImageAI=function(force=false){
  if(!me){setReady(false);return Promise.resolve(false);}
  current();
  if(checking)return checking;
  if(!force&&Date.now()-checkedAt<30000)return Promise.resolve(ready);
  const version=epoch;
  const request=api('/ai/images/status').then(result=>{
   if(version===epoch)setReady(result.enabled===true);
   return version===epoch&&result.enabled===true;
  }).catch(()=>{if(version===epoch)setReady(false);return false;}).finally(()=>{
   if(checking===request){checking=null;checkedAt=Date.now();}
  });
  checking=request;return request;
 };
 function bytes(encoded){
  if(typeof encoded!=='string'||encoded.length>14000000)throw Error('Изображение превышает допустимый размер');
  try{return Uint8Array.from(atob(encoded),c=>c.charCodeAt(0));}catch{throw Error('Не удалось прочитать изображение');}
 }
 function base64(file){return new Promise((resolve,reject)=>{
  const reader=new FileReader();reader.onload=()=>resolve(String(reader.result).split(',')[1]);reader.onerror=()=>reject(Error('Не удалось прочитать файл'));reader.readAsDataURL(file);
 });}
 function choose(s,file,title=''){
  if(!file||!['image/png','image/jpeg','image/gif'].includes(file.type)||file.size>MAX_FILE||!file.size)throw Error('Выберите PNG, JPEG или GIF размером до 10 МБ');
  if(s.preview)URL.revokeObjectURL(s.preview);
  s.file=file;s.preview=URL.createObjectURL(file);s.request=null;
  if(title)s.title=title;else if(!s.title.trim())s.title=file.name.replace(/\.[^.]+$/,'').slice(0,64);
  s.notice='';s.error='';redraw?.();
 }
 function icon(path){
  const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.setAttribute('viewBox','0 0 24 24');svg.setAttribute('fill','none');svg.setAttribute('stroke','currentColor');svg.setAttribute('stroke-width','1.7');svg.setAttribute('stroke-linecap','round');svg.setAttribute('stroke-linejoin','round');svg.setAttribute('aria-hidden','true');
  const p=document.createElementNS(svg.namespaceURI,'path');p.setAttribute('d',path);svg.append(p);return svg;
 }
 const photoIcon='M3 3h18v18H3zM3 16l6-6 5 5 3-3 4 4M15 7h.01';
 async function attachSticker(item,target,live){
   if(!target||selected?.id!==target)throw Error('Откройте нужный чат и выберите стикер снова');
   if(sending||pending||recording||voiceFile)throw Error('Сначала завершите отправку или запись голосового сообщения');
   const result=await api('/stickers/'+encodeURIComponent(item.id)+'/image');
   if(!live()||selected?.id!==target)return false;
   if(sending||pending||recording||voiceFile)throw Error('Сначала завершите отправку или запись голосового сообщения');
   const files=[...$('attachment').files];if(files.length>=20)throw Error('В сообщении уже 20 вложений');
   if(!['image/png','image/jpeg','image/gif'].includes(result.mimeType))throw Error('Неизвестный формат стикера');
   const data=bytes(result.image),extension=result.mimeType.split('/')[1];
   window.mangoAddDraftFiles([new File([data],'mango-sticker.'+extension,{type:result.mimeType})]);
   return true;
 }
 window.mangoStickerGrid=async(grid,live,done)=>{
  const target=selected?.id;
  try{
   const result=await api('/stickers');
   if(!live())return;
   const queue=result.items.slice(0,30).map(item=>{
    const thumb=node('img'),choice=btn('',async()=>{if(await attachSticker(item,target,live))done()});
    thumb.alt=item.title;choice.title=item.title;choice.append(thumb);grid.append(choice);
    return {item,thumb};
   });
   async function load(){
    while(queue.length&&live()){
     const {item,thumb}=queue.shift();
     try{
      const data=await api('/stickers/'+encodeURIComponent(item.id)+'/image?thumbnail=true');
      if(live()&&typeof data.image==='string'&&data.image.length<1000000)thumb.src='data:image/png;base64,'+data.image;
     }catch{ /* Text alternative remains available. */ }
    }
   }
   await Promise.all([load(),load(),load()]);
  }catch(e){if(live())grid.replaceChildren(node('p',e.message))}
 };
 window.mangoOpenStickers=function(focusAI=false){
  if(!me)return;
  const s=current(),version=epoch,target=selected?.id;
  const root=modal('Стикеры'),dialog=$('modal');dialog.classList.add('image-studio-modal');root.classList.add('sticker-studio');
  const urls=new Set();let disposed=false,listRun=0;
  const live=()=>!disposed&&state===s&&epoch===version;
  const heading=node('div',undefined,'sticker-heading'),symbol=node('span',undefined,'sticker-symbol'),titles=node('div'),count=node('span','0','sticker-count');
  symbol.append(icon(photoIcon));titles.append(node('h3','Мои стикеры'),node('p','Ваш набор для любого настроения'));heading.append(symbol,titles,count);root.append(heading);
  const error=node('p',undefined,'error'),notice=node('p',undefined,'sticker-notice'),loading=node('p','Загружаем ваш набор…','muted'),grid=node('div',undefined,'sticker-library');
  error.setAttribute('role','alert');notice.setAttribute('role','status');loading.setAttribute('role','status');
  const reload=btn('Обновить набор',()=>load());reload.classList.add('sticker-reload');reload.hidden=true;root.append(error,notice,loading,grid,reload);
  const form=node('form',undefined,'sticker-create');form.append(node('h3','Добавить стикер'));
  const upload=node('label',undefined,'sticker-upload'),uploadArt=node('span',undefined,'sticker-upload-art'),uploadName=node('strong','Выбрать картинку'),uploadHelp=node('span','PNG, JPEG или GIF · до 10 МБ'),fileInput=node('input');
  fileInput.type='file';fileInput.accept='image/png,image/jpeg,image/gif';fileInput.setAttribute('aria-label','Картинка стикера');uploadArt.append(icon('M12 16V3m-6 6 6-6 6 6M4 15v6h16v-6'));upload.append(uploadArt,uploadName,uploadHelp,fileInput);
  const titleLabel=node('label','Название стикера'),title=node('input');title.required=true;title.maxLength=64;title.placeholder='Например, отличное настроение';title.value=s.title;titleLabel.append(title);
  const add=node('button','Добавить в мои стикеры','sticker-primary');add.type='submit';
  form.append(upload,titleLabel,add,node('p','В чат ничего не отправится до нажатия «Отправить».','muted'));root.append(form);
  const ai=node('section',undefined,'sticker-ai');ai.hidden=!ready;
  ai.append(node('h3','Стикер с ИИ'),node('p','Опишите персонажа, эмоцию и стиль. Готовую картинку можно добавить в ваш набор.','muted'));
  const aiForm=node('form'),promptLabel=node('label','Описание стикера'),prompt=node('textarea');prompt.rows=3;prompt.minLength=3;prompt.maxLength=1500;prompt.required=true;prompt.value=s.prompt;promptLabel.append(prompt);
  const generate=node('button','Сгенерировать стикер','sticker-primary');generate.type='submit';
  aiForm.append(promptLabel,generate,node('p','Провайдер ИИ получит только описание, без переписки. До 5 запросов за 24 часа вместе с подарками; неудачные запросы тоже учитываются.','small muted'));ai.append(aiForm);root.append(ai);
  let shown=null;
  function draw(){
   if(!live())return;
   const busy=s.busy||s.generating;fileInput.disabled=busy;title.disabled=busy;prompt.disabled=busy;aiForm.setAttribute('aria-busy',String(s.generating));
   title.value=s.title;add.disabled=busy||!s.file||!s.title.trim();add.textContent=s.busy?'Добавляем…':'Добавить в мои стикеры';
   generate.disabled=busy||!ready||s.prompt.trim().length<3;generate.textContent=s.generating?'Создаём стикер…':'Сгенерировать стикер';
   ai.hidden=!ready;error.textContent=s.error;error.hidden=!s.error;
   notice.textContent=s.generating?'Создаём стикер. Это может занять несколько минут. Можно закрыть окно и вернуться.':s.notice;notice.hidden=!notice.textContent;
   uploadName.textContent=s.file?s.file.name:'Выбрать картинку';uploadHelp.textContent=s.file?(s.file.size/1024/1024).toFixed(2)+' МБ · Нажмите, чтобы заменить':'PNG, JPEG или GIF · до 10 МБ';
   if(shown!==s.preview){shown=s.preview;uploadArt.replaceChildren();if(shown){const image=node('img');image.src=shown;image.alt='Предпросмотр стикера';uploadArt.append(image);}else uploadArt.append(icon('M12 16V3m-6 6 6-6 6 6M4 15v6h16v-6'));}
  }
  redraw=draw;
  fileInput.onchange=()=>{try{if(fileInput.files[0])choose(s,fileInput.files[0]);}catch(e){s.error=e.message;fileInput.value='';draw();}};
  title.oninput=()=>{s.title=title.value;s.request=null;draw();};prompt.oninput=()=>{s.prompt=prompt.value;draw();};
  async function attach(item){
   if(!await attachSticker(item,target,live))return;
   dialog.close();$('message-text').focus();toast('Стикер добавлен в черновик. Нажмите «Отправить», когда будете готовы.');
  }
  async function load(){
   const run=++listRun;loading.hidden=false;loading.textContent='Загружаем ваш набор…';reload.hidden=true;
   try{
    const result=await api('/stickers');if(!live()||run!==listRun)return;
    for(const url of urls)URL.revokeObjectURL(url);urls.clear();grid.replaceChildren();count.textContent=String(result.items.length);
    loading.textContent=result.items.length?'':'Здесь будет ваш первый стикер. Добавьте картинку ниже.';loading.hidden=!!result.items.length;
    const queue=[];
    for(const item of result.items){
     const card=node('article'),pick=btn('',()=>attach(item),'sticker-pick'),image=node('img'),label=node('span',item.title);
     image.alt='';pick.setAttribute('aria-label','Выбрать: '+item.title);pick.append(image,label);
     const remove=btn('',async()=>{
      if(!confirm('Удалить стикер «'+item.title+'» из вашего набора?'))return;
      await api('/stickers/'+encodeURIComponent(item.id),undefined,'DELETE');if(!live())return;
      s.notice='Стикер удалён из набора. Отправленные сообщения сохранены.';draw();await load();
     },'sticker-remove');remove.setAttribute('aria-label','Удалить стикер '+item.title);remove.append(icon('M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7m4-7v7'));
     card.append(pick,remove);grid.append(card);queue.push({item,image,card});
    }
    // Small thumbnails, with bounded concurrency; originals load only on selection.
    async function worker(){while(queue.length&&live()&&run===listRun){const entry=queue.shift();try{
     const data=await api('/stickers/'+encodeURIComponent(entry.item.id)+'/image?thumbnail=true');if(!live()||run!==listRun)return;
     const url=URL.createObjectURL(new Blob([bytes(data.image)],{type:'image/png'}));urls.add(url);entry.image.src=url;
    }catch{if(live()&&run===listRun){entry.image.alt='Предпросмотр недоступен';reload.hidden=false;}}}}
    await Promise.all([worker(),worker(),worker(),worker()]);
   }catch(e){if(live()&&run===listRun){loading.textContent=e.message;reload.hidden=false;}}
  }
  form.onsubmit=async event=>{
   event.preventDefault();if(s.busy||s.generating||!s.file||!s.title.trim()||!form.reportValidity())return;
   s.busy=true;s.error='';draw();
   try{
    if(!s.request)s.request={id:crypto.randomUUID(),title:s.title.trim(),image:await base64(s.file)};
    if(state!==s||epoch!==version)return;
    await api('/stickers',s.request);if(state!==s||epoch!==version)return;
    if(s.preview)URL.revokeObjectURL(s.preview);s.file=null;s.preview=null;s.title='';s.request=null;
    s.notice='Стикер добавлен. Выберите его в наборе, чтобы прикрепить к сообщению.';
    if(live())fileInput.value='';
    await refreshLibrary?.();
   }catch(e){if(state===s&&epoch===version)s.error=e.message;}
   finally{if(state===s&&epoch===version){s.busy=false;redraw?.();}}
  };
  aiForm.onsubmit=async event=>{
   event.preventDefault();if(s.busy||s.generating||!ready||!aiForm.reportValidity()||s.prompt.trim().length<3)return;
   s.generating=true;s.error='';draw();
   try{
    const result=await api('/ai/images',{id:crypto.randomUUID(),prompt:s.prompt.trim()});if(state!==s||epoch!==version)return;
    const data=bytes(result?.image);
    if(data.length<24||![137,80,78,71,13,10,26,10].every((v,i)=>data[i]===v))throw Error('ИИ вернул некорректный PNG');
    const header=new DataView(data.buffer),width=header.getUint32(16),height=header.getUint32(20);
    if(width<1||height<1||width>2048||height>2048)throw Error('Изображение превышает допустимый размер');
    choose(s,new File([data],'mango-ai-sticker.png',{type:'image/png'}),'Стикер с ИИ');
    s.notice='Стикер готов. Нажмите «Добавить в мои стикеры», чтобы сохранить его в наборе.';
    if(live())form.scrollIntoView({block:'nearest'});
   }catch(e){if(state===s&&epoch===version){s.error=e.message+' Новый запуск расходует ещё один запрос из лимита.';if(e.status===503)void window.mangoCheckImageAI(true);}}
   finally{if(state===s&&epoch===version){s.generating=false;redraw?.();if(live()&&s.error)error.scrollIntoView({block:'nearest'});}}
  };
  function dispose(){
   disposed=true;listRun++;for(const url of urls)URL.revokeObjectURL(url);urls.clear();
   if(redraw===draw)redraw=null;if(refreshLibrary===load)refreshLibrary=null;dialog.classList.remove('image-studio-modal');root.classList.remove('sticker-studio');dialog.removeEventListener('close',onClose);
   if(window.mangoDisposeImageStudio===dispose)window.mangoDisposeImageStudio=null;
  }
  const onClose=()=>{if(!dialog.open)dispose();};
  window.mangoDisposeImageStudio=dispose;dialog.addEventListener('close',onClose);refreshLibrary=load;draw();void load();
  void window.mangoCheckImageAI().then(enabled=>{if(live()&&focusAI&&enabled){ai.scrollIntoView({block:'nearest'});prompt.focus();}});
 };
 window.mangoOpenImageStudio=()=>window.mangoOpenStickers(true);
 function openGift(){if(ready)window.mangoOpenGifts?.('',null,true);}
 function aiButton(text,action){const button=btn(text,action);button.hidden=!ready;button.classList.add('ai-generator-entry');aiEntries.push(button);return button;}
 const shortcuts=node('div',undefined,'creation-shortcuts');shortcuts.setAttribute('aria-label','Стикеры и подарки');
 shortcuts.append(btn('Мои стикеры',()=>window.mangoOpenStickers()),aiButton('Создать стикер с ИИ',()=>window.mangoOpenImageStudio()),aiButton('Создать подарок',openGift));$('chat-list').before(shortcuts);
 const menu=document.querySelector('.rail-more-menu');
 if(menu){menu.insertBefore(btn('Стикеры',()=>window.mangoOpenStickers()),$('logout'));menu.insertBefore(aiButton('Генератор стикеров',()=>window.mangoOpenImageStudio()),$('logout'));menu.insertBefore(aiButton('Генератор подарков',openGift),$('logout'));}
})();
