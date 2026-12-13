'use strict';
let activeBoard=null,boardBusy=false,boardEpoch=0;
const boardPanel=node('main',undefined,'tasks-shell');boardPanel.id='boards-screen';boardPanel.hidden=true;$('app').append(boardPanel);
const boardsTab=btn('Доски',()=>openBoards());boardsTab.id='tab-boards';navigationIcon(boardsTab,'boards','Доски');document.querySelector('.app-header nav').append(boardsTab);
const originalShowScreen=showScreen;
showScreen=function(name){originalShowScreen(name);boardPanel.hidden=name!=='boards';boardsTab.classList.toggle('active',name==='boards');if(name!=='boards')boardEpoch++;};
async function openBoards(){showScreen('boards');activeBoard=null;await boardList();}
async function boardList(){const generation=++boardEpoch;const data=await api('/boards');if(generation!==boardEpoch||screen!=='boards'||!me)return;boardPanel.replaceChildren();const head=node('div',undefined,'tasks-heading');head.append(node('h1','Kanban-доски'),btn('＋ Доска',createBoard,'primary'));boardPanel.append(head,node('p','Личные доски видны только вам. Общие доски доступны действующим участникам выбранного чата.','muted'));const list=node('div',undefined,'task-list');for(const b of data.items){const card=btn('',()=>openBoard(b.id),'task-card');card.append(node('h2',b.title),node('p',b.conversationId?'Общая доска':'Личная доска'));if(b.unread)card.append(node('span',b.unread+' новых изменений','badge'));list.append(card);}if(!data.items.length)list.append(node('p','Создайте доску для личных дел или команды.'));boardPanel.append(list);}
async function createBoard(){await loadChats();const body=modal('Новая доска'),f=node('form');field(f,'title','Название');choose(f,'conversationId','Доступ',[['','Только мне'],...chats.map(c=>[c.id,c.title])],'');const id=crypto.randomUUID();submit(f,'Создать',async d=>{await api('/boards',{id,title:d.title,conversationId:d.conversationId||null});$('modal').close();await openBoard(id);});body.append(f);}
async function openBoard(id){const generation=++boardEpoch;const b=await api('/boards/'+id);if(generation!==boardEpoch||!me||screen!=='boards')return;if(activeBoard?.id===id)b._filters=activeBoard._filters;activeBoard=b;renderBoard();}
async function boardChange(change){if(boardBusy||!activeBoard)return;boardBusy=true;const id=activeBoard.id;try{await api('/boards/'+id,{...change,version:activeBoard.version});if(activeBoard?.id===id&&screen==='boards')await openBoard(id);return true;}catch(e){toast(e.message);if(activeBoard?.id===id&&screen==='boards')await openBoard(id).catch(()=>openBoards());return false;}finally{boardBusy=false;}}
function renderBoard(){const b=activeBoard;boardPanel.replaceChildren();const head=node('div',undefined,'tasks-heading board-hero'),heading=node('div',undefined,'board-heading'),tools=node('div',undefined,'board-tools');heading.append(btn('← Все доски',openBoards,'board-back'),node('p',b.conversationId?'КОМАНДНОЕ ПРОСТРАНСТВО':'ЛИЧНОЕ ПРОСТРАНСТВО','board-eyebrow'),node('h1',b.title));const done=b.tasks.filter(t=>t.status==='DONE').length;heading.append(node('p',b.cards.length+' карточек · '+b.columns.length+' колонок · '+done+' задач завершено','board-summary'));tools.append(btn('Участники',boardMembers),btn('Обновить',()=>openBoard(b.id)),btn('История и уведомления',boardHistory));if(b.ownerId===me.id)tools.append(btn('Колонки и название',boardSettings));head.append(heading,tools);boardPanel.append(head);
 const savedFilters=b._filters||{};const filters=node('div',undefined,'task-filters'),search=node('input'),tag=node('input'),person=node('select'),deadline=node('select');search.placeholder='Поиск карточек';search.setAttribute('aria-label','Поиск карточек');tag.placeholder='Тег';tag.setAttribute('aria-label','Фильтр по тегу');person.setAttribute('aria-label','Исполнитель');deadline.setAttribute('aria-label','Срок');
 person.append(new Option('Все исполнители',''),new Option('Назначено мне',me.id));for(const a of new Map(b.tasks.flatMap(t=>t.assignees).map(a=>[a.userId,a])).values())if(a.userId!==me.id)person.append(new Option(a.displayName,a.userId));deadline.append(new Option('Любой срок',''),new Option('Просроченные','overdue'),new Option('На этой неделе','week'),new Option('Без срока','none'));search.value=savedFilters.search||'';tag.value=savedFilters.tag||'';person.value=savedFilters.person||'';deadline.value=savedFilters.deadline||'';filters.append(search,tag,person,deadline);boardPanel.append(filters);
 const quick=node('div',undefined,'board-quick-filters'),summary=node('span',undefined,'filter-summary');
 const mine=btn('Мои',()=>{person.value=person.value===me.id?'':me.id;draw();},'filter-chip');
 const late=btn('Просроченные',()=>{deadline.value=deadline.value==='overdue'?'':'overdue';draw();},'filter-chip');
 const week=btn('На этой неделе',()=>{deadline.value=deadline.value==='week'?'':'week';draw();},'filter-chip');
 const reset=btn('Сбросить',()=>{search.value=tag.value=person.value=deadline.value='';draw();},'filter-reset');
 quick.append(mine,late,week,summary,reset);boardPanel.append(quick);
 const grid=node('div',undefined,'kanban-grid');boardPanel.append(grid);
 const draw=()=>{b._filters={search:search.value,tag:tag.value,person:person.value,deadline:deadline.value};grid.replaceChildren();let visible=0;
 mine.setAttribute('aria-pressed',String(person.value===me.id));late.setAttribute('aria-pressed',String(deadline.value==='overdue'));week.setAttribute('aria-pressed',String(deadline.value==='week'));
 reset.hidden=![search.value,tag.value,person.value,deadline.value].some(Boolean);
 for(const col of b.columns){const column=node('section',undefined,'kanban-column');column.dataset.column=col.id;const columnTitle=node('h2',col.title);columnTitle.append(node('span',b.cards.filter(c=>c.columnId===col.id).length,'column-count'));column.append(columnTitle);column.append(btn('＋ Карточка',()=>addCard(col.id)));column.ondragover=e=>{if(e.dataTransfer.types.includes('text/mango-task'))e.preventDefault();};column.ondrop=e=>{e.preventDefault();const id=e.dataTransfer.getData('text/mango-task'),card=b.cards.find(c=>c.taskId===id);if(card)boardChange({op:'place',taskId:id,columnId:col.id,tags:card.tags});};
 for(const card of b.cards.filter(c=>c.columnId===col.id)){const t=b.tasks.find(t=>t.id===card.taskId);if(!t)continue;if(search.value&&!((t.title+' '+(t.description||'')).toLowerCase().includes(search.value.toLowerCase())))continue;if(tag.value&&!card.tags.some(x=>x.toLowerCase().includes(tag.value.toLowerCase())))continue;if(person.value&&!t.assignees.some(a=>a.userId===person.value))continue;if(deadline.value==='none'&&t.dueAt)continue;
 if(deadline.value==='week'){const now=new Date(),start=new Date(now.getFullYear(),now.getMonth(),now.getDate()),end=new Date(start);end.setDate(end.getDate()+(7-((start.getDay()+6)%7)));if(!t.dueAt||new Date(t.dueAt)<start||new Date(t.dueAt)>=end||['DONE','CANCELLED'].includes(t.status))continue;}if(deadline.value==='overdue'&&(!t.dueAt||new Date(t.dueAt)>=new Date()||['DONE','CANCELLED'].includes(t.status)))continue;
 visible++;const el=node('article',undefined,'kanban-card');el.draggable=true;el.dataset.task=t.id;el.dataset.status=t.status;el.ondragstart=e=>{e.dataTransfer.setData('text/mango-task',t.id);};el.ondragover=e=>e.preventDefault();el.ondrop=e=>{e.preventDefault();e.stopPropagation();const moving=b.cards.find(c=>c.taskId===e.dataTransfer.getData('text/mango-task'));if(moving&&moving.taskId!==t.id)boardChange({op:'place',taskId:moving.taskId,columnId:col.id,position:b.cards.filter(c=>c.columnId===col.id&&c.taskId!==moving.taskId).findIndex(c=>c.taskId===t.id),tags:moving.tags});};
 el.append(btn(t.title,()=>taskDetails(t.id),'kanban-title'),node('p',statuses[t.status]||t.status,'card-status'));if(t.description)el.append(node('p',t.description,'card-description'));if(t.dueAt){const overdue=new Date(t.dueAt)<new Date()&&!['DONE','CANCELLED'].includes(t.status);el.append(node('p',(overdue?'Просрочено · ':'Срок · ')+date(t.dueAt),'small due'+(overdue?' overdue':'')));}const labels=node('div',undefined,'kanban-labels');card.tags.forEach(label=>labels.append(node('span',label,'kanban-tag tag-'+([...label].reduce((h,c)=>h+c.codePointAt(0),0)%4))));const people=node('div',undefined,'kanban-people');for(const a of t.assignees){const avatar=node('span',a.displayName.slice(0,1).toUpperCase(),'kanban-avatar');avatar.title=a.displayName;people.append(avatar);}const counters=node('span',(t.commentCount||0)+' комм. · '+(t.completedSubtaskCount||0)+'/'+(t.subtaskCount||0)+' пунктов','small muted');people.prepend(counters);if(!t.assignees.length)people.append(node('span','Без исполнителя','small muted'));el.prepend(labels);el.append(people,btn('Переместить / теги',()=>editCard(card)));column.append(el);}
 const shown=column.querySelectorAll('.kanban-card').length,total=b.cards.filter(c=>c.columnId===col.id).length;columnTitle.querySelector('.column-count').textContent=shown===total?String(total):shown+' / '+total;
 if(!shown)column.append(node('p',total?'Нет карточек по фильтрам':'Добавьте первую карточку','column-empty'));grid.append(column);}summary.textContent='Показано '+visible+' из '+b.cards.length;};for(const input of [search,tag,person,deadline])input.oninput=draw;draw();
}
async function addCard(columnId){const b=activeBoard,body=modal('Добавить карточку'),f=node('form');const data=await api('/tasks?scope='+(b.conversationId?'chat&conversationId='+b.conversationId:'mine')+'&includeCompleted=true&limit=500');const candidates=data.items.filter(t=>!b.cards.some(c=>c.taskId===t.id)&&(t.conversationId||null)===(b.conversationId||null));body.append(btn('Создать новую задачу',()=>newTask(null,{boardId:b.id,columnId,conversationId:b.conversationId||null}),'primary'));if(candidates.length){choose(f,'taskId','Существующая задача',candidates.map(t=>[t.id,t.title]),candidates[0].id);submit(f,'Добавить',async d=>{if(await boardChange({op:'place',taskId:d.taskId,columnId,tags:[]}))$('modal').close();});body.append(f);}else body.append(node('p','Все подходящие задачи уже на доске.'));}
function editCard(card){const b=activeBoard,body=modal('Карточка на доске'),f=node('form');choose(f,'columnId','Колонка',b.columns.map(c=>[c.id,c.title]),card.columnId);field(f,'tags','Теги через запятую',card.tags.join(', '),'text',false);field(f,'position','Позиция (начиная с 1)',card.position+1,'number');submit(f,'Сохранить',async d=>{if(await boardChange({op:'place',taskId:card.taskId,columnId:d.columnId,position:Math.max(0,Number(d.position)-1),tags:[...new Set(d.tags.split(',').map(t=>t.trim()).filter(Boolean))]}))$('modal').close();});body.append(f,btn('Убрать с доски (задача сохранится)',async()=>{if(await boardChange({op:'remove',taskId:card.taskId}))$('modal').close();}));}
function boardSettings(){const b=activeBoard,body=modal('Настройки доски'),f=node('form');field(f,'title','Название доски',b.title);const rows=node('div');let columns=b.columns.map(c=>({...c}));function draw(){rows.replaceChildren();columns.forEach((c,i)=>{const row=node('div',undefined,'kanban-settings-row'),input=node('input');input.value=c.title;input.setAttribute('aria-label','Название колонки');input.oninput=()=>c.title=input.value;const limit=node('input');limit.type='number';limit.min='1';limit.max='500';limit.placeholder='Без лимита';limit.setAttribute('aria-label','Лимит карточек');limit.value=c.wipLimit||'';limit.oninput=()=>c.wipLimit=limit.value?Number(limit.value):null;row.append(input,limit,btn('↑',()=>{if(i){[columns[i-1],columns[i]]=[columns[i],columns[i-1]];draw();}}),btn('Убрать',()=>{columns.splice(i,1);draw();}));rows.append(row);});}draw();f.append(rows,btn('＋ Колонка',()=>{columns.push({id:crypto.randomUUID(),title:'Новая колонка'});draw();}));submit(f,'Сохранить',async d=>{if(await boardChange({op:'settings',title:d.title,columns}))$('modal').close();});body.append(f,btn('Удалить доску',deleteBoard));}
async function boardHistory(){const b=activeBoard,body=modal('История доски');for(const e of b.events){const d=e.detail;const action=d.op==='settings'?'Изменены настройки':d.op==='remove'?'Карточка убрана с доски':d.op==='attach'?'Добавлена ссылка CloudBox':d.op==='detach'?'Убрана ссылка CloudBox':'Карточка перемещена / обновлены теги';const task=b.tasks.find(t=>t.id===d.taskId);body.append(node('p',e.actor+' · '+date(e.createdAt)),node('p',action+(task?' — '+task.title:'')));}if(!b.events.length)body.append(node('p','Изменений пока нет'));await api('/boards/'+b.id+'/read',{eventId:Math.max(0,...b.events.map(e=>e.id))});}
setInterval(async()=>{if(!me||document.hidden||boardBusy||$('modal').open)return;try{const list=await api('/boards');const unread=list.items.reduce((n,b)=>n+b.unread,0);navigationIcon(boardsTab,'boards','Доски',unread);if(screen==='boards'&&activeBoard){const latest=list.items.find(b=>b.id===activeBoard.id);if(!latest){await openBoards();return;}if(latest.version!==activeBoard.version){toast('На доске появились изменения. Нажмите «Обновить».');}}}catch{}},5000);

