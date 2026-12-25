'use strict';
function navigationIcon(button,kind,label,count=0){
 const paths={chats:'M21 11.5a8.4 8.4 0 0 1-.9 3.8 8.5 8.5 0 0 1-7.6 4.7 8.4 8.4 0 0 1-3.8-.9L3 21l1.9-5.7a8.4 8.4 0 0 1-.9-3.8 8.5 8.5 0 0 1 4.7-7.6 8.4 8.4 0 0 1 3.8-.9H13a8.5 8.5 0 0 1 8 8v.5Z',welcome:'m12 3 2.5 6.5L21 12l-6.5 2.5L12 21l-2.5-6.5L3 12l6.5-2.5L12 3Z',tasks:'m3 6 2 2 4-4M12 6h9M3 14l2 2 4-4M12 14h9M12 21h9',boards:'M3 4h18v16H3V4Zm6 0v16m6-16v16M5 8h2m4 0h2m4 0h2M5 12h2m6 0h-2'};
 button.replaceChildren();button.classList.add('nav-icon');button.title=label+(count?' · '+count:'');button.setAttribute('aria-label',button.title);
 const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.setAttribute('viewBox','0 0 24 24');svg.setAttribute('aria-hidden','true');svg.setAttribute('fill','none');svg.setAttribute('stroke','currentColor');svg.setAttribute('stroke-width','1.8');svg.setAttribute('stroke-linecap','round');svg.setAttribute('stroke-linejoin','round');const path=document.createElementNS(svg.namespaceURI,'path');path.setAttribute('d',paths[kind]);svg.append(path);button.append(svg);
 if(count){const badge=document.createElement('span');badge.className='nav-count';badge.textContent=count>99?'99+':String(count);badge.setAttribute('aria-hidden','true');button.append(badge);}
}
for(const [id,kind,label] of [['tab-chats','chats','Чаты'],['welcome','welcome','Первые шаги'],['tab-tasks','tasks','Задачи']])navigationIcon(document.getElementById(id),kind,label);
const $=id=>document.getElementById(id),node=(tag,text,cls)=>{const e=document.createElement(tag);if(text!==undefined)e.textContent=String(text);if(cls)e.className=cls;return e;};
let access=null,refresh=null,refreshing=null,epoch=0,me=null,mode='login',screen='chats',chats=[],selected=null,messages=new Map(),taskData=[],polling=false,sending=false,pending=null,toastTimer,registrationOpen=true;
const drafts=new Map(),reads=new Map();
const HISTORY_PAGE_SIZE=100;
let historyPage={oldest:null,hasMore:false,loading:false};
function resetHistoryPage(){historyPage={oldest:null,hasMore:false,loading:false};}
const statuses={TODO:'Новая',IN_PROGRESS:'В работе',DONE:'Выполнена',CANCELLED:'Отменена'};
const emojis=['👍','👎','❤️','😂','😮','😢','🙏','🔥','🎉','👏','😍','🥰','😊','😁','😎','🤔','😅','😭','😡','🤯','💯','✅','💪','🤝','👀','🚀','⭐','💔','🤗','🫡'];
function toast(s){$('toast').textContent=s;$('toast').classList.add('visible');clearTimeout(toastTimer);toastTimer=setTimeout(()=>$('toast').classList.remove('visible'),6000);}
function btn(text,fn,cls){const b=node('button',text,cls);b.type='button';b.onclick=async()=>{b.disabled=true;try{await fn();}catch(e){toast(e.message);}finally{b.disabled=false;}};return b;}
function date(s){return s?new Date(s).toLocaleString('ru-RU'):'Без срока';}
function modal(title){window.mangoDisposeImageStudio?.();window.mangoDisposeGifts?.();const dialog=$('modal');delete dialog.dataset.task;dialog.classList.remove('story-modal');const drawer=title==='Задача'&&screen==='boards';const mode=drawer&&innerWidth>700?'drawer':'modal';if(dialog.open&&dialog.dataset.mode!==mode)dialog.close();dialog.dataset.mode=mode;dialog.classList.toggle('task-drawer',drawer);$('modal-title').textContent=title;$('modal-body').replaceChildren();if(!dialog.open){if(mode==='drawer')dialog.show();else dialog.showModal();}$('modal-title').focus({preventScroll:true});return $('modal-body');}
$('modal-close').onclick=()=>$('modal').close();
function field(form,name,title,value='',type='text',required=true){const l=node('label',title),i=node(type==='textarea'?'textarea':'input');if(type!=='textarea')i.type=type;i.name=name;i.value=value??'';i.required=required;l.append(i);form.append(l);return i;}
function choose(form,name,title,options,value){const l=node('label',title),s=node('select');s.name=name;for(const [k,t]of options){const o=node('option',t);o.value=k;s.append(o);}s.value=value;l.append(s);form.append(l);return s;}
function submit(form,title,fn){const err=node('p',undefined,'error'),b=node('button',title,'primary');err.setAttribute('role','alert');b.type='submit';form.append(err,b);form.onsubmit=async e=>{e.preventDefault();b.disabled=true;err.textContent='';try{await fn(Object.fromEntries(new FormData(form)));}catch(e){err.textContent=e.message;}finally{b.disabled=false;}};}
async function api(path,body,method,retry=true){
 if(body!==undefined&&selected&&(/^\/ai\/text/.test(path)||/\/transcript$/.test(path))&&await protectedChatRequired(selected))throw Error('Серверный ИИ не получает содержимое защищённого чата');
 const r=await window.mangoSessionFetch('/v1'+path,{method:method||(body===undefined?'GET':'POST'),credentials:'omit',cache:'no-store',headers:{...(access?{Authorization:'Bearer '+access}:{}),...(body!==undefined?{'Content-Type':'application/json'}:{})},body:body===undefined?undefined:JSON.stringify(body)}),data=await r.json().catch(()=>null);
 if(r.status===401&&(refresh||refreshing)&&retry){
  if(!refreshing){const token=refresh,version=epoch;refresh=null;refreshing=(async()=>{const pair=await api('/auth/refresh',{refreshToken:token},'POST',false);if(version!==epoch)throw Error('Сессия завершена');access=pair.accessToken;refresh=pair.refreshToken;})().finally(()=>{refreshing=null;});}
  try{await refreshing;return await api(path,body,method,false);}catch{logoutLocal();throw Error('Войдите снова: сессия завершена.');}
 }
 if(!r.ok){if(r.status===401&&access)logoutLocal();throw Object.assign(Error(Object.values(data?.fieldErrors||{}).join('; ')||data?.message||'Ошибка '+r.status),{status:r.status,code:data?.code});}
 return data;
}
function logoutLocal(){window.dispatchEvent(new Event('spaces-signout'));window.mangoClearImageStudio?.();window.mangoE2ee?.clear();window.mangoDismissIncomingCall?.();window.mangoClearTextAI?.();window.mangoCloseAdmin?.();resetMedia();replyDraft=null;renderReply();epoch++;access=null;refresh=null;me=null;selected=null;chats=[];messages.clear();resetHistoryPage();drafts.clear();reads.clear();pending=null;$('app').hidden=true;$('auth').hidden=false;$('modal').close();$('modal-body').replaceChildren();$('messages').replaceChildren();$('chat-list').replaceChildren();$('task-list').replaceChildren();$('message-text').value='';$('attachment').value='';setMode('login');}
function setMode(value){mode=value;const f=$('auth-form');$('register-fields').hidden=mode!=='register';$('code-field').hidden=!['verify','reset'].includes(mode);$('password-field').hidden=['verify','forgot'].includes(mode);f.elements.password.required=!['verify','forgot'].includes(mode);f.elements.token.required=['verify','reset'].includes(mode);f.elements.displayName.required=f.elements.username.required=mode==='register';f.elements.password.autocomplete=mode==='login'?'current-password':'new-password';f.elements.password.minLength=mode==='login'?1:8;const titles={login:['С возвращением','Войти'],register:['Начнём знакомство','Создать аккаунт'],verify:['Подтвердите email','Подтвердить'],forgot:['Восстановить доступ','Отправить код'],reset:['Новый пароль','Сохранить пароль']};$('auth-title').textContent=titles[mode][0];$('auth-submit').textContent=titles[mode][1];$('auth-description').textContent=['verify','reset'].includes(mode)?'Введите код из письма от вашего сервера Mango.':'Один аккаунт для телефона и браузера.';$('auth-error').textContent='';}
document.querySelectorAll('[data-mode]').forEach(b=>b.onclick=()=>setMode(b.dataset.mode));
api('/site').then(site=>{registrationOpen=site.registrationOpen;document.title=site.name+' · Web';document.querySelector('[data-mode="register"]').hidden=!registrationOpen;}).catch(()=>{});
$('auth-form').onsubmit=async e=>{e.preventDefault();const f=e.currentTarget,d=Object.fromEntries(new FormData(f)),b=$('auth-submit');b.disabled=true;$('auth-error').textContent='';try{
 if(mode==='register'){await api('/auth/register',{email:d.email,password:d.password,displayName:d.displayName,username:d.username});f.elements.password.value='';setMode('verify');}
 else if(mode==='verify'){await api('/auth/verify-email',{email:d.email,token:d.token});setMode('login');toast('Email подтверждён. Войдите со своим паролем.');}
 else if(mode==='forgot'){await api('/auth/password/forgot',{email:d.email});setMode('reset');}
 else if(mode==='reset'){await api('/auth/password/reset',{email:d.email,token:d.token,newPassword:d.password});f.elements.password.value='';setMode('login');toast('Пароль изменён. Войдите снова.');}
 else{const pair=await api('/auth/login',{email:d.email,password:d.password,device:{platform:'WEB',model:'Mango Web',appVersion:'1'}},'POST',false);access=pair.accessToken;refresh=pair.refreshToken;me=await api('/users/me');f.reset();$('auth').hidden=true;$('app').hidden=false;$('account').textContent=me.displayName;window.mangoCheckAdmin?.();showScreen('chats');startRealtime();await loadChats();}
}catch(err){$('auth-error').textContent=err.message;}finally{b.disabled=false;}};
$('logout').onclick=async()=>{if(sending){toast('Дождитесь завершения отправки');return;}try{const session=await api('/auth/session-provider');let target=null;if(session.provider==='mango'||session.provider==='custom'){target=(await api('/auth/oidc/'+session.provider+'/logout',{})).redirect;}else{await api('/auth/logout',{});}try{sessionStorage.setItem('mango-auto-login-attempted','1');}catch{}await window.mangoForgetBrowserSession();logoutLocal();if(target)location.assign(target);}catch{toast('Не удалось завершить сессию на сервере. Проверьте соединение и повторите выход.');}};
let resolveInitialSession;
window.mangoInitialSession = new Promise(resolve => { resolveInitialSession = resolve; });
window.addEventListener('DOMContentLoaded',async()=>{
 let initialState='error';
 const version=epoch;$('auth-submit').disabled=true;
 try{
  const pair=await api('/auth/refresh',{refreshToken:''},'POST',false);
  if(version!==epoch)return;access=pair.accessToken;refresh=pair.refreshToken;
  me=await api('/users/me');initialState='authenticated';$('auth').hidden=true;$('app').hidden=false;$('account').textContent=me.displayName;
  window.mangoCheckAdmin?.();showScreen('chats');startRealtime();await loadChats();
 }catch(e){if(e.status===401)initialState='anonymous';if(e.status!==401)toast('Не удалось восстановить вход. Проверьте соединение.');}
 finally{$('auth-submit').disabled=false;resolveInitialSession(initialState);}
});
function showScreen(name){screen=name;$('chats-screen').hidden=name!=='chats';$('tasks-screen').hidden=name!=='tasks';$('tab-chats').classList.toggle('active',name==='chats');$('tab-tasks').classList.toggle('active',name==='tasks');}
$('tab-chats').onclick=()=>showScreen('chats');$('tab-tasks').onclick=()=>{showScreen('tasks');loadTasks().catch(e=>toast(e.message));};
async function loadChats(){window.mangoCheckImageAI?.();window.mangoCheckTextAI?.();const version=epoch;const data=await api('/conversations');if(version!==epoch||!me)return;chats=data.items;renderChats();}
function renderChats(){const list=$('chat-list');list.replaceChildren();const q=$('chat-filter').value.toLowerCase();chats.filter(c=>c.title.toLowerCase().includes(q)).forEach(c=>{const b=btn('',()=>openChat(c),'chat-item'+(selected?.id===c.id?' selected':''));const name=node('div');name.append(node('strong',c.title),node('div',c.lastMessage?.body||(c.lastMessage?'Вложение':'Начните разговор'),'preview'));b.append(node('span',c.title.slice(0,1).toUpperCase(),'avatar'),name);if(c.unreadCount)b.append(node('span',c.unreadCount,'badge'));list.append(b);});if(!chats.length)list.append(node('p','Чатов пока нет. Нажмите ＋, чтобы начать.','small muted'));}
$('chat-filter').oninput=renderChats;
async function openChat(c){
 if(sending){toast('Дождитесь отправки');return;}
 // Returning from the mobile chat list must not reset a pending send or a draft.
 if(selected?.id===c.id){
  if($('messages').querySelector('.history-retry'))await loadInitialHistory();
  return;
 }
 resetMedia();replyDraft=null;renderReply();
 if(selected)drafts.set(selected.id,$('message-text').value);
 selected=c;messages.clear();resetHistoryPage();pending=null;
 $('attachment').value='';$('file-name').textContent='';$('pending-hint').textContent='';
 $('message-text').value=drafts.get(c.id)||'';
 $('chat-title').textContent=c.title;
 $('chat-info').hidden=false;$('composer').hidden=false;
 renderChats();
 await loadInitialHistory();
}
async function loadInitialHistory(){
 const page=historyPage,version=epoch;
 const status=node('p','Загрузка сообщений…','empty');
 status.setAttribute('role','status');
 // Clear the previous conversation before the first asynchronous operation.
 $('messages').replaceChildren(status);
 delete $('connection').dataset.updated;$('connection').textContent='Загрузка…';
 try{await loadMessages(true);}
 catch(error){
  if(version!==epoch||page!==historyPage)return;
  // A background refresh or a successful load followed by a failed read receipt
  // may already have rendered messages. Keep that history intact.
  if(!status.isConnected){toast(error.message);return;}
  $('connection').textContent='Не удалось загрузить сообщения';
  status.textContent='История чата недоступна. ';
  status.append(btn('Повторить загрузку',loadInitialHistory,'history-more history-retry'));
  toast(error.message);
 }
}
async function loadMessages(scroll=false,before){
 if(!selected)return;
 const chat=selected,id=chat.id,version=epoch,page=historyPage,older=before!==undefined;
 if(older&&page.loading)return;
 if(older)page.loading=true;
 try{
  const encrypted=await protectedChatRequired(chat);
  if(version!==epoch||selected?.id!==id||page!==historyPage)return;
  if(encrypted){
   selected.e2eeRequired=true;
   const items=await window.mangoE2ee.messages(chat);
   if(version!==epoch||selected?.id!==id||page!==historyPage)return;
   messages.clear();items.forEach(m=>messages.set(m.id,m));page.hasMore=false;
   renderMessages(scroll);$('connection').textContent='Сквозное шифрование · ключи на устройстве';return;
  }
  const data=await api('/conversations/'+id+'/messages?limit='+HISTORY_PAGE_SIZE+(older?'&beforeSeq='+before:''));
  if(version!==epoch||selected?.id!==id||page!==historyPage)return;
  data.items.forEach(m=>messages.set(m.id,m));
  if(older||page.oldest===null){
   page.hasMore=data.items.length===HISTORY_PAGE_SIZE;
   if(data.items.length)page.oldest=Math.min(...data.items.map(m=>m.seq));
  }
  renderMessages(scroll);
  $('connection').dataset.updated='1';$('connection').textContent='Обновлено '+new Date().toLocaleTimeString('ru-RU');
  const max=Math.max(0,...data.items.map(m=>m.seq));
  if(!older&&max>(reads.get(id)||0)&&!document.hidden&&screen==='chats'){
   await api('/conversations/'+id+'/read',{seq:max},'PUT');
   if(version===epoch&&selected?.id===id&&page===historyPage)reads.set(id,max);
  }
 }finally{
  if(older&&page===historyPage){page.loading=false;const button=$('messages').querySelector('.history-more');if(button)button.disabled=false;}
 }
}
function linkText(text){const n=node('div',undefined,'body'),re=/https?:\/\/[^\s<>]+/gi;let last=0;for(const match of (text||'').matchAll(re)){n.append(document.createTextNode(text.slice(last,match.index)));const url=match[0].replace(/[.,;!?]+$/,'');const a=node('a',url);a.href=url;a.target='_blank';a.rel='noopener noreferrer';n.append(a,document.createTextNode(match[0].slice(url.length)));last=match.index+match[0].length;}n.append(document.createTextNode((text||'').slice(last)));return n;}
// Local extractive notes. No text leaves the browser.
function meetingNotes(items){
 const decisions=[],tasks=[],other=[];
 for(const m of items){
  if(m.encrypted||m.historyOrigin||m.deletedAt||m.type==='SYSTEM'||!m.body?.trim())continue;
  const text=m.body.toLowerCase();
  let marked=false;
  if(/решили|договорились|утвердили|согласовали|итог:|\b(decided|agreed|approved)\b/.test(text)){decisions.push(m);marked=true;}
  if(/задача|надо |нужно |поручаю|сделаю|подготовить|ответственн|\b(todo|action item|deadline|will)\b/.test(text)){tasks.push(m);marked=true;}
  if(!marked)other.push(m);
 }
 return {decisions,tasks,other:other.slice(-3)};
}
function showMeetingNotes(end){
 const id=selected?.id,version=epoch;
 const input=[...messages.values()].filter(m=>m.seq<=end.seq).sort((a,b)=>a.seq-b.seq).slice(-100);
 const notes=meetingNotes(input),body=modal('Итоги обсуждения');
 if(window.mangoTextAIReady)offerSummary(body,input,id,version);
 body.append(node('p','До 100 загруженных сообщений по выбранное включительно. Подборка по словам на устройстве, без отправки ИИ. Проверьте решения и сроки.','muted'));
 for(const [label,rows] of [['Решения',notes.decisions],['Задачи',notes.tasks],['Последние реплики',notes.other]]){
  body.append(node('h3',label));if(!rows.length)body.append(node('p','Нет подходящих сообщений'));
  for(const m of rows){
   const current=()=>epoch===version&&id===selected?.id&&messages.get(m.id)?.body===m.body&&!messages.get(m.id)?.deletedAt;
   const item=node('article');item.append(node('strong',m.senderName||'Участник'),node('p',m.body),btn('К сообщению',()=>{
    if(!current())return toast('Сообщение недоступно');
    $('modal').close();document.querySelector('[data-message-id="'+CSS.escape(String(m.id))+'"]')?.scrollIntoView({block:'center'});
   }));
   if(rows===notes.tasks)item.append(btn('Создать задачу',()=>current()?newTask(m):toast('Сообщение недоступно')));
   body.append(item);
  }
 }
}
function renderMessages(scroll){
 const list=$('messages'),nearBottom=list.scrollHeight-list.scrollTop-list.clientHeight<100,previousHeight=list.scrollHeight,previousTop=list.scrollTop;
 const openMenus=new Set([...list.querySelectorAll('.message-menu[open]')].map(menu=>menu.closest('.message').dataset.messageId));
 list.replaceChildren();const sorted=[...messages.values()].sort((a,b)=>a.seq-b.seq);let day='';
 if(historyPage.hasMore&&historyPage.oldest!==null){const more=btn('Загрузить более ранние сообщения',()=>loadMessages(false,historyPage.oldest),'history-more');more.disabled=historyPage.loading;list.append(more);}
 for(const m of sorted){
  const stamp=new Date(m.createdAt),label=stamp.toLocaleDateString('ru-RU',{day:'numeric',month:'long'});
  if(day!==stamp.toDateString()){day=stamp.toDateString();list.append(node('div',label,'day-divider'));}
  const own=m.senderId===me.id,box=node('article',undefined,'message'+(own?' mine':''));box.dataset.messageId=m.id;
  if(m.historyOrigin)box.append(node('small',m.historyOrigin==='legacy'?'История до сквозного шифрования':'Восстановлено из зашифрованной копии','muted'));
  if(!own&&selected?.type==='GROUP'){
   const name=m.senderName||'Участник';
   box.dataset.initials=name.trim().split(/\s+/).slice(0,2).map(word=>Array.from(word)[0]).join('').toLocaleUpperCase();
   box.dataset.tone=[...String(m.senderId||name)].reduce((n,c)=>n+c.codePointAt(0),0)%5;
   box.append(node('div',name,'sender'));
  }
  if(m.replyTo&&!m.deletedAt){const ref=m.replyTo,quote=node('blockquote',undefined,'message-quote');quote.append(node('strong',ref.senderName||'Ответ'),node('div',ref.isUnavailable?'Сообщение удалено':ref.textSnapshot||'Вложение'));box.append(quote);}
  const text=m.deletedAt?'Сообщение удалено':m.body||(m.type==='SYSTEM'?'Событие группы':'');if(text)box.append(highlightMentions(linkText(text)));
  if(!m.deletedAt){
   const images=node('div',undefined,'image-album'),other=node('div',undefined,'message-files');
   for(const a of m.attachments||[]){if(/^image\/(jpeg|png|webp|gif)$/i.test(a.mimeType||''))images.append(attachmentView(a,m));else other.append(attachmentView(a,m));}
   if(images.children.length){images.classList.toggle('single',images.children.length===1);box.append(images);}if(other.children.length)box.append(other);
   const menu=node('details',undefined,'message-menu'),summary=node('summary','⋯');summary.setAttribute('aria-label','Действия с сообщением');summary.title='Действия с сообщением';
   const actions=node('div',undefined,'message-actions');
   const action=(title,fn)=>btn(title,async()=>{menu.open=false;await fn();});
   if(window.meetingNotesEnabled&&!m.encrypted&&!m.historyOrigin&&m.body)actions.append(action('Итоги обсуждения',()=>showMeetingNotes(m)));
   if(!m.historyOrigin)actions.append(action('Ответить',()=>setReply(m)));
   if(own&&!m.historyOrigin&&!m.encrypted&&m.type!=='SYSTEM')actions.append(action('Кто прочитал',()=>showReaders(m)));
   actions.append(action('Копировать',async()=>{await navigator.clipboard.writeText(m.body||'');toast('Текст скопирован');}));if(!m.encrypted)actions.append(action('＋ Реакция',()=>emojiPicker(e=>react(m,e))),action('В задачу',()=>newTask(m)));
   if(m.type!=='SYSTEM'&&!m.encrypted){
    if(own)actions.append(action('Редактировать',()=>editChatMessage(m)));
    if(own||(selected?.type==='GROUP'&&['OWNER','ADMIN'].includes(selected.myRole)))actions.append(action('Удалить',()=>deleteChatMessage(m)));
   }
   if(!m.encrypted&&window.mangoTextAIReady&&m.body)actions.append(action('Перевести с ИИ',()=>window.mangoMessageAI(m,'translate')),action('Предложить ответ с ИИ',()=>window.mangoMessageAI(m,'reply')));
   menu.open=openMenus.has(m.id);menu.append(summary,actions);box.append(menu);
   const reactions=node('div',undefined,'message-reactions'),groups=new Map();for(const r of m.reactions||[]){if(!groups.has(r.emoji))groups.set(r.emoji,[]);groups.get(r.emoji).push(r.userId);}
   for(const [emoji,users]of groups){const b=btn(emoji+' '+users.length,()=>react(m,emoji),users.includes(me.id)?'reacted':'');b.setAttribute('aria-pressed',String(users.includes(me.id)));reactions.append(b);}if(groups.size)box.append(reactions);
  }
  const meta=node('div',undefined,'meta'),time=node('time',(m.editedAt?'изм. · ':'')+stamp.toLocaleTimeString('ru-RU',{hour:'2-digit',minute:'2-digit'}));time.dateTime=m.createdAt;time.title=date(m.createdAt);meta.append(time);
  if(own){const tick=node('span','✓','message-delivery');tick.title='Принято сервером';tick.setAttribute('aria-label','Принято сервером');meta.append(tick);}box.append(meta);list.append(box);
 }
 if(!sorted.length)list.append(node('div','Напишите первое сообщение.','empty'));if(scroll||nearBottom)list.scrollTop=list.scrollHeight;else list.scrollTop=previousTop+(list.scrollHeight-previousHeight);
 updateComposer();
}
function editChatMessage(message){
 const chatId=selected?.id,version=epoch,body=modal('Редактировать сообщение'),form=node('form');
 const input=field(form,'body','Текст сообщения',message.body||'','textarea');input.maxLength=8192;
 submit(form,'Сохранить',async data=>{
  const updated=await api('/messages/'+message.id,{body:data.body},'PATCH');
  if(version!==epoch||selected?.id!==chatId||!body.contains(form))return;
  messages.set(updated.id,updated);$('modal').close();renderMessages(false);toast('Сообщение изменено');
 });
 body.append(form);input.focus();
}
function deleteChatMessage(message){
 const chatId=selected?.id,version=epoch,body=modal('Удалить сообщение'),form=node('form');
 body.append(node('p','Сообщение будет удалено для всех участников чата. Отменить это действие нельзя.'));
 submit(form,'Удалить для всех',async()=>{
  await api('/messages/'+message.id,undefined,'DELETE');
  if(version!==epoch||selected?.id!==chatId||!body.contains(form))return;
  messages.set(message.id,{...message,body:null,attachments:[],reactions:[],deletedAt:new Date().toISOString()});
  if(replyDraft?.id===message.id){replyDraft=null;renderReply();}
  $('modal').close();renderMessages(false);toast('Сообщение удалено');
 });
 body.append(form,btn('Отмена',()=>$('modal').close()));
}

