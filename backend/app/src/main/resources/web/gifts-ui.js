'use strict';
// Shared by the web client and the authenticated Android gift window.
window.createMangoGifts = function ({api, image, userId, root, notify, recipient = '', owner = null, availability = () => api('/ai/images/status')}) {
 const el=(tag,text,cls)=>{const n=document.createElement(tag);if(text!==undefined)n.textContent=text;if(cls)n.className=cls;return n;};
 let tab=owner?'profile':'catalog',offset=0,version=0,artSequence=0,disposed=false;
 const urls=new Set();
 const motionKey='mango:gift-motion:'+userId;
 let motion=window.MangoLive?.mode()||'once';
 if(!window.MangoLive)try{motion=localStorage.getItem(motionKey)||motion}catch{}
 function setMotion(){
   root.dataset.motion=['loop','once'].includes(motion)&&!window.matchMedia?.('(prefers-reduced-motion: reduce)').matches&&!navigator.connection?.saveData?motion:'save';
 }
 function giftMotion(){
   const menu=el('select',undefined,'gift-motion');
   menu.setAttribute('aria-label','Анимация подарков');
   for(const [value,label] of [['loop','Повтор'],['once','Один раз'],['save','Экономия']])menu.add(new Option(label,value));
   menu.value=motion;setMotion();
   menu.onchange=()=>{
     motion=menu.value;
     if(window.MangoLive)window.MangoLive.setMode(motion);
     else try{localStorage.setItem(motionKey,motion)}catch{}
     setMotion();
   };
   return menu;
 }
 function release(){version++;for(const u of urls)URL.revokeObjectURL(u);urls.clear();}
 function button(text,action,cls=''){const b=el('button',text,'gift-button '+cls);b.type='button';b.onclick=async()=>{b.disabled=true;try{await action();}catch(e){notify(e.message);}finally{b.disabled=false;}};return b;}
 function input(parent,title,value='',type='text'){const l=el('label',title,'gift-label'),i=el(type==='textarea'?'textarea':'input');if(type!=='textarea')i.type=type;i.value=value;l.append(i);parent.append(l);return i;}
 function check(parent,title){const l=el('label',undefined,'gift-check'),i=el('input');i.type='checkbox';l.append(i,el('span',title));parent.append(l);return i;}
 function art(item){const box=el('div',undefined,'gift-art gift-art-'+item.art);
  function replay(){
   box.classList.remove('gift-replay');void box.offsetWidth;box.classList.add('gift-replay');
   box.onanimationend=()=>box.classList.remove('gift-replay');
  }
  box.addEventListener('click',replay);
  box.addEventListener('keydown',e=>{if(e.target===box&&['Enter',' '].includes(e.key)){e.preventDefault();replay()}});
  queueMicrotask(()=>{
   if(box.isConnected&&!box.closest('button,a')){
    box.tabIndex=0;box.setAttribute('role','button');box.setAttribute('aria-label','Повторить анимацию подарка');
   }
  });
  if(item.art==='ai'){const img=el('img');img.alt=item.name;box.append(img);image(item.designId||item.id).then(blob=>{if(!box.isConnected)return;const url=URL.createObjectURL(blob);urls.add(url);img.src=url;}).catch(()=>{box.replaceChildren(el('span','Изображение недоступно','gift-image-error'));});return box;}
  const paths={mango:'M46 20C13 20 10 82 43 88c33 6 51-35 33-56-8-9-18-10-30-12Z',heart:'M50 84 17 51C-5 23 31 4 50 28 69 4 105 23 83 51Z',star:'m50 8 13 27 30 4-22 22 5 31-26-15-26 15 5-31L7 39l30-4Z',rocket:'M33 67 25 48C39 17 61 9 87 13 90 39 78 62 50 76ZM32 67 15 85l23-6M24 44 9 52l19 7M54 74l-4 17 17-17'};
  const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.setAttribute('viewBox','0 0 100 100');svg.setAttribute('aria-hidden','true');const path=document.createElementNS(svg.namespaceURI,'path');path.setAttribute('d',paths[item.art]||paths.star);const gradientId='gift-paint-'+(++artSequence),defs=document.createElementNS(svg.namespaceURI,'defs'),gradient=document.createElementNS(svg.namespaceURI,'linearGradient');gradient.id=gradientId;gradient.setAttribute('x2','80%');gradient.setAttribute('y2','100%');
  const colors={mango:['#fff293','#ff9824'],heart:['#ffb0c9','#dd447c'],star:['#fff4a4','#e8a424'],rocket:['#d8c7ff','#8570cb']};
  (colors[item.art]||colors.star).forEach((color,i)=>{const stop=document.createElementNS(svg.namespaceURI,'stop');stop.setAttribute('offset',i?'100%':'0%');stop.setAttribute('stop-color',color);gradient.append(stop);});defs.append(gradient);path.setAttribute('fill','url(#'+gradientId+')');svg.append(defs,path);
  function accent(d,fill,stroke='none'){const p=document.createElementNS(svg.namespaceURI,'path');p.setAttribute('d',d);p.setAttribute('fill',fill);p.setAttribute('stroke',stroke);p.setAttribute('stroke-linecap','round');svg.append(p);}
  if(item.art==='mango'){accent('M48 23C36 24 30 12 32 9 46 8 58 15 57 23Z','#48895e');accent('M30 39C23 50 24 59 25 62','none','#fff5b5');}
  if(item.art==='heart')accent('M20 36C18 24 30 21 37 27','none','#ffebf3');
  if(item.art==='rocket'){accent('M58 28a9 9 0 1 1-1 0Z','#edfaff','#7964b1');accent('M27 74 20 85 35 79Z','#ffca58');}
  accent('m88 10 2 5 5 2-5 2-2 5-2-5-5-2 5-2Z','#fff9e5');
  box.append(svg);return box;
 }
 function frame(title){release();root.replaceChildren();root.classList.remove('gift-generator');root.classList.add('mango-gifts');const top=el('div',undefined,'gift-heading');top.append(el('span','MANGO · ПОДАРКИ','gift-eyebrow'),el('h2',title));top.append(giftMotion());root.append(top);const heading=top.querySelector('h2');heading.tabIndex=-1;heading.focus({preventScroll:true});return top;}
 function operation(body,success){let request=null,signature='';return async()=>{const data=typeof body==='function'?body():body,now=JSON.stringify(data);if(now!==signature){signature=now;request={...data,id:crypto.randomUUID()};}await api('/gifts/actions',request);notify(success);await render();};}
 function detail(item){frame(item.name);const panel=el('section',undefined,'gift-detail');panel.append(art(item));const info=el('div');info.append(el('span',item.collectible?'Коллекционный · № '+item.serial:'Личный подарок','gift-badge'),el('h3',item.name),el('p','Владелец: '+item.ownerName,'gift-muted'));if(item.senderName)info.append(el('p','От: '+item.senderName,'gift-muted'));if(item.note)info.append(el('blockquote',item.note));const actions=el('div',undefined,'gift-actions');
  if(item.mine){actions.append(button(item.displayed?'Скрыть из профиля':'Показать в профиле',operation({action:'DISPLAY',giftId:item.id,displayed:!item.displayed},'Видимость обновлена')));
   if(item.listingId)actions.append(button('Снять с продажи',operation({action:'UNLIST',giftId:item.id},'Подарок снят с продажи')));
   else if(item.collectible){const price=input(info,'Цена продажи в баллах','100','number');price.min='1';price.max='1000000';actions.append(button('Выставить на продажу',operation(()=>({action:'LIST',giftId:item.id,price:Number(price.value)}),'Подарок выставлен на продажу'),'gift-primary'));const to=input(info,'Передать пользователю · логин Messenger');actions.append(button('Передать бесплатно',()=>confirmTransfer(item,to.value)));}
   actions.append(button('История владения',async()=>{const rows=await api('/gifts/'+item.id+'/history');const list=el('ol',undefined,'gift-history');for(const h of rows)list.append(el('li',({SEND:'Получен',BUY:'Куплен',TRANSFER:'Передан'})[h.kind]+' · '+h.price+' баллов · '+new Date(h.at).toLocaleString('ru-RU')));info.querySelector('.gift-history')?.remove();info.append(list);}));
  }else if(item.listingId)actions.append(button('Купить за '+item.price+' баллов',()=>confirmBuy(item),'gift-primary'));
  actions.append(button('Назад',render));info.append(actions);panel.append(info);root.append(panel);
 }
 function confirmTransfer(item,to){if(!to.trim())throw Error('Укажите логин получателя');frame('Передать подарок');root.append(el('p',item.name+' № '+item.serial+' перейдёт пользователю @'+to.trim().replace(/^@/, '')+'. После передачи вы потеряете владение.'));root.append(button('Подтвердить передачу',operation({action:'TRANSFER',giftId:item.id,recipient:to},'Подарок передан'),'gift-primary'),button('Назад',()=>detail(item)));}
 function confirmBuy(item){frame('Подтвердите покупку');root.append(art(item),el('h3',item.name+' № '+item.serial),el('p','С вашего баланса спишется '+item.price+' баллов Mango. Подарок перейдёт в вашу коллекцию.'));root.append(button('Купить · '+item.price+' баллов',operation({action:'BUY',giftId:item.id,listingId:item.listingId,price:item.price},'Подарок теперь ваш'),'gift-primary'),button('Назад',()=>detail(item)));}
 function send(item){frame('Подарите немного радости');const panel=el('section',undefined,'gift-detail');panel.append(art(item));const form=el('form');form.append(el('span',item.collectible?'Коллекционный подарок':'Обычный подарок','gift-badge'),el('h3',item.name),el('p',item.price+' баллов Mango','gift-price'));
  const to=input(form,'Кому · логин Messenger',recipient);to.required=true;to.maxLength=32;const note=input(form,'Ваше поздравление (необязательно)','','textarea');note.maxLength=300;
  const anon=check(form,'Скрыть отправителя при показе в профиле');form.append(el('p','Получатель увидит отправителя. Поздравление доступно только первоначальному получателю.','gift-muted'));
  const sendAction=operation(()=>({action:'SEND',designId:item.id,recipient:to.value,note:note.value,anonymous:anon.checked,price:item.price}),'Подарок доставлен в коллекцию получателя');
  const submit=button('Отправить · '+item.price+' баллов',async()=>{if(form.reportValidity())await sendAction();},'gift-primary');form.onsubmit=e=>{e.preventDefault();submit.click();};form.append(submit,button('Назад',render));panel.append(form);root.append(panel);
 }
 async function aiForm(){if(disposed)return;frame('Подарки');root.classList.add('gift-generator');const run=version;
  const loading=el('p','Загружаем подарки…','gift-muted');loading.setAttribute('role','status');root.append(loading);
  let enabled=false;try{enabled=(await availability()).enabled===true;}catch(e){
   if(disposed||version!==run)return;
   loading.setAttribute('role','alert');loading.textContent=e.message||'Не удалось проверить доступность ИИ';
   root.append(button('Проверить ещё раз',aiForm,'gift-primary'),button('В каталог',()=>{tab='catalog';return render();}));return;
  }
  if(disposed||version!==run)return;
  if(!enabled){tab='catalog';return render();}
  loading.remove();root.querySelector('h2').textContent='Подарок с ИИ';root.append(el('p','Опишите идею — ИИ создаст дизайн для вашего каталога. Выпуск и отправка коллекционного экземпляра стоят 100 баллов Mango; до отправки баллы не списываются.','gift-muted'));
  const form=el('form'),name=input(form,'Название'),prompt=input(form,'Как выглядит подарок?','','textarea');name.required=true;name.maxLength=80;prompt.required=true;prompt.minLength=3;prompt.maxLength=1500;prompt.placeholder='Например: хрустальный кот с золотым сердцем';const status=el('p','','gift-muted');status.setAttribute('role','status');let draft=null,signature='';
  const create=button('Создать дизайн с ИИ',async()=>{if(!enabled||!form.reportValidity())return;const key=JSON.stringify([name.value,prompt.value]);if(signature!==key){signature=key;draft={id:crypto.randomUUID(),name:name.value,prompt:prompt.value};}status.setAttribute('role','status');status.textContent='Создаём подарок… Это может занять несколько минут.';form.setAttribute('aria-busy','true');name.disabled=prompt.disabled=true;
   try{await api('/gifts/generate',draft);if(disposed||version!==run)return;notify('Дизайн сохранён в вашем каталоге');tab='catalog';await render();}catch(e){if(disposed||version!==run)return;status.setAttribute('role','alert');status.textContent=e.message+' Если ответ потерялся, проверьте каталог перед новым запуском.';}finally{form.setAttribute('aria-busy','false');name.disabled=prompt.disabled=false;}
  },'gift-primary');form.onsubmit=e=>{e.preventDefault();create.click();};form.append(create,button('В каталог',()=>{tab='catalog';return render();}),status);root.append(form,el('p','До 5 запросов на изображения за 24 часа вместе со стикерами. Сбои также учитываются. ИИ может ошибаться.','gift-muted'));
  status.textContent='Провайдер ИИ получит только описание подарка. Переписка не передаётся.';

 }
 async function render(){if(disposed)return;const heading=frame(owner?'Подарки в профиле':'Маленький знак внимания');const run=version;heading.append(el('p','Дарите, собирайте и находите особенные экземпляры.','gift-muted'));const nav=el('nav',undefined,'gift-tabs');nav.setAttribute('aria-label','Раздел подарков');
  if(!owner)for(const [key,label] of [['catalog','Каталог'],['mine','Мои подарки'],['market','Маркет'],['ai','Создать с ИИ']]){const b=button(label,()=>{tab=key;offset=0;return key==='ai'?aiForm():render();});b.setAttribute('aria-current',String(tab===key));if(key==='ai'){b.hidden=true;Promise.resolve().then(availability).then(result=>{if(!disposed&&version===run)b.hidden=result.enabled!==true;}).catch(()=>{});}nav.append(b);}root.append(nav);
  const loading=el('p','Загружаем подарки…','gift-muted');loading.setAttribute('role','status');root.append(loading);
  try{const [items,account]=await Promise.all([api(tab==='catalog'?'/gifts/catalog':'/gifts?offset='+offset+(tab==='market'?'&market=true':'')+(owner?'&owner='+encodeURIComponent(owner):'')),api('/users/me/account')]);if(run!==version)return;loading.remove();heading.append(el('span',new Intl.NumberFormat('ru-RU').format(account.points)+' баллов','gift-balance'));
   if(!items.length)root.append(el('p',tab==='market'?'Пока нет подарков в продаже.':owner?'Нет подарков, открытых для просмотра.':'Здесь появятся ваши подарки.','gift-empty'));
   const grid=el('div',undefined,'gift-grid');root.append(grid);
   for(const item of items){const card=button('',()=>tab==='catalog'?send(item):detail(item),'gift-card');card.append(art(item),el('strong',item.name));if(item.collectible)card.append(el('span',tab==='catalog'?'Коллекционный · '+(item.supply-item.minted)+' из '+item.supply:'Экземпляр № '+item.serial,'gift-badge'));else card.append(el('span','Знак внимания','gift-muted'));card.append(el('span',tab==='catalog'||item.listingId?item.price+' баллов':item.displayed?'В профиле':'В коллекции','gift-price'));if(tab==='catalog'&&item.supply!==null&&item.minted>=item.supply){card.disabled=true;card.append(el('span','Выпуск завершён'));}grid.append(card);}
   if(tab!=='catalog'){const pages=el('div',undefined,'gift-actions');if(offset)pages.append(button('Предыдущие',()=>{offset-=50;return render();}));if(items.length===50)pages.append(button('Следующие',()=>{offset+=50;return render();}));root.append(pages);}root.append(button('Обновить',render));
  }catch(e){if(run!==version)return;loading.textContent=e.message;root.append(button('Попробовать снова',render));}
 }
 return {render,create:aiForm,dispose(){disposed=true;release();root.classList.remove('mango-gifts','gift-generator');}};
};
