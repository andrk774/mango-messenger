'use strict';
// Workspace adds presentation to existing task/board APIs; no parallel local database.
let workspaceView='board',workspaceColumn='',workspaceMonth=new Date(),workspaceTask=null,workspaceDetailsEpoch=0;
const workspaceSidebar=node('aside',undefined,'workspace-sidebar');workspaceSidebar.hidden=true;$('app').append(workspaceSidebar);
const priorWorkspaceScreen=showScreen;
showScreen=function(name){if(name!=='boards'){workspaceTask=null;workspaceDetailsEpoch++;if($('modal').classList.contains('task-drawer'))$('modal').close();}priorWorkspaceScreen(name);document.body.classList.toggle('workspace-mode',name==='boards');workspaceSidebar.hidden=name!=='boards';};
const priorWorkspaceRender=renderBoard;
renderBoard=function(){priorWorkspaceRender();renderWorkspaceSidebar();enhanceWorkspace();};
let workspaceEcosystemRequest=null,workspaceCloudboxEnabled=false;
function loadWorkspaceEcosystem(){
 if(workspaceEcosystemRequest)return;
 // Use this server's confirmed Mango ID configuration, never the hostname or a local flag.
 workspaceEcosystemRequest=fetch('/v1/auth/options',{credentials:'same-origin',cache:'no-store'})
  .then(response=>{if(!response.ok)throw Error('Auth options unavailable');return response.json();})
  .then(options=>{
   workspaceCloudboxEnabled=options?.mango===true&&['hybrid','ecosystem'].includes(options.mode);
   renderWorkspaceSidebar();
  }).catch(()=>{/* Remain hidden if the connection could not be confirmed. */});
}
function renderWorkspaceSidebar(){
 loadWorkspaceEcosystem();
 workspaceSidebar.replaceChildren();
 workspaceSidebar.append(node('h2','Mango Messenger'),node('p','РАБОЧЕЕ ПРОСТРАНСТВО','eyebrow'),btn('◷  Мои задачи',()=>{showScreen('tasks');return loadTasks();}),btn('▥  Все проекты',openBoards),btn('☁  Файлы проекта',showWorkspaceFiles));
 if(workspaceCloudboxEnabled){
  const cloud=node('a','Открыть CloudBox ↗');cloud.href='https://cloud.mangoecosystem.ru/';cloud.target='_blank';cloud.rel='noopener noreferrer';workspaceSidebar.append(cloud);
 }
 workspaceSidebar.append(node('h3','Командные чаты'));
 for(const c of chats.filter(c=>!c.isArchived).slice(0,12)){const b=btn(c.title,async()=>{showScreen('chats');await openChat(c);});if(c.unreadCount)b.append(node('span',c.unreadCount,'badge'));workspaceSidebar.append(b);}
 if(!chats.length)workspaceSidebar.append(btn('Загрузить чаты',async()=>{await loadChats();renderWorkspaceSidebar();}));
}
function enhanceWorkspace(){const b=activeBoard;if(!b)return;const tabs=node('div',undefined,'workspace-tabs');for(const [key,label] of [['board','Доска'],['list','Список'],['calendar','Календарь']]){const button=btn(label,()=>{workspaceView=key;renderBoard();});button.setAttribute('aria-pressed',String(workspaceView===key));tabs.append(button);}tabs.append(btn('＋ Задача',()=>addCard(b.columns[0].id),'primary'));boardPanel.querySelector('.task-filters').before(tabs);
 const stage=node('select');stage.className='workspace-stage';stage.setAttribute('aria-label','Этап доски');if(!b.columns.some(c=>c.id===workspaceColumn))workspaceColumn=b.columns[0].id;for(const c of b.columns)stage.append(new Option(c.title,c.id));stage.value=workspaceColumn;stage.onchange=()=>{workspaceColumn=stage.value;updateWorkspaceView();};tabs.after(stage);
 const grid=boardPanel.querySelector('.kanban-grid');const observer=new MutationObserver(()=>updateWorkspaceView());observer.observe(grid,{childList:true});boardPanel._workspaceObserver?.disconnect();boardPanel._workspaceObserver=observer;
 updateWorkspaceView();}
function updateWorkspaceView(){const b=activeBoard,grid=boardPanel.querySelector('.kanban-grid');if(!b||!grid)return;const mobile=matchMedia('(max-width:700px)').matches;boardPanel.querySelector('.workspace-stage').hidden=workspaceView!=='board';
 for(const col of b.columns){const el=[...grid.children].find(e=>e.dataset.column===col.id);if(!el)continue;el.hidden=workspaceView==='board'&&mobile&&col.id!==workspaceColumn;const count=b.cards.filter(c=>c.columnId===col.id).length;if(col.wipLimit){el.querySelector('.column-count').textContent=count+' / '+col.wipLimit;el.classList.toggle('at-limit',count>=col.wipLimit);}for(const card of el.querySelectorAll('.kanban-card')){const t=b.tasks.find(t=>t.id===card.dataset.task);if(t&&!card.querySelector('.workspace-priority'))card.prepend(node('span',({LOW:'Низкий',MEDIUM:'Обычный',HIGH:'Высокий',URGENT:'Срочный'})[t.priority]||t.priority,'workspace-priority priority-'+t.priority));card.classList.toggle('selected',t?.id===workspaceTask);}}
 boardPanel.querySelector('.workspace-alternate')?.remove();grid.hidden=workspaceView!=='board';if(workspaceView==='board')return;
 const cards=[...grid.querySelectorAll('.kanban-card')].map(e=>b.tasks.find(t=>t.id===e.dataset.task)).filter(Boolean);const view=node('section',undefined,'workspace-alternate');
 if(workspaceView==='list'){const table=node('table',undefined,'workspace-table'),head=node('tr');for(const s of ['Задача','Этап','Исполнитель','Срок'])head.append(node('th',s));const th=node('thead');th.append(head);table.append(th);const body=node('tbody');for(const t of cards){const row=node('tr'),title=node('td');title.append(btn(t.title,()=>taskDetails(t.id)));row.append(title,node('td',b.columns.find(c=>c.id===b.cards.find(c=>c.taskId===t.id)?.columnId)?.title||''),node('td',t.assignees.map(a=>a.displayName).join(', ')||'Не назначен'),node('td',date(t.dueAt)));body.append(row);}table.append(body);view.append(table);if(!cards.length)view.append(node('p','Нет задач по выбранным фильтрам'));}
 else{const header=node('div',undefined,'workspace-calendar-head');header.append(btn('←',()=>{workspaceMonth=new Date(workspaceMonth.getFullYear(),workspaceMonth.getMonth()-1,1);updateWorkspaceView();}),node('h2',workspaceMonth.toLocaleDateString('ru-RU',{month:'long',year:'numeric'})),btn('→',()=>{workspaceMonth=new Date(workspaceMonth.getFullYear(),workspaceMonth.getMonth()+1,1);updateWorkspaceView();}));view.append(header);const calendar=node('div',undefined,'workspace-calendar');for(const s of ['Пн','Вт','Ср','Чт','Пт','Сб','Вс'])calendar.append(node('strong',s));const y=workspaceMonth.getFullYear(),m=workspaceMonth.getMonth(),start=(new Date(y,m,1).getDay()+6)%7,total=new Date(y,m+1,0).getDate();for(let i=0;i<start;i++)calendar.append(node('div',undefined,'calendar-blank'));for(let day=1;day<=total;day++){const cell=node('section',undefined,'calendar-day');cell.append(node('strong',day));for(const t of cards){const d=t.dueAt?new Date(t.dueAt):null;if(d&&d.getFullYear()===y&&d.getMonth()===m&&d.getDate()===day)cell.append(btn(t.title,()=>taskDetails(t.id)));}calendar.append(cell);}view.append(calendar,node('p','Без срока: '+cards.filter(t=>!t.dueAt).length,'muted'));for(const t of cards.filter(t=>!t.dueAt))view.append(btn(t.title,()=>taskDetails(t.id)));}grid.after(view);}