let replyDraft=null;
function setReply(m){if(sending||pending){toast('Сначала завершите отправку');return;}replyDraft=m;renderReply();$('message-text').focus();}
function renderReply(){let preview=$('reply-preview');if(!preview){preview=node('div',undefined,'reply-preview');preview.id='reply-preview';$('composer').prepend(preview);}preview.replaceChildren();preview.hidden=!replyDraft;if(replyDraft){const quote=node('div');quote.append(node('strong','Ответ: '+replyDraft.senderName),node('div',replyDraft.body||'Вложение'));preview.append(quote,btn('×',()=>setReply(null)));preview.querySelector('button').setAttribute('aria-label','Отменить ответ');}}

async function react(m,emoji){await api('/messages/'+m.id+'/reactions',{emoji,add:!(m.reactions||[]).some(r=>r.emoji===emoji&&r.userId===me.id)},'PUT');await loadMessages();}
function emojiPicker(onPick){const body=modal('Выберите эмоджи'),grid=node('div',undefined,'emoji-grid');for(const e of emojis)grid.append(btn(e,async()=>{$('modal').close();await onPick(e);}));body.append(grid);}
$('emoji').onclick=()=>emojiPicker(e=>{$('message-text').value+=e;updateComposer();});
async function download(a,cached){const blob=cached||await attachmentBlob(a),link=node('a');link.href=URL.createObjectURL(blob);link.download=a.fileName;document.body.append(link);link.click();link.remove();setTimeout(()=>URL.revokeObjectURL(link.href),10000);}
$('composer').onsubmit=async e=>{e.preventDefault();if(sending||!selected)return;if(recording){toast('Сначала остановите запись');return;}const text=$('message-text').value.trim(),files=voiceFile?[voiceFile]:[...$('attachment').files];if(!text&&!files.length)return;
 if(files.length>20){toast('Не больше 20 файлов в одном сообщении');return;}if(files.some(f=>f.size>100*1024*1024||f.size===0)){toast('Каждый файл должен быть непустым и не больше 100 МБ');return;}
 if(pending&&(pending.body!==text||pending.files.length!==files.length||pending.files.some((f,i)=>f.file!==files[i]))){toast('Сначала повторите предыдущую отправку без изменения текста или заново откройте чат.');return;}
 if(!pending)pending={id:crypto.randomUUID(),chatId:selected.id,body:text,replyToId:replyDraft?.id||null,files:files.map(file=>({file,id:crypto.randomUUID()}))};sending=true;window.mangoRefreshDraftFiles?.();const b=$('composer').querySelector('button[type="submit"]');b.disabled=true;$('message-text').disabled=true;$('attachment').disabled=true;$('pending-hint').textContent='Отправляем…';try{
 const p=pending,attachmentIds=[],types=[];let type='TEXT';
 if(await protectedChatRequired(selected)){
  await window.mangoE2ee.send(selected,p);drafts.delete(p.chatId);pending=null;replyDraft=null;renderReply();clearVoice();
  $('message-text').value='';$('attachment').value='';$('file-name').textContent='';$('pending-hint').textContent='';await loadMessages(true);return;
 }
for(const [index,item] of p.files.entries()){
 $('pending-hint').textContent='Загрузка '+(index+1)+' из '+p.files.length+' · '+item.file.name;
 const file=item.file,bytes=await file.arrayBuffer(),digest=await crypto.subtle.digest('SHA-256',bytes),checksum=[...new Uint8Array(digest)].map(x=>x.toString(16).padStart(2,'0')).join('');let mime=file.type||'application/octet-stream';if(/\.m4a$/i.test(file.name))mime='audio/mp4';const ticket=await api('/attachments/upload-ticket',{attachmentId:item.id,conversationId:p.chatId,mimeType:mime,sizeBytes:file.size,checksumSha256:checksum,fileName:file.name});if(!ticket.uploaded){const url=new URL(ticket.uploadUrl,location.origin);if(url.origin!==location.origin)throw Error('Внешнее хранилище не настроено');const upload=await fetch(url,{method:'PUT',body:bytes,headers:{'Content-Type':mime},credentials:'omit'});if(!upload.ok)throw Error('Не удалось загрузить файл: '+file.name);}attachmentIds.push(item.id);types.push(mime.startsWith('image/')?'IMAGE':mime.startsWith('video/')?'VIDEO':mime.startsWith('audio/')?'VOICE':'FILE');}
 if(types.length)type=types.every(t=>t===types[0])?types[0]:'FILE';$('pending-hint').textContent='Сохраняем сообщение…';
 await api('/conversations/'+p.chatId+'/messages',{clientMsgId:p.id,type,body:p.body||null,replyToId:p.replyToId,attachmentIds});drafts.delete(p.chatId);pending=null;replyDraft=null;renderReply();clearVoice();$('message-text').value='';$('attachment').value='';$('file-name').textContent='';$('pending-hint').textContent='';await loadMessages(true);await loadChats();
 }catch(err){$('pending-hint').textContent=pending?'Не отправлено. Повторите отправку; текст и файл сохранены до закрытия страницы.':'Сообщение отправлено. Обновление истории повторится автоматически.';toast(err.message);}finally{sending=false;b.disabled=false;$('message-text').disabled=false;$('attachment').disabled=false;updateComposer();}};
