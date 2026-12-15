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
 for(const c of chats.slice(0,12)){const b=btn(c.title,async()=>{showScreen('chats');await openChat(c);});if(c.unreadCount)b.append(node('span',c.unreadCount,'badge'));workspaceSidebar.append(b);}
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
 const paths={chat:'M21 11a8 8 0 0 1-8 8H7l-4 3V11a9 9 0 1 1 18 0Z',plus:'M12 5v14M5 12h14',search:'M21 21l-5-5M18 10a8 8 0 1 1-16 0 8 8 0 0 1 16 0',star:'m12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2-5.6-3-5.6 3 1.1-6.2L3 9.6l6.2-.9L12 3Z',phone:'M5 3h4l2 5-3 2a14 14 0 0 0 6 6l2-3 5 2v4a2 2 0 0 1-2 2C10 21 3 14 3 5a2 2 0 0 1 2-2Z',video:'M3 5h12v14H3zM15 10l6-4v12l-6-4',people:'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8M17 4a4 4 0 0 1 0 8M22 21v-2a4 4 0 0 0-3-4',attach:'m8 12 6-6a3 3 0 0 1 4 4l-8 8a5 5 0 0 1-7-7l9-9',smile:'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M8 14c2 3 6 3 8 0M8 9h.01M16 9h.01',send:'m22 2-7 20-4-9-9-4L22 2ZM11 13 22 2',profile:'M20 21a8 8 0 0 0-16 0M12 13a5 5 0 1 0 0-10 5 5 0 0 0 0 10',more:'M5 12h.01M12 12h.01M19 12h.01',stories:'M12 3a9 9 0 0 1 9 9M21 16a9 9 0 0 1-7 5M9 21a9 9 0 0 1-6-7M3 9a9 9 0 0 1 5-6M10 8l6 4-6 4V8Z'};
 function icon(kind){const s=document.createElementNS('http://www.w3.org/2000/svg','svg');s.setAttribute('viewBox','0 0 24 24');s.setAttribute('fill','none');s.setAttribute('stroke','currentColor');s.setAttribute('stroke-width','1.8');s.setAttribute('stroke-linecap','round');s.setAttribute('stroke-linejoin','round');s.setAttribute('aria-hidden','true');const p=document.createElementNS(s.namespaceURI,'path');p.setAttribute('d',paths[kind]);s.append(p);return s;}
 function iconButton(b,kind,label){if(!b)return;b.replaceChildren(icon(kind));b.title=label;b.setAttribute('aria-label',label);b.classList.add('shell-icon');}
 function avatar(title,url,id){const el=node('span',undefined,'chat-avatar avatar-tone-'+([...String(id||title)].reduce((a,c)=>a+c.codePointAt(0),0)%5));el.setAttribute('aria-hidden','true');el.textContent=(title||'?').trim().split(/\s+/).slice(0,2).map(s=>Array.from(s)[0]).join('').toLocaleUpperCase();if(url){try{const u=new URL(url,location.origin);if((u.origin===location.origin&&['https:','http:'].includes(u.protocol))||(/^data:image\/(jpeg|png|webp|gif);base64,[A-Za-z0-9+/=]+$/.test(url)&&url.length<500000)){const img=node('img');img.alt='';img.loading='lazy';img.referrerPolicy='no-referrer';img.src=u.href;img.onerror=()=>img.remove();el.append(img);}}catch{}}return el;}
 function timeLabel(value){const d=new Date(value);if(!value||!Number.isFinite(d.getTime()))return null;const now=new Date(),yesterday=new Date(now);yesterday.setDate(now.getDate()-1);let label=d.toLocaleDateString('ru-RU',{day:'numeric',month:'short',...(d.getFullYear()!==now.getFullYear()?{year:'numeric'}:{})});if(d.toDateString()===now.toDateString())label=d.toLocaleTimeString('ru-RU',{hour:'2-digit',minute:'2-digit'});else if(d.toDateString()===yesterday.toDateString())label='Вчера';const t=node('time',label,'chat-time');t.dateTime=d.toISOString();t.title=d.toLocaleString('ru-RU');return t;}
 let filter='all',owner=null,favourites=new Set(),favouriteBusy=false;
 function loadFavourites(){if(owner!==me?.id){owner=me?.id||null;filter='all';}favourites=new Set(chats.filter(c=>c.isFavourite).map(c=>c.id));}
 async function toggleFavourite(){
  if(!selected||!me||favouriteBusy)return;
  const account=me.id,id=selected.id,session=epoch;favouriteBusy=true;refreshHeader();
  try {
   const updated=await api('/conversations/'+id+'/favourite',{favourite:!favourites.has(id)},'PUT');
   if(me?.id!==account||epoch!==session)return;
   chats=chats.map(c=>c.id===id?updated:c);if(selected?.id===id)selected=updated;renderChats();
  }catch(e){if(me?.id===account&&epoch===session)toast(e.message||'Не удалось сохранить избранное. Попробуйте ещё раз.');}
  finally{favouriteBusy=false;refreshHeader();}
 }
 const filterBar=node('div',undefined,'chat-filters');filterBar.setAttribute('role','group');filterBar.setAttribute('aria-label','Фильтры чатов');
 for(const [key,label]of [['all','Все'],['unread','Непрочитанные'],['favourites','Избранное'],['groups','Группы'],['archive','Архив']]){const b=btn(label,()=>{filter=key;renderChats();});b.dataset.chatFilter=key;b.setAttribute('aria-pressed',String(key==='all'));filterBar.append(b);}
 const names=()=>[...new Set(chats.map(c=>c.folder).filter(Boolean))].sort((a,b)=>a.localeCompare(b,'ru'));
 function editFolder(){
  if(!me||!chats.length){toast('Чтобы выбрать папку, начните чат.');return;}
  const account=me.id,session=epoch,body=modal('Папки и архив');
  const form=node('form',undefined,'organize-form');
  const chat=node('select'),folder=node('input'),archive=node('input'),options=node('datalist');
  chat.id='organize-chat';folder.id='organize-folder';archive.id='organize-archive';
  folder.type='text';folder.maxLength=40;folder.placeholder='Без папки';folder.autocomplete='off';
  options.id='saved-folders';folder.setAttribute('list',options.id);
  for(const title of names())options.append(new Option(title,title));
  archive.type='checkbox';
  for(const c of chats)chat.append(new Option(c.title,c.id));
  if(chats.some(c=>c.id===selected?.id))chat.value=selected.id;
  const update=()=>{
   const c=chats.find(x=>x.id===chat.value);
   folder.value=c?.folder||'';archive.checked=!!c?.isArchived;
  };
  chat.onchange=update;update();
  function field(label,item){
   const title=node('label',label);title.htmlFor=item.id;
   form.append(title,item);
  }
  field('Чат',chat);field('Папка',folder);form.append(options);
  const check=node('label',undefined,'organize-check');
  check.append(archive,document.createTextNode('Переместить в архив'));
  const save=node('button','Сохранить','primary');save.type='submit';
  const message=node('p');message.setAttribute('role','alert');
  form.append(check,node('p','Чтобы убрать чат из папки, очистите название. Архив сохраняет историю и уведомления.','small muted'),message,save);
  form.onsubmit=async event=>{
   event.preventDefault();
   if(save.disabled||me?.id!==account||epoch!==session)return;
   save.disabled=chat.disabled=folder.disabled=archive.disabled=true;
   const id=chat.value;
   try{
    const result=await api('/conversations/'+id+'/organization',{folder:folder.value.trim(),archived:archive.checked},'PUT');
    if(me?.id!==account||epoch!==session)return;
    if(result?.id!==id)throw Error('Сервер не подтвердил изменение');
    chats=chats.map(c=>c.id===id?result:c);
    if(selected?.id===id)selected=result;
    renderChats();
    if(form.isConnected)$('modal').close();
   }catch(e){message.textContent=e.message||'Не удалось сохранить. Повторите попытку.';}
   finally{save.disabled=chat.disabled=folder.disabled=archive.disabled=false;}
  };
  body.append(form);
 }
 const organize=btn('Папки',editFolder);organize.id='chat-organize';organize.title='Настроить папки и архив';
 filterBar.append(organize);
 let previousFolders='';
 function syncFolders(){
  const folders=names(),signature=JSON.stringify(folders);
  if(filter.startsWith('folder:')&&!folders.includes(filter.slice(7)))filter='all';
  if(signature===previousFolders)return;
  previousFolders=signature;
  for(const button of filterBar.querySelectorAll('.chat-folder-filter'))button.remove();
  for(const name of folders){
   const key='folder:'+name;
   const button=btn('Папка · '+name,()=>{filter=key;renderChats()},'chat-folder-filter');
   button.dataset.chatFilter=key;button.title=name;filterBar.append(button);
  }
 }
 const hint=node('p','Избранное синхронизируется между вашими устройствами.','chat-filter-hint');hint.hidden=true;
 const importLocal=btn('Перенести избранное из этого браузера',async()=>{
  if(!me||favouriteBusy)return;const account=me.id,session=epoch;favouriteBusy=true;importLocal.disabled=true;
  try{const ids=localFavourites();for(const id of ids){
   if(me?.id!==account||epoch!==session)return;
   const updated=await api('/conversations/'+id+'/favourite',{favourite:true},'PUT');
   if(me?.id!==account||epoch!==session)return;chats=chats.map(c=>c.id===id?updated:c);
  }localStorage.removeItem('mango-chat-favourites:'+account);renderChats();}
  catch(e){if(me?.id===account&&epoch===session)toast(e.message||'Не удалось перенести избранное. Повторите попытку.');}
  finally{favouriteBusy=false;importLocal.disabled=false;refreshHeader();}
 },'chat-favourites-import');importLocal.hidden=true;
 function localFavourites(){try{const ids=JSON.parse(localStorage.getItem('mango-chat-favourites:'+me?.id)||'[]');return Array.isArray(ids)?[...new Set(ids)].filter(id=>chats.some(c=>c.id===id&&!c.isFavourite)):[];}catch{return [];}}

 $('chat-filter').after(filterBar,hint);$('chat-filter').placeholder='Поиск чатов';hint.after(importLocal);
 const heading=document.querySelector('.conversation-header'),identity=heading.firstElementChild;identity.classList.add('conversation-identity');
 const headerAvatar=node('span');headerAvatar.id='chat-header-avatar';heading.prepend(headerAvatar);
 const favourite=btn('',toggleFavourite);favourite.id='chat-favourite';iconButton(favourite,'star','Добавить чат в избранное');favourite.hidden=true;heading.append(favourite);
 const listButton=btn('',()=>{document.body.classList.remove('chat-open');$('chat-filter').focus();});listButton.id='chat-list-toggle';iconButton(listButton,'chat','Все чаты');heading.prepend(listButton);
 function refreshHeader(){const c=selected&&chats.find(x=>x.id===selected.id)||selected;headerAvatar.replaceChildren();headerAvatar.hidden=!c;favourite.hidden=!c;favourite.disabled=favouriteBusy;if(c){headerAvatar.append(avatar(c.title,c.avatarUrl,c.id));const active=favourites.has(c.id);favourite.setAttribute('aria-pressed',String(active));favourite.title=active?'Убрать чат из избранного':'Добавить чат в избранное';favourite.setAttribute('aria-label',favourite.title);}for(const b of heading.querySelectorAll('#chat-search,.call-actions button'))b.disabled=!c;}
 renderChats=function(){loadFavourites();syncFolders();const list=$('chat-list'),q=$('chat-filter').value.trim().toLocaleLowerCase();list.replaceChildren();const visible=chats.filter(c=>!!c.isArchived===(filter==='archive')&&(!filter.startsWith('folder:')||c.folder===filter.slice(7))&&(c.title||'').toLocaleLowerCase().includes(q)&&(filter!=='unread'||c.unreadCount>0)&&(filter!=='favourites'||favourites.has(c.id))&&(filter!=='groups'||c.type==='GROUP'));
  for(const c of visible){const b=btn('',()=>openChat(c),'chat-item'+(selected?.id===c.id?' selected':'')+(c.unreadCount?' has-unread':''));b.dataset.chatId=c.id;b.setAttribute('aria-current',String(selected?.id===c.id));const content=node('span',undefined,'chat-item-content'),top=node('span',undefined,'chat-item-top'),bottom=node('span',undefined,'chat-item-bottom');top.append(node('strong',c.title));const time=timeLabel(c.lastMessage?.createdAt);if(time)top.append(time);const m=c.lastMessage,preview=m?.deletedAt?'Сообщение удалено':m?.body||(m?'Вложение':'Начните разговор');bottom.append(node('span',(m?.senderId===me?.id?'Вы: ':'')+preview,'preview'));if(favourites.has(c.id)){const star=node('span',undefined,'chat-favourite-mark');star.append(icon('star'));star.title='Избранный чат';bottom.append(star);}if(c.unreadCount){const badge=node('span',c.unreadCount>99?'99+':c.unreadCount,'badge');badge.setAttribute('aria-label','Непрочитанных: '+c.unreadCount);bottom.append(badge);}content.append(top,bottom);b.append(avatar(c.title,c.avatarUrl,c.id),content);list.append(b);}
  if(!visible.length){const box=node('div',undefined,'chat-list-empty');box.append(icon('chat'),node('strong',q?'Ничего не найдено':filter==='favourites'?'Здесь будут избранные чаты':filter==='unread'?'Всё прочитано':filter==='groups'?'Групп пока нет':filter==='archive'?'Архив пуст':filter.startsWith('folder:')?'В папке нет активных чатов':'Начните разговор'),node('p',q?'Попробуйте другое имя или название.':filter==='archive'||filter.startsWith('folder:')?'Выберите «Папки», чтобы переместить чат.':filter==='favourites'?'Откройте чат и нажмите звезду в его шапке.':'Новый разговор можно начать кнопкой «Новый чат».'));list.append(box);}
  for(const b of filterBar.children)b.setAttribute('aria-pressed',String(b.dataset.chatFilter===filter));hint.hidden=filter!=='favourites';importLocal.hidden=filter!=='favourites'||!localFavourites().length;refreshHeader();
  const account=$('account');iconButton(account,'profile','Профиль: '+(me?.displayName||'Аккаунт'));
  const menuIdentity=document.querySelector('.rail-account-identity');if(menuIdentity)menuIdentity.replaceChildren(node('strong',me?.displayName||'Аккаунт'),node('span',me?.username?'@'+me.username:'','small muted'));
 };
 $('chat-filter').oninput=renderChats;
 $('tab-chats').addEventListener('click',()=>document.body.classList.remove('chat-open'));
 const oldOpen=openChat;openChat=async function(c){if(sending)return oldOpen(c);document.body.classList.add('chat-open');await oldOpen(c);refreshHeader();};
 const oldScreen=showScreen;showScreen=function(name){oldScreen(name);if(name==='chats'&&!selected)document.body.classList.remove('chat-open');document.querySelectorAll('.app-header nav button').forEach(b=>b.setAttribute('aria-current',b.classList.contains('active')?'page':'false'));};
 const oldLogout=logoutLocal;logoutLocal=function(){document.body.classList.remove('chat-open');owner=null;filter='all';previousFolders='';filterBar.querySelectorAll('.chat-folder-filter').forEach(b=>b.remove());favourites.clear();return oldLogout();};

 const nav=document.querySelector('.app-header nav');nav.setAttribute('aria-label','Разделы Mango');
 const story=document.querySelector('.stories-entry');if(story){story.classList.remove('stories-entry');iconButton(story,'stories','Истории');nav.append(story);}
 for(const [id,label]of [['tab-chats','Чаты'],['tab-tasks','Задачи'],['tab-boards','Доски']]){const b=$(id);b.classList.add('rail-item');b.append(node('span',label,'rail-label'));}
 if(story){story.classList.add('rail-item');story.append(node('span','Истории','rail-label'));}
 const oldNavigationIcon=navigationIcon;navigationIcon=function(button,kind,label,count=0){oldNavigationIcon(button,kind,label,count);if(button.classList.contains('rail-item'))button.append(node('span',label,'rail-label'));};
 const brand=document.querySelector('.app-header .brand');brand.setAttribute('aria-label','Mango — главная');for(const n of [...brand.childNodes])if(n.nodeType===Node.TEXT_NODE)n.remove();
 const accountArea=document.querySelector('.header-account'),more=node('details',undefined,'rail-more'),summary=node('summary');summary.title='Ещё';summary.setAttribute('aria-label','Ещё');summary.append(icon('more'));const menu=node('div',undefined,'rail-more-menu');menu.append($('welcome'),$('open-admin'),$('logout'));more.append(summary,menu);accountArea.append(more);menu.addEventListener('click',e=>{if(e.target.closest('button'))more.open=false;});document.addEventListener('click',e=>{if(!more.contains(e.target))more.open=false;});document.addEventListener('keydown',e=>{if(e.key==='Escape')more.open=false;});
 $('welcome').classList.remove('nav-icon');$('welcome').replaceChildren(icon('star'),document.createTextNode('Первые шаги'));
 const menuIdentity=node('div',undefined,'rail-account-identity'),profileLink=btn('',()=>$('account').click());profileLink.append(icon('profile'),node('span','Мой профиль'));menu.prepend(menuIdentity,profileLink);
 $('logout').replaceChildren(composeIcon('M9 5H4v14h5M13 8l4 4-4 4M8 12h12'));$('logout').append(node('span','Выйти'));$('logout').classList.add('account-logout');
 summary.addEventListener('keydown',e=>{if(e.key==='ArrowDown'){e.preventDefault();more.open=true;profileLink.focus();}});
 menu.addEventListener('keydown',e=>{if(e.key==='Escape'){more.open=false;summary.focus();}if(e.key==='ArrowDown'||e.key==='ArrowUp'){const items=[...menu.querySelectorAll('button')].filter(b=>!b.hidden&&!b.disabled&&b.getClientRects().length);const index=items.indexOf(document.activeElement);if(items.length){e.preventDefault();items[(index+(e.key==='ArrowDown'?1:items.length-1))%items.length].focus();}}});
 iconButton($('new-chat'),'plus','Новый чат');iconButton($('chat-info'),'people','Участники');iconButton($('chat-search'),'search','Поиск в чате');iconButton(heading.querySelector('[aria-label="Аудиозвонок"]'),'phone','Аудиозвонок');iconButton(heading.querySelector('[aria-label="Видеозвонок"]'),'video','Видеозвонок');iconButton($('emoji'),'smile','Выбрать эмоджи');iconButton($('composer').querySelector('[type="submit"]'),'send','Отправить сообщение');
 const attach=document.querySelector('.attach');attach.replaceChildren(icon('attach'),$('attachment'));
 const conversation=document.querySelector('.conversation');let swipe=null;conversation.addEventListener('touchstart',e=>{const t=e.touches[0];swipe=t.clientX<28?{x:t.clientX,y:t.clientY}:null;},{passive:true});conversation.addEventListener('touchend',e=>{const t=e.changedTouches[0];if(swipe&&t.clientX-swipe.x>80&&Math.abs(t.clientY-swipe.y)<60)document.body.classList.remove('chat-open');swipe=null;},{passive:true});
})();
