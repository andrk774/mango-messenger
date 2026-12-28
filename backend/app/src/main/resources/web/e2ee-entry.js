'use strict';
(() => {
 let current=null, owner=null;
 async function client() {
  if(!me)throw Error('Войдите в аккаунт');
  const account=me.id, version=epoch;
  if(current&&owner===account)return current;
  if(current){(await current).close();current=null;}
  owner=account;
  current=(async()=>{
   const [{default:init,transition},{EncryptedChatClient}]=await Promise.all([import('/web/e2ee/mango_e2ee.js'),import('/web/e2ee/chat-client.mjs')]);
   await init();
   const request=async(expected,path,body,method)=>{
    if(!me||me.id!==expected||epoch!==version)throw Error('Аккаунт изменился. Повторно откройте чат');
    const result=await api(path,body,method);
    if(!me||me.id!==expected||epoch!==version)throw Error('Аккаунт изменился. Результат не применён');
    return result;
   };
   return EncryptedChatClient.open(account,request,transition);
  })();
  try{return await current;}catch(e){current=null;throw e;}
 }
 async function protectedChat(chat) {
  if(chat?.e2eeRequired)return true;
  if(!chat)return false;
  const c=await client();
  return Boolean(await c.store.setting('protected-'+chat.id)) || await c.localGroup(chat.id) || (await c.store.recoverySnapshot()).records.some(r=>r.group_id===chat.id);
 }
 function saveFile(name,text) {
  const url=URL.createObjectURL(text instanceof Blob?text:new Blob([text],{type:'application/json'})),link=node('a');
  link.href=url;link.download=name;document.body.append(link);link.click();link.remove();setTimeout(()=>URL.revokeObjectURL(url),1000);
 }
 async function settings() {
  const container=modal('Защита переписки'), body=node('section',undefined,'e2ee-settings-panel'), c=await client();container.append(body);
  body.append(node('p','Ключи хранятся на этом устройстве. Вход по паролю не восстанавливает зашифрованную историю.','muted'));
  body.append(btn('Подготовить ключи устройства',async()=>{await c.enroll();toast('Устройство зарегистрировано. Подтвердите его ключ на другом доверенном устройстве.');}));
  const card=node('textarea');card.rows=7;card.readOnly=true;card.setAttribute('aria-label','Публичная карточка проверки устройства');
  card.value=await c.verificationCard();
  const fingerprintValue=JSON.parse(card.value).fingerprint;
  body.append(node('p','Отпечаток этого устройства'),node('code',fingerprintValue.match(/.{1,8}/g).join(' '),'e2ee-fingerprint'));
  body.append(node('h3','Ключ этого устройства'),btn('Сохранить файл ключа',async()=>saveFile('mango-device-key.json',card.value)));
  body.append(node('p','Передайте этот публичный файл на другое устройство. Закрытого ключа и переписки в нём нет.','small muted'));
  const advanced=node('details');advanced.append(node('summary','Показать данные публичного ключа'),card,btn('Скопировать карточку',async()=>{await navigator.clipboard.writeText(card.value);toast('Публичная карточка скопирована');}));body.append(advanced);
  const form=node('form');form.autocomplete='off';
  const other=field(form,'card','Карточка другого устройства','','textarea');other.rows=5;
  other.maxLength=4096;other.required=false;
  const paste=node('details');paste.append(node('summary','Вставить публичную карточку вручную'),other.parentElement);form.append(paste);
  const publicFile=field(form,'publicFile','Файл ключа другого устройства','','file',false);publicFile.accept='.json,application/json';
  form.insertBefore(publicFile.parentElement,paste);
  publicFile.addEventListener('change',async()=>{
   try {
    const file=publicFile.files[0];if(!file)return;
    if(file.size>4096)throw Error('Файл публичного ключа превышает 4 КБ');
    const text=await file.text(),value=JSON.parse(text);
    if(value.version!==1||!/^[a-zA-Z0-9-]{1,128}$/.test(value.identity?.device_id)||!/^[0-9a-f]{64}$/.test(value.fingerprint))throw Error('Некорректный файл публичного ключа');
    other.value=text;fingerprint.value='';
    toast('Файл загружен. Сверьте отпечаток на экране другого устройства и введите его ниже. Ключ ещё не подтверждён.');
   } catch(e){other.value='';fingerprint.value='';toast(e.message||'Не удалось прочитать файл ключа');}
   finally{publicFile.value='';}
  });
  const fingerprint=field(form,'fingerprint','Отпечаток, сверенный лично или по независимому каналу');fingerprint.maxLength=96;
  form.append(node('p','Не подтверждайте ключ только потому, что его показал сервер. Сверьте 64 символа с владельцем устройства.','small muted'));
  submit(form,'Подтвердить устройство',async d=>{if(!d.card.trim())throw Error('Выберите файл публичного ключа или вставьте карточку');await c.confirmDevice(d.card,d.fingerprint.replace(/\s/g,'').toLowerCase());const target=body.querySelector('input[name="device"]');if(target)target.value=JSON.parse(d.card).identity.device_id;other.value='';fingerprint.value='';toast('Ключ подтверждён на этом устройстве');});body.append(form);
  if(selected)body.append(btn('Настроить шифрование этого чата',async()=>{
   const group=selected.id, data=await api('/conversations/'+group+'/members');
   const users=(data.items||data.members||[]).map(m=>m.userId);
   if(!users.length)throw Error('Не удалось проверить участников чата');
   await c.activate(group,users);selected.e2eeRequired=true;await loadChats();await loadMessages(true);toast('Новые сообщения этого чата передаются с шифрованием. Старая история ещё требует переноса.');
  }));
  if(selected)body.append(btn('Перенести старую историю этого чата',async()=>{
   const result=await c.migrateLegacyPaged(selected.id,async file=>{
    const ticket=await c.call('/attachments/'+file.id+'/url'),url=new URL(ticket.url,location.origin);
    if(url.origin!==location.origin||url.pathname!=='/v1/attachments/'+file.id+'/content'||ticket.sizeBytes!==file.sizeBytes)throw Error('Некорректная ссылка старого вложения');
    const response=await fetch(url,{credentials:'omit',redirect:'error'});
    if(!response.ok||!response.body)throw Error('Не удалось загрузить старое вложение');
    const reader=response.body.getReader(),parts=[];let size=0;
    try{while(true){const {done,value}=await reader.read();if(done)break;size+=value.length;if(size>file.sizeBytes)throw Error('Размер старого вложения изменился');parts.push(value);}}
    finally{await reader.cancel().catch(()=>{});}
    const bytes=new Uint8Array(size);let offset=0;for(const part of parts){bytes.set(part,offset);offset+=part.length;part.fill(0);}return bytes;
   });
   await loadMessages(true);
   toast('Перенесено сообщений: '+result.messages+', файлов: '+result.files+'. История доступна в чате; серверные исходники сохранены.');
  }));
  if(selected) {
   const group=selected.id, devices=node('section'), target=field(devices,'device','Идентификатор подтверждённого устройства');target.maxLength=128;
   devices.prepend(node('h3','Устройства этого чата'));
   devices.append(node('p','Добавление не открывает старые эпохи. Удаление закрывает доступ к новым сообщениям после подтверждения операции; уже полученные копии остаются у устройства.','small muted'));
   const deviceRows=node('div');devices.append(deviceRows);
   devices.append(btn('Показать допущенные устройства',async()=>{
    const info=await c.groupDevices(group),view=deviceRows;view.replaceChildren();
    view.append(node('p','Управляющий защитой: '+info.controller),node('p','Резервные управляющие: '+(info.recovery_controllers.join(', ')||'не назначены')));
    for(const device of info.members){const item=node('p');item.append(node('strong',device.account_id),node('br'),node('code',device.device_id),btn('Выбрать это устройство',async()=>{target.value=device.device_id;target.focus();}));view.append(item);}
   }),btn('Добавить устройство',async()=>{await c.changeDevice(group,target.value.trim(),false);toast('Устройство добавлено в защищённый чат');}),
   btn('Исключить устройство',async()=>{await c.changeDevice(group,target.value.trim(),true);toast('Устройство исключено. Новые сообщения используют новую эпоху ключей.');}),
   btn('Управление и восстановление',async()=>{
    const info=await c.groupDevices(group),view=modal('Управляющие защитой');
    view.append(node('p','Основной: '+info.controller),node('p','Резервные: '+(info.recovery_controllers.join(', ')||'не назначены')),
      node('p','Резервный управляющий сможет добавлять и исключать устройства, передавать управление. Назначьте его заранее. В групповом чате ему также нужны права администратора.'),
      node('p','После потери основного устройства резервный управляющий исключает его и добавляет новое после независимой сверки ключа. Старую историю возвращает отдельный зашифрованный архив с кодом. Если потеряны все устройства управляющих, восстановить управление этой группой нельзя.'));
    if(!info.can_manage){view.append(node('p','Изменить права может действующий управляющий.'));return;}
    const roles=node('form'),label=node('label','Основной управляющий'),primary=node('select');primary.name='controller';primary.setAttribute('aria-label','Основной управляющий');
    const accounts=[...new Set(info.members.map(d=>d.account_id))];
    for(const account of accounts){const option=node('option',account);option.value=account;primary.append(option);}primary.value=info.controller;label.append(primary);roles.append(label);
    const choices=[];roles.append(node('p','Резервные управляющие (до 8):'));
    for(const account of accounts){const row=node('label'),check=node('input');check.type='checkbox';check.value=account;check.checked=info.recovery_controllers.includes(account);row.append(check,document.createTextNode(account));roles.append(row);choices.push(check);}
    const refresh=()=>{for(const check of choices){check.disabled=check.value===primary.value;if(check.disabled)check.checked=false;}};primary.onchange=refresh;refresh();
    roles.append(node('p','Включение требует совместимых обновлений Android и веба у участников. Старые версии не смогут принять новую политику.','small muted'));
    const consent=node('label'),agree=node('input');agree.type='checkbox';agree.required=true;consent.append(agree,document.createTextNode('Разрешаю выбранным участникам управлять защитой и подтверждаю обновление клиентов'));roles.append(consent);
    submit(roles,'Сохранить управляющих',async()=>{
      await c.setControllers(group,primary.value,choices.filter(x=>x.checked).map(x=>x.value));
      toast('Управляющие изменены. Решение подтверждено зашифрованной группой.');
    });view.append(roles);
   }));body.append(devices);
  }
  body.append(node('h3','Копия истории'));
  const accountDevices=node('section'), ownTarget=field(accountDevices,'ownDevice','Идентификатор своего устройства');
  accountDevices.prepend(node('h3','Все мои устройства'));
  accountDevices.append(btn('Показать мои устройства',async()=>{
   const view=modal('Устройства аккаунта');
   for(const device of await c.accountDevices())view.append(node('code',device.deviceId),node('p',device.revoked?'Отозвано · ожидают обновления ключей: '+device.pendingGroups.length:'Активно'));
  }),btn('Отозвать устройство во всех чатах',async()=>{
   const target=ownTarget.value.trim(),view=modal('Подтвердите отзыв устройства');
   view.append(node('p','Устройство потеряет доступ к защищённым чатам. Отправка в затронутых чатах приостановится до обновления ключей. Уже полученные копии остаются у устройства.'),node('code',target),btn('Отозвать',async()=>{
    const result=await c.revokeDevice(target);
    toast(result.pendingGroups.length?'Устройство заблокировано. Ожидают обновления ключей чаты: '+result.pendingGroups.length:'Устройство отозвано, ключи затронутых чатов обновлены');
   }));
  }));
  if(selected)accountDevices.append(btn('Завершить отзыв в этом чате',async()=>{await c.finishRevocations(selected.id);toast('Ключи чата обновлены после отзыва');}));
  body.insertBefore(accountDevices,body.lastChild);
  body.append(btn('Открыть восстановленную историю',async()=>{
   const view=modal('Архив для чтения'), records=await c.readonlyHistory();
   view.append(node('p','Это восстановленная копия. Она не подтверждает устройство и не меняет текущие ключи.'));
   const filter=field(view,'filter','Поиск по архиву'), list=node('div');view.append(list);
   function render(){const matches=records.filter(r=>r.body.toLowerCase().includes(filter.value.trim().toLowerCase()));list.replaceChildren(node('p','Найдено: '+matches.length));for(const r of matches.slice(0,500)){const item=node('article');item.append(node('strong',r.senderId),node('p',r.body),node('small',r.createdAt+' · '+r.groupId));for(const a of r.attachments){if(a.available)item.append(btn('Сохранить '+a.fileName,async()=>saveFile(a.fileName,await c.readonlyAttachment(r.groupId,a.id))));else item.append(node('p',a.fileName+' — файл не включён в старый архив'));}list.append(item);}}
   filter.oninput=render;render();
  }));
  body.append(btn('Сохранить зашифрованный архив',async()=>{
   const result=await c.exportHistory();saveFile('mango-encrypted-history.json',result.archive);
   const view=modal('Сохраните код восстановления');view.append(node('p','Без этого кода архив нельзя открыть. Храните код отдельно от архива. Проверено сообщений: '+result.count+', файлов: '+result.files+'. Старые незашифрованные чаты сюда не входят.'));
   const key=node('textarea');key.readOnly=true;key.value=result.key;key.setAttribute('aria-label','Код восстановления');view.append(key,btn('Скопировать код',async()=>{await navigator.clipboard.writeText(key.value);toast('Код скопирован');}));
  }));
  const recovery=node('form'), file=field(recovery,'archive','Зашифрованный архив','','file'), key=field(recovery,'key','Код восстановления','','password');file.accept='.json,application/json';key.autocomplete='off';
  submit(recovery,'Восстановить архив для чтения',async()=>{
   if(!file.files[0]||file.files[0].size>128*1024*1024)throw Error('Выберите архив до 128 МБ');
   const count=await c.restoreHistory(await file.files[0].text(),key.value.trim());key.value='';toast('Восстановлено записей: '+count+'. Ключи отправки не заменены.');
   if(selected)await loadMessages(true);
  });body.append(recovery);
 }
 window.mangoE2ee={client,protectedChat,settings,
  async messages(chat){const c=await client();try{await c.sync(chat.id);}catch(e){const local=await c.messages(chat.id);if(!local.length)throw e;toast('Синхронизация защищённого чата прервана. Показана сохранённая история.');}return c.messages(chat.id);},
  async attachment(a){const c=await client();return c.attachment(a.groupId,a.id);},
  async send(chat,pending){const c=await client();const result=pending.files.length?await c.sendMedia(chat.id,pending.id,pending.body,pending.files,pending.replyToId):await c.send(chat.id,pending.id,pending.body,pending.replyToId);if(result.queued)toast('Сообщение сохранено на устройстве. Зашифрованная отправка повторится при восстановлении связи.','queued');else if(pending.files.length)toast('Сообщение отправлено','sent');},
  clear(){const prior=current;current=null;owner=null;prior?.then(c=>c.close()).catch(()=>{});}
 };
 const button=btn('',settings,'shell-icon');button.id='e2ee-settings';button.title='Защита переписки';button.setAttribute('aria-label','Защита переписки и устройства');
 const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.setAttribute('viewBox','0 0 24 24');svg.setAttribute('fill','none');svg.setAttribute('stroke','currentColor');svg.setAttribute('stroke-width','1.8');svg.setAttribute('aria-hidden','true');
 const path=document.createElementNS(svg.namespaceURI,'path');path.setAttribute('d','M12 3 4 6v6c0 5 8 9 8 9s8-4 8-9V6l-8-3Zm-4 9 3 3 5-6');svg.append(path);button.append(svg);$('chat-info').before(button);
})();