$('new-chat').onclick=()=>{
 const body=modal('Новый чат'),f=node('form'),chosen=new Map(),results=node('div'),selection=node('div',undefined,'new-chat-selection');
 const session=epoch;let request=0,found=[];
 f.autocomplete='off';
 const kind=choose(f,'type','Тип чата',[['DIRECT','Личный'],['GROUP','Группа']],'DIRECT');
 const title=field(f,'title','Название группы','','text',false);
 title.maxLength=200;
 const q=field(f,'q','Имя или логин собеседника','','search',false);
 q.placeholder='Например, @username';q.autocomplete='off';q.maxLength=100;
 const hint=node('p','Ищем пользователей Mango Messenger. Логин в другом сервисе может отличаться.','muted');
 results.setAttribute('aria-live','polite');selection.setAttribute('aria-live','polite');
 const query=()=>q.value.trim().replace(/^@/,'');
 let create;
 const refreshSelection=()=>{
  selection.replaceChildren();
  for(const u of chosen.values()){
   const remove=btn(u.displayName+' ×',()=>{chosen.delete(u.id);refreshSelection();renderResults();},'result-user');
   remove.setAttribute('aria-label','Убрать участника '+u.displayName);selection.append(remove);
  }
  if(create)create.disabled=!chosen.size;
 };
 const renderResults=()=>{
  results.replaceChildren();
  for(const u of found){
   const b=btn(u.displayName+' · @'+u.username,()=>{
    if(chosen.has(u.id))chosen.delete(u.id);
    else{if(kind.value==='DIRECT')chosen.clear();chosen.set(u.id,u);}
    refreshSelection();renderResults();
   },'result-user');
   b.setAttribute('aria-pressed',String(chosen.has(u.id)));results.append(b);
  }
 };
 const search=btn('Найти пользователей',async()=>{
  const value=query(),version=++request;
  found=[];results.replaceChildren();
  if(value.length<2){results.append(node('p','Введите хотя бы 2 символа.','muted'));q.focus();return;}
  results.append(node('p','Ищем пользователей…','muted'));
  try{
   const data=await api('/users/search?q='+encodeURIComponent(value));
   if(version!==request||epoch!==session||!f.isConnected)return;
   found=data.items.filter(u=>u.id!==me.id);renderResults();
   if(!found.length){
    const self=value.toLocaleLowerCase()===String(me.username||'').toLocaleLowerCase();
    results.append(node('p',self?'Это ваш логин. Для нового чата найдите другого пользователя.':'Пользователи не найдены. Проверьте имя или логин именно в Messenger.','muted'));
   }
  }catch(e){
   if(version===request&&epoch===session&&f.isConnected)results.replaceChildren(node('p',e.message,'error'));
  }
 });
 q.oninput=()=>{request++;found=[];results.replaceChildren();};
 q.onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();if(!search.disabled)search.click();}};
 kind.onchange=()=>{
  const group=kind.value==='GROUP';
  title.parentElement.hidden=!group;title.disabled=!group;title.required=group;
  if(!group&&chosen.size>1){const first=chosen.values().next().value;chosen.clear();chosen.set(first.id,first);}
  refreshSelection();renderResults();
 };
 f.append(hint,search,results,selection);
 submit(f,'Создать чат',async()=>{
  if(!chosen.size)throw Error('Выберите собеседника');
  if(kind.value==='DIRECT'&&chosen.size!==1)throw Error('Для личного чата выберите одного пользователя');
  if(kind.value==='GROUP'&&!title.value.trim())throw Error('Введите название группы');
  const c=await api('/conversations',{type:kind.value,memberIds:[...chosen.keys()],title:kind.value==='GROUP'?title.value.trim():null});
  if(epoch!==session)return;
  $('modal').close();await loadChats();await openChat(c);
 });
 create=f.querySelector('button[type=submit]');kind.onchange();body.append(f);q.focus();
};
$('chat-info').onclick=async()=>{try{const id=selected.id,version=epoch,body=modal('Участники'),list=node('section',undefined,'chat-members');
 body.append(list);
 const data=await api('/conversations/'+id+'/members');
 if(version!==epoch||id!==selected?.id||!list.isConnected)return;
 for(const u of data.items){const row=node('div',undefined,'member');row.append(node('span',u.displayName+' · '+u.role),btn('Подарки',()=>window.mangoOpenGifts('',u.userId)));if(u.userId!==me.id&&u.username)row.append(btn('@'+u.username,()=>{
    const draft=$('message-text');
    if(version!==epoch||id!==selected?.id||draft.disabled||draft.readOnly)return toast('Поле ввода недоступно');
    const start=draft.selectionStart,end=draft.selectionEnd;
    const value=(start&&!/\s/.test(draft.value[start-1])?' ':'')+'@'+u.username+' ';
    if(draft.maxLength>0&&draft.value.length+value.length-(end-start)>draft.maxLength)return toast('Слишком длинное сообщение');
    draft.setRangeText(value,start,end,'end');
    draft.dispatchEvent(new Event('input',{bubbles:true}));
    $('modal').close();draft.focus();
   },'insert-mention'));
   if(u.userId!==me.id)row.append(btn('Подарить',()=>window.mangoOpenGifts(u.username))); if(u.userId!==me.id)row.append(btn('Пожаловаться',()=>{const b=modal('Жалоба на '+u.displayName),f=node('form');field(f,'reason','Причина','','textarea');submit(f,'Отправить жалобу',async d=>{await api('/reports',{targetId:u.userId,reason:d.reason});$('modal').close();toast('Жалоба отправлена');});b.append(f);}));list.append(row);}}catch(e){toast(e.message);}};
