'use strict';

// Motion preferences are stored locally for each signed-in profile.
(() => {
    const features = [["reactions", "Реакции на сообщения", "Reactions"], ["toasts", "Смена статуса", "Status changes"], ["menu", "Открытие меню", "Menus"], ["emoji", "Выбор эмодзи", "Emoji picker"], ["attachments", "Появление вложений", "Attachments"]];
    const heading = ["Эффекты чатов", "Chat effects"];
    const levels = ["full", "soft", "off"];
    const root = document.documentElement;
    const reduced = matchMedia("(prefers-reduced-motion: reduce)");
    let key = "", allowed = true, intensity = "full";
    let skipped = new Set();
    let temporary = false;
    function read() {
        intensity = "full";
        skipped.clear();
        temporary = false;
        try {
            const stored = key && JSON.parse(localStorage.getItem(key) || "null");
            if (stored && levels.includes(stored.intensity))
                intensity = stored.intensity;
            if (Array.isArray(stored?.off)) {
                for (const [name] of features)
                    if (stored.off.includes(name))
                        skipped.add(name);
            }
        }
        catch {
            temporary = true;
        }
    }
    function level() {
        return !allowed || reduced.matches ? "off" : intensity;
    }
    const enabled = (name) => level() !== "off" && !skipped.has(name);
    function apply() {
        root.dataset.motionLevel = level();
        root.dataset.motionOff = features.filter(([name]) => !enabled(name)).map(([name]) => name).join(" ");
        window.dispatchEvent(new Event("mango:motion-change"));
    }
    function save() {
        temporary = !key;
        try {
            if (key)
                localStorage.setItem(key, JSON.stringify({ intensity, off: [...skipped] }));
        }
        catch {
            temporary = true;
        }
        apply();
    }
    window.mangoMotion = {
        enabled,
        get level() { return level(); },
        sync(owner, active = allowed) {
            const next = owner == null ? "" : "mango.ui.messenger.v1." + owner;
            if (key === next && allowed === active)
                return;
            if (key !== next) {
                key = next;
                read();
            }
            allowed = active;
            apply();
        },
        master(active) {
            if (allowed !== active) {
                allowed = active;
                apply();
            }
        }
    };
    window.addEventListener("storage", event => {
        if (key && (event.key === key || event.key === null)) {
            read();
            apply();
        }
    });
    reduced.addEventListener("change", apply);
    apply();
    function el(tag, label = "") {
        const node = document.createElement(tag);
        node.textContent = label;
        return node;
    }
    class MotionOptions extends HTMLElement {
        refresh = () => { };
        connectedCallback() {
            const en = this.lang === "en";
            const text = (ru, english) => en ? english : ru;
            const box = el("details");
            box.open = this.hasAttribute("open");
            const summary = el("summary");
            const current = el("small");
            summary.append(el("strong", heading[en ? 1 : 0]), current);
            const modes = el("div");
            modes.className = "mx-modes";
            modes.setAttribute("role", "group");
            modes.setAttribute("aria-label", text("Движение", "Motion"));
            const buttons = levels.map((value, i) => {
                const b = el("button", [text("Полное", "Full"), text("Плавное", "Subtle"), text("Выкл.", "Off")][i]);
                b.type = "button";
                b.onclick = () => {
                    intensity = value;
                    save();
                    if (level() !== "off" && typeof b.animate === "function") {
                        const soft = level() === "soft";
                        b.animate([{ opacity: .72, transform: soft ? "none" : "scale(.93)" }, { opacity: 1, transform: "none" }], { duration: soft ? 130 : 300, easing: "cubic-bezier(.2,.8,.25,1)" });
                    }
                };
                modes.append(b);
                return b;
            });
            const list = el("div");
            list.className = "mx-choices";
            const switches = features.map(([name, ru, english]) => {
                const label = el("label");
                const toggle = el("input");
                toggle.type = "checkbox";
                toggle.setAttribute("role", "switch");
                toggle.dataset.effect = name;
                toggle.onchange = () => {
                    if (toggle.checked)
                        skipped.delete(name);
                    else
                        skipped.add(name);
                    save();
                };
                label.append(el("span", text(ru, english)), toggle);
                list.append(label);
                return toggle;
            });
            const hint = el("small");
            hint.setAttribute("role", "status");
            box.append(summary, modes, list, hint);
            this.replaceChildren(box);
            this.refresh = () => {
                buttons.forEach((b, i) => b.setAttribute("aria-pressed", String(levels[i] === intensity)));
                switches.forEach((s, i) => { s.checked = !skipped.has(features[i][0]); });
                current.textContent = level() === "off" ? text("Выкл.", "Off") : (features.length - skipped.size) + " / " + features.length;
                const warning = reduced.matches ? text("В системе включено уменьшение движения. ", "Reduced motion is on. ")
                    : !allowed ? text("Общая анимация отключена. ", "Animations are paused. ") : "";
                hint.textContent = warning + (temporary ? text("Выбор действует до закрытия страницы.", "Settings apply to this tab only.")
                    : text("Выбор сохраняется в этом браузере для вашего профиля.", "Saved for your profile in this browser."));
            };
            window.addEventListener("mango:motion-change", this.refresh);
            this.refresh();
        }
        disconnectedCallback() {
            window.removeEventListener("mango:motion-change", this.refresh);
        }
    }
    if (!customElements.get("mango-motion-options"))
        customElements.define("mango-motion-options", MotionOptions);
})();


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
function resetHistoryPage(){clearTimeout(historyPage.expiryTimer);historyPage={oldest:null,hasMore:false,loading:false};}
const statuses={TODO:'Новая',IN_PROGRESS:'В работе',DONE:'Выполнена',CANCELLED:'Отменена'};
const emojis=['👍','👎','❤️','😂','😮','😢','🙏','🔥','🎉','👏','😍','🥰','😊','😁','😎','🤔','😅','😭','😡','🤯','💯','✅','💪','🤝','👀','🚀','⭐','💔','🤗','🫡'];
function toast(text,state='info'){
 const box=$('toast');
 clearTimeout(toastTimer);
 box.dataset.state=state;
 box.setAttribute('aria-atomic','true');
 box.replaceChildren(node('span',text));
 box.classList.add('visible');
 toastTimer=setTimeout(()=>box.classList.remove('visible'),state==='sent'?2600:6000);
}
function fileProgress(index,count){
 toast('Загрузка вложений · '+(index+1)+' из '+count,'busy');
}
window.addEventListener('spaces-signout',()=>{
 clearTimeout(toastTimer);
 $('toast').classList.remove('visible');
 $('toast').replaceChildren();
});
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
function logoutLocal(){window.mangoMotion.sync();window.dispatchEvent(new Event('spaces-signout'));window.mangoClearImageStudio?.();window.mangoE2ee?.clear();window.mangoDismissIncomingCall?.();window.mangoClearTextAI?.();window.mangoCloseAdmin?.();resetMedia();replyDraft=null;renderReply();epoch++;access=null;refresh=null;me=null;selected=null;chats=[];messages.clear();resetHistoryPage();drafts.clear();reads.clear();pending=null;$('app').hidden=true;$('auth').hidden=false;$('modal').close();$('modal-body').replaceChildren();$('messages').replaceChildren();$('chat-list').replaceChildren();$('task-list').replaceChildren();$('message-text').value='';$('attachment').value='';setMode('login');}
function setMode(value){mode=value;const f=$('auth-form');$('register-fields').hidden=mode!=='register';$('code-field').hidden=!['verify','reset'].includes(mode);$('password-field').hidden=['verify','forgot'].includes(mode);f.elements.password.required=!['verify','forgot'].includes(mode);f.elements.token.required=['verify','reset'].includes(mode);f.elements.displayName.required=f.elements.username.required=mode==='register';f.elements.password.autocomplete=mode==='login'?'current-password':'new-password';f.elements.password.minLength=mode==='login'?1:8;const titles={login:['С возвращением','Войти'],register:['Начнём знакомство','Создать аккаунт'],verify:['Подтвердите email','Подтвердить'],forgot:['Восстановить доступ','Отправить код'],reset:['Новый пароль','Сохранить пароль']};$('auth-title').textContent=titles[mode][0];$('auth-submit').textContent=titles[mode][1];$('auth-description').textContent=['verify','reset'].includes(mode)?'Введите код из письма от вашего сервера Mango.':'Один аккаунт для телефона и браузера.';$('auth-error').textContent='';}
document.querySelectorAll('[data-mode]').forEach(b=>b.onclick=()=>setMode(b.dataset.mode));
api('/site').then(site=>{registrationOpen=site.registrationOpen;document.title=site.name+' · Web';document.querySelector('[data-mode="register"]').hidden=!registrationOpen;}).catch(()=>{});
$('auth-form').onsubmit=async e=>{e.preventDefault();const f=e.currentTarget,d=Object.fromEntries(new FormData(f)),b=$('auth-submit');b.disabled=true;$('auth-error').textContent='';try{
 if(mode==='register'){await api('/auth/register',{email:d.email,password:d.password,displayName:d.displayName,username:d.username});f.elements.password.value='';setMode('verify');}
 else if(mode==='verify'){await api('/auth/verify-email',{email:d.email,token:d.token});setMode('login');toast('Email подтверждён. Войдите со своим паролем.');}
 else if(mode==='forgot'){await api('/auth/password/forgot',{email:d.email});setMode('reset');}
 else if(mode==='reset'){await api('/auth/password/reset',{email:d.email,token:d.token,newPassword:d.password});f.elements.password.value='';setMode('login');toast('Пароль изменён. Войдите снова.');}
 else{const pair=await api('/auth/login',{email:d.email,password:d.password,device:{platform:'WEB',model:'Mango Web',appVersion:'1'}},'POST',false);access=pair.accessToken;refresh=pair.refreshToken;me=await api('/users/me');window.mangoMotion.sync(me.id);f.reset();$('auth').hidden=true;$('app').hidden=false;$('account').textContent=me.displayName;window.mangoCheckAdmin?.();showScreen('chats');startRealtime();await loadChats();}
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
  me=await api('/users/me');window.mangoMotion.sync(me.id);initialState='authenticated';$('auth').hidden=true;$('app').hidden=false;$('account').textContent=me.displayName;
  window.mangoCheckAdmin?.();showScreen('chats');startRealtime();await loadChats();
 }catch(e){if(e.status===401)initialState='anonymous';if(e.status!==401)toast('Не удалось восстановить вход. Проверьте соединение.');}
 finally{$('auth-submit').disabled=false;resolveInitialSession(initialState);}
});
function showScreen(name){screen=name;$('chats-screen').hidden=name!=='chats';$('tasks-screen').hidden=name!=='tasks';$('tab-chats').classList.toggle('active',name==='chats');$('tab-tasks').classList.toggle('active',name==='tasks');}
$('tab-chats').onclick=()=>showScreen('chats');$('tab-tasks').onclick=()=>{showScreen('tasks');loadTasks().catch(e=>toast(e.message));};
let chatListRequest=0;
async function loadChats(){
 window.mangoCheckImageAI?.();window.mangoCheckTextAI?.();
 const version=epoch,request=++chatListRequest,items=new Map(),seen=new Set();
 let cursor=null;
 do{
  const page=await api('/conversations'+(cursor?'?limit=200&cursor='+encodeURIComponent(cursor):''));
  if(version!==epoch||!me||request!==chatListRequest)return;
  for(const chat of page.items)items.set(chat.id,chat);
  cursor=page.nextCursor;
  if(cursor&&seen.has(cursor))throw Error('Не удалось обновить список чатов');
  if(cursor)seen.add(cursor);
 }while(cursor);
 chats=[...items.values()];renderChats();
}
function renderChats(){const list=$('chat-list');list.replaceChildren();const q=$('chat-filter').value.toLowerCase();chats.filter(c=>c.title.toLowerCase().includes(q)).forEach(c=>{const b=btn('',()=>openChat(c),'chat-item'+(selected?.id===c.id?' selected':''));const name=node('div');name.append(node('strong',c.title),node('div',c.lastMessage?.body||(c.lastMessage?'Вложение':'Начните разговор'),'preview'));b.append(node('span',c.title.slice(0,1).toUpperCase(),'avatar'),name);if(c.unreadCount)b.append(node('span',c.unreadCount,'badge'));list.append(b);});if(!chats.length)list.append(node('p','Чатов пока нет. Нажмите ＋, чтобы начать.','small muted'));}
$('chat-filter').oninput=renderChats;
async function openChat(c){
 if(sending){toast('Дождитесь отправки');return;}
 // Returning from the mobile chat list must not reset a pending send or a draft.
 if(selected?.id===c.id){
  if($('messages').querySelector('.history-retry'))await loadInitialHistory();
  else if(c.unreadCount)await loadMessages();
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
  // Sync can refresh a previously selected chat behind a dialog or the mobile chat list.
  if(!older&&max>(reads.get(id)||0)&&!document.hidden&&screen==='chats'&&!chatSecurity.hidden()&&
     $('messages').getClientRects().length&&!document.querySelector('dialog[open]')&&
     !(chat.type==='DIRECT'&&chatSecurity.enabled('hideReceipts'))){
   await api('/conversations/'+id+'/read',{seq:max},'PUT');
   if(version===epoch&&selected?.id===id&&page===historyPage)reads.set(id,max);
  }
 }finally{
  if(older&&page===historyPage){page.loading=false;const button=$('messages').querySelector('.history-more');if(button)button.disabled=false;}
 }
}
// Local checks only. No prefetching, reputation requests or link history.
const chatSecurity = (() => {
 const key = () => me?.id ? 'mango.chat.privacy.v1.' + me.id : null;
 const defaults = { hidePreview:false, hideReceipts:false, shieldOnBlur:false,
  buttonOnly:false, privateInput:false, favouriteCalls:false, forceRelay:false };
 function prepareInput(input){
  if(!input)return;
  if(enabled('privateInput')){
   input.autocomplete='off';input.spellcheck=false;
   input.setAttribute('autocorrect','off');input.setAttribute('autocapitalize','off');
  }else{
   for(const attr of ['autocomplete','spellcheck','autocorrect','autocapitalize'])input.removeAttribute(attr);
  }
 }
 let owner=null, prefs={...defaults};
 const read=()=>{
  owner=key();prefs={...defaults};
  try {
   const stored=owner && JSON.parse(localStorage.getItem(owner));
   for (const field of Object.keys(defaults)) if (stored?.[field]===true) prefs[field]=true;
  } catch { /* Session-only preferences. */ }
 };
 const enabled=field=>{if(owner!==key())read();return prefs[field];};
 window.addEventListener('storage',e=>{
  if (me && (!e.key || e.key===key())) { read();prepareInput($('message-text'));renderChats(); }
 });
 $('message-text').addEventListener('focus',e=>prepareInput(e.target));
 const cover=node('dialog',undefined,'privacy-cover'),returnButton=btn('Вернуться к переписке',()=>cover.close());
 cover.setAttribute('aria-label','Экран скрыт');
 cover.append(node('strong','Mango'),returnButton);
 cover.addEventListener('cancel',e=>e.preventDefault());
 document.body.append(cover);
 function shield(){
  if(!me||cover.open)return;
  document.querySelectorAll('audio,video').forEach(media=>media.pause());
  cover.showModal();
  // Require an explicit click. Enter from the composer must not uncover messages.
  cover.tabIndex=-1;cover.focus();
 }
 document.addEventListener('keydown',e=>{
  if(me&&!e.repeat&&e.ctrlKey&&e.shiftKey&&e.code==='Space'){e.preventDefault();shield();}
 },true);
 document.addEventListener('visibilitychange',()=>{
  if(document.hidden&&enabled('shieldOnBlur'))shield();
 });
 window.addEventListener('spaces-signout',()=>{cover.close();owner=null;prefs={...defaults};});
 function options(){
  const body=modal('Конфиденциальность чатов'),settings=node('div',undefined,'privacy-controls');
  body.append(settings);
  for(const [name,title] of [
   ['hidePreview','Скрывать текст в списке чатов'],
   ['hideReceipts','Не отправлять отметки о прочтении в личных чатах'],
   ['shieldOnBlur','Скрывать экран при смене вкладки'],
   ['buttonOnly','Отправлять текст только кнопкой, включая каналы серверов'],
   ['privateInput','Отключить автозаполнение и проверку слов в сообщениях, если клавиатура поддерживает'],
   ['forceRelay','Передавать звонки и голосовые комнаты только через TURN. Если сервер недоступен, вход не состоится'],
   ['favouriteCalls','Показывать входящие вызовы только из избранных чатов. Остальные видны в самом чате']
  ]){
   const label=node('label'),toggle=node('input');toggle.type='checkbox';toggle.checked=enabled(name);toggle.name=name;
   toggle.onchange=()=>{
    if(!me||owner!==key())return;
    prefs[name]=toggle.checked;
    if(name==='privateInput')prepareInput($('message-text'));
    try{localStorage.setItem(key(),JSON.stringify(prefs));}catch{toast('Настройка действует до перезагрузки страницы');}
    renderChats();
   };
   label.append(toggle,node('span',title));settings.append(label);
  }
  const help=node('p','Настройки действуют только в этом браузере. Ctrl + Shift + пробел скрывает экран без выхода из аккаунта. Это не блокировка паролем.','small muted');
  settings.append(help,btn('Запросы и согласие на переписку',()=>{$('modal').close();return openMessengerSpaces('inbox');}),
   btn('Скрыть экран',()=>{$('modal').close();shield();}),
   btn('Проверить ссылку',()=>inspectLink()),
   btn('Очистить черновики',()=>{
    if(sending||recording)return toast('Завершите запись или отправку сообщения');
    if(!confirm('Удалить неотправленные тексты и выбранные вложения во всех чатах этой вкладки? Отправленные сообщения сохранятся.'))return;
    drafts.clear();pending=null;replyDraft=null;renderReply();clearVoice();window.mangoClearDraftFiles?.();
    $('message-text').value='';$('attachment').value='';$('pending-hint').textContent='';updateComposer();
    $('modal').close();renderChats();toast('Черновики очищены');
   }));
 }
 return {enabled,options,prepareInput,hidden:()=>cover.open||!!$('community-spaces')?.open};
})();