addEventListener('resize',()=>{if(screen==='boards'&&activeBoard)updateWorkspaceView();});
function showWorkspaceFiles(){const b=activeBoard;if(!b)return;const body=modal('Файлы проекта');body.append(node('p','Ссылки на файлы CloudBox, прикреплённые к карточкам. Доступ к файлу определяется настройками ссылки в CloudBox.'));for(const a of b.assets||[]){const row=node('div',undefined,'workspace-file');const link=node('a',a.title+' ↗');link.href=a.url;link.target='_blank';link.rel='noopener noreferrer';row.append(link,btn('К задаче',()=>taskDetails(a.taskId)));body.append(row);}if(!b.assets?.length)body.append(node('p','Пока нет вложений. Откройте задачу и добавьте ссылку CloudBox.'));}
const priorWorkspaceDetails=taskDetails;
taskDetails=async function(id){workspaceTask=id;const generation=++workspaceDetailsEpoch;await priorWorkspaceDetails(id);if($('modal').dataset.task!==id||generation!==workspaceDetailsEpoch||!$('modal').open)return;const body=$('modal-body'),t=await api('/tasks/'+id);if($('modal').dataset.task!==id||generation!==workspaceDetailsEpoch)return;const card=activeBoard?.cards.find(c=>c.taskId===id);if(card&&screen==='boards'){activeBoard.tasks=activeBoard.tasks.map(old=>old.id===id?t:old);renderBoard();}
 if(screen==='boards'&&card){$('modal').classList.add('task-drawer');document.body.classList.add('workspace-detail-open');const stage=node('select');stage.setAttribute('aria-label','Этап задачи');for(const c of activeBoard.columns)stage.append(new Option(c.title,c.id));stage.value=card.columnId;stage.onchange=async()=>{stage.disabled=true;try{await boardChange({op:'place',taskId:id,columnId:stage.value,tags:card.tags});await taskDetails(id);}finally{stage.disabled=false;}};body.prepend(stage);updateWorkspaceView();}
 const checklist=node('section',undefined,'workspace-checklist');checklist.append(node('h3','Чек-лист'));const all=await api('/tasks?scope='+(t.conversationId?'chat&conversationId='+t.conversationId:'mine')+'&includeCompleted=true&limit=500');if($('modal').dataset.task!==id||generation!==workspaceDetailsEpoch)return;for(const child of all.items.filter(x=>x.parentTaskId===id)){const label=node('label',child.title,'member'),input=node('input');input.type='checkbox';input.checked=child.status==='DONE';input.onchange=async()=>{input.disabled=true;try{await api('/tasks/'+child.id,{baseVersion:child.version,changedFields:{status:input.checked?'DONE':'TODO'},fieldTimestamps:{status:Date.now()}},'PATCH');await taskDetails(id);}catch(e){input.checked=!input.checked;toast(e.message);}finally{input.disabled=false;}};label.prepend(input);checklist.append(label);}const form=node('form');field(form,'title','Новый пункт');const taskId=crypto.randomUUID();submit(form,'Добавить пункт',async d=>{await api('/tasks',{taskId,title:d.title,parentTaskId:id,conversationId:t.conversationId||null});await taskDetails(id);});checklist.append(form);body.append(checklist);
 if(t.source){const section=node('section',undefined,'workspace-source');section.append(node('h3','Создано из сообщения'),node('p',t.source.textSnapshot||'Текст недоступен'));if(t.source.conversationId&&!t.source.isSourceUnavailable)section.append(btn('Открыть исходный чат',async()=>{await loadChats();const chat=chats.find(c=>c.id===t.source.conversationId);if(!chat)throw Error('Чат недоступен');$('modal').close();showScreen('chats');await openChat(chat);}));body.append(section);}
 if(card&&screen==='boards'){const section=node('section',undefined,'workspace-files');section.append(node('h3','Вложения CloudBox'));for(const a of activeBoard.assets||[]){if(a.taskId!==id)continue;const link=node('a',a.title+' ↗');link.href=a.url;link.target='_blank';link.rel='noopener noreferrer';section.append(link,btn('Убрать ссылку',async()=>{if(await boardChange({op:'detach',taskId:id,assetId:a.id}))await taskDetails(id);}));}const f=node('form');field(f,'title','Название файла');field(f,'url','Ссылка CloudBox','','url');f.append(node('p','Создайте ссылку на файл в CloudBox. Она будет доступна участникам этой доски; удаление здесь не удаляет файл.','small muted'));const assetId=crypto.randomUUID();submit(f,'Прикрепить ссылку',async d=>{if(await boardChange({op:'attach',taskId:id,assetId,title:d.title,url:d.url}))await taskDetails(id);});section.append(f);body.append(section);}
};
$('modal').addEventListener('close',()=>{if($('modal').open)return;workspaceDetailsEpoch++;workspaceTask=null;document.body.classList.remove('workspace-detail-open');});

