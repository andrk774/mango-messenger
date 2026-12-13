'use strict';
(()=>{
 let history=[],lastUser=null,checking=false,checkedAt=0,busy=false;
 const entry=btn('',()=>openAssistant());entry.hidden=true;entry.id='text-ai-entry';entry.title='ИИ-ассистент';entry.setAttribute('aria-label','ИИ-ассистент');
 const mark=node('span','✦','text-ai-mark');mark.setAttribute('aria-hidden','true');entry.append(mark,node('span','ИИ-ассистент','text-ai-label'));$('new-chat').parentElement.append(entry);
 window.mangoTextAIReady=false;
 window.mangoClearTextAI=()=>{window.meetingNotesEnabled=undefined;history=[];lastUser=null;checkedAt=0;window.mangoTextAIReady=false;entry.hidden=true;};
 window.mangoCheckTextAI=async()=>{if(checking||!me||Date.now()-checkedAt<30000)return;checking=true;const version=epoch;try{const s=await api('/ai/text/status');if(version!==epoch)return;const enabled=s.meeting_notes!==false;if(enabled!==window.meetingNotesEnabled){window.meetingNotesEnabled=enabled;if(selected)renderMessages(false);}if(lastUser!==me.id)history=[];lastUser=me.id;entry.hidden=!(window.mangoTextAIReady=s.text);}catch{entry.hidden=true;window.mangoTextAIReady=false;}finally{checking=false;checkedAt=Date.now();}};
 function context(){const out=[];let count=0;for(let i=history.length-2;i>=0&&out.length<20;i-=2){const pair=history.slice(i,i+2),n=pair.reduce((s,m)=>s+m.content.length,0);if(count+n>24000||pair.some(m=>m.content.length>12000))break;out.unshift(...pair);count+=n;}return out;}
 function openAssistant(){
  const body=modal('ИИ-ассистент'),log=node('div'),form=node('form'),draft=field(form,'prompt','Ваш вопрос','','textarea');draft.maxLength=8192;
  const draw=()=>{log.replaceChildren();for(const m of history){const p=node('p',m.content);p.style.whiteSpace='pre-wrap';p.style.overflowWrap='anywhere';log.append(node('strong',m.role==='user'?'Вы':'Mango AI'),p);}};draw();
  body.append(node('p','Вопрос и последние сообщения этого диалога отправляются провайдеру. История хранится в памяти страницы. ИИ может ошибаться.','muted'),log,form);
  submit(form,'Отправить ИИ',async()=>{if(busy)return;const prompt=draft.value.trim();if(!prompt)return;busy=true;const version=epoch;try{const r=await api('/ai/text',{action:'chat',prompt,history:context(),request_id:crypto.randomUUID()});if(version!==epoch)return;history.push({role:'user',content:prompt},{role:'assistant',content:r.text});draft.value='';draw();}finally{busy=false;}});
  body.append(btn('Новый диалог',()=>{if(!busy&&confirm('Очистить этот диалог на устройстве?')){history=[];draw();}}));
 }
 window.mangoMessageAI=async(m,action)=>{
  const body=modal(action==='translate'?'Перевод с ИИ':'Предложить ответ'),output=node('p'),chatID=selected?.id,version=epoch;
  output.style.whiteSpace='pre-wrap';body.append(node('p','Провайдер получит только выбранное сообщение. Результат не отправляется автоматически.','muted'));
  const tone=action==='reply'?choose(body,'tone','Тон ответа',[['polite','Вежливый'],['creative','Творческий']],'polite'):null;
  body.append(output);
  const current=()=>version===epoch&&output.isConnected&&$('modal').open&&selected?.id===chatID;
  let draft='';
  const apply=btn('Вставить в черновик',()=>{
   if(!current()||!draft)throw Error('Откройте исходный чат');
   if($('message-text').value&&!confirm('Заменить текущий черновик?'))return;
   $('message-text').value=draft;$('modal').close();$('message-text').focus();
  });
  apply.hidden=true;
  if(tone)tone.onchange=()=>{draft='';output.textContent='';apply.hidden=true;};
  const controls=node('div',undefined,'actions');body.append(controls);
  controls.append(btn('Получить вариант · отправить выбранный текст провайдеру',async()=>{
   if(!current())return;
   output.textContent='Готовим…';apply.hidden=true;
   if(tone)tone.disabled=true;
   try{
    const payload={action,message_id:m.id,request_id:crypto.randomUUID()};
    if(tone)payload.tone=tone.value;
    const r=await api('/ai/text',payload);
    if(!current())return;
    draft=r.text;output.textContent=draft;
    apply.hidden=action!=='reply';
   }catch(e){if(current())output.textContent=e.message;}
   finally{if(tone)tone.disabled=false;}
  }),apply);
 };
})();
