'use strict';
let liveConnection=null,liveRetry=null,liveAttempt=0,liveCursor=0,liveGeneration=0;
const liveState=node('span','Подключение…','small muted');liveState.id='realtime-state';liveState.setAttribute('role','status');document.querySelector('.conversation-header>div').append(liveState);
function liveCurrent(c){return me&&c===liveConnection&&c.epoch===epoch&&c.generation===liveGeneration;}
function realtimeReady(){return !!liveConnection?.ready;}
function stopRealtime(reset=true){liveGeneration++;clearTimeout(liveRetry);liveRetry=null;const c=liveConnection;liveConnection=null;if(c){clearInterval(c.heartbeat);clearTimeout(c.timeout);clearTimeout(c.syncTimer);c.ws.onclose=null;c.ws.close();}if(reset){liveCursor=0;liveAttempt=0;}liveState.textContent='Нет соединения';}
function startRealtime(){
 stopRealtime(false);if(!me||!access)return;
 liveState.textContent='Подключение…';const ws=new WebSocket((location.protocol==='https:'?'wss://':'ws://')+location.host+'/v1/ws');
 const c={ws,epoch,generation:liveGeneration,ready:false,busy:false,pending:false,lastFrame:Date.now()};liveConnection=c;
 c.timeout=setTimeout(()=>{if(liveCurrent(c)&&!c.ready)ws.close();},10000);
 ws.onopen=()=>{if(liveCurrent(c))ws.send(JSON.stringify({type:'AUTH',token:access}));else ws.close();};
 ws.onmessage=e=>{if(!liveCurrent(c))return;c.lastFrame=Date.now();let frame;try{frame=JSON.parse(e.data);}catch{return;}
  if(frame.type==='SERVER_HELLO'){clearTimeout(c.timeout);c.ready=true;liveAttempt=0;liveState.textContent='На связи';queueLiveSync(c);c.heartbeat=setInterval(()=>{if(!liveCurrent(c))return;if(Date.now()-c.lastFrame>65000){ws.close();return;}if(ws.readyState===WebSocket.OPEN)ws.send(JSON.stringify({type:'PING'}));},Math.min(30,Math.max(5,frame.heartbeatSeconds||25))*1000);}
  if(frame.type==='EVENT')queueLiveSync(c);
  if(frame.type==='ERROR'&&frame.code==='UNAUTHENTICATED')ws.close(1000,'refresh');
 };
 ws.onclose=async e=>{if(!liveCurrent(c))return;c.ready=false;clearInterval(c.heartbeat);clearTimeout(c.timeout);clearTimeout(c.syncTimer);liveState.textContent='Соединение потеряно · переподключение';
  if(e.code===1008||e.reason==='refresh'){try{await api('/users/me');}catch{}if(!liveCurrent(c))return;}
  const delay=Math.min(30000,1000*2**Math.min(liveAttempt++,5))+Math.random()*300;liveRetry=setTimeout(()=>{if(liveCurrent(c))startRealtime();},delay);
 };
 ws.onerror=()=>{if(liveCurrent(c))liveState.textContent='Нет соединения · повторяем';};
}
function queueLiveSync(c){c.pending=true;if(c.busy||c.syncTimer)return;c.syncTimer=setTimeout(()=>{c.syncTimer=null;drainLiveSync(c);},80);}
function clearUnavailableChat(){
 if($('modal-body').querySelector('.message-finder')){
  $('modal-body').replaceChildren();$('modal').close();
 }
 resetMedia();replyDraft=null;renderReply();selected=null;messages.clear();resetHistoryPage();pending=null;$('messages').replaceChildren(node('p','Чат больше недоступен.','empty'));$('composer').hidden=true;$('chat-info').hidden=true;$('chat-title').textContent='Выберите чат';$('message-text').value='';$('attachment').value='';}
