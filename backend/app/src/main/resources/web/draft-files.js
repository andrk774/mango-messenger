'use strict';
(()=>{
 const input=$('attachment'),tray=node('section',undefined,'draft-files');
 const heading=node('strong'),list=node('div',undefined,'draft-file-list');
 const chat=$('composer').closest('.conversation');
 heading.setAttribute('role','status');
 tray.setAttribute('aria-label','Выбранные вложения');
 tray.hidden=true;
 tray.append(heading,list);
 $('composer').insertBefore(tray,$('composer').querySelector('.compose-row'));
 let entries=[];
 const locked=()=>sending||!!pending;
 function sync(){
  const transfer=new DataTransfer();
  for(const entry of entries)transfer.items.add(entry.file);
  input.files=transfer.files;
 }
 function release(entry){
  if(entry.url)URL.revokeObjectURL(entry.url);
  entry.card.remove();
 }
 function clear(){
  entries.forEach(release);
  entries=[];
  input.value='';
  render();
 }
 // Keep previews, object URLs and keyboard focus stable across chat refreshes.
 function render(){
  tray.hidden=!entries.length;
  $('file-name').textContent='';
  const title='Вложения · '+entries.length+' / 20';
  if(heading.textContent!==title)heading.textContent=title;
  for(const entry of entries)entry.remove.disabled=locked();
 }
 function preview(file){
  const card=node('div',undefined,'draft-file-card');
  const url=/^image\/(png|jpeg|gif|webp)$/i.test(file.type)?URL.createObjectURL(file):null;
  if(url){
   const img=node('img');img.src=url;img.alt='';card.append(img);
  }else{
   const ext=file.name.match(/\.([a-z\d]{1,5})$/i)?.[1];
   card.append(node('span',ext?ext.toUpperCase():'Файл','draft-file-symbol'));
  }
  const name=node('span',undefined,'draft-file-name');fileNameLabel(name,file.name);
  const entry={file,url,card};
  const remove=btn('×',()=>{
   if(locked())return;
   const index=entries.indexOf(entry);
   if(index<0)return;
   entries.splice(index,1);
   release(entry);sync();render();updateComposer();
   (entries[index]?.remove||entries.at(-1)?.remove||$('message-text')).focus({preventScroll:true});
  },'draft-file-remove');
  entry.remove=remove;
  remove.setAttribute('aria-label','Удалить вложение: '+visibleFileName(file.name));
  card.append(name,remove);
  return entry;
 }
 window.mangoAddDraftFiles=files=>{
  if(locked())throw Error('Сначала повторите отправку текущего сообщения');
  if(recording||voiceFile)throw Error('Сначала отправьте или отмените запись');
  if(entries.length+files.length>20)throw Error('Можно прикрепить до 20 файлов');
  if(files.some(f=>!f.size||f.size>100*1024*1024))throw Error('Каждый файл должен быть непустым и не больше 100 МБ');
  const added=files.map(preview);
  entries.push(...added);
  list.append(...added.map(entry=>entry.card));
  sync();render();updateComposer();
  list.scrollLeft=list.scrollWidth;
 };
 window.mangoClearDraftFiles=clear;
 window.mangoRefreshDraftFiles=render;
 input.onchange=()=>{
  try{window.mangoAddDraftFiles([...input.files]);}
  catch(e){sync();toast(e.message,'error');updateComposer();}
 };
 const original=updateComposer;
 updateComposer=()=>{
  if(entries.length){
   if(!input.files.length)clear();
   else render();
  }
  original();
 };
 const overlay=node('div',undefined,'draft-drop');
 overlay.setAttribute('aria-hidden','true');
 overlay.append(node('strong','Отпустите файлы, чтобы прикрепить'),node('span','До 20 файлов по 100 МБ'));
 chat.append(overlay);
 const accepts=e=>e.dataTransfer?.types.includes('Files')&&selected&&screen==='chats'&&
  !document.querySelector('dialog[open]')&&$('composer').getClientRects().length;
 const hide=()=>chat.classList.remove('draft-drag');
 for(const type of ['dragenter','dragover'])chat.addEventListener(type,e=>{
  if(!accepts(e))return;
  e.preventDefault();
  const available=!locked()&&!recording&&!voiceFile;
  chat.classList.toggle('draft-drag',available);
  e.dataTransfer.dropEffect=available?'copy':'none';
 });
 chat.addEventListener('dragleave',e=>{if(!chat.contains(e.relatedTarget))hide();});
 chat.addEventListener('drop',e=>{
  hide();
  if(!accepts(e))return;
  e.preventDefault();
  try{window.mangoAddDraftFiles([...e.dataTransfer.files]);}
  catch(error){toast(error.message,'error');}
 });
 window.addEventListener('dragend',hide);
 window.addEventListener('spaces-signout',()=>{hide();clear();});
 window.addEventListener('pagehide',e=>{if(!e.persisted)clear();});
})();
// CloudBox keeps its own login, files and sharing permissions. Only a link chosen
// by the user returns to the original draft. No token or conversation ID leaves Mango.
(() => {
 const origin = 'https://cloud.mangoecosystem.ru';
 const shareUrl = /^https:\/\/cloud\.mangoecosystem\.ru\/s\/[A-Za-z0-9_-]{16,128}$/;
 const lifetime = 30 * 60 * 1000;
 let active;
 function cancel() {
  if (active) clearTimeout(active.timer);
  active = null;
 }
 window.addEventListener('pagehide', cancel);
 window.addEventListener('spaces-signout', cancel);

 function fallback() {
  const dialog = node('dialog', undefined, 'cloudbox-fallback');
  dialog.setAttribute('aria-label', 'Ссылка из CloudBox');
  const link = node('a', 'Открыть CloudBox ↗');
  link.href = origin + '/';
  link.target = '_blank';
  link.rel = 'noopener noreferrer';
  dialog.append(node('h3', 'Ссылка из CloudBox'),
   node('p', 'Браузер заблокировал окно. Откройте CloudBox, выберите файл или папку и нажмите «Поделиться». Скопируйте ссылку и вставьте её в сообщение.'),
   link, btn('Закрыть', () => dialog.close()));
  dialog.addEventListener('close', () => dialog.remove(), {once: true});
  document.body.append(dialog);
  dialog.showModal();
 }

 function pick(input, valid, notify) {
  if (!workspaceCloudboxEnabled || !valid()) return;
  cancel();
  const nonce = Array.from(crypto.getRandomValues(new Uint8Array(16)),
   n => n.toString(16).padStart(2, '0')).join('');
  const popup = window.open(origin + '/?chat=1#/chat-share/messenger/' + nonce, 'cloudbox_' + nonce,
   'popup,width=1050,height=780,resizable=yes,scrollbars=yes');
  if (!popup) return fallback();
  active = {input, valid, notify, nonce, popup, expires: Date.now() + lifetime, timer: setTimeout(cancel, lifetime)};
 }

 window.addEventListener('message', event => {
  const request = active, data = event.data;
  if (!request || event.origin !== origin || event.source !== request.popup ||
      data?.type !== 'mango.cloudbox.share.v1' || data.nonce !== request.nonce ||
      typeof data.url !== 'string' || !shareUrl.test(data.url)) return;
  cancel();
  const {input, valid, notify, nonce, popup} = request;
  if (Date.now() >= request.expires || !input.isConnected || !valid()) return;
  const text = input.value + (input.value && !input.value.endsWith('\n') ? '\n' : '') + data.url;
  if (text.trim().length > (input.maxLength > 0 ? input.maxLength : 8192)) {
   notify('Для ссылки не хватает места. Сократите текст или отправьте ссылку отдельно.');
   return;
  }
  input.value = text;
  input.dispatchEvent(new Event('input', {bubbles: true}));
  input.focus();
  input.setSelectionRange(text.length, text.length);
  popup.postMessage({type: 'mango.cloudbox.accept.v1', nonce}, origin);
  window.focus();
  notify('Ссылка CloudBox добавлена в черновик. Передайте пароль отдельно.');
 });

 loadWorkspaceEcosystem();
 workspaceEcosystemRequest.then(() => {
  if (!workspaceCloudboxEnabled) return;
  window.mangoCloudBox = Object.freeze({pick, isLink: value => shareUrl.test(value)});
  const input = $('message-text');
  const button = btn('', () => {
   if (sending || pending) return toast('Сначала завершите отправку текущего сообщения.');
   if (recording || voiceFile) return toast('Сначала отправьте или отмените запись.');
   const user = me?.id, version = epoch, chat = selected?.id, page = historyPage;
   pick(input, () => user && me?.id === user && epoch === version && chat && selected?.id === chat &&
    historyPage === page && screen === 'chats' && !document.querySelector('dialog[open]') &&
    !sending && !pending && !recording && !voiceFile && !input.disabled && input.getClientRects().length, toast);
  });
  button.id = 'cloudbox-chat';
  button.title = 'Поделиться файлом или папкой из CloudBox';
  button.setAttribute('aria-label', button.title);
  button.append(composeIcon('M7 18H6a4 4 0 1 1 .4-8A6 6 0 0 1 18 9a4.5 4.5 0 1 1 .5 9H17M12 20V10m-4 4 4-4 4 4'),
   node('span', 'CloudBox'));
  input.before(button);
 });
})();
