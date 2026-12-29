'use strict';
(() => {
 const audio=btn('☎',()=>start(false)),video=btn('▣',()=>start(true));audio.setAttribute('aria-label','Аудиозвонок');audio.title='Аудиозвонок';video.setAttribute('aria-label','Видеозвонок');video.title='Видеозвонок';
 const actions=document.createElement('div');actions.className='call-actions';actions.append(audio,video);document.querySelector('.conversation-header').append(actions);
 const dismissed=new Set();let incoming=null,sessionEpoch=epoch;
 const quietUntil=new Map();
 function inviteAllowed(call){
  if(chatSecurity.hidden())return false;
  if(call.otherDevice)return true;
  if(quietUntil.get(call.conversationId)>Date.now())return false;
  return !chatSecurity.enabled('favouriteCalls')||chats.some(c=>c.id===call.conversationId&&c.isFavourite);
 }
 window.addEventListener('spaces-signout',()=>quietUntil.clear());
 async function start(withVideo,conversationId=selected?.id,autoJoin=false){if(!conversationId){toast('Сначала выберите чат');return;}const id=conversationId;dismissed.add(id);const version=epoch;const body=modal(withVideo?'Видеозвонок':'Аудиозвонок'),loading=node('p','Проверяем доступ к звонку…');body.append(loading);try{
   const grant=await api('/conversations/'+id+'/call/join',{});if(version!==epoch||!$('modal').open||!loading.isConnected)return;
   const frame=document.createElement('iframe');frame.title='Звонок Mango';frame.className='call-frame';frame.allow='camera; microphone; autoplay; display-capture';frame.src='/web/call.html';frame.onload=()=>frame.contentWindow.postMessage({type:'mango-call',config:{...grant,relayOnly:grant.relayOnly||chatSecurity.enabled('forceRelay'),video:withVideo,autoJoin}},location.origin);body.replaceChildren(frame);$('modal').classList.add('call-dialog');
 }catch(e){if(loading.isConnected)body.replaceChildren(node('p',e.message,'error'));}}
 $('modal').addEventListener('close',()=>{$('modal').classList.remove('call-dialog');$('modal-body').querySelectorAll('.call-frame').forEach(f=>f.remove());});
 const notice=btn('Присоединиться к звонку',()=>start(false),'active-call-notice');notice.hidden=true;document.querySelector('.conversation').prepend(notice);
 const invitation=document.createElement('dialog');invitation.className='incoming-call-dialog';invitation.setAttribute('aria-labelledby','incoming-call-title');
 const heading=node('h2','Звонок в чате');heading.id='incoming-call-title';const caller=node('p',undefined,'incoming-call-name'),hint=node('p','При входе камера и микрофон выключены.','muted'),buttons=node('div',undefined,'incoming-call-actions');
 function closeInvitation(){incoming=null;if(invitation.open)invitation.close();}
 function decline(){
  if(incoming){
   dismissed.add(incoming.conversationId);
   if(!incoming.otherDevice)quietUntil.set(incoming.conversationId,Date.now()+15*60000);
  }
  closeInvitation();
 }
 buttons.append(btn('Отклонить',decline),btn('Принять',async()=>{const call=incoming;if(!call)return;closeInvitation();await start(false,call.conversationId,true);},'primary'));
 hint.textContent+=' После отказа повторные звонки в этом чате не всплывают 15 минут в этой вкладке.';
 invitation.append(heading,caller,hint,buttons);document.body.append(invitation);invitation.addEventListener('cancel',e=>{e.preventDefault();decline();});
 let checking=false;
 async function check(){
  if(sessionEpoch!==epoch||!me){sessionEpoch=epoch;quietUntil.clear();dismissed.clear();closeInvitation();notice.hidden=true;}
  for(const [id,end] of quietUntil)if(end<=Date.now())quietUntil.delete(id);
  if(!me||document.hidden||checking)return;
  const version=epoch;checking=true;
  try{
   const data=await api('/calls/active');if(version!==epoch||!me)return;
   const items=data.items.filter(c=>c.participants>0),ids=new Set(items.map(c=>c.conversationId));
   for(const id of dismissed)if(!ids.has(id))dismissed.delete(id);
   const active=items.find(c=>c.conversationId===selected?.id);notice.hidden=!active;
   if(active)notice.textContent='В чате идёт звонок · '+active.participants+' участников · Присоединиться';
   if(incoming&&!ids.has(incoming.conversationId))closeInvitation();
   if(!incoming&&!document.querySelector('.call-frame')){
    const candidate=items.find(c=>!dismissed.has(c.conversationId)&&inviteAllowed(c));
    if(candidate){incoming=candidate;caller.textContent=chats.find(c=>c.id===candidate.conversationId)?.title||candidate.title||'Звонок';invitation.showModal();}
   }
  }catch{notice.hidden=true;closeInvitation();}finally{checking=false;}
 }
 setInterval(check,10000);document.addEventListener('visibilitychange',check);
 window.mangoDismissIncomingCall=()=>{dismissed.clear();closeInvitation();notice.hidden=true;};
})();