async function drainLiveSync(c){
 if(!liveCurrent(c)||c.busy)return;c.busy=true;
 try{do{c.pending=false;let more=true;while(more&&liveCurrent(c)){
   let page;try{page=await api('/sync?since='+liveCursor+'&limit=500');}catch(e){if(e.status===410&&liveCurrent(c)){liveCursor=0;messages.clear();continue;}throw e;}
   if(!liveCurrent(c))return;
   const protectedSelection=selected&&await protectedChatRequired(selected);
   for(const event of (protectedSelection?[]:page.events||[])){const p=event.payload||{};if(p.message&&p.message.conversationId===selected?.id)messages.set(p.message.id,p.message);if(p.messageId&&p.deletedAt&&messages.has(p.messageId)){const m=messages.get(p.messageId);messages.set(m.id,{...m,deletedAt:p.deletedAt,body:null,attachments:[]});}}
   if(page.events?.length)window.dispatchEvent(new Event('mango-inbox-change'));
   liveCursor=page.lastEventId;more=page.hasMore;
  }
  if(!liveCurrent(c))return;await loadChats();if(!liveCurrent(c))return;
  if(selected){const current=chats.find(chat=>chat.id===selected.id);if(current)selected=current;else clearUnavailableChat();}
  if(selected)await loadMessages();if(screen==='tasks')await loadTasks();
  if(liveCurrent(c)&&c.ws.readyState===WebSocket.OPEN)c.ws.send(JSON.stringify({type:'ACK',eventId:liveCursor}));
 }while(c.pending&&liveCurrent(c));
 }catch{if(liveCurrent(c)){liveState.textContent='Синхронизация прервана · повторяем';c.ws.close();}}finally{c.busy=false;}
}
window.addEventListener('online',()=>{if(me)startRealtime();});
window.addEventListener('offline',()=>{if(liveConnection)liveConnection.ws.close();});
window.addEventListener('pagehide',()=>stopRealtime());
window.addEventListener('pageshow',e=>{if(e.persisted&&me)startRealtime();});
document.addEventListener('visibilitychange',()=>{if(!document.hidden&&me){if(liveConnection?.ready)queueLiveSync(liveConnection);else startRealtime();}});
const logoutBeforeLive=logoutLocal;logoutLocal=function(){stopRealtime();logoutBeforeLive();};

// Search reads independent pages. Never mutate messages, the history cursor or read receipts.
const searchChatButton=btn('Поиск',searchChat);
searchChatButton.id='chat-search';
document.querySelector('.conversation-header').append(searchChatButton);

function searchDay(value){
 const d=new Date(value),two=n=>String(n).padStart(2,'0');
 return d.getFullYear()+'-'+two(d.getMonth()+1)+'-'+two(d.getDate());
}
function searchMatches(m,spec){
 if(spec.author&&!(m.senderName||'').toLowerCase().includes(spec.author))return false;
 if(spec.day&&searchDay(m.createdAt)!==spec.day)return false;
 const text=m.body||'',files=m.attachments||[];
 const contains=value=>String(value||'').toLowerCase().includes(spec.query);
 if(spec.type==='links')return /https?:\/\/[^\s<>]+/i.test(text)&&contains(text);
 if(spec.type==='text')return !!text&&!files.length&&contains(text);
 if(!spec.type)return contains(text);
 const matching=files.filter(a=>{
  const mime=a.mimeType||'';
  if(spec.type==='media')return /^(image|video)\//i.test(mime);
  if(spec.type==='audio')return /^audio\//i.test(mime)||m.type==='VOICE';
  return !/^(image|video|audio)\//i.test(mime)&&m.type!=='VOICE';
 });
 return (matching.length>0||spec.type==='audio'&&m.type==='VOICE')&&
  (contains(text)||matching.some(a=>contains(a.fileName)));
}

