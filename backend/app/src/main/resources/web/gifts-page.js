'use strict';
// Native credentials remain in OkHttp. The page receives only bounded gift responses.
let giftPort=null,giftSequence=0,giftNoticeTimer;
const giftRequests=new Map();
function giftRequest(path,body){
 if(!giftPort)return Promise.reject(Error('Откройте подарки из профиля Mango Messenger.'));
 return new Promise((resolve,reject)=>{
  const id=++giftSequence,timer=setTimeout(()=>{giftRequests.delete(id);reject(Error('Ответ задерживается. Повторите действие: его номер сохранён.'));},195000);
  giftRequests.set(id,{resolve,reject,timer});giftPort.postMessage(JSON.stringify({id,path,method:body===undefined?'GET':'POST',body}));
 });
}
window.addEventListener('message',async event=>{
 if(event.origin!==location.origin||event.data!=='mango-native-gifts'||giftPort||!event.ports?.[0])return;
 giftPort=event.ports[0];giftPort.onmessage=e=>{
  let reply;try{reply=JSON.parse(e.data);}catch{return;}
  const pending=giftRequests.get(reply.id);if(!pending)return;giftRequests.delete(reply.id);clearTimeout(pending.timer);
  if(reply.status>=200&&reply.status<300)pending.resolve(reply.data);
  else pending.reject(Error(reply.data?.message||'Не удалось выполнить действие. Проверьте соединение и аккаунт.'));
 };
 const root=document.getElementById('gifts');
 try{
  const user=await giftRequest('/users/me');
  const instance=window.createMangoGifts({root,userId:user.id,api:giftRequest,notify:message=>{
   const notice=document.getElementById('gift-notice');notice.textContent=message;notice.hidden=false;clearTimeout(giftNoticeTimer);giftNoticeTimer=setTimeout(()=>notice.hidden=true,6000);
  },image:async id=>{const data=await giftRequest('/gifts/art/'+id);return new Blob([Uint8Array.from(atob(data.base64),c=>c.charCodeAt(0))],{type:'image/png'});}});
  window.addEventListener('pagehide',()=>instance.dispose(),{once:true});await instance.render();
 }catch(e){root.textContent=e.message;}
});
setTimeout(()=>{if(!giftPort)document.querySelector('#gifts p').textContent='Откройте «Подарки» в профиле приложения или в меню веб-версии Messenger.';},8000);