async function loadTasks(){const version=epoch,d=await api('/tasks?limit=500&scope='+$('task-scope').value+'&includeCompleted='+$('completed').checked);if(version!==epoch||!me)return;taskData=d.items;renderTasks();}
function renderTasks(){const list=$('task-list'),q=$('task-search').value.toLowerCase();list.replaceChildren();taskData.filter(t=>t.title.toLowerCase().includes(q)||(t.description||'').toLowerCase().includes(q)).forEach(t=>{const card=btn('',()=>taskDetails(t.id),'task-card');card.append(node('span',statuses[t.status],'badge'),node('h3',t.title),node('p',t.conversationTitle||'Личная задача'));if(t.dueAt)card.append(node('p',date(t.dueAt),'due'+(new Date(t.dueAt)<new Date()&&!['DONE','CANCELLED'].includes(t.status)?' overdue':'')));card.append(node('p',t.assignees.map(a=>a.displayName).join(', ')||'Без исполнителя'),node('div',t.commentCount+' комментариев','footer'));list.append(card);});if(!list.children.length)list.append(node('div','Задач пока нет. Создайте первую или выберите «Команда».','empty'));}
$('task-scope').onchange=$('completed').onchange=$('refresh-tasks').onclick=()=>loadTasks().catch(e=>toast(e.message));$('task-search').oninput=renderTasks;
$('new-task').onclick=()=>newTask().catch(e=>toast(e.message));
async function newTask(source,boardContext=null){await loadChats();const body=modal(source?'Задача из сообщения':'Новая задача'),f=node('form');field(f,'title','Название',source?.body?.slice(0,200)||'');field(f,'description','Описание','','textarea',false);const chat=choose(f,'conversationId','Кому доступна',[['','Только мне'],...chats.map(c=>[c.id,c.title])],source?.conversationId||boardContext?.conversationId||'');if(source||boardContext)chat.disabled=true;const members=node('div');f.append(members);let selectedMembers=new Set(),memberLoad=0;async function updateMembers(){const request=++memberLoad;selectedMembers.clear();members.replaceChildren();if(!chat.value)return;const data=await api('/conversations/'+chat.value+'/members');if(request!==memberLoad)return;members.append(node('p','Исполнители','muted'));for(const u of data.items){const l=node('label',u.displayName+(u.userId===me.id?' · Вы':''),'member'),i=node('input');i.type='checkbox';i.onchange=()=>i.checked?selectedMembers.add(u.userId):selectedMembers.delete(u.userId);l.prepend(i);members.append(l);}}chat.onchange=()=>updateMembers().catch(e=>toast(e.message));await updateMembers();field(f,'dueAt','Срок','','datetime-local',false);const taskId=crypto.randomUUID();submit(f,'Создать задачу',async d=>{const draft={taskId,title:d.title,description:d.description||null,priority:'MEDIUM',dueAt:d.dueAt?new Date(d.dueAt).toISOString():null,assigneeIds:[...selectedMembers]};if(!source)draft.conversationId=chat.value||null;await api(source?'/messages/'+source.id+'/to-task':'/tasks',draft);$('modal').close();if(boardContext){showScreen('boards');await openBoard(boardContext.boardId);await boardChange({op:'place',taskId,columnId:boardContext.columnId,tags:[]});}else{showScreen('tasks');await loadTasks();await taskDetails(taskId);}});body.append(f);}
async function taskDetails(id){const body=modal('Задача');$('modal').dataset.task=id;const current=()=> $('modal').open&&$('modal').dataset.task===id;body.append(node('p','Загрузка…','muted'));const t=await api('/tasks/'+id);if(!current())return;body.replaceChildren();const f=node('form');field(f,'title','Название',t.title);field(f,'description','Описание',t.description,'textarea',false);choose(f,'status','Статус',Object.entries(statuses),t.status);choose(f,'priority','Приоритет',[['LOW','Низкий'],['MEDIUM','Обычный'],['HIGH','Высокий'],['URGENT','Срочный']],t.priority);let localDate='';if(t.dueAt){const date=new Date(t.dueAt);localDate=new Date(date.getTime()-date.getTimezoneOffset()*60000).toISOString().slice(0,16);}field(f,'dueAt','Срок',localDate,'datetime-local',false);const reminderDate=t.remindAt?new Date(new Date(t.remindAt).getTime()-new Date(t.remindAt).getTimezoneOffset()*60000).toISOString().slice(0,16):'';field(f,'remindAt','Напоминание',reminderDate,'datetime-local',false);submit(f,'Сохранить',async d=>{const fields={};if(d.title!==t.title)fields.title=d.title;if(d.description!==(t.description||''))fields.description=d.description||null;if(d.status!==t.status)fields.status=d.status;if(d.priority!==t.priority)fields.priority=d.priority;if(d.dueAt!==localDate)fields.due_at=d.dueAt?new Date(d.dueAt).toISOString():null;if(d.remindAt!==reminderDate)fields.remind_at=d.remindAt?new Date(d.remindAt).toISOString():null;if(!Object.keys(fields).length){toast('Изменений нет');return;}const r=await api('/tasks/'+id,{baseVersion:t.version,changedFields:fields,fieldTimestamps:Object.fromEntries(Object.keys(fields).map(k=>[k,Date.now()]))},'PATCH');toast(r.conflicts?.length?'Часть изменений конфликтует с правкой другого участника. Показаны данные сервера.':'Задача сохранена');await loadTasks();await taskDetails(id);});body.append(f);
 if(t.conversationId){const members=await api('/conversations/'+t.conversationId+'/members').catch(()=>({items:[]}));if(!current())return;const section=node('section',undefined,'comments');section.append(node('h3','Исполнители'));for(const u of members.items){const l=node('label',u.displayName,'member'),i=node('input');i.type='checkbox';i.checked=t.assignees.some(a=>a.userId===u.userId);i.onchange=async()=>{i.disabled=true;try{await api('/tasks/'+id+'/assignees',{add:i.checked?[u.userId]:[],remove:i.checked?[]:[u.userId]});await loadTasks();}catch(e){i.checked=!i.checked;toast(e.message);}finally{i.disabled=false;}};l.prepend(i);section.append(l);}body.append(section);}
 const section=node('section',undefined,'comments');section.append(node('h3','Обсуждение'));const data=await api('/tasks/'+id+'/comments');if(!current())return;for(const c of data.items){const box=node('div',undefined,'comment');box.append(node('strong',c.authorName),node('p',c.body));section.append(box);}const cf=node('form');field(cf,'body','Комментарий','','textarea');const clientOpId=crypto.randomUUID();submit(cf,'Отправить',async d=>{await api('/tasks/'+id+'/comments',{clientOpId,body:d.body});await taskDetails(id);});section.append(cf);body.append(section);
}
$('account').onclick=async()=>{
 const account=me,session=epoch;if(!account)return;
 try{
  const data=await api('/users/me/account');if(epoch!==session||me?.id!==account.id)return;
  const body=modal('Мой профиль'),profile=node('section',undefined,'account-profile'),identity=node('div',undefined,'account-identity'),avatar=node('span',account.displayName.trim().split(/\s+/).slice(0,2).map(s=>Array.from(s)[0]).join('').toLocaleUpperCase(),'account-avatar'),name=node('div');
  avatar.setAttribute('aria-hidden','true');name.append(node('h3',account.displayName),node('p','@'+account.username,'muted'));identity.append(avatar,name);
  const cards=node('div',undefined,'account-cards'),balance=node('section',undefined,'account-stat'),subscription=node('section',undefined,'account-stat');
  balance.append(node('span','Баллы Mango','muted'),node('strong',new Intl.NumberFormat('ru-RU').format(data.points)),node('span','Ваш текущий баланс','small muted'));
  const active=data.subscriptionUntil&&new Date(data.subscriptionUntil)>new Date();
  subscription.append(node('span','Подписка','muted'),node('strong',active?'Активна':'Не подключена'),node('span',active?'До '+date(data.subscriptionUntil):'Платные функции пока недоступны','small muted'));cards.append(balance,subscription);
  profile.append(identity,cards,node('p','Баллы Mango можно использовать для подарков. Приём денежных платежей не подключён.','account-note'));profile.append(btn('Мои подарки',()=>window.mangoOpenGifts('',account.id)));body.append(profile);
 }catch(e){if(epoch===session)toast(e.message);}
};
setInterval(async()=>{if(!me||document.hidden||polling)return;polling=true;try{if(realtimeReady()&&(!selected||!await protectedChatRequired(selected)))return;if(screen==='chats'){await loadChats();await loadMessages();}else await loadTasks();}catch(e){$('connection').textContent='Нет соединения. Повторим автоматически.';}finally{polling=false;}},5000);