// Annotate only text nodes. Link confirmation and file-extension warnings stay intact.
function searchHighlight(container,query){
 if(!query)return;
 const pattern=new RegExp(query.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'),'giu');
 const walker=document.createTreeWalker(container,NodeFilter.SHOW_TEXT);
 const parts=[];while(walker.nextNode())parts.push(walker.currentNode);
 let count=0;
 for(const part of parts){
  const fragment=document.createDocumentFragment();
  let pos=0;
  for(const hit of part.data.matchAll(pattern)){
   fragment.append(part.data.slice(pos,hit.index),node('mark',hit[0]));
   pos=hit.index+hit[0].length;
   if(++count===30)break;
  }
  if(pos)part.replaceWith(fragment,part.data.slice(pos));
  if(count===30)break;
 }
}

async function searchChat(){
 if(!selected||!me)return;
 const version=epoch,id=selected.id,owner=me.id;
 const sameChat=()=>epoch===version&&me?.id===owner&&selected?.id===id;
 const secure=await protectedChatRequired(selected);
 if(!sameChat())return;

 const dialog=$('modal'),body=modal(secure?'Поиск на этом устройстве':'Поиск в чате');
 const form=node('form',undefined,'message-finder'),controls=node('div',undefined,'finder-controls');
 const q=field(form,'q','Текст сообщения','','search',false);
 const kind=choose(controls,'type','Искать в',[
  ['','Сообщениях'],['media','Фото и видео'],['audio','Аудио'],['files','Файлах'],['links','Ссылках'],['text','Тексте без вложений']
 ],'');
 const day=field(controls,'day','Дата','','date',false);
 const sender=field(form,'sender','Автор','','search',false);
 form.autocomplete='off';q.maxLength=200;sender.maxLength=128;
 for(const input of [q,sender]){
  input.spellcheck=false;input.setAttribute('autocorrect','off');input.setAttribute('autocapitalize','off');
 }
 sender.placeholder='Имя участника';q.placeholder='Слово или фраза';
 sender.parentElement.before(controls);
 const row=node('div',undefined,'finder-row'),go=node('button','Найти','primary');
 go.type='submit';
 const reset=btn('Сбросить',()=>{form.reset();cancel();q.focus();});
 row.append(go,reset);form.append(row);
 const note=node('p','','finder-note'),status=node('p','','finder-status'),results=node('div',undefined,'finder-results');
 status.setAttribute('role','status');
 const more=btn('Загрузить ещё',()=>run(false),'finder-more');
 more.hidden=true;
 body.append(form,note,status,results,more);
 const pageSize=50,path='/conversations/'+encodeURIComponent(id)+'/messages';
 let ticket=0,cursor=null,history=[],offset=0,checked=0;
 const seen=new Set();
 function active(n){return n===ticket&&sameChat()&&dialog.open&&body.contains(form);}
 async function checkProtection(n){
  if(!active(n))return false;
  const protectedNow=await protectedChatRequired(selected);
  if(!active(n))return false;
  if(secure!==protectedNow||(!secure&&selected.e2eeRequired)){
   cancel();go.disabled=true;
   status.textContent='Защита чата изменилась. Откройте поиск заново.';
   return false;
  }
  return true;
 }
 function available(m){
  return !!m.id&&m.conversationId===id&&!m.deletedAt&&!messages.get(m.id)?.deletedAt;
 }
 function cancel(){
  ticket++;cursor=null;history=[];checked=offset=0;seen.clear();results.replaceChildren();
  more.hidden=true;go.disabled=false;status.textContent='';
  const files=['files','media','audio'].includes(kind.value);
  q.placeholder=files?'Название файла или подпись':'Слово или фраза';
  note.textContent=secure?'Поиск только по защищённой истории на этом устройстве.':
   files?'Поиск по названиям и подписям. Проверяем по 50 сообщений за раз.':
   'Поиск по тексту всей переписки. Фильтры применяются к каждой странице.';
 }
 form.oninput=cancel;form.onsubmit=e=>{e.preventDefault();void run(true);};
 dialog.addEventListener('close',()=>{
  ticket++;history=[];if(body.contains(form))body.replaceChildren();
 },{once:true});
 cancel();q.focus();

 function item(m,spec){
  const box=node('article',undefined,'message finder-item');
  const meta=node('div',undefined,'finder-meta');
  meta.append(node('strong',m.senderName||'Участник'),node('time',date(m.createdAt)));
  box.append(meta);
  if(m.body){
   const text=linkText(m.body);searchHighlight(text,spec.query);box.append(text);
  }
  for(const a of m.attachments||[]){
   const file=node('div',undefined,'finder-file');fileNameLabel(file,a.fileName);
   searchHighlight(file,spec.query);box.append(file);
  }
  return box;
 }
 function addResult(m,spec,n){
  const card=item(m,spec),tools=node('div',undefined,'finder-row');
  const target=()=>[...$('messages').children].find(el=>el.dataset.messageId===m.id);
  if(target())tools.append(btn('Показать в чате',()=>{
   if(!active(n)||!available(m)||!target())return toast('Сообщение недоступно');
   dialog.close();
   const el=target();el.scrollIntoView({block:'center',behavior:'instant'});el.classList.add('finder-hit');
   setTimeout(()=>el.classList.remove('finder-hit'),2200);
  }));
  const context=node('div',undefined,'finder-context');context.hidden=true;
  const toggle=btn('Контекст',async()=>{
   if(!context.hidden){context.replaceChildren();context.hidden=true;toggle.textContent='Контекст';toggle.setAttribute('aria-expanded','false');return;}
   if(!await checkProtection(n)||!active(n))return;
   let rows;
   if(secure){
    const i=history.findIndex(x=>x.id===m.id);
    rows=history.slice(Math.max(0,i-3),i+4).reverse();
   }else{
    if(!Number.isSafeInteger(m.seq+4))throw Error('Контекст недоступен');
    const data=await api(path+'?limit=7&beforeSeq='+(m.seq+4));
    if(!await checkProtection(n)||!active(n))return;
    rows=data.items.slice().sort((a,b)=>a.seq-b.seq);
   }
   if(!rows.some(x=>x.id===m.id&&available(x)))throw Error('Сообщение больше недоступно');
   for(const x of rows.filter(available)){
    const entry=item(x,spec);entry.classList.toggle('finder-current',x.id===m.id);context.append(entry);
   }
   context.hidden=false;toggle.textContent='Свернуть';toggle.setAttribute('aria-expanded','true');
  });
  toggle.setAttribute('aria-expanded','false');tools.append(toggle);card.append(tools,context);results.append(card);
 }
 async function run(first){
  if(first)cancel();
  const n=ticket,text=q.value.trim();
  const spec={query:text.toLowerCase(),author:sender.value.trim().toLowerCase(),type:kind.value,day:day.value};
  if(!text&&!spec.author&&!spec.type&&!spec.day){status.textContent='Введите текст или выберите фильтр.';return;}
  const byText=text.length>=2&&['','text','links'].includes(spec.type);
  if(!secure&&text.length===1&&!spec.type&&!spec.author&&!spec.day){
   status.textContent='Введите хотя бы два символа.';return;
  }
  go.disabled=true;more.hidden=true;status.textContent='Ищем…';
  try{
   if(!await checkProtection(n)||!active(n))return;
   let page,hasNext;
   if(secure){
    if(first){
     const client=await window.mangoE2ee.client();
     if(!active(n))return;
     const local=await client.messages(id);
     if(!active(n))return;
     history=local.filter(available).sort((a,b)=>b.seq-a.seq);
    }
    page=history.slice(offset,offset+pageSize);offset+=page.length;hasNext=offset<history.length;
   }else{
    const url=path+(byText?'/search?q='+encodeURIComponent(text)+'&':'?')+'limit='+pageSize+(cursor?'&beforeSeq='+cursor:'');
    const data=await api(url);
    if(!await checkProtection(n)||!active(n))return;
    page=data.items;
    const next=Math.min(...page.map(m=>m.seq));
    hasNext=page.length===pageSize&&Number.isSafeInteger(next)&&next>1&&(!cursor||next<cursor);
    cursor=next;
   }
   checked+=page.length;
   for(const m of page){
    if(!available(m)||seen.has(m.id)||!searchMatches(m,spec))continue;
    seen.add(m.id);addResult(m,spec,n);
   }
   status.textContent=seen.size?'Найдено сообщений: '+seen.size:hasNext?'На этой странице нет совпадений':'Ничего не найдено';
   if(!byText||secure)status.textContent+=' · Проверено: '+checked;
   more.hidden=!hasNext;
  }catch(e){
   if(active(n)){status.textContent=e.message||'Не удалось выполнить поиск.';more.hidden=first;}
  }finally{if(active(n))go.disabled=false;}
 }
}

const originalChatMembers=$('chat-info').onclick;
$('chat-info').onclick=async()=>{try{await originalChatMembers();if(!selected||!me)return;const chat={...selected},version=epoch;const data=await api('/conversations/'+chat.id+'/members');if(version!==epoch||selected?.id!==chat.id)return;const role=data.items.find(u=>u.userId===me.id)?.role;if(chat.type!=='GROUP'||!['OWNER','ADMIN'].includes(role))return;const body=$('modal-body'),section=node('section',undefined,'comments');section.append(node('h3','Управление группой'));
 for(const u of data.items.filter(u=>u.userId!==me.id&&(role==='OWNER'||u.role==='MEMBER'))){section.append(btn('Исключить: '+u.displayName,async()=>{if(!confirm('Исключить '+u.displayName+' из группы?'))return;await api('/conversations/'+chat.id+'/members/'+u.userId,undefined,'DELETE');await $('chat-info').onclick();}));}
 const f=node('form'),q=field(f,'q','Добавить участника: username или имя'),results=node('div');submit(f,'Найти пользователя',async()=>{if(q.value.trim().length<2)throw Error('Введите хотя бы два символа');const found=await api('/users/search?q='+encodeURIComponent(q.value));results.replaceChildren();for(const u of found.items.filter(u=>!data.items.some(m=>m.userId===u.id)))results.append(btn('Добавить '+u.displayName,async()=>{await api('/conversations/'+chat.id+'/members',{userIds:[u.id]});await $('chat-info').onclick();}));if(!results.children.length)results.append(node('p','Новых участников не найдено'));});section.append(f,results);body.append(section);
 }catch(e){toast(e.message);}};
