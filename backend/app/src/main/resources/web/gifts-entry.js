'use strict';
window.mangoOpenGifts = function(recipient='',owner=null,create=false){
 if(!me)return;
 const root=modal('Подарки'),dialog=document.getElementById('modal');dialog.classList.add('gift-modal');
 const instance=window.createMangoGifts({api,userId:me.id,root,notify:toast,recipient,owner,availability:()=>api('/ai/images/status'),image:async id=>{await api('/users/me');const r=await fetch('/v1/gifts/art/'+encodeURIComponent(id),{headers:{Authorization:'Bearer '+access}});if(!r.ok)throw Error('Изображение недоступно');return r.blob();}});
 const onClose=()=>{if(!dialog.open)dispose();};
 const dispose=()=>{instance.dispose();dialog.removeEventListener('close',onClose);if(window.mangoDisposeGifts===dispose){dialog.classList.remove('gift-modal');window.mangoDisposeGifts=null;}};
 window.mangoDisposeGifts=dispose;
 dialog.addEventListener('close',onClose);if(create)instance.create();else instance.render();
};
const giftAccount=document.createElement('button');giftAccount.type='button';giftAccount.textContent='Подарки';giftAccount.title='Каталог и моя коллекция';giftAccount.onclick=()=>window.mangoOpenGifts();
const giftMenu=document.querySelector('.rail-more-menu');
if(giftMenu)giftMenu.insertBefore(giftAccount,document.getElementById('logout'));
else document.getElementById('account').insertAdjacentElement('afterend',giftAccount);
