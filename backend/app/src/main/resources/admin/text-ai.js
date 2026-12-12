'use strict';
async function textAiSettingsView(v){
 const d=await api('/admin/text-ai'),p=panel('ИИ · текстовый помощник'),f=el('form');
 const mode=el('select');for(const [value,title]of [['off','Выключено'],['direct','Прямое подключение'],['gateway','Через Mango AI']]){const o=el('option',title);o.value=value;mode.append(o);}mode.value=d.mode;const l=el('label','Режим');l.append(mode);f.append(l);
 const provider=el('select');for(const value of ['openai','yandex']){const o=el('option',value==='openai'?'OpenAI':'Yandex AI Studio');o.value=value;provider.append(o);}provider.value=d.provider;const pl=el('label','Провайдер');pl.append(provider);f.append(pl);
 const model=field(f,'model','Текстовая модель',d.model);model.maxLength=256;
 const key=field(f,'key',d.key_set?'Ключ сохранён · пустое поле сохраняет его':'API-ключ','','password',false);key.autocomplete='new-password';
 const clear=el('input');clear.type='checkbox';const cl=el('label','Удалить ключ');cl.prepend(clear);f.append(cl);
 const allow=el('input');allow.type='checkbox';allow.checked=d.allow_users;const al=el('label','Разрешить пользователям');al.prepend(allow);f.append(al);
 const monthly=field(f,'monthly','Месячный резерв, USD',d.monthly_microusd/1e6,'number');monthly.min='0.01';monthly.max='1000';monthly.step='0.01';
 const request=field(f,'request','Резерв на запрос, USD',d.request_microusd/1e6,'number');request.min='0.000001';request.step='0.000001';
 const wizard=document.createElement('fieldset'),heading=document.createElement('legend'),summary=document.createElement('p');
 heading.textContent='Быстрая настройка';summary.setAttribute('role','status');wizard.append(heading);
 for(const [id,label] of [['off','Локально'],['direct','Свой провайдер'],['gateway','Mango AI']]){
  const choose=document.createElement('button');choose.type='button';choose.textContent=label;
  choose.onclick=()=>{mode.value=id;mode.dispatchEvent(new Event('change',{bubbles:true}));if(id!=='off')model.focus();};wizard.append(choose);
 }
 const checkSetup=()=>{
  const local='Подборка решений и задач работает без подключения к ИИ.';
  const missing=[];
  if(!model.value.trim())missing.push('модель');
  if(clear.checked||(!d.key_set&&!key.value))missing.push('ключ');
  if(!(Number(request.value)>0&&Number(monthly.value)>=Number(request.value)))missing.push('бюджет');
  summary.textContent=local+' '+(mode.value==='off'?'Генерация отключена.':(mode.value==='gateway'?'Mango AI требует настроенного шлюза. ':'Прямое подключение. ')+(missing.length?'Укажите: '+missing.join(', '):'Поля заполнены. После сохранения проверьте подключение кнопкой теста.'));
 };
 const notes=el('input');notes.type='checkbox';notes.checked=d.meeting_notes!==false;
 const notesLabel=el('label',' Показывать итоги обсуждения в веб-чатах');notesLabel.prepend(notes);
 wizard.append(notesLabel,summary);f.prepend(wizard);f.addEventListener('input',checkSetup);f.addEventListener('change',checkSetup);checkSetup();
 formSubmit(f,'Сохранить текстовое подключение',async()=>{await api('/admin/text-ai',{meeting_notes:notes.checked,mode:mode.value,provider:provider.value,model:model.value,key:key.value,clear_key:clear.checked,allow_users:allow.checked,monthly_microusd:Math.round(+monthly.value*1e6),request_microusd:Math.round(+request.value*1e6)});d.key_set=!clear.checked&&!!(key.value||d.key_set);key.value='';clear.checked=false;checkSetup();note('Сохранено. Генерация не запускалась.');});
 f.append(button('Проверить текст · возможен расход',async()=>{await api('/admin/text-ai/test',{});note('Короткий ответ получен. Проверена только текстовая генерация.');}));
 p.append(el('p','30 попыток в сутки на пользователя. Резерв включает ошибки и не является счётом провайдера. Для Mango AI оператор задаёт MANGO_AI_GATEWAY_URL; используйте отдельный ключ приложения. Стикеры и речь подключаются независимо.','muted'),f);v.append(p);
}