const originalBoardLogout=logoutLocal;logoutLocal=function(){boardEpoch++;activeBoard=null;boardPanel.replaceChildren();navigationIcon(boardsTab,'boards','Доски');originalBoardLogout();};

async function boardMembers(){
 const b=activeBoard,body=modal('Участники доски');
 if(!b.conversationId){body.append(node('p',me.displayName+' — владелец'),node('p','Личная доска доступна только вам. Для команды создайте доску с общим чатом.','muted'));return;}
 const data=await api('/conversations/'+b.conversationId+'/members');
 body.append(node('p','Доступ наследуется от чата: добавление или удаление участника меняет доступ также к чату и всем его доскам.','warning'));
 const canManage=chats.find(c=>c.id===b.conversationId)?.type==='GROUP'&&data.items.some(u=>u.userId===me.id&&['OWNER','ADMIN'].includes(u.role));
 for(const u of data.items){const row=node('div',undefined,'member');row.append(node('span',u.displayName+(u.userId===b.ownerId?' · Владелец доски':'')));if(canManage&&u.userId!==me.id&&u.role==='MEMBER')row.append(btn('Исключить',async()=>{if(!confirm('Исключить участника из чата и его досок?'))return;await api('/conversations/'+b.conversationId+'/members/'+u.userId,undefined,'DELETE');await boardMembers();}));body.append(row);}
 if(canManage){const f=node('form'),q=field(f,'q','Найти пользователя'),results=node('div');f.append(btn('Найти',async()=>{if(q.value.trim().length<2)throw Error('Введите хотя бы два символа');const found=await api('/users/search?q='+encodeURIComponent(q.value));results.replaceChildren();for(const u of found.items.filter(u=>!data.items.some(m=>m.userId===u.id)))results.append(btn(u.displayName+' · @'+u.username,async()=>{await api('/conversations/'+b.conversationId+'/members',{userIds:[u.id]});await boardMembers();}));}),results);f.onsubmit=e=>e.preventDefault();body.append(f);}
}
async function deleteBoard(){const b=activeBoard,body=modal('Удалить доску?');body.append(node('p','Доска «'+b.title+'» исчезнет из списка у всех участников. Задачи и комментарии сохранятся в разделе «Задачи».'));body.append(btn('Отмена',()=>$('modal').close()),btn('Удалить доску',async()=>{await api('/boards/'+b.id,{op:'delete',version:b.version});$('modal').close();await openBoards();}));}

