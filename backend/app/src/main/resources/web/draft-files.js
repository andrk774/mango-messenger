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