addEventListener('keydown',e=>{if(e.key==='Escape'&&$('modal').open&&$('modal').dataset.mode==='drawer')$('modal').close();});
'use strict';
// Chat presentation. Favourites belong to authenticated memberships and sync through the API.
(() => {
 const paths={
  folder:'M3 6q0-2 2-2h5l2 3h7q2 0 2 2v9q0 2-2 2H5q-2 0-2-2Z',
  pin:'M16 3l5 5-3 1-4 5-.5 4L6 10.5l4-.5 5-4zM10 14l-7 7',
  archive:'M3 4h18v4H3zM5 8v12h14V8M10 12h4',
  unread:'M20 12a8 8 0 0 1-8 8H5l-2 2v-9a9 9 0 0 1 10-9M21 6a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z',
  silent:'M4 4l16 16M6 8a8 8 0 0 0-1 4v2l-2 3h13M10 20q2 2 4 0M9 5a7 7 0 0 1 10 6v3',
  bell:'M5 11a7 7 0 1 1 14 0v3l2 3H3l2-3ZM10 20q2 2 4 0',
  draft:'M5 16 17 4l3 3-12 12-5 1zM14 7l3 3M13 20h8',
  filters:'M4 6h16M7 12h10M10 18h4',
  later:'M12 7v5l3 2 M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0Z',chat:'M21 11a8 8 0 0 1-8 8H7l-4 3V11a9 9 0 1 1 18 0Z',plus:'M12 5v14M5 12h14',search:'M21 21l-5-5M18 10a8 8 0 1 1-16 0 8 8 0 0 1 16 0',star:'m12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2-5.6-3-5.6 3 1.1-6.2L3 9.6l6.2-.9L12 3Z',phone:'M5 3h4l2 5-3 2a14 14 0 0 0 6 6l2-3 5 2v4a2 2 0 0 1-2 2C10 21 3 14 3 5a2 2 0 0 1 2-2Z',video:'M3 5h12v14H3zM15 10l6-4v12l-6-4',people:'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8M17 4a4 4 0 0 1 0 8M22 21v-2a4 4 0 0 0-3-4',attach:'m8 12 6-6a3 3 0 0 1 4 4l-8 8a5 5 0 0 1-7-7l9-9',smile:'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M8 14c2 3 6 3 8 0M8 9h.01M16 9h.01',send:'m22 2-7 20-4-9-9-4L22 2ZM11 13 22 2',profile:'M20 21a8 8 0 0 0-16 0M12 13a5 5 0 1 0 0-10 5 5 0 0 0 0 10',more:'M5 12h.01M12 12h.01M19 12h.01',stories:'M12 3a9 9 0 0 1 9 9M21 16a9 9 0 0 1-7 5M9 21a9 9 0 0 1-6-7M3 9a9 9 0 0 1 5-6M10 8l6 4-6 4V8Z'};
 function icon(kind){const s=document.createElementNS('http://www.w3.org/2000/svg','svg');s.setAttribute('viewBox','0 0 24 24');s.setAttribute('fill','none');s.setAttribute('stroke','currentColor');s.setAttribute('stroke-width','1.8');s.setAttribute('stroke-linecap','round');s.setAttribute('stroke-linejoin','round');s.setAttribute('aria-hidden','true');const p=document.createElementNS(s.namespaceURI,'path');p.setAttribute('d',paths[kind]);s.append(p);return s;}
 function iconButton(b,kind,label){if(!b)return;b.replaceChildren(icon(kind));b.title=label;b.setAttribute('aria-label',label);b.classList.add('shell-icon');}
 function avatar(title,url,id){const el=node('span',undefined,'chat-avatar avatar-tone-'+([...String(id||title)].reduce((a,c)=>a+c.codePointAt(0),0)%5));el.setAttribute('aria-hidden','true');el.textContent=(title||'?').trim().split(/\s+/).slice(0,2).map(s=>Array.from(s)[0]).join('').toLocaleUpperCase();if(url){try{const u=new URL(url,location.origin);if((u.origin===location.origin&&['https:','http:'].includes(u.protocol))||(/^data:image\/(jpeg|png|webp|gif);base64,[A-Za-z0-9+/=]+$/.test(url)&&url.length<500000)){const img=node('img');img.alt='';img.loading='lazy';img.referrerPolicy='no-referrer';img.src=u.href;img.onerror=()=>img.remove();el.append(img);}}catch{}}return el;}
 function timeLabel(value){const d=new Date(value);if(!value||!Number.isFinite(d.getTime()))return null;const now=new Date(),yesterday=new Date(now);yesterday.setDate(now.getDate()-1);let label=d.toLocaleDateString('ru-RU',{day:'numeric',month:'short',...(d.getFullYear()!==now.getFullYear()?{year:'numeric'}:{})});if(d.toDateString()===now.toDateString())label=d.toLocaleTimeString('ru-RU',{hour:'2-digit',minute:'2-digit'});else if(d.toDateString()===yesterday.toDateString())label='Вчера';const t=node('time',label,'chat-time');t.dateTime=d.toISOString();t.title=d.toLocaleString('ru-RU');return t;}
 let filter='all',owner=null,favourites=new Set(),favouriteBusy=false;
 function loadFavourites(){if(owner!==me?.id){owner=me?.id||null;filter='all';}favourites=new Set(chats.filter(c=>c.isFavourite).map(c=>c.id));}
 async function savePreference(id,kind,enabled){
  const version=epoch,account=me?.id,isStar=kind==='favourite';
  const body=isStar?{favourite:enabled}:{muted:enabled};
  const data=await api('/conversations/'+id+'/'+kind,body,'PUT');
  if(version!==epoch||account!==me?.id)return;
  if(data?.id!==id||(isStar?!!data.isFavourite:Date.parse(data.mutedUntil)>Date.now())!==enabled)
   throw Error('Сервер не подтвердил изменение');
  const patch=isStar?{isFavourite:enabled}:{mutedUntil:data.mutedUntil??null};
  chats=chats.map(c=>c.id===id?{...c,...patch}:c);
  if(id===selected?.id)Object.assign(selected,patch);
 }
 async function toggleFavourite(){
  if(!selected||!me||favouriteBusy)return;
  const account=me.id,id=selected.id,session=epoch;favouriteBusy=true;refreshHeader();
  try {
   await savePreference(id,'favourite',!favourites.has(id));
   if(me?.id===account&&epoch===session)renderChats();
  }catch(e){if(me?.id===account&&epoch===session)toast(e.message||'Не удалось сохранить избранное. Попробуйте ещё раз.');}
  finally{favouriteBusy=false;refreshHeader();}
 }
 // This is a sibling of the chat button. It must never open or read the conversation.
 const reminderChanges=new Set();
 function reminderButton(chat){
  const user=me.id,session=epoch,id=chat.id,key=session+':'+id;
  const enabled=chat.returnLater===true;
  const button=btn('',async()=>{
   if(session!==epoch||me?.id!==user||reminderChanges.has(key))return;
   reminderChanges.add(key);
   try{
    const result=await api('/conversations/'+id+'/return-later',{returnLater:!enabled},'PUT');
    if(session!==epoch||me?.id!==user)return;
    if(result.id!==id||!!result.returnLater!==!enabled)throw Error('Сервер не подтвердил изменение напоминания');
    // A response can be older than a message or a read receipt that arrived while waiting.
    chats=chats.map(c=>c.id===id?{...c,returnLater:!enabled}:c);
    if(selected?.id===id)selected.returnLater=!enabled;
    toast(enabled?'Напоминание снято':'Напоминание видно только вам. Статус прочтения сохранён.');
   }catch(e){
    if(session===epoch&&me?.id===user)toast(e.message||'Не удалось сохранить напоминание');
   }finally{
    reminderChanges.delete(key);
    if(session===epoch&&me?.id===user){
     const focused=document.activeElement===button||document.activeElement===document.body;
     renderChats();
     if(focused){
      const row=[...$('chat-list').querySelectorAll('.chat-row')].find(item=>item.firstElementChild.dataset.chatId===id);
      (row?.querySelector('.chat-reminder')||filterBar.querySelector('[aria-pressed=true]'))?.focus({preventScroll:true});
     }
    }
   }
  },'chat-reminder');
  const label=(enabled?'Снять напоминание':'Вернуться к чату')+' · '+chat.title;
  button.append(icon('later'));
  button.setAttribute('aria-label',label);
  button.title=label;
  button.disabled=reminderChanges.has(key);
  button.setAttribute('aria-pressed',String(enabled));
  return button;
 }
 // Change membership preferences without selecting the chat or sending a read receipt.
 const changing=new Set();
 const filterLabels={all:'Все',unread:'Непрочитанные',direct:'Личные',groups:'Группы',later:'Вернуться',drafts:'Черновики',favourites:'Избранное',archive:'Архив'};
 function selectFilter(key){
  filter=key;renderChats();$('chat-list').scrollTop=0;
  const active=filterBar.querySelector('[aria-pressed="true"]');
  if(active)active.scrollIntoView({block:'nearest',inline:'nearest'});
 }
 function hasDraft(c){
  const text=c.id===selected?.id?$('message-text').value:drafts.get(c.id);
  return !!text?.trim();
 }
 function matches(c,key,query){
  if(key==='archive')return !!c.isArchived;
  if(c.isArchived)return key==='all'&&!!query;
  switch(key){
   case 'unread':return c.unreadCount>0;
   case 'direct':return c.type==='DIRECT';
   case 'groups':return c.type==='GROUP';
   case 'later':return c.returnLater;
   case 'drafts':return hasDraft(c);
   case 'favourites':return favourites.has(c.id);
   default:return true;
  }
 }
 function orgAction(kind,text,fn){
  const b=btn('',fn,'org-action');b.append(icon(kind),node('span',text));return b;
 }
 function showFilters(){
  const box=modal('Показать чаты'),panel=node('div',undefined,'org-panel');
  const scope=chats.filter(included);
  for(const [key,label] of Object.entries(filterLabels)){
   const b=orgAction({all:'chat',unread:'unread',direct:'profile',groups:'people',later:'later',drafts:'draft',favourites:'star',archive:'archive'}[key],label,()=>{
    $('modal').close();$('chat-filter').value='';selectFilter(key);
   });
   b.append(node('small',scope.filter(c=>matches(c,key,'')).length));
   b.setAttribute('aria-pressed',String(key===filter));panel.append(b);
  }
  panel.append(orgAction('chat','Запросы на переписку',()=>{$('modal').close();inbox.click();}));
  box.append(panel);
 }
 function organizeChat(chat,notice=''){
  const session=epoch,account=me?.id,id=chat.id,key=session+':'+id;
  if(!account||changing.has(key))return;
  const box=modal('Управление чатом'),panel=node('div',undefined,'org-panel'),status=node('p',notice,'error');
  const current=()=>epoch===session&&me?.id===account;
  const open=()=>current()&&$('modal').open&&box.contains(panel);
  const name=node('div',undefined,'org-summary');
  name.append(avatar(chat.title,chat.avatarUrl,id),node('strong',chat.title));
  status.setAttribute('role','alert');
  async function apply(save,success){
   if(!open()||changing.has(key))return;
   changing.add(key);panel.inert=true;status.textContent='';
   try{
    await save();
    if(!current())return;
    renderChats();
    if(open()){
     $('modal').close();toast(success);
     const row=[...$('chat-list').querySelectorAll('.chat-item')].find(item=>item.dataset.chatId===id);
     (row?.parentElement.querySelector('.chat-organize')||filterBar.querySelector('[aria-pressed=true]'))?.focus({preventScroll:true});
    }
   }catch(e){if(open())status.textContent=e.message||'Не удалось сохранить. Попробуйте ещё раз.';}
   finally{changing.delete(key);panel.inert=false;}
  }
  function change(patch,success){
   return apply(async()=>{
    const data=await api('/conversations/'+id+'/organization',patch,'PUT');
    if(!current())return;
    if(data?.id!==id||('pinned' in patch&&!!data.isPinned!==patch.pinned)||('archived' in patch&&!!data.isArchived!==patch.archived))
     throw Error('Сервер не подтвердил изменение');
    // Preserve messages and unread counters delivered while this request was in flight.
    const prefs={isPinned:!!data.isPinned,isArchived:!!data.isArchived};
    chats=chats.map(c=>c.id===id?{...c,...prefs}:c);
    if(selected?.id===id)Object.assign(selected,prefs);
   },success);
  }
  panel.append(
   orgAction('pin',chat.isPinned?'Открепить':chat.isArchived?'Вернуть и закрепить':'Закрепить сверху',
    ()=>change({pinned:!chat.isPinned},chat.isPinned?'Чат откреплён':'Чат закреплён')),
   orgAction('archive',chat.isArchived?'Вернуть из архива':'В архив',
    ()=>change({archived:!chat.isArchived},chat.isArchived?'Чат возвращён':'Чат в архиве')),
   orgAction('star',chat.isFavourite?'Убрать из избранного':'Добавить в избранное',
    ()=>apply(()=>savePreference(id,'favourite',!chat.isFavourite),chat.isFavourite?'Чат убран из избранного':'Чат добавлен в избранное'))
  );
  const muted=Date.parse(chat.mutedUntil)>Date.now();
  panel.append(orgAction(muted?'bell':'silent',muted?'Включить уведомления':'Отключить уведомления',
   ()=>apply(()=>savePreference(id,'mute',!muted),muted?'Уведомления включены':'Уведомления отключены')));
  panel.append(node('p','Личные папки','org-section'));
  for(const folder of folders){
   const active=inFolder(chat,folder);
   const b=orgAction('folder',folder.title,()=>apply(async()=>{
    const {title,rule,version}=folder;
    const payload={title,rule,version,include:folder.include.filter(x=>x!==id),exclude:folder.exclude.filter(x=>x!==id)};
    if(!active)payload.include.push(id);
    else if(rule!=='manual')payload.exclude.push(id);
    try{await api('/chat-folders/'+folder.id,payload,'PUT');}
    catch(e){
     if(current()&&e.status===409){
      await refreshOrganization(true);
      if(open()){
       changing.delete(key);
       const latest=chats.find(c=>c.id===id);
       if(latest)organizeChat(latest,'Папка изменилась на другом устройстве. Проверьте обновлённый список.');
      }
     }
     throw e;
    }
    if(current())await refreshOrganization(true);
   },active?'Чат убран из папки':'Чат добавлен в папку'));
   b.setAttribute('aria-pressed',String(active));b.append(node('small',active?'Убрать':'Добавить'));panel.append(b);
  }
  panel.append(orgAction('plus','Новая папка',()=>editFolder(null,chat)));
  box.append(name,panel,status,node('p','Настройки видны только вам. Архив сохраняет переписку и не отключает уведомления.','org-note'));
 }
 function organizationButton(chat){
  const b=btn('',()=>organizeChat(chat),'chat-organize');
  b.setAttribute('aria-haspopup','dialog');b.setAttribute('aria-label','Управление чатом · '+chat.title);
  b.title='Закрепить, переместить в архив или папку';b.append(icon('more'));return b;
 }
 const filterBar=node('div',undefined,'chat-filters');filterBar.setAttribute('role','group');filterBar.setAttribute('aria-label','Фильтры чатов');
 for(const [key,label] of Object.entries(filterLabels)){
  const b=btn(label,()=>selectFilter(key));b.dataset.chatFilter=key;b.setAttribute('aria-pressed',String(key==='all'));
  if(key==='archive'||key==='unread')b.append(node('span','','org-count'));
  filterBar.append(b);
 }
 const allFilters=btn('',showFilters,'org-filters');
 iconButton(allFilters,'filters','Все фильтры чатов');allFilters.setAttribute('aria-haspopup','dialog');
 filterBar.append(allFilters);
 const inbox=btn('Запросы',()=>openMessengerSpaces('inbox'));
 inbox.id='chat-requests';
 inbox.setAttribute('aria-haspopup','dialog');
 filterBar.querySelector('[data-chat-filter=groups]').after(inbox);
 const hint=node('p','Избранное синхронизируется между вашими устройствами.','chat-filter-hint');hint.hidden=true;
 const importLocal=btn('Перенести избранное из этого браузера',async()=>{
  if(!me||favouriteBusy)return;const account=me.id,session=epoch;favouriteBusy=true;importLocal.disabled=true;
  try{const ids=localFavourites();for(const id of ids){
   if(me?.id!==account||epoch!==session)return;
   const updated=await api('/conversations/'+id+'/favourite',{favourite:true},'PUT');
   if(me?.id!==account||epoch!==session)return;chats=chats.map(c=>c.id===id?{...c,isFavourite:updated.isFavourite}:c);
  }localStorage.removeItem('mango-chat-favourites:'+account);renderChats();}
  catch(e){if(me?.id===account&&epoch===session)toast(e.message||'Не удалось перенести избранное. Повторите попытку.');}
  finally{favouriteBusy=false;importLocal.disabled=false;refreshHeader();}
 },'chat-favourites-import');importLocal.hidden=true;
 function localFavourites(){try{const ids=JSON.parse(localStorage.getItem('mango-chat-favourites:'+me?.id)||'[]');return Array.isArray(ids)?[...new Set(ids)].filter(id=>chats.some(c=>c.id===id&&!c.isFavourite)):[];}catch{return [];}}

 $('chat-filter').after(filterBar,hint);$('chat-filter').placeholder='Поиск чатов';hint.after(importLocal);
 // Folder rules belong to the signed-in user. Overrides can also reference off-screen chats.
 let folders=[],folderOwner=null,checkedAt=0,fetchId=0;
 const folderBar=node('div',undefined,'organizer'),folderChoice=node('select');
 folderChoice.setAttribute('aria-label','Личная папка');
 const addFolder=btn('',()=>editFolder(null)),manage=btn('Править',()=>editFolder(currentFolder()));
 iconButton(addFolder,'plus','Создать папку');
 folderBar.append(icon('folder'),folderChoice,manage,addFolder);
 filterBar.after(folderBar);
 const currentFolder=()=>folders.find(f=>f.id===folderChoice.value);
 function drawFolders(id){
  folderChoice.replaceChildren(new Option('Все папки',''));
  for(const f of folders)folderChoice.add(new Option(f.title,f.id));
  folderChoice.value=folders.some(f=>f.id===id)?id:'';
  manage.hidden=!currentFolder();
 }
 function inFolder(c,f){
  if(!f)return true;
  if(f.exclude.includes(c.id))return false;
  return f.include.includes(c.id)||({direct:c.type==='DIRECT',groups:c.type==='GROUP',unread:c.unreadCount>0,favourites:c.isFavourite})[f.rule]===true;
 }
 function included(c){return inFolder(c,currentFolder());}
 folderChoice.onchange=()=>{manage.hidden=!currentFolder();selectFilter('all');};
 function resetOrganization(){
  fetchId++;folders=[];folderOwner=null;checkedAt=0;
  drawFolders('');
 }
 async function refreshOrganization(force=false){
  if(!me)return;
  if(me.id!==folderOwner){resetOrganization();folderOwner=me.id;}
  if(!force&&Date.now()-checkedAt<15000)return;
  const version=++fetchId;checkedAt=Date.now();
  const list=await api('/chat-folders');
  if(version!==fetchId||folderOwner!==me?.id||!Array.isArray(list?.items))return;
  folders=list.items;drawFolders(folderChoice.value);renderChats();
 }
 function syncFolders(force){void refreshOrganization(force).catch(()=>{checkedAt=0;});}
 window.addEventListener('focus',()=>syncFolders(true));
 document.addEventListener('visibilitychange',()=>{if(!document.hidden)syncFolders(true);});
 const originalLoadChats=loadChats;
 loadChats=async function(){await originalLoadChats();syncFolders(false);};
 function editFolder(folder,initialChat){
  const box=modal(folder?'Настроить папку':'Новая папка'),form=node('form'),id=folder?.id||crypto.randomUUID();
  const session=epoch;
  const title=field(form,'title','Название',folder?.title||'');title.maxLength=40;title.placeholder='Например, Проекты';
  const rules=choose(form,'rule','Добавлять автоматически',[
   ['manual','Только выбранные чаты'],['direct','Личные чаты'],['groups','Все группы'],
   ['unread','Непрочитанные'],['favourites','Избранное']
  ],folder?.rule||'manual');
  const rows=node('div',undefined,'folder-options');
  const overrides=new Map();
  for(const id of folder?.include||[])overrides.set(id,'include');
  for(const id of folder?.exclude||[])overrides.set(id,'exclude');
  if(initialChat)overrides.set(initialChat.id,'include');
  for(const c of chats){
   const row=node('label'),choice=node('select');
   row.append(node('span',c.title),choice);
   choice.add(new Option('По правилу',''));choice.add(new Option('Всегда включать','include'));choice.add(new Option('Исключить','exclude'));
   choice.value=overrides.get(c.id)||'';
   choice.onchange=()=>choice.value?overrides.set(c.id,choice.value):overrides.delete(c.id);
   rows.append(row);
  }
  if(chats.length>8){
   const find=field(form,'filter','Найти чат','','search',false);
   find.oninput=()=>{for(const row of rows.children)row.hidden=!row.firstChild.textContent.toLocaleLowerCase().includes(find.value.trim().toLocaleLowerCase());};
  }
  form.append(rows);
  submit(form,'Сохранить',async()=>{
   const payload={title:title.value.trim(),rule:rules.value,include:[],exclude:[],version:folder?.version||0};
   if(!payload.title)throw Error('Введите название папки');
   for(const [chat,kind] of overrides)payload[kind].push(chat);
   try{await api('/chat-folders/'+id,payload,'PUT');}catch(e){syncFolders(true);throw e;}
   if(epoch!==session)return;
   await refreshOrganization(true);
   if(epoch!==session||!box.contains(form)||!$('modal').open)return;
   $('modal').close();drawFolders(id);selectFilter('all');
  });
  if(folder)form.append(btn('Удалить папку',async()=>{
   if(!confirm('Удалить папку? Все чаты сохранятся.'))return;
   try{await api('/chat-folders/'+id+'?version='+folder.version,undefined,'DELETE');}
   finally{if(epoch===session)syncFolders(true);}
   if(box.contains(form))$('modal').close();
  }));
  box.append(form);title.focus();
 }
 drawFolders('');
 const heading=document.querySelector('.conversation-header'),identity=heading.firstElementChild;identity.classList.add('conversation-identity');
 const headerAvatar=node('span');headerAvatar.id='chat-header-avatar';heading.prepend(headerAvatar);
 const favourite=btn('',toggleFavourite);favourite.id='chat-favourite';iconButton(favourite,'star','Добавить чат в избранное');favourite.hidden=true;heading.append(favourite);
 const showChatList=()=>{document.body.classList.remove('chat-open');renderChats();$('chat-filter').focus();};
 const listButton=btn('',showChatList);listButton.id='chat-list-toggle';iconButton(listButton,'chat','Все чаты');heading.prepend(listButton);
 function refreshHeader(){const c=selected&&chats.find(x=>x.id===selected.id)||selected;headerAvatar.replaceChildren();headerAvatar.hidden=!c;favourite.hidden=!c;favourite.disabled=favouriteBusy;if(c){headerAvatar.append(avatar(c.title,c.avatarUrl,c.id));const active=favourites.has(c.id);favourite.setAttribute('aria-pressed',String(active));favourite.title=active?'Убрать чат из избранного':'Добавить чат в избранное';favourite.setAttribute('aria-label',favourite.title);}for(const b of heading.querySelectorAll('#chat-search,.call-actions button'))b.disabled=!c;}
 renderChats=function(){
  loadFavourites();
  draftWasVisible=!!selected&&hasDraft(selected);
  const list=$('chat-list'),q=$('chat-filter').value.trim().toLocaleLowerCase();
  const scope=chats.filter(included);
  const visible=scope.filter(c=>(c.title||'').toLocaleLowerCase().includes(q)&&matches(c,filter,q))
   .sort((a,b)=>Number(!!b.isPinned)-Number(!!a.isPinned));
  // A live refresh can reorder or replace rows between ArrowDown and Enter.
  const focused=list.contains(document.activeElement)?document.activeElement:null;
  const activeRow=focused?.closest('.chat-row');
  const activeId=activeRow?.querySelector('.chat-item')?.dataset.chatId;
  const activeControl=focused?.matches('.chat-reminder')?'.chat-reminder':
   focused?.matches('.chat-organize')?'.chat-organize':'.chat-item';
  let restoreFocus=null;
  list.replaceChildren();
  for(const c of visible){
   const b=btn('',()=>openChat(c),'chat-item'+(selected?.id===c.id?' selected':'')+(c.unreadCount?' has-unread':''));
   b.dataset.chatId=c.id;b.setAttribute('aria-current',String(selected?.id===c.id));
   const content=node('span',undefined,'chat-item-content'),top=node('span',undefined,'chat-item-top'),bottom=node('span',undefined,'chat-item-bottom');
   if(c.type==='GROUP')top.append(icon('people'));
   top.append(node('strong',c.title));
   if(Date.parse(c.mutedUntil)>Date.now()){
    const mark=icon('silent');mark.removeAttribute('aria-hidden');mark.setAttribute('role','img');
    mark.setAttribute('aria-label','Уведомления отключены');top.append(mark);
   }
   const time=timeLabel(c.lastMessage?.createdAt);if(time)top.append(time);
   const m=c.lastMessage,preview=m?.deletedAt?'Сообщение удалено':m?.body||(m?'Вложение':'Начните разговор');
   if(c.isArchived)bottom.append(node('span','Архив','org-archived'));
   if(!chatSecurity.enabled('hidePreview')){
    // Never duplicate the text of an unsent or protected message into the sidebar.
    if(hasDraft(c))bottom.append(node('span','Черновик','preview org-draft'));
    else bottom.append(node('span',(m?.senderId===me?.id?'Вы: ':'')+preview,'preview'));
   }
   if(c.isPinned){
    const pin=node('span',undefined,'org-pin');pin.title='Закреплён';pin.setAttribute('role','img');pin.setAttribute('aria-label',pin.title);
    pin.append(icon('pin'));bottom.append(pin);
   }
   if(favourites.has(c.id)){const star=node('span',undefined,'chat-favourite-mark');star.append(icon('star'));star.title='Избранный чат';bottom.append(star);}
   if(c.unreadCount){const badge=node('span',c.unreadCount>99?'99+':c.unreadCount,'badge');badge.setAttribute('aria-label','Непрочитанных: '+c.unreadCount);bottom.append(badge);}
   content.append(top,bottom);b.append(avatar(c.title,c.avatarUrl,c.id),content);
   const row=node('div',undefined,'chat-row');
   row.append(b,reminderButton(c),organizationButton(c));list.append(row);
   if(activeId===String(c.id))restoreFocus=row.querySelector(activeControl);
  }
  if(activeId&&!document.querySelector('dialog[open]')){
   (restoreFocus||$('chat-filter')).focus({preventScroll:true});
  }
  if(!visible.length){
   const box=node('div',undefined,'chat-list-empty');
   const empty={
    favourites:['Здесь будут избранные чаты','Откройте чат и нажмите звезду в его шапке.'],
    unread:['Всё прочитано','Новые сообщения появятся здесь.'],
    drafts:['Черновиков пока нет','Здесь появятся чаты с неотправленным текстом в этой вкладке.'],
    later:['Напоминаний пока нет','Нажмите на часы рядом с чатом. Отметку увидите только вы. Статус прочтения сохранится.'],
    groups:['Групп пока нет','Создайте группу кнопкой «Новый чат».'],
    direct:['Личных чатов пока нет','Начните разговор кнопкой «Новый чат».'],
    archive:['Архив пуст','Нажмите «…» рядом с чатом и выберите «В архив».']
   };
   const [label,help]=q?['Ничего не найдено','Попробуйте другое имя или название.']:empty[filter]||
    (currentFolder()?['В этой папке пока нет чатов','Нажмите «Править», чтобы выбрать чаты.']:['Начните разговор','Новый разговор можно начать кнопкой «Новый чат».']);
   box.append(icon('chat'),node('strong',label),node('p',help));list.append(box);
  }
  for(const b of filterBar.querySelectorAll('[data-chat-filter]')){
   const key=b.dataset.chatFilter;
   b.setAttribute('aria-pressed',String(key===filter));
   const counter=b.querySelector('.org-count');
   if(counter){
    const count=scope.filter(c=>matches(c,key,'')).length;
    counter.hidden=!count;counter.textContent=count>99?'99+':String(count);
   }
  }
  hint.hidden=filter!=='favourites';importLocal.hidden=filter!=='favourites'||!localFavourites().length;refreshHeader();
  const account=$('account');iconButton(account,'profile','Профиль: '+(me?.displayName||'Аккаунт'));
  const menuIdentity=document.querySelector('.rail-account-identity');if(menuIdentity)menuIdentity.replaceChildren(node('strong',me?.displayName||'Аккаунт'),node('span',me?.username?'@'+me.username:'','small muted'));
 };
 const findChat=$('chat-filter');
 findChat.oninput=renderChats;
 findChat.setAttribute('aria-keyshortcuts','Control+k Meta+k');
 findChat.title='Поиск чатов · Ctrl+K / ⌘K';
 $('tab-chats').addEventListener('click',()=>{document.body.classList.remove('chat-open');renderChats();});
 document.addEventListener('keydown',event=>{
  if(!me||screen!=='chats'||event.isComposing||event.defaultPrevented||document.querySelector('dialog[open]')||chatSecurity.hidden())return;
  if((event.ctrlKey||event.metaKey)&&!event.shiftKey&&!event.altKey&&event.code==='KeyK'){
   event.preventDefault();showChatList();findChat.select();return;
  }
  const here=event.target===findChat,chatButton=event.target.closest?.('.chat-item');
  if((!here&&!chatButton)||event.altKey||event.ctrlKey||event.metaKey||event.shiftKey)return;
  if(event.key==='Escape'){event.preventDefault();findChat.value='';renderChats();findChat.focus();return;}
  const items=[...$('chat-list').querySelectorAll('.chat-item')];
  if(event.key==='Enter'&&here&&findChat.value.trim()&&items.length){event.preventDefault();items[0].click();return;}
  if(event.key!=='ArrowDown'&&event.key!=='ArrowUp')return;
  event.preventDefault();
  const next=items.indexOf(chatButton)+(event.key==='ArrowDown'?1:-1);
  (items[next]||findChat).focus();
 });
 let draftWasVisible=false;
 $('message-text').addEventListener('input',()=>{
  if(!selected)return;
  const visible=hasDraft(selected);
  if(draftWasVisible!==visible){draftWasVisible=visible;renderChats();}
 });
 const oldOpen=openChat;openChat=async function(c){if(sending)return oldOpen(c);document.body.classList.add('chat-open');await oldOpen(c);refreshHeader();};
 const oldScreen=showScreen;showScreen=function(name){oldScreen(name);if(name==='chats'&&!selected)document.body.classList.remove('chat-open');document.querySelectorAll('.app-header nav button').forEach(b=>b.setAttribute('aria-current',b.classList.contains('active')?'page':'false'));};
 const oldLogout=logoutLocal;logoutLocal=function(){document.body.classList.remove('chat-open');owner=null;filter='all';favourites.clear();resetOrganization();$('chat-filter').value='';filterBar.scrollLeft=0;return oldLogout();};

 const nav=document.querySelector('.app-header nav');nav.setAttribute('aria-label','Разделы Mango');
 const story=document.querySelector('.stories-entry');if(story){story.classList.remove('stories-entry');iconButton(story,'stories','Истории');nav.append(story);}
 for(const [id,label]of [['tab-chats','Чаты'],['tab-tasks','Задачи'],['tab-boards','Доски']]){const b=$(id);b.classList.add('rail-item');b.append(node('span',label,'rail-label'));}
 if(story){story.classList.add('rail-item');story.append(node('span','Истории','rail-label'));}
 const oldNavigationIcon=navigationIcon;navigationIcon=function(button,kind,label,count=0){oldNavigationIcon(button,kind,label,count);if(button.classList.contains('rail-item'))button.append(node('span',label,'rail-label'));};
 const brand=document.querySelector('.app-header .brand');brand.setAttribute('aria-label','Mango — главная');for(const n of [...brand.childNodes])if(n.nodeType===Node.TEXT_NODE)n.remove();
 const accountArea=document.querySelector('.header-account'),more=node('details',undefined,'rail-more'),summary=node('summary');summary.title='Ещё';summary.setAttribute('aria-label','Ещё');summary.append(icon('more'));const menu=node('div',undefined,'rail-more-menu');menu.append($('welcome'),$('open-admin'),$('logout'));more.append(summary,menu);accountArea.append(more);menu.addEventListener('click',e=>{if(e.target.closest('button'))more.open=false;});document.addEventListener('click',e=>{if(!more.contains(e.target))more.open=false;});document.addEventListener('keydown',e=>{if(e.key==='Escape')more.open=false;});
 $('welcome').classList.remove('nav-icon');$('welcome').replaceChildren(icon('star'),document.createTextNode('Первые шаги'));
 const menuIdentity=node('div',undefined,'rail-account-identity'),profileLink=btn('',()=>$('account').click());profileLink.append(icon('profile'),node('span','Мой профиль'));menu.prepend(menuIdentity,profileLink);
 const effects=btn('',()=>{
   const prefs=document.createElement('mango-motion-options');
   prefs.setAttribute('open','');
   modal('Анимации').append(prefs);
 });
 effects.append(icon('star'),node('span','Анимации'));
 const privacy=btn('',chatSecurity.options);
 privacy.id='chat-protection';
 privacy.append(composeIcon('M12 2 4 5v6c0 5 3 9 8 11 5-2 8-6 8-11V5L12 2 M9 12l2 2 4-5'),node('span','Конфиденциальность чатов'));
 $('logout').before(effects,privacy);
 $('logout').replaceChildren(composeIcon('M9 5H4v14h5M13 8l4 4-4 4M8 12h12'));$('logout').append(node('span','Выйти'));$('logout').classList.add('account-logout');
 summary.addEventListener('keydown',e=>{if(e.key==='ArrowDown'){e.preventDefault();more.open=true;profileLink.focus();}});
 menu.addEventListener('keydown',e=>{if(e.key==='Escape'){more.open=false;summary.focus();}if(e.key==='ArrowDown'||e.key==='ArrowUp'){const items=[...menu.querySelectorAll('button')].filter(b=>!b.hidden&&!b.disabled&&b.getClientRects().length);const index=items.indexOf(document.activeElement);if(items.length){e.preventDefault();items[(index+(e.key==='ArrowDown'?1:items.length-1))%items.length].focus();}}});
 iconButton($('new-chat'),'plus','Новый чат');iconButton($('chat-info'),'people','Участники');iconButton($('chat-search'),'search','Поиск в чате');iconButton(heading.querySelector('[aria-label="Аудиозвонок"]'),'phone','Аудиозвонок');iconButton(heading.querySelector('[aria-label="Видеозвонок"]'),'video','Видеозвонок');iconButton($('emoji'),'smile','Выбрать эмоджи');iconButton($('composer').querySelector('[type="submit"]'),'send','Отправить сообщение');
 const attach=document.querySelector('.attach');attach.replaceChildren(icon('attach'),$('attachment'));
 const conversation=document.querySelector('.conversation');let swipe=null;conversation.addEventListener('touchstart',e=>{const t=e.touches[0];swipe=t.clientX<28?{x:t.clientX,y:t.clientY}:null;},{passive:true});conversation.addEventListener('touchend',e=>{const t=e.changedTouches[0];if(swipe&&t.clientX-swipe.x>80&&Math.abs(t.clientY-swipe.y)<60)document.body.classList.remove('chat-open');swipe=null;},{passive:true});

 // Conversation tools use the existing memberships, attachments and draft. Never send on selection.
 const desk=$('chats-screen'), input=$('message-text'), face=$('emoji');
 const wide=matchMedia('(min-width: 1350px)');
 const dock=node('aside',undefined,'desk-picker');
 dock.hidden=true;dock.id='desk-picker';dock.setAttribute('aria-label','Эмодзи и стикеры');
 face.setAttribute('aria-controls',dock.id);face.setAttribute('aria-expanded','false');
 desk.append(dock);
 const symbols={
  back:'M20 12H4m7-7-7 7 7 7',dots:'M12 5h.01M12 12h.01M12 19h.01', close:'M6 6l12 12M6 18 18 6',
  media:'M3 4h18v16H3zM3 16l6-6 6 6 3-3 3 3M15 8h.1',
  files:'M6 2h8l5 5v15H6zM14 2v6h5M9 13h7m-7 4h5',
  links:'M9 15l6-6M11 7l2-2a4.25 4.25 0 0 1 6 6l-2 2M7 11l-2 2a4.25 4.25 0 0 0 6 6l2-2',
  sound:'M8 18V6l12-3v12M8 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0M20 15a3 3 0 1 1-6 0 3 3 0 0 1 6 0',
  info:'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0M12 11v6M12 7h.01',
  heart:'M12 21C10 19 2 14 2 8a5 5 0 0 1 10-1 5 5 0 0 1 10 1c0 6-8 11-10 13Z',
  leaf:'M20 3C8 3 2 7 4 15s18 5 16-12ZM3 21 15 9',
  food:'M12 6C1-1 0 18 9 21l3-1 3 1C24 18 23-1 12 6Zm0 0c0-3 2-4 5-4',
  ball:'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0M2 12h20M12 2v20M5 5q8 7 0 14M19 5q-8 7 0 14',
  panel:'M3 4h18v16H3zM15 4v16', down:'M5 9l7 7 7-7'
 };
 Object.assign(paths,symbols);
 iconButton(listButton,'back','Все чаты');
 function tool(kind,label,fn){
  const el=btn('',fn);iconButton(el,kind,label);return el;
 }
 const categories=[
  ['smile','Смайлы и люди','радость улыбка смех лицо люди смайл','😀 😃 😄 😁 😆 😅 😂 🤣 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😗 😙 😚 😋 😛 😝 😜 🤪 🤨 🧐 🤓 😎 🥸 🤩 🥳 😏 😒 😞 😔 😟 😕 🙁 ☹️ 😣 😖 😫 😩 🥺 😢 😭 😤 😠 😡 🤬 🤯 😳 🥵 🥶 😱 😨 😰 😥 😓 🤗 🤔 🫣 🤭 🤫 🤥 😶 😐 😑 😬 🙄 😮 😧 😲 🥱 😴 🤤 😪 😵 🤐 🥴 🤢 🤮 🤧 😷 🤒 🤕 🤠 🤑 👻 🤖 😺 😹 🙀'],
  ['people','Жесты','рука привет класс палец лайк спасибо','👋 🤚 🖐️ ✋ 🖖 👌 🤌 🤏 ✌️ 🤞 🫶 🤟 🤘 🤙 👈 👉 👆 👇 👍 👎 ✊ 👊 👏 🙌 🤲 🤝 🙏 💪 👀 🧠 ✍️'],
  ['heart','Сердца и символы','любовь сердце сердц цвет огонь искры','❤️ 🧡 💛 💚 🩵 💙 💜 🖤 🤍 🤎 💔 💗 💖 💞 💕 💌 💯 ✅ ❌ ❗ ❓ 🔥 ⭐ ✨ ⚡ 💫 💡 🎉 🎁 🥇'],
  ['leaf','Животные и природа','кот собака животные природа цветы погода','🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🐧 🦆 🐥 🐢 🐬 🐝 🦋 🌸 🌹 🌻 🌵 🌿 🍁 🌲 🌍 ☀️ 🌙 🌧️ 🌈 ❄️'],
  ['food','Еда и напитки','еда напитки фрукты кофе чай манго','🥭 🍏 🍎 🍊 🍋 🍌 🍉 🍇 🍓 🍒 🍍 🥝 🥑 🥕 🍞 🧀 🍔 🍟 🍕 🥗 🍣 🍩 🍪 🍰 ☕ 🍵 🥤 🥂'],
  ['ball','Досуг и поездки','спорт путешествия транспорт музыка','⚽ 🏀 🏈 🎾 🏐 🏓 🥅 ⛷️ 🎯 🎮 🎨 🎬 🎧 🎸 🎵 🏆 🚲 🚙 🚕 🚂 ✈️ 🚀 ⛵ 🏝️ ⛺ 🏠 🗺️']
 ];
 const common=['😂','🥰','😘','😍','👍','🔥','😀','🤔','👋','❤️','🙏','🎉','💯','✨'];
 const tags=new Map(Object.entries({'👍':'класс лайк палец','👎':'дизлайк','🔥':'огонь пламя','😂':'смех слезы','😘':'поцелуй','🤔':'думаю','🙏':'спасибо','👋':'привет','🥭':'манго','🎉':'праздник','🐱':'кот','🐶':'собака','☕':'кофе','🚀':'ракета','✅':'галочка'}));
 const tabs=node('div',undefined,'desk-tabs'),pickerBody=node('div',undefined,'desk-pick-body');
 const hidePicker=tool('close','Закрыть панель',()=>{preferred=false;togglePicker(false);face.focus()});
 const tabNames=['Эмодзи','Стикеры','GIF'];
 let preferred,tabIndex=0,revision=0,currentChat=null;
 const tabButtons=tabNames.map((name,i)=>btn(name,()=>showTab(i)));
 tabs.append(...tabButtons,hidePicker);dock.append(tabs,pickerBody);
 function togglePicker(value){
  const pin=atEnd;
  dock.hidden=!value;face.setAttribute('aria-expanded',String(value));
  if(value)showTab(tabIndex);else{revision++;pickerBody.replaceChildren()}
  if(pin)list.scrollTop=list.scrollHeight;
 }
 function chooseEmoji(symbol){
  if(insertEmoji(symbol)&&!wide.matches)togglePicker(false);
 }
 function emojiContent(){
  const bar=node('div',undefined,'desk-categories'),q=node('input'),area=node('div',undefined,'desk-emoji-list');
  q.type='search';q.placeholder='Поиск';q.setAttribute('aria-label','Поиск эмодзи');
  bar.append(q);
  const sections=[['','Часто используют','',common.join(' ')],...categories].map(([kind,title,terms,icons])=>{
   const section=node('section'),grid=node('div',undefined,'desk-symbols');
   section.append(node('h3',title),grid);area.append(section);
   if(kind)bar.append(tool(kind,title,()=>{q.value='';q.oninput();section.scrollIntoView({block:'start'})}));
   const buttons=icons.split(' ').map(symbol=>{
    const b=btn(symbol,()=>chooseEmoji(symbol));grid.append(b);return b;
   });
   return {section,terms:terms+' '+title.toLowerCase(),buttons};
  });
  const none=node('p','Ничего не найдено','desk-empty');none.hidden=true;area.append(none);
  const reset=emojiNavigation(area,'Эмодзи',q);
  reset();
  q.oninput=()=>{
   const value=q.value.toLowerCase().trim(), specific=[...tags.values()].some(t=>t.includes(value));
   let total=0;
   for(const {section,terms,buttons} of sections){
    let count=0;
    for(const b of buttons){
     const symbol=b.textContent;
     b.hidden=!!value&&(section===sections[0].section||!(symbol.includes(value)||tags.get(symbol)?.includes(value)||(!specific&&terms.includes(value))));
     if(!b.hidden)count++;
    }
    section.hidden=!count;total+=count;
   }
   none.hidden=!!total;area.scrollTop=0;reset();
  };
  pickerBody.append(bar,area);
 }
 function showTab(index){
  tabIndex=index;const generation=++revision,owner=selected?.id,session=epoch;
  const live=()=>generation===revision&&selected?.id===owner&&session===epoch&&!dock.hidden;
  tabButtons.forEach((b,i)=>b.setAttribute('aria-pressed',String(index===i)));
  pickerBody.replaceChildren();
  if(index===0){emojiContent();return}
  const panel=node('section',undefined,'desk-library');
  pickerBody.append(panel);
  if(index===2){
   const file=node('input');file.type='file';file.accept='image/gif';file.hidden=true;
   file.onchange=()=>{
    const gif=file.files[0];file.value='';
    if(!gif||!live())return;
    try{
     if(gif.type!=='image/gif')throw Error('Выберите GIF-файл');
     window.mangoAddDraftFiles([gif]);togglePicker(false);input.focus();
    }catch(e){toast(e.message)}
   };
   panel.append(icon('media'),node('h3','GIF из файла'),node('p','Выберите анимацию на устройстве. Она появится в черновике.'),btn('Выбрать GIF',()=>file.click(),'primary'),file);
   return;
  }
  panel.append(btn('Мои стикеры',()=>window.mangoOpenStickers(),'primary'),node('p','Создавайте стикеры или добавляйте их из личной коллекции.'));
  const grid=node('div',undefined,'desk-stickers');panel.append(grid);
  window.mangoStickerGrid?.(grid, live,()=>{if(!wide.matches)togglePicker(false);input.focus()});
 }
 face.onclick=()=>{
  preferred=dock.hidden;togglePicker(preferred);
  if(preferred)pickerBody.querySelector('input[type=search],button')?.focus({preventScroll:true});
 };
 function syncDock(){
  if(currentChat===selected?.id)return;
  currentChat=selected?.id;atEnd=true;jump.hidden=true;
  tabIndex=0;
  togglePicker(!!selected&&(preferred??wide.matches)&&wide.matches);
 }
 wide.addEventListener('change',()=>togglePicker(!!selected&&wide.matches&&preferred!==false));
 const moreChat=node('details',undefined,'desk-more'),trigger=node('summary');
 trigger.setAttribute('aria-label','Меню чата');trigger.title='Меню чата';trigger.append(icon('dots'));
 const actions=node('div',undefined,'desk-actions');moreChat.append(trigger,actions);heading.append(moreChat);
 function menuItem(kind,title,fn){
  const action=btn(title,()=>{moreChat.open=false;return fn()});action.prepend(icon(kind));return action;
 }
 function details(){
  if(!selected)return;
  const chat=selected,group=chat.type==='GROUP',version=epoch;
  const body=modal(group?'Информация о группе':'Информация о чате');
  const profile=node('div',undefined,'desk-profile'),title=node('strong',chat.title),subtitle=node('span',group?'Группа':'Личный чат');
  profile.append(avatar(chat.title,chat.avatarUrl,chat.id),title,subtitle);
  const shortcuts=node('div',undefined,'desk-shortcuts');
  shortcuts.append(menuItem('search','Поиск',()=>$('chat-search').click()),menuItem('people','Участники',()=>$('chat-info').click()),
   menuItem('star',favourite.getAttribute('aria-pressed')==='true'?'Убрать звезду':'В избранное',()=>{$('modal').close();favourite.click()}));
  const media=node('div',undefined,'desk-media-list');
  body.append(profile,shortcuts,media);
  if(group)api('/conversations/'+chat.id+'/members').then(data=>{
   if(epoch===version&&selected?.id===chat.id&&profile.isConnected&&data.items?.length){
    const n=data.items.length;
    subtitle.textContent=n+' '+({one:'участник',few:'участника',many:'участников'}[new Intl.PluralRules('ru').select(n)]||'участников');
   }
  }).catch(()=>{ /* The participants button can retry. */ });
  const types=[['media','Фотографии'],['video','Видео'],['files','Файлы'],['sound','Аудио'],['links','Ссылки'],['smile','GIF']];
  const groups=types.map(()=>[]);
  for(const m of [...messages.values()].reverse()){
   if(m.deletedAt||m.conversationId!==chat.id)continue;
   for(const a of m.attachments||[]){
    const mime=(a.mimeType||'').split(';')[0].toLowerCase();
    groups[mime==='image/gif'?5:mime.startsWith('image/')?0:mime.startsWith('video/')?1:mime.startsWith('audio/')?3:2].push([m,a.fileName||a.name||mime]);
   }
   for(const [link] of (m.body||'').matchAll(/https?:\/\/[^\s<>]+/gi))groups[4].push([m,link]);
  }
  const draw=()=>{
   media.replaceChildren(node('small','В загруженных сообщениях'));
   types.forEach(([kind,label],i)=>{
    const rows=groups[i],item=menuItem(kind,label,()=>{
     media.replaceChildren(menuItem('down','К разделам',draw));
     for(const [m,text] of rows)media.append(menuItem(kind,text,()=>{
      if(selected?.id!==chat.id||epoch!==version)return;
      const el=[...$('messages').children].find(n=>n.dataset.messageId===m.id);
      if(!el){toast('Сообщение больше не загружено');return}
      $('modal').close();el.scrollIntoView({block:'center'});el.classList.add('desk-found');setTimeout(()=>el.classList.remove('desk-found'),1700);
     }));
    });
    item.disabled=!rows.length;item.append(node('span',rows.length));media.append(item);
   });
  };
  draw();
 }
 const title=$('chat-title');
 headerAvatar.onclick=details;
 title.onclick=details;title.setAttribute('aria-haspopup','dialog');
 title.onkeydown=e=>{if(['Enter',' '].includes(e.key)){e.preventDefault();details()}};
 async function toggleNotifications(){
  if(!selected)return;
  const id=selected.id,version=epoch,muted=!(Date.parse(selected.mutedUntil)>Date.now());
  await savePreference(id,'mute',muted);
  if(epoch!==version)return;
  renderChats();
  toast(muted?'Уведомления чата отключены':'Уведомления чата включены');
 }
 moreChat.ontoggle=()=>{
  if(!moreChat.open||!selected)return;
  actions.replaceChildren(
   menuItem('info',selected.type==='GROUP'?'Информация о группе':'Информация о чате',details),
   menuItem('search','Поиск в чате',()=>$('chat-search').click()),
   menuItem('folder','Папки, закрепление и архив',()=>organizeChat(selected)),
   menuItem('star',favourite.getAttribute('aria-pressed')==='true'?'Убрать из избранного':'Добавить в избранное',()=>favourite.click()),
   menuItem('people','Участники',()=>$('chat-info').click()),
   menuItem('info',Date.parse(selected.mutedUntil)>Date.now()?'Включить уведомления':'Отключить уведомления',toggleNotifications),
   menuItem('panel',dock.hidden?'Открыть панель эмодзи':'Скрыть панель эмодзи',()=>face.click())
  );
  for(const call of heading.querySelectorAll('.call-actions button')){
   const label=call.getAttribute('aria-label')||call.title;
   if(label&&!call.disabled)actions.append(menuItem(label.includes('Видео')?'video':'phone',label,()=>call.click()));
  }
 };
 document.addEventListener('click',e=>{
  if(!moreChat.contains(e.target))moreChat.open=false;
  if(!wide.matches&&!dock.hidden&&!dock.contains(e.target)&&!moreChat.contains(e.target)&&!face.contains(e.target)&&!$('modal').open)togglePicker(false);
 });
 document.addEventListener('keydown',e=>{
  if(e.key!=='Escape'||$('modal').open||desk.hidden)return;
  if(moreChat.open){moreChat.open=false;trigger.focus()}
  else if(!dock.hidden){preferred=false;togglePicker(false);face.focus()}
 });
 const list=$('messages');
 let atEnd=true;
 const jump=tool('down','К последним сообщениям',()=>{list.scrollTop=list.scrollHeight});
 jump.classList.add('desk-jump');jump.hidden=true;conversation.append(jump);
 function trackPosition(){
  if(!list.clientHeight)return;
  const distance=list.scrollHeight-list.scrollTop-list.clientHeight;
  atEnd=distance<60;
  jump.hidden=distance<180;
 }
 list.addEventListener('scroll',trackPosition,{passive:true});
 // Preserve the reading position when resizing or showing the draft tray.
 new ResizeObserver(()=>{
  if(!list.clientHeight)return;
  if(atEnd)list.scrollTop=list.scrollHeight;
  trackPosition();
 }).observe(list);
 const drawChats=renderChats;
 renderChats=function(){
  drawChats();moreChat.hidden=!selected;title.tabIndex=selected?0:-1;
  if(selected)title.setAttribute('role','button');else title.removeAttribute('role');
  if(!selected)moreChat.open=false;
  syncDock();
 };
 const resetSession=logoutLocal;
 logoutLocal=function(){togglePicker(false);preferred=undefined;currentChat=null;moreChat.open=false;return resetSession()};
 moreChat.hidden=true;title.tabIndex=-1;
})();
