'use strict';
// Attachment content stays on this origin; encrypted files are decrypted by attachmentBlob locally.
(()=>{
 let active=null;
 const imageTypes=new Set(['image/jpeg','image/png','image/webp','image/gif']);
 const textTypes=new Set(['application/json','application/xml','application/javascript','application/x-yaml']);
 function kind(a){
  const mime=(a.mimeType||'').split(';')[0].toLowerCase();
  if(imageTypes.has(mime))return 'image';
  if(['audio/webm','audio/ogg','audio/mp4','audio/mpeg','audio/wav'].includes(mime))return 'audio';
  if(['video/mp4','video/webm','video/ogg'].includes(mime))return 'video';
  if(mime==='application/pdf'||/\.pdf$/i.test(a.fileName||''))return 'pdf';
  if(mime.startsWith('text/')||textTypes.has(mime)||/\.(txt|md|csv|json|log|xml|ya?ml|js|ts|css|html?|kt|py|sh|sql)$/i.test(a.fileName||''))return 'text';
  return 'other';
 }
 function iconButton(label,path,fn,cls=''){
  const b=btn('',fn,'av-icon '+cls);b.title=label;b.setAttribute('aria-label',label);b.append(composeIcon(path));return b;
 }
 const closePath='M6 6l12 12M18 6 6 18';
 window.mangoCloseAttachmentViewer=()=>active?.close();
 window.mangoOpenAttachment=(attachment,message)=>{
  active?.close();
  const focus=document.activeElement,dialog=node('dialog',undefined,'attachment-viewer');
  dialog.setAttribute('aria-label',kind(attachment)==='image'?'Просмотр фотографии':'Просмотр файла');
  const photo=kind(attachment)==='image',gallery=[];
  if(photo)for(const m of [...messages.values()].sort((a,b)=>a.seq-b.seq)){
   if(!m.deletedAt)for(const a of m.attachments||[])if(kind(a)==='image')gallery.push({a,m});
  }
  let index=gallery.findIndex(x=>x.a.id===attachment.id);
  if(index<0){gallery.push({a:attachment,m:message});index=gallery.length-1;}
  let version=0,urls=[],blob=null,closed=false,zoom=false;
  const stage=node('section',undefined,'av-stage'),canvas=node('div',undefined,'av-canvas'),footer=node('footer',undefined,'av-footer');
  const details=node('aside',undefined,'av-details'),author=node('header',undefined,'av-author'),avatar=node('span',undefined,'av-avatar'),identity=node('div'),name=node('strong'),time=node('time');
  const caption=node('p',undefined,'av-caption'),filename=node('p',undefined,'av-filename'),meta=node('p',undefined,'av-meta'),privacy=node('p',undefined,'av-privacy');
  const count=node('span',undefined,'av-count'),title=node('span',undefined,'av-location');
  identity.append(name,time);author.append(avatar,identity);details.append(author,caption,filename,meta,privacy);
  const save=btn('Скачать оригинал',()=>download(gallery[index].a,blob),'av-save');
  const reply=btn('Ответить на сообщение',()=>{const m=gallery[index].m;close();if(m)setReply(m);},'av-reply');
  details.append(save,reply);
  const fit=iconButton('Увеличить фото','M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14m5 12 6 6M7 10h6m-3-3v6',()=>{zoom=!zoom;canvas.classList.toggle('av-zoomed',zoom);fit.setAttribute('aria-pressed',String(zoom));fit.title=zoom?'Вписать в окно':'Увеличить фото';fit.setAttribute('aria-label',fit.title);},'av-zoom');
  fit.hidden=!photo;fit.setAttribute('aria-pressed','false');
  const prev=iconButton('Предыдущее фото','m15 5-7 7 7 7',()=>show(index-1),'av-prev');
  const next=iconButton('Следующее фото','m9 5 7 7-7 7',()=>show(index+1),'av-next');
  prev.hidden=next.hidden=!photo||gallery.length<2;
  const dismiss=iconButton('Закрыть просмотр','M6 6l12 12M18 6 6 18',close,'av-close');
  footer.append(title,count,fit);stage.append(canvas,prev,next,footer);dialog.append(stage,details,dismiss);
  function release(){
   canvas.querySelectorAll('audio,video').forEach(el=>{el.pause();el.removeAttribute('src');el.load();});
   canvas.replaceChildren();for(const url of urls)URL.revokeObjectURL(url);urls=[];blob=null;
  }
  function close(){
   if(closed)return;closed=true;version++;release();if(dialog.open)dialog.close();dialog.remove();
   if(active?.dialog===dialog)active=null;if(focus?.isConnected)focus.focus({preventScroll:true});
  }
  function urlFor(data,type){const url=URL.createObjectURL(new Blob([data],{type}));urls.push(url);return url;}
  function notice(text,action){const box=node('div',undefined,'av-notice');box.setAttribute('role','status');box.append(node('p',text));if(action)box.append(action);canvas.replaceChildren(box);}
  async function show(n){
   index=(n+gallery.length)%gallery.length;const generation=++version;release();zoom=false;canvas.classList.remove('av-zoomed');fit.setAttribute('aria-pressed','false');fit.setAttribute('aria-label','Увеличить фото');
   const {a,m}=gallery[index],type=kind(a),current=()=>!closed&&generation===version;
   name.textContent=m?.senderName||'Участник беседы';avatar.textContent=(name.textContent.trim()[0]||'M').toUpperCase();
   time.textContent=m?.createdAt?date(m.createdAt):'';if(m?.createdAt)time.dateTime=m.createdAt;
   caption.textContent=m?.body||'';caption.hidden=!caption.textContent;
   fileNameLabel(filename,a.fileName);meta.textContent=(a.mimeType||'Файл')+' · '+((a.sizeBytes||0)/1024).toFixed(0)+' КБ';
   privacy.textContent=a.encrypted?'Расшифровка выполняется на устройстве. Сервер не может проверить исходный файл антивирусом.':'';privacy.hidden=!a.encrypted;
   reply.hidden=!m||!!m.deletedAt||!!m.historyOrigin;title.textContent=selected?.title||'Файлы беседы';count.textContent=photo?(index+1)+' из '+gallery.length:'';
   prev.disabled=next.disabled=false;save.disabled=false;
   if(type==='other'){notice('Для этого формата предпросмотр недоступен. Скачайте файл, чтобы открыть его в приложении.');return;}
   if(type==='text'&&a.sizeBytes>1024*1024){notice('Текстовый файл больше 1 МБ. Скачайте его для просмотра.');return;}
   notice('Загрузка…');
   const failed=()=>{if(current())notice('Не удалось открыть файл. Повторите загрузку или скачайте оригинал.',btn('Повторить загрузку',()=>show(index),'av-retry'));};
   try{
    const data=await attachmentBlob(a);if(!current())return;if(!data.size)throw Error('Пустое вложение');blob=data;
    if(type==='text'){
     if(data.size>1024*1024){notice('Текстовый файл больше 1 МБ. Скачайте его для просмотра.');return;}
     const text=await data.text();if(!current())return;const pre=node('pre',text,'av-text');pre.tabIndex=0;canvas.replaceChildren(pre);
    }else if(type==='pdf'){
     const header=await data.slice(0,5).text();if(!current())return;if(header!=='%PDF-')throw Error('Неверный PDF');
     const frame=node('iframe',undefined,'av-document');frame.title=a.fileName||'PDF';frame.src=urlFor(data,'application/pdf');canvas.replaceChildren(frame);
    }else{
     const media=node(type==='image'?'img':type,undefined,'av-media');
     media.addEventListener('error',failed);media.src=urlFor(data,a.mimeType.split(';')[0]);
     if(type==='image'){media.alt=a.fileName||'Фотография';await media.decode();if(!current())return;}
     else{media.controls=true;media.preload='metadata';if(type==='video')media.playsInline=true;}
     canvas.replaceChildren(media);
    }
   }catch{failed();}
  }
  dialog.addEventListener('cancel',e=>{e.preventDefault();close();});dialog.addEventListener('close',close);
  dialog.addEventListener('click',e=>{if(e.target===dialog)close();});
  dialog.addEventListener('keydown',e=>{if(photo&&gallery.length>1&&['ArrowLeft','ArrowRight'].includes(e.key)){e.preventDefault();void show(index+(e.key==='ArrowRight'?1:-1));}});
  active={dialog,close};document.body.append(dialog);dialog.showModal();dismiss.focus();void show(index);
 };
})();