async function protectedChatRequired(chat) {
 if(!chat)return false;
 if(!window.mangoE2ee){if(chat.e2eeRequired)throw Error('Модуль шифрования недоступен. Отправка остановлена');return false;}
 return window.mangoE2ee.protectedChat(chat);
}

// Only annotate plain text nodes. Preserve links and avoid matching email addresses.
function highlightMentions(container){
 for(const part of [...container.childNodes]){
  if(part.nodeType!==Node.TEXT_NODE||!part.data.includes('@'))continue;
  const fragment=document.createDocumentFragment();
  let pos=0;
  for(const hit of part.data.matchAll(/(?<![\p{L}\p{N}_.@])@[\p{L}\p{N}_]{1,64}(?![\p{L}\p{N}_])/gu)){
   fragment.append(part.data.slice(pos,hit.index),node('strong',hit[0],'message-mention'));
   pos=hit.index+hit[0].length;
  }
  if(pos)part.replaceWith(fragment,part.data.slice(pos));
 }
 return container;
}

async function showReaders(message){
 const id=selected.id,version=epoch,list=node('section',undefined,'read-receipts');
 modal('Кто прочитал').append(list);
 list.textContent='Загрузка…';
 try{
  const data=await api('/conversations/'+id+'/members');
  if(version!==epoch||id!==selected?.id||!list.isConnected)return;
  list.replaceChildren();
  const current=messages.get(message.id);
  if(!current||current.deletedAt){list.textContent='Сообщение недоступно';return;}
  for(const u of data.items){
   if(u.userId===me.id)continue;
   const read=u.lastReadSeq>=message.seq,row=node('div',undefined,'member');
   row.append(node('strong',u.displayName),node('span',read?'Прочитано':'Нет отметки о прочтении',read?'read':'muted'));
   list.append(row);
  }
  if(!list.children.length)list.textContent='В чате пока только вы';
 }catch(e){if(list.isConnected)list.textContent='Не удалось загрузить отметки. '+e.message;}
}