function visibleFileName(name){
 return String(name||'Вложение').replace(/[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]/gu,
  ch=>'[U+'+ch.codePointAt(0).toString(16).toUpperCase().padStart(4,'0')+']');
}
function fileNameLabel(el,name){
 const text=visibleFileName(name),dot=text.lastIndexOf('.');
 el.title=text;el.dir='ltr';el.classList.add('safe-filename');
 el.replaceChildren();
 if(dot<1||dot===text.length-1||(text.length<=10&&text.indexOf('.')===dot)){el.textContent=text;return;}
 const base=text.slice(0,dot),ending=text.slice(dot);
 const prefix=node('bdi',base),ext=node('span',ending);
 if(/\.[a-z0-9]{1,8}$/i.test(base)&&/^\.(exe|msi|scr|com|bat|cmd|ps1|sh|apk|vbs|jar|js|lnk|dmg)$/i.test(ending)){
  ext.classList.add('active-extension');el.title='Двойное расширение. Фактический формат '+ending+' · '+text;
 }
 el.append(prefix,ext);
}
function inspectLink(value=''){
 const body=modal('Проверка ссылки'),panel=node('div',undefined,'privacy-controls');
 const dest=node('div',undefined,'link-destination');
 const close=btn('Отмена',()=>$('modal').close());
 function check(raw){
  dest.replaceChildren();
  let target;
  try{
   target=new URL(raw);
   if(!['https:','http:'].includes(target.protocol)||target.password||target.username)throw Error();
  }catch{
   dest.append(node('p','Укажите полный HTTP- или HTTPS-адрес без логина и пароля.','error'));return;
  }
  const host=node('strong',target.host);host.dir='ltr';
  const url=node('bdi',target.href);url.dir='ltr';
  dest.append(node('span',target.origin===location.origin?'Сайт этого мессенджера':'Переход на другой сайт'),host);
  if(target.hostname.split('.').some(x=>x.startsWith('xn--'))){
   const original=node('bdi',visibleFileName(raw.split('://').slice(1).join('://').split(/[/?#\\]/)[0]));
   dest.append(node('span','В домене есть международные символы. Сравните техническое написание выше с исходным.'),original);
  }
  if(/^\[|^\d+(?:\.\d+){3}$/.test(target.hostname))dest.append(node('span','Вместо домена указан IP-адрес. Проверьте, куда ведёт ссылка.'));
  if(target.protocol==='http:')dest.append(node('span','Соединение не защищено. Не вводите пароли и платёжные данные.'));
  dest.append(node('small','Репутация сайта неизвестна. Проверка адреса выполняется на устройстве без запроса к сайту.'),url);
  const open=node('a','Открыть сайт ↗','verified-destination');
  open.href=target.href;open.target='_blank';open.rel='noopener noreferrer';open.referrerPolicy='no-referrer';
  open.onclick=()=>$('modal').close();
  const tags=[...target.searchParams.keys()].filter(k=>/^(utm_(source|medium|campaign|content|term|id)|gclid|fbclid|yclid)$/i.test(k));
  if(tags.length)dest.append(btn('Убрать рекламные метки',()=>{
   // Preserve original encoding and order of non-tracking parameters.
   target.search=target.search.slice(1).split('&').filter(pair=>!tags.includes(new URLSearchParams(pair).keys().next().value)).join('&');
   check(target.href);
  }));
  dest.append(open);
 }
 if(!value){
  const input=node('input');input.type='url';input.autocomplete='off';input.spellcheck=false;
  input.placeholder='https://…';input.setAttribute('aria-label','Адрес сайта');
  input.oninput=()=>dest.replaceChildren();
  panel.append(input,btn('Посмотреть адрес',()=>check(input.value.trim())));
 }else check(value);
 panel.append(dest,close);body.append(panel);
}
function linkText(text){
 const body=node('div',undefined,'body'),re=/https?:\/\/[^\s<>]+/gi;
 let last=0;
 for(const match of (text||'').matchAll(re)){
  body.append(document.createTextNode(text.slice(last,match.index)));
  const url=match[0].replace(/[.,;!?]+$/,'');
  // Only the separate confirmation screen creates a navigable external anchor.
  const link=btn(visibleFileName(url),()=>inspectLink(url),'inspect-chat-link');
  link.dir='ltr';link.title='Посмотреть адрес перед переходом';
  body.append(link,document.createTextNode(match[0].slice(url.length)));
  last=match.index+match[0].length;
 }
 body.append(document.createTextNode((text||'').slice(last)));
 return body;
}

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
// The server owns deletion. Also hide expired content in the open chat while
// disconnected, including after a delayed response for an older history page.
function refreshMessageExpiry(){
 const page=historyPage,now=Date.now();
 clearTimeout(page.expiryTimer);
 let next=Infinity;
 for(const m of messages.values()){
  if(!m.expiresAt||m.deletedAt)continue;
  const due=new Date(m.expiresAt).getTime();
  if(!Number.isFinite(due))continue;
  if(due>now){next=Math.min(next,due);continue;}
  messages.set(m.id,{...m,deletedAt:m.expiresAt,body:null,replyTo:null,attachments:[],reactions:[]});
 }
 for(const m of messages.values()){
  const ref=m.replyTo;
  if(ref&&messages.get(ref.messageId)?.deletedAt){
   messages.set(m.id,{...m,replyTo:{...ref,textSnapshot:null,isUnavailable:true}});
  }
 }
 // The sidebar receives a shorter version of the message without expiresAt.
 const chat=chats.find(c=>c.id===selected?.id);
 const last=chat?.lastMessage;
 if(last&&!last.deletedAt&&messages.get(last.id)?.deletedAt){
  chat.lastMessage={...last,body:null,attachments:[],deletedAt:messages.get(last.id).deletedAt};
  renderChats();
 }
 if(replyDraft&&messages.get(replyDraft.id)?.deletedAt){replyDraft=null;renderReply();}
 if(Number.isFinite(next))page.expiryTimer=setTimeout(()=>{
  if(page===historyPage&&me&&selected)renderMessages(false);
 },Math.min(next-now,2147483647));
}
function renderMessages(scroll){
 refreshMessageExpiry();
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
  if(m.expiresAt&&!m.deletedAt)box.append(node('small','Удалится '+new Date(m.expiresAt).toLocaleString('ru-RU',{day:'numeric',month:'short',hour:'2-digit',minute:'2-digit',second:'2-digit'}),'mt-expiry'));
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
   actions.append(action('Копировать',async()=>{await navigator.clipboard.writeText(m.body||'');toast('Текст скопирован');}));
   if(canReact(m))actions.append(action('＋ Реакция',()=>emojiPicker(e=>react(m,e))));
   if(!m.encrypted)actions.append(action('В задачу',()=>newTask(m)));
   if(m.type!=='SYSTEM'&&!m.encrypted){
    if(own)actions.append(action('Редактировать',()=>editChatMessage(m)));
    if(own||(selected?.type==='GROUP'&&['OWNER','ADMIN'].includes(selected.myRole)))actions.append(action('Удалить',()=>deleteChatMessage(m)));
   }
   if(!m.encrypted&&window.mangoTextAIReady&&m.body)actions.append(action('Перевести с ИИ',()=>window.mangoMessageAI(m,'translate')),action('Предложить ответ с ИИ',()=>window.mangoMessageAI(m,'reply')));
   quickActions(m,actions,action);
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
 body.append(node('p','Сообщение будет удалено для всех участников чата. Участники могут сохранить скачанные файлы или снимки экрана. Отменить удаление нельзя.'));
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

function canReact(m){
 return m&&!m.deletedAt&&!m.pending&&!m.encrypted&&!m.historyOrigin&&!selected?.e2eeRequired&&m.type!=='SYSTEM';
}
async function react(message,emoji){
 const m=messages.get(message.id);
 if(!canReact(m))return;
 const add=!(m.reactions||[]).some(r=>r.emoji===emoji&&r.userId===me.id);
 await api('/messages/'+m.id+'/reactions',{emoji,add},'PUT');
 await loadMessages();
}
function insertEmoji(symbol){
 const input=$('message-text');
 if(!selected||sending||pending||input.disabled||input.readOnly)return false;
 const {selectionStart:start,selectionEnd:end}=input;
 if(input.value.length+symbol.length-(end-start)>(input.maxLength>0?input.maxLength:8192)){
  toast('Достигнут лимит сообщения','error');
  return false;
 }
 input.setRangeText(symbol,start,end,'end');
 input.dispatchEvent(new Event('input',{bubbles:true}));
 input.focus({preventScroll:true});
 return true;
}
// One Tab stop per picker. Use the rendered column count, including after resizing.
function emojiNavigation(grid,label,search){
 grid.setAttribute('role','group');
 grid.setAttribute('aria-label',label);
 const items=()=>[...grid.querySelectorAll('button:not([hidden]):not(:disabled)')];
 function activate(button){
  const previous=grid.querySelector('button[tabindex="0"]');
  if(previous)previous.tabIndex=-1;
  if(button)button.tabIndex=0;
 }
 function reset(){
  const buttons=items();
  for(const b of buttons)b.tabIndex=-1;
  activate(buttons[0]);
 }
 grid.addEventListener('focusin',e=>{if(e.target.matches('button'))activate(e.target);});
 grid.addEventListener('keydown',e=>{
  if(!['ArrowRight','ArrowLeft','ArrowDown','ArrowUp','Home','End'].includes(e.key))return;
  const buttons=items(),index=buttons.indexOf(e.target);
  if(index<0)return;
  e.preventDefault();
  const columns=getComputedStyle(e.target.parentElement).gridTemplateColumns.split(' ').length;
  const next={ArrowRight:index+1,ArrowLeft:index-1,ArrowUp:index-columns,ArrowDown:index+columns,Home:0,End:buttons.length-1}[e.key];
  if(next<0&&e.key==='ArrowUp'&&search)search.focus();
  else if(next>=buttons.length&&e.key==='ArrowDown'&&grid.classList.contains('mx-quick')){
   grid.nextElementSibling?.focus();
  }else buttons[Math.max(0,Math.min(next,buttons.length-1))].focus();
 });
 search?.addEventListener('keydown',e=>{
  if(e.key==='ArrowDown'){e.preventDefault();items()[0]?.focus();}
 });
 return reset;
}
function quickActions(m,actions,action){
 if(!canReact(m))return;
 const bar=node('div',undefined,'mx-quick');
 for(const icon of ['👍','❤️','😂','🔥','👏']){
  const button=action('',()=>react(m,icon));
  button.append(node('span',icon));
  button.setAttribute('aria-label','Реакция '+icon);
  button.setAttribute('aria-pressed',String((m.reactions||[]).some(x=>x.userId===me.id&&x.emoji===icon)));
  bar.append(button);
 }
 emojiNavigation(bar,'Быстрые реакции')();
 actions.prepend(bar);
}
// Keep the action sheet inside the scrollable history, including for short replies.
$('messages').addEventListener('toggle',e=>{
 const menu=e.target;
 if(!menu.matches('details.message-menu[open]'))return;
 const actions=menu.querySelector('.message-actions');
 const bounds=$('messages').getBoundingClientRect(),origin=menu.getBoundingClientRect();
 const above=origin.top-bounds.top-8,below=bounds.bottom-origin.bottom-8;
 actions.style.maxHeight=Math.min(380,Math.max(90,above,below))+'px';
 const top=below>=actions.offsetHeight||below>=above?origin.bottom+4:origin.top-actions.offsetHeight-4;
 const left=Math.min(bounds.right-actions.offsetWidth-6,Math.max(bounds.left+6,origin.right-actions.offsetWidth));
 actions.style.left=(left-origin.left)+'px';
 actions.style.top=(Math.max(top,bounds.top+4)-origin.top)+'px';
},true);
function emojiPicker(onPick){
 const body=modal('Реакция на сообщение'),grid=node('div',undefined,'emoji-grid reaction-grid');
 for(const e of emojis)grid.append(btn(e,async()=>{$('modal').close();await onPick(e);}));
 body.append(grid);
 emojiNavigation(grid,'Реакции')();
 grid.firstElementChild.focus();
}
$('emoji').onclick=()=>emojiPicker(insertEmoji);
async function download(a,cached){const blob=cached||await attachmentBlob(a),link=node('a');link.href=URL.createObjectURL(blob);link.download=visibleFileName(a.fileName);document.body.append(link);link.click();link.remove();setTimeout(()=>URL.revokeObjectURL(link.href),10000);}
$('composer').onsubmit=async e=>{e.preventDefault();if(sending||!selected)return;if(recording){toast('Сначала остановите запись');return;}const text=$('message-text').value.trim(),files=voiceFile?[voiceFile]:[...$('attachment').files];if(!text&&!files.length)return;
 if(files.length>20){toast('Не больше 20 файлов в одном сообщении');return;}if(files.some(f=>f.size>100*1024*1024||f.size===0)){toast('Каждый файл должен быть непустым и не больше 100 МБ');return;}
 if(pending&&(pending.body!==text||pending.files.length!==files.length||pending.files.some((f,i)=>f.file!==files[i]))){toast('Сначала повторите предыдущую отправку без изменения текста или заново откройте чат.');return;}
 if(!pending)pending={id:crypto.randomUUID(),chatId:selected.id,body:text,replyToId:replyDraft?.id||null,files:files.map(file=>({file,id:crypto.randomUUID()}))};sending=true;window.mangoRefreshDraftFiles?.();const b=$('composer').querySelector('button[type="submit"]');b.disabled=true;$('message-text').disabled=true;$('attachment').disabled=true;$('pending-hint').textContent='Отправляем…';
 if(files.length)toast('Подготовка вложений…','busy');
 try{
 const p=pending,attachmentIds=[],types=[];let type='TEXT';
 if(await protectedChatRequired(selected)){
  await window.mangoE2ee.send(selected,p);
  drafts.delete(p.chatId);pending=null;replyDraft=null;renderReply();clearVoice();
  $('message-text').value='';$('attachment').value='';$('file-name').textContent='';$('pending-hint').textContent='';renderChats();await loadMessages(true);return;
 }
 for(const [index,item] of p.files.entries()){
 fileProgress(index,p.files.length);
 $('pending-hint').textContent='Загрузка и проверка '+(index+1)+' из '+p.files.length+' · '+visibleFileName(item.file.name);
 const file=item.file,bytes=await file.arrayBuffer(),digest=await crypto.subtle.digest('SHA-256',bytes),checksum=[...new Uint8Array(digest)].map(x=>x.toString(16).padStart(2,'0')).join('');let mime=file.type||'application/octet-stream';if(/\.m4a$/i.test(file.name))mime='audio/mp4';const ticket=await api('/attachments/upload-ticket',{attachmentId:item.id,conversationId:p.chatId,mimeType:mime,sizeBytes:file.size,checksumSha256:checksum,fileName:file.name});if(!ticket.uploaded){const url=new URL(ticket.uploadUrl,location.origin);if(url.origin!==location.origin)throw Error('Внешнее хранилище не настроено');const upload=await fetch(url,{method:'PUT',body:bytes,headers:{'Content-Type':mime},credentials:'omit'});if(!upload.ok){
  const reason=(await upload.json().catch(()=>null))?.message;
  const name=visibleFileName(file.name);
  if(upload.status===503)throw Error('Проверка не завершена. Повторите загрузку позже. '+name);
  if(upload.status===415){
   pending=null;
   throw Object.assign(Error((reason||'Файл не прошёл проверку. Выберите другой файл.')+' · '+name),{blockedUpload:true});
  }
  throw Error('Не удалось загрузить файл. '+name);
 }}attachmentIds.push(item.id);types.push(mime.startsWith('image/')?'IMAGE':mime.startsWith('video/')?'VIDEO':mime.startsWith('audio/')?'VOICE':'FILE');}
 if(types.length)type=types.every(t=>t===types[0])?types[0]:'FILE';$('pending-hint').textContent='Сохраняем сообщение…';
 if(p.files.length)toast('Отправляем сообщение…','busy');
 await api('/conversations/'+p.chatId+'/messages',{clientMsgId:p.id,type,body:p.body||null,replyToId:p.replyToId,attachmentIds});
 if(p.files.length)toast('Сообщение отправлено','sent');
 drafts.delete(p.chatId);pending=null;replyDraft=null;renderReply();clearVoice();$('message-text').value='';$('attachment').value='';$('file-name').textContent='';$('pending-hint').textContent='';await loadMessages(true);await loadChats();
 }catch(err){
 if(err.blockedUpload){
  $('pending-hint').textContent='Вложение отклонено. Удалите его или выберите другой файл.';
  toast(err.message,'error');return;
 }
 $('pending-hint').textContent=pending?'Не отправлено. Повторите отправку; текст и файл сохранены до закрытия страницы.':'Сообщение отправлено. Обновление истории повторится автоматически.';toast(pending?err.message:$('pending-hint').textContent,pending?'error':'info');}finally{sending=false;b.disabled=false;$('message-text').disabled=false;$('attachment').disabled=false;updateComposer();}};
$('new-chat').onclick=()=>{
 const body=modal('Новый чат'),f=node('form'),chosen=new Map(),results=node('div'),selection=node('div',undefined,'new-chat-selection');
 const session=epoch;let request=0,found=[];
 f.autocomplete='off';
 const kind=choose(f,'type','Тип чата',[['DIRECT','Личный'],['GROUP','Группа']],'DIRECT');
 const title=field(f,'title','Название группы','','text',false);
 title.maxLength=128;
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
async function openMessengerSpaces(initial='home'){
 const account=me?.id, version=epoch;
 const valid=()=>!!account && me?.id===account && version===epoch;
 const {openSpaces}=await import('/web/spaces.js');
 if(!valid())return;
 const normalize=value=>String(value).normalize('NFKC').replace(/^@/,'').toLowerCase();
 const matches=name=>chats.filter(c=>c.type==='DIRECT'&&normalize(c.title)===normalize(name));
 await openSpaces({name:'Mango',css:'/web/spaces.css',initial,account,valid,
   relayOnly:()=>chatSecurity.enabled('forceRelay'),
   buttonOnly:()=>chatSecurity.enabled('buttonOnly'),prepareInput:chatSecurity.prepareInput,
   matches:name=>matches(name).length,
   async compare(name){
     const handles=new Set();
     for(const chat of matches(name).slice(0,5)){
       if(!valid())throw Error('Сеанс закрыт');
       const members=await api('/conversations/'+chat.id+'/members');
       for(const u of members.items)if(u.userId!==account&&u.username)handles.add(u.username);
     }
     return [...handles];
   },
   request:body=>api('/spaces',body)});
}
{
 const spacesButton = btn('Серверы',()=>openMessengerSpaces());
 spacesButton.id='spaces-launch';
 $('new-chat').before(spacesButton);
}

// Mango chat toolkit
(()=>{
 const el=(tag,label,cls)=>node(tag,label,cls);
 const panel=()=>el('section',undefined,'org-panel');
 const action=(label,run)=>btn(label,run,'org-action');
 const topic=()=>typeof activeTopic==='string'?activeTopic:'';
 const isOpen=box=>$('modal').open&&$('modal-body').contains(box);
 function pane(title,info){
  const wrap=panel();
  modal(title).append(wrap);
  if(info)wrap.append(el('p',info,'org-note'));
  return wrap;
 }
 function session(){
  const version=epoch,user=me?.id,id=selected?.id,thread=topic();
  const valid=()=>!!id&&user===me?.id&&version===epoch&&selected?.id===id&&topic()===thread;
  async function guard(box){
   if(!valid()||!isOpen(box))throw Error('Чат изменился. Откройте инструменты заново.');
   const privateChat=await protectedChatRequired(selected);
   if(!valid()||!isOpen(box))throw Error('Чат изменился. Откройте инструменты заново.');
   if(privateChat||selected.e2eeRequired)throw Error('Серверные инструменты недоступны в защищённом чате.');
  }
  return {id,thread,valid,guard,path:'/conversations/'+encodeURIComponent(id)};
 }
 function localTime(t){
  const d=new Date(t);
  return new Date(t-d.getTimezoneOffset()*60000).toISOString().slice(0,16);
 }
 function dueField(form,when){
  const input=field(form,'due','Время на этом устройстве',localTime(when),'datetime-local');
  input.min=localTime(Date.now());input.max=localTime(Date.now()+30*86400000);
  return input;
 }
 function parseDue(value){
  const ms=Date.parse(value);
  if(!Number.isFinite(ms)||ms<=Date.now()||ms>Date.now()+30*86400000)throw Error('Выберите время в пределах следующих 30 дней.');
  return ms;
 }
 async function composeTimed(sc,temporary){
  const box=pane(temporary?'Исчезающее сообщение':'Отправить позже',temporary?
   'Текст удалится из чата по таймеру. Получатели могут сохранить копию.':
   'Сервер отправит текст по расписанию, даже если вы закроете приложение. Текущий черновик останется в чате.');
  await sc.guard(box);
  const form=el('form'),input=field(form,'body','Сообщение','','textarea');
  input.maxLength=8192;input.rows=4;chatSecurity.prepareInput(input);
  if(temporary)choose(form,'seconds','Удалить через',[['60','1 минуту'],['3600','1 час'],['86400','1 день'],['604800','7 дней']],'60');
  else dueField(form,Date.now()+3600000);
  // Retrying the same operation reuses its id. Never fall back to a regular message.
  let id=crypto.randomUUID(),busy=false;
  form.addEventListener('input',()=>{if(!busy)id=crypto.randomUUID();});
  submit(form,temporary?'Отправить с таймером':'Запланировать',async fields=>{
   if(busy)return;
   const text=fields.body.trim();
   if(!text)throw Error('Введите сообщение');
   const due=temporary?null:parseDue(fields.due);
   const message={type:'TEXT',body:text,clientMsgId:id};
   if(sc.thread)message.topicId=sc.thread;
   busy=true;form.inert=true;
   try{
    await sc.guard(box);
    if(temporary){
     const result=await api(sc.path+'/temporary?seconds='+encodeURIComponent(fields.seconds),message);
     if(!result?.expiresAt||result.conversationId!==sc.id)throw Error('Сервер не подтвердил таймер. Проверьте чат перед повтором.');
    }else{
     const result=await api(sc.path+'/scheduled',{due,message});
     if(result?.id!==id||result?.due!==due)throw Error('Проверьте список отложенных сообщений перед повтором.');
    }
    if(!sc.valid()||!isOpen(box))return;
    $('modal').close();toast(temporary?'Сообщение отправлено с таймером':'Отправка запланирована на '+date(due));
    if(temporary)void loadMessages(true).catch(()=>{});
   }finally{form.inert=false;busy=false;}
  });
  box.append(form);input.focus();
 }
 async function queue(sc){
  const box=pane('Отложенные','Только ваши сообщения в этом чате.');
  await sc.guard(box);
  const path=sc.path+'/scheduled',list=await api(path);
  if(!isOpen(box)||!sc.valid())return;
  if(!list.items.length)box.append(el('p','Отложенных сообщений нет.'));
  for(const entry of list.items){
   const card=el('article',undefined,'mt-card'),endpoint=path+'/'+encodeURIComponent(entry.id);
   const state={pending:'Запланировано',sending:'Отправляется',failed:'Не отправлено'}[entry.state];
   card.append(el('strong',state+' · '+date(entry.due)),el('p',entry.body||'Вложения: '+entry.files));
   if(entry.state==='pending')card.append(action('Изменить время',()=>{
    const form=el('form');dueField(form,entry.due);
    submit(form,'Перенести',async data=>{
     const due=parseDue(data.due);await sc.guard(box);await api(endpoint,{due},'PUT');
     if(sc.valid()&&isOpen(box))await queue(sc);
    });card.replaceChildren(form);
   }));
   if(['pending','failed'].includes(entry.state))card.append(action('Отменить отправку',async()=>{
    if(!confirm('Отменить отправку этого сообщения?'))return;
    await sc.guard(box);await api(endpoint,undefined,'DELETE');
    if(sc.valid()&&isOpen(box))await queue(sc);
   }));
   box.append(card);
  }
  box.append(action('Отправить позже',()=>composeTimed(sc,false)));
 }
 async function polls(sc){
  const box=pane('Опросы','Один голос на участника. Выбор можно изменить.');
  await sc.guard(box);
  const path=sc.path+'/polls',data=await api(path);
  if(!sc.valid()||!isOpen(box))return;
  box.append(action('Создать опрос',()=>{
   const form=el('form');
   field(form,'question','Вопрос').maxLength=200;
   const input=field(form,'choices','Варианты, по одному в строке','','textarea');
   input.rows=5;input.maxLength=810;
   submit(form,'Опубликовать в группе',async data=>{
    const choices=data.choices.split(/\r?\n/).map(x=>x.trim()).filter(Boolean);
    if(!data.question.trim()||choices.length<2||choices.length>10||new Set(choices).size!==choices.length||choices.some(x=>x.length>80))
     throw Error('Введите вопрос и от 2 до 10 разных вариантов длиной до 80 символов.');
    await sc.guard(box);await api(path,{question:data.question.trim(),choices});
    if(sc.valid()&&isOpen(box))await polls(sc);
   });box.replaceChildren(form);
  }));
  for(const poll of data.items){
   const card=el('article',undefined,'mt-card');card.append(el('strong',poll.question));
   poll.choices.forEach((value,choice)=>{
    const b=action(value,async()=>{
     await sc.guard(box);await api(path+'/'+encodeURIComponent(poll.id),{choice},'PUT');
     if(sc.valid()&&isOpen(box))await polls(sc);
    });
    b.setAttribute('aria-pressed',String(poll.mine===choice));b.append(el('small',poll.votes?.[choice]||0));card.append(b);
   });
   box.append(card);
  }
 }
 function addDraft(sc,box,value){
  const input=$('message-text');
  if(!sc.valid()||!isOpen(box)||pending||sending||input.disabled||input.readOnly)throw Error('Черновик сейчас недоступен.');
  const text=(input.value?input.value+'\n':'')+value;
  if(text.length>(input.maxLength>0?input.maxLength:8192))throw Error('Сократите черновик');
  input.value=text;input.dispatchEvent(new Event('input',{bubbles:true}));
  $('modal').close();input.focus();
 }
 function splitBill(sc){
  const box=pane('Разделить счёт','Расчёт выполняется на устройстве. Суммы попадут в черновик. Деньги не списываются.');
  const form=el('form'),amount=field(form,'amount','Сумма в рублях'),people=field(form,'people','Участников','2','number');
  amount.inputMode='decimal';amount.maxLength=12;people.min='2';people.max='100';people.step='1';
  submit(form,'Рассчитать и вставить',data=>{
   const value=data.amount.trim().replace(',','.'),n=Number(data.people);
   if(!/^\d{1,9}(?:\.\d{1,2})?$/.test(value)||!Number.isInteger(n)||n<2||n>100)throw Error('Проверьте сумму и число участников.');
   const total=Math.round(Number(value)*100),whole=Math.floor(total/n),extra=total%n;
   if(whole<1)throw Error('Сумма слишком мала для разделения.');
   const rub=x=>(x/100).toLocaleString('ru-RU',{style:'currency',currency:'RUB'});
   const result=extra?(n-extra)+' × '+rub(whole)+' и '+extra+' × '+rub(whole+1):'по '+rub(whole);
   addDraft(sc,box,'Счёт на '+rub(total)+' для '+n+' чел. — '+result);
  });box.append(form);
 }
 function bot(sc){
  const box=pane('Бот-помощник','Выберите команду. Бот работает на устройстве и не читает переписку.');
  box.append(action('/время · местное время',()=>addDraft(sc,box,date(Date.now()))),
   action('/кубик · бросить кубик',()=>addDraft(sc,box,'На кубике выпало '+(1+Math.floor(Math.random()*6)))),
   action('/счёт · разделить сумму',()=>splitBill(sc)),
   action('Настроить бота сообщества',()=>{$('modal').close();return openMessengerSpaces();}));
 }
 function profile(user){
  const box=pane('Публичный профиль','Виден по ссылке после входа в Messenger. Показаны только имя и логин.');
  const login=user.username,link=location.origin+'/web/#profile='+encodeURIComponent(login);
  box.append(el('h3',user.displayName),el('bdi','@'+login));
  const input=field(box,'link','Ссылка на профиль',link,'text',false);input.readOnly=true;
  box.append(action('Копировать ссылку',async()=>{
   try{await navigator.clipboard.writeText(link);toast('Ссылка скопирована');}
   catch{input.select();input.focus();}
  }));
  if(user.id!==me.id)box.append(action('Начать переписку',async()=>{
   const version=epoch,c=await api('/conversations',{type:'DIRECT',memberIds:[user.id],title:null});
   if(version!==epoch||!isOpen(box))return;
   $('modal').close();showScreen('chats');await loadChats();
   if(version===epoch)await openChat(c);
  }));
 }
 let handled='';
 async function profileFromLink(){
  const hash=location.hash,version=epoch;
  if(!me||!hash.startsWith('#profile=')||handled===version+hash)return;
  handled=version+hash;
  try{
   const name=decodeURIComponent(hash.slice(9));
   if(!/^[a-zA-Z0-9_.-]{2,64}$/.test(name))throw Error();
   const user=name===me.username?me:(await api('/users/search?q='+encodeURIComponent(name))).items.find(u=>u.username.toLowerCase()===name.toLowerCase());
   if(!user)throw Error();
   if(me&&version===epoch&&location.hash===hash&&!$('modal').open)profile(user);
  }catch{if(me&&version===epoch)toast('Профиль недоступен');}
 }
 window.addEventListener('hashchange',()=>{handled='';void profileFromLink();});
 window.addEventListener('DOMContentLoaded',()=>{
  const prev=renderChats;
  renderChats=function(){prev();void profileFromLink();};
  void profileFromLink();
  const profileButton=$('account'),original=profileButton.onclick;
  if(original)profileButton.onclick=async function(event){
   await original.call(this,event);
   const card=$('modal-body').querySelector('.account-profile');
   if(me&&card&&!card.querySelector('.mt-profile')){
    const b=action('Мой публичный профиль',()=>profile(me));b.classList.add('mt-profile');card.append(b);
   }
  };
 });
 window.mangoChatToolkit=async()=>{
  if(!selected||!me)return;
  const sc=session(),group=selected.type==='GROUP',box=pane('Инструменты чата',selected.title);
  box.append(action('Мой публичный профиль',()=>profile(me)),action('Каналы и сообщества',()=>{$('modal').close();return openMessengerSpaces();}));
  const timed=panel();box.append(timed,el('strong','Мини-приложения'),action('Разделить счёт',()=>splitBill(sc)),action('Бот-помощник',()=>bot(sc)));
  try{await sc.guard(box);}
  catch{if(isOpen(box))timed.append(el('p','Для этого чата доступны только локальные инструменты.','org-note'));return;}
  timed.append(action('Отправить позже',()=>composeTimed(sc,false)),action('Отложенные',()=>queue(sc)),action('Исчезающее сообщение',()=>composeTimed(sc,true)));
  if(group)box.append(action('Опросы',()=>polls(sc)));
 };
})();