const originalTaskDetails=taskDetails;
$('modal').addEventListener('close',()=>{if(!$('modal').open&&screen==='boards'&&activeBoard)openBoard(activeBoard.id).catch(e=>toast(e.message));});
function taskEventAction(event){
 const target=event.type==='ASSIGNED'?event.newValue:event.oldValue;
 const self=typeof event.actorId==='string'&&event.actorId.length>0&&event.actorId===target;
 if(event.type==='UNASSIGNED')return self?'покинул(а) задачу':'снял(а) исполнителя';
 if(event.type==='ASSIGNED')return self?'взял(а) задачу':'назначил(а) исполнителя';
 const labels={CREATED:'создал(а) задачу',TITLE_CHANGED:'изменил(а) название',
  DESCRIPTION_CHANGED:'изменил(а) описание',STATUS_CHANGED:'изменил(а) статус',
  PRIORITY_CHANGED:'изменил(а) приоритет',DUE_DATE_CHANGED:'изменил(а) срок',
  REMINDER_CHANGED:'изменил(а) напоминание',COMMENT_ADDED:'оставил(а) комментарий',
  EDIT_REJECTED:'изменение отклонено из-за конфликта',DELETED:'удалил(а) задачу'};
 return labels[event.type]||'обновил(а) задачу';
}
taskDetails=async function(id){
 await originalTaskDetails(id);
 const current=()=>$('modal').open&&$('modal').dataset.task===id;
 if(!current())return;
 $('modal-body').append(btn('История задачи',async()=>{
  const data=await api('/tasks/'+id+'/events');
  if(!current())return;
  const body=modal('История задачи');
  body.append(btn('← К задаче',()=>taskDetails(id)));
  for(const event of data.items){
   const entry=node('article',undefined,'comment');
   entry.append(node('strong',event.actorName||'Участник'),node('span',' · '+date(event.createdAt),'small muted'),
    node('p',taskEventAction(event)));
   if(!['UNASSIGNED','ASSIGNED','COMMENT_ADDED'].includes(event.type)&&event.field){
    const format=v=>v==null?'—':typeof v==='string'?v:JSON.stringify(v);
    entry.append(node('p',format(event.oldValue)+' → '+format(event.newValue),'small muted'));
   }
   body.append(entry);
  }
  if(!data.items.length)body.append(node('p','Изменений пока нет','muted'));
 }));
};