function offerSummary(body,input,id,version){
 const eligible=m=>m&&!m.deletedAt&&!m.encrypted&&!m.historyOrigin&&m.type==='TEXT'&&m.body?.trim();
 const rows=input.filter(eligible).slice(-20).map(m=>({id:m.id,text:m.body}));
 if(!rows.length)return;
 const lines=rows.map((m,i)=>(i+1)+'. '+m.text.trim());
 while(lines.length>1&&lines.join('\n').length>8192){lines.shift();rows.shift();}
 const prompt=lines.join('\n');
 if(prompt.length>8192)return;
 const details=node('details',undefined,'notes-model'),result=node('p');
 details.append(node('summary','Сводка с ИИ · показать перед отправкой'),
  node('p','Проверьте текст. По кнопке ниже он будет отправлен настроенной модели. Вложения и зашифрованные сообщения исключены.'),
  node('pre',prompt));
 result.setAttribute('role','status');
 const current=()=>details.isConnected&&$('modal').open&&version===epoch&&selected?.id===id&&
  rows.every(row=>{const m=messages.get(row.id);return eligible(m)&&m.body===row.text;});
 details.append(btn('Отправить текст модели и получить сводку',async()=>{
  if(!current()||!window.mangoTextAIReady||!window.meetingNotesEnabled){
   result.textContent='Данные изменились. Откройте итоги заново.';return;
  }
  result.textContent='Составляем сводку…';
  try{
   const r=await api('/ai/text',{action:'summary',prompt,request_id:crypto.randomUUID()});
   result.textContent=current()?r.text:'Данные изменились. Откройте итоги заново.';
  }catch(e){result.textContent='Сводка недоступна. '+e.message;}
 },'primary'),result);
 body.append(details);
}

// Private servers share the current login. Stop media immediately on logout.
{
 const spacesButton = btn('Серверы',async()=>{
   const account=me?.id, version=epoch;
   const {openSpaces}=await import('/web/spaces.js');
   if(!account||version!==epoch)return;
   await openSpaces({name:'Mango',css:'/web/spaces.css',valid:()=>me?.id===account&&version===epoch,
     request:body=>api('/spaces',body)});
 });
 spacesButton.id='spaces-launch';
 $('new-chat').before(spacesButton);
}
