'use strict';
let voiceFile=null,recording=null,mediaGeneration=0,voiceUrl=null;
const mediaCache=new Map();
navigator.mediaDevices?.addEventListener?.('devicechange',()=>{
 // Include cached messages even while switching conversations. Never auto-resume playback.
 const players=new Set(document.querySelectorAll('.voice-message audio,#voice-preview'));
 for(const entry of mediaCache.values())players.add(entry.element.querySelector('audio'));
 for(const player of players)if(player&&!player.paused)player.pause();
});
async function attachmentBlob(a){
 if(a.encrypted){if(!window.mangoE2ee)throw Error('Модуль шифрования недоступен');return window.mangoE2ee.attachment(a);}
 const signed=await api('/attachments/'+a.id+'/url'),url=new URL(signed.url,location.origin);
 if(url.origin!==location.origin)throw Error('Внешнее хранилище не настроено');
 const r=await fetch(url,{credentials:'omit',cache:'no-store'});if(!r.ok)throw Error('Не удалось загрузить вложение');return r.blob();
}
function attachmentView(a,message){
 if(mediaCache.has(a.id))return mediaCache.get(a.id).element;
 const wrap=node('div',undefined,'attachment-preview'),entry={element:wrap,url:null};mediaCache.set(a.id,entry);
 const mime=(a.mimeType||'').split(';')[0].toLowerCase(),isImage=['image/jpeg','image/png','image/webp','image/gif'].includes(mime),isAudio=['audio/webm','audio/ogg','audio/mp4','audio/mpeg','audio/wav'].includes(mime);
 const animated=mime==='image/gif' && /^(?:mango-live-[a-z0-9_-]{1,80}|mango-sticker)\.gif$/i.test(a.fileName||'')
   && a.sizeBytes>0 && a.sizeBytes<=10485760 && window.MangoLive;
 if(animated){
  wrap.classList.add('mango-live-message');
  const player=node('div',undefined,'mango-live-surface');wrap.append(player);
  entry.stopLive=window.MangoLive.play(player,async()=>{
    if(mediaCache.get(a.id)!==entry)throw Error();
    const file=await attachmentBlob(a);
    if(mediaCache.get(a.id)!==entry||file.size>10485760)throw Error();
    return file.slice(0,file.size,'image/gif');
  },a.fileName.includes('-gift-')?'Открытка':'Живой стикер');
 }else if(isImage||isAudio){
  const media=node(isImage?'img':'audio'),generation=mediaGeneration;
  const current=()=>generation===mediaGeneration&&mediaCache.get(a.id)===entry;
  const status=node('div',undefined,'attachment-status'),label=node('span','Загрузка…');status.setAttribute('role','status');status.append(label);wrap.append(status);
  let busy=false,open=null;
  if(isImage){
   media.alt=a.fileName;media.hidden=true;
   open=btn('',()=>window.mangoOpenAttachment(a,message),'image-open');
   open.disabled=true;open.setAttribute('aria-label','Открыть изображение: '+a.fileName);open.append(media);wrap.append(open);
  }else{media.preload='metadata';wrap.append(media);}
  const wave=isAudio?voicePlayer(media,a,wrap,{transcript:!a.encrypted}):null;
  const retry=btn('Повторить загрузку',()=>load(),'attachment-retry');retry.hidden=true;status.append(retry);
  function failed(){if(!current())return;status.hidden=false;label.textContent='Не удалось загрузить предпросмотр';retry.hidden=false;wrap.classList.add('attachment-failed');if(isImage){media.hidden=true;open.disabled=true;}}
  media.addEventListener('error',()=>{if(!busy)failed();});
  async function load(){
   if(busy||!current())return;busy=true;retry.hidden=true;status.hidden=false;label.textContent='Загрузка…';wrap.classList.remove('attachment-failed');
   try{
    const blob=await attachmentBlob(a);if(!current())return;
    if(!blob.size)throw Error('Пустое вложение');
    if(entry.url)URL.revokeObjectURL(entry.url);
    entry.url=URL.createObjectURL(new Blob([blob],{type:mime}));media.src=entry.url;
    if(isImage){await media.decode();if(!current())return;media.hidden=false;open.disabled=false;}
    if(wave)await wave(blob,generation);
    if(current()){if(media.error)throw Error('Формат недоступен');status.hidden=true;}
   }catch{failed();}finally{busy=false;}
  }
  void load();
 }
 if(!isImage&&!isAudio){wrap.classList.add('attachment-file');const open=btn('',()=>window.mangoOpenAttachment(a,message),'file-open');fileNameLabel(open,a.fileName);wrap.append(open);}
 const save=btn((isAudio?'Скачать аудио':'↓ '+visibleFileName(a.fileName))+' · '+(a.sizeBytes/1024).toFixed(0)+' КБ',()=>download(a),'file-link');save.title=visibleFileName(a.fileName);if(isImage)save.classList.add('image-download');
 if(isAudio){save.classList.add('voice-download');save.setAttribute('aria-label','Скачать голосовое сообщение');save.title='Скачать аудио · '+(a.sizeBytes/1024).toFixed(0)+' КБ';save.replaceChildren(composeIcon('M12 3v12m-5-5 5 5 5-5M4 15v6h16v-6'));wrap.querySelector('.voice-actions').append(save);}else wrap.append(save);return wrap;
}
function voicePlayer(audio,a,wrap,options={}){
 wrap.classList.add('voice-message');audio.hidden=true;
 const row=node('div',undefined,'voice-player'),play=btn('',async()=>{if(audio.paused){for(const entry of mediaCache.values())entry.element.querySelector('audio')?.pause();const preview=$('voice-preview');if(preview!==audio)preview?.pause();await audio.play();}else audio.pause();},'voice-play');play.setAttribute('aria-label','Воспроизвести голосовое');
 const playIcon=()=>play.replaceChildren(composeIcon(audio.paused?'m9 5 11 7-11 7Z':'M9 5v14M16 5v14'));playIcon();
 const track=node('div',undefined,'voice-track'),canvas=node('canvas'),seek=node('input'),time=node('span','0:00','voice-time');canvas.width=480;canvas.height=64;canvas.setAttribute('aria-hidden','true');seek.type='range';seek.min=0;seek.max=1000;seek.value=0;seek.disabled=true;seek.setAttribute('aria-label','Позиция голосового сообщения');track.append(canvas,seek,time);row.append(play,track);wrap.append(row);
 let peaks=null,decodedDuration=options.duration||0;const duration=()=>Number.isFinite(audio.duration)&&audio.duration>0?audio.duration:decodedDuration;
 const format=n=>Math.floor(n/60)+':'+String(Math.floor(n%60)).padStart(2,'0');
 function draw(){const ctx=canvas.getContext('2d'),fraction=duration()?audio.currentTime/duration():0;ctx.clearRect(0,0,480,64);for(let i=0;i<60;i++){ctx.fillStyle=i/60<fraction?'#315c43':'#a3b8a8';const h=peaks?Math.max(4,peaks[i]*56):4;ctx.fillRect(i*8,32-h/2,4,h);}}
 function update(){const d=duration();seek.disabled=!d;seek.value=d?Math.round(audio.currentTime/d*1000):0;time.textContent=format(audio.currentTime)+' / '+(d>0?format(Math.max(1,Math.round(d))):'—:—');draw();}
 audio.addEventListener('loadedmetadata',update);audio.addEventListener('timeupdate',update);audio.addEventListener('ended',update);
 audio.addEventListener('play',()=>{playIcon();play.setAttribute('aria-label','Приостановить голосовое');});audio.addEventListener('pause',()=>{playIcon();play.setAttribute('aria-label','Воспроизвести голосовое');});
 seek.oninput=()=>{if(duration())audio.currentTime=Number(seek.value)/1000*duration();update();};draw();
 const actions=node('div',undefined,'voice-actions');row.append(actions);
 if(options.transcript!==false){
 const details=node('section',undefined,'voice-transcript'),summary=btn('Aa',()=>{details.hidden=!details.hidden;summary.setAttribute('aria-expanded',String(!details.hidden));if(!details.hidden)void recognizeText();},'voice-transcript-toggle'),text=node('p');let done=false,busy=false;
 details.hidden=true;details.id='transcript-'+crypto.randomUUID();summary.title='Расшифровка голосового';summary.setAttribute('aria-label','Расшифровка голосового');summary.setAttribute('aria-expanded','false');summary.setAttribute('aria-controls',details.id);actions.append(summary);
 text.setAttribute('role','status');
 const retry=btn('Повторить',()=>recognizeText(),'transcript-retry');retry.hidden=true;
 async function recognizeText(){
  if(done||busy)return;busy=true;retry.hidden=true;details.setAttribute('aria-busy','true');text.textContent='Распознаём речь…';const generation=mediaGeneration;
  try{const result=await api('/attachments/'+a.id+'/transcript',{});if(generation!==mediaGeneration)return;text.textContent=result.text||'Речь не обнаружена';done=true;}
  catch(e){if(generation===mediaGeneration){if(e.status===503&&e.message==='Расшифровка не настроена на сервере'){done=true;text.textContent='Распознавание речи пока недоступно. Сообщение можно прослушать или скачать.';}else{text.textContent=e.message||'Не удалось распознать речь';retry.hidden=false;}}}
  finally{busy=false;details.setAttribute('aria-busy','false');}
 }
 details.append(node('strong','Расшифровка'),text,retry);wrap.append(details);
 }
 update();
 return async(blob,generation)=>{if(blob.size>20*1024*1024)return;let ctx;try{ctx=new AudioContext();const buffer=await ctx.decodeAudioData(await blob.arrayBuffer());if(generation!==mediaGeneration)return;decodedDuration=buffer.duration;const samples=buffer.getChannelData(0),step=Math.max(1,Math.floor(samples.length/60));peaks=Array.from({length:60},(_,i)=>{let peak=0;for(let j=i*step;j<Math.min(samples.length,(i+1)*step);j++)peak=Math.max(peak,Math.abs(samples[j]));return peak;});const max=Math.max(...peaks,0.01);peaks=peaks.map(v=>v/max);update();}catch{/* Unsupported decoding retains the playable audio and seek control. */}finally{if(ctx)await ctx.close();}};
}
function updateComposer(){const send=$('composer').querySelector('button[type=submit]'),hasContent=!!$('message-text').value.trim()||!!$('attachment').files.length||!!voiceFile;send.hidden=!hasContent&&!sending;$('microphone').hidden=hasContent&&!recording;}
$('message-text').addEventListener('input',updateComposer);
$('attachment').addEventListener('change',updateComposer);

function clearVoice(){voiceFile=null;const preview=$('voice-preview');preview.pause();preview.removeAttribute('src');preview.load();if(voiceUrl)URL.revokeObjectURL(voiceUrl);voiceUrl=null;$('voice-controls').querySelector('.voice-draft')?.remove();$('voice-controls').hidden=true;updateComposer();}
function previewVoice(blob,duration){const previous=$('voice-preview');previous.pause();const audio=node('audio');audio.id='voice-preview';audio.preload='metadata';audio.hidden=true;previous.replaceWith(audio);const draft=node('div',undefined,'voice-draft');draft.append(node('strong','Голосовое сообщение'),node('span','Прослушайте перед отправкой','small muted'));$('voice-controls').insertBefore(draft,$('voice-cancel'));audio.src=voiceUrl;const decode=voicePlayer(audio,null,draft,{transcript:false,duration});$('voice-controls').hidden=false;void decode(blob,mediaGeneration);}
function resetMedia(){
 window.mangoCloseAttachmentViewer?.();window.mangoClearDraftFiles?.();
 mediaGeneration++;if(recording){recording.cancelled=true;recording.stream?.getTracks().forEach(t=>t.stop());if(recording.recorder?.state==='recording')recording.recorder.stop();clearInterval(recording.timer);recording=null;}
 clearVoice();updateMic();for(const e of mediaCache.values()){e.stopLive?.();e.element.querySelector('audio')?.pause();if(e.url)URL.revokeObjectURL(e.url);}mediaCache.clear();
}
function updateMic(){const b=$('microphone');b.classList.toggle('recording',!!recording);b.setAttribute('aria-label',recording?'Остановить запись':'Записать голосовое сообщение');b.title=b.getAttribute('aria-label');b.setAttribute('aria-pressed',String(!!recording));$('voice-status').textContent=recording?'Запись… нажмите микрофон для остановки':'';}
$('microphone').onclick=async()=>{
 if(sending||pending)return;
 if(recording){if(recording.recorder?.state==='recording')recording.recorder.stop();else{recording.cancelled=true;recording=null;updateMic();}return;}
 if(voiceFile||$('attachment').files.length){toast('Сначала отправьте или отмените вложение');return;}
 if(!navigator.mediaDevices?.getUserMedia||!window.MediaRecorder){toast('Для записи нужен поддерживаемый браузер и HTTPS (или localhost)');return;}
 const session={generation:mediaGeneration,stream:null,recorder:null,cancelled:false};recording=session;updateMic();
 try{
  const stream=await navigator.mediaDevices.getUserMedia({audio:true});session.stream=stream;
  if(session.cancelled||session.generation!==mediaGeneration){stream.getTracks().forEach(t=>t.stop());return;}
  const mime=['audio/webm;codecs=opus','audio/ogg;codecs=opus','audio/mp4'].find(t=>MediaRecorder.isTypeSupported(t));if(!mime)throw Error('Формат записи браузера не поддерживается');
  const recorder=new MediaRecorder(stream,{mimeType:mime}),chunks=[];session.recorder=recorder;let size=0;
  recorder.ondataavailable=e=>{if(e.data.size){chunks.push(e.data);size+=e.data.size;if(size>20*1024*1024&&recorder.state==='recording')recorder.stop();}};
  recorder.onstop=()=>{stream.getTracks().forEach(t=>t.stop());clearInterval(session.timer);if(recording===session)recording=null;updateMic();if(session.cancelled||session.generation!==mediaGeneration)return;const type=mime.split(';')[0],blob=new Blob(chunks,{type});if(!blob.size)return;voiceFile=new File([blob],'voice-'+Date.now()+'.'+(type==='audio/mp4'?'m4a':type.split('/')[1]),{type});voiceUrl=URL.createObjectURL(blob);previewVoice(blob,Math.max(0,(Date.now()-session.started)/1000));updateComposer();};
  recorder.onerror=()=>{session.cancelled=true;stream.getTracks().forEach(t=>t.stop());clearInterval(session.timer);recording=null;updateMic();toast('Не удалось записать звук');};
  recorder.start(1000);const started=Date.now();session.started=started;session.timer=setInterval(()=>{const seconds=Math.floor((Date.now()-started)/1000);$('voice-status').textContent='Запись '+Math.floor(seconds/60)+':'+String(seconds%60).padStart(2,'0');if(seconds>=300&&recorder.state==='recording')recorder.stop();},1000);
 }catch(e){session.stream?.getTracks().forEach(t=>t.stop());if(recording===session){recording=null;updateMic();toast(e.name==='NotAllowedError'?'Разрешите доступ к микрофону в браузере':e.message);}}
};
$('voice-cancel').onclick=()=>{if(sending||pending){toast('Повторите отправку или заново откройте чат');return;}clearVoice();};
$('voice-cancel').textContent='Удалить запись';$('voice-preview').controls=false;$('voice-preview').hidden=true;
window.addEventListener('pagehide',resetMedia);
const previousAttachmentChange=$('attachment').onchange;
$('attachment').onchange=()=>{if(recording){recording.cancelled=true;recording.stream?.getTracks().forEach(t=>t.stop());if(recording.recorder?.state==='recording')recording.recorder.stop();clearInterval(recording.timer);recording=null;updateMic();}if(!pending)clearVoice();previousAttachmentChange();};

const composerRow=document.querySelector('.compose-row');composerRow.insertBefore($('emoji'),$('message-text'));$('emoji').textContent='☺';$('emoji').setAttribute('aria-label','Выбрать эмоджи');const attach=document.querySelector('.attach');attach.firstChild.textContent='📎';const sendButton=$('composer').querySelector('button[type=submit]');sendButton.textContent='➤';sendButton.setAttribute('aria-label','Отправить сообщение');updateComposer();
// Local vector icons keep controls consistent across desktop and mobile fonts.
function composeIcon(path){const ns='http://www.w3.org/2000/svg',svg=document.createElementNS(ns,'svg'),line=document.createElementNS(ns,'path');for(const [key,value]of Object.entries({viewBox:'0 0 24 24',width:'22',height:'22',fill:'none',stroke:'currentColor','stroke-width':'1.8','stroke-linecap':'round','stroke-linejoin':'round','aria-hidden':'true'}))svg.setAttribute(key,value);line.setAttribute('d',path);svg.append(line);return svg;}
attach.firstChild.remove();attach.prepend(composeIcon('M8 12l6-6a3 3 0 0 1 4 4l-8 8a5 5 0 0 1-7-7l9-9M8 12l6-6'));
sendButton.replaceChildren(composeIcon('M3 3l18 9-18 9 4-9-4-9zm4 9h14'));
document.addEventListener('click',e=>{for(const menu of document.querySelectorAll('.message-menu[open]'))if(!menu.contains(e.target))menu.open=false;});
document.addEventListener('keydown',e=>{if(e.key==='Escape')for(const menu of document.querySelectorAll('.message-menu[open]')){menu.open=false;menu.querySelector('summary').focus();}});

// Mango chat extras
(() => {
 const dialog=$('modal'),tools=node('div');
 tools.id='chat-quick-tools';
 tools.setAttribute('role','group');
 tools.setAttribute('aria-label','Быстрые действия в чате');
 composerRow.before(tools);
 const paths={
  clip:'M3 7a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Zm13 3 5-3v10l-5-3Z',
  note:'M3 10v4m4-7v10m5-14v18m5-14v10m4-7v4',
  calls:'M6 4h3l2 5-3 2a15 15 0 0 0 5 5l2-3 5 2v3a3 3 0 0 1-3 3C10 20 4 14 3 7a3 3 0 0 1 3-3Zm11-1v7m-3-3.5h6',
  ai:'M11 3c1 7 3 8 9 9-6 1-8 3-9 9-1-6-3-8-9-9 6-1 8-2 9-9ZM19 2v5m-2.5-2.5h5',
  tone:'M12 3a9 9 0 1 0 0 18c3 0 1-3 2-4 2-2 7 2 7-5a9 9 0 0 0-9-9ZM7.5 11h.01M11 7.5h.01M16 9h.01',
  more:'M5 12h.1M12 12h.1M19 12h.1'
 };
 function action(container,label,icon,fn,aria=label){
  const button=btn('',fn,'cq-action');
  button.title=aria;
  button.setAttribute('aria-label',aria);
  button.setAttribute('aria-haspopup','dialog');
  button.append(composeIcon(paths[icon]),node('span',label));
  container.append(button);
  return button;
 }
 function active(){
  return !!(me&&selected&&!$('composer').hidden&&!chatSecurity.hidden());
 }
 action(tools,'Видео','clip',()=>capture(true),'Записать видеосообщение');
 action(tools,'Голос','note',()=>capture(false),'Записать аудио с предпросмотром');
 action(tools,'Звонок','calls',callOptions,'Аудио и видеозвонки');
 action(tools,'ИИ','ai',aiOptions,'Ассистент и перевод');
 action(tools,'Вид','tone',appearance,'Оформление чатов');
 const more=action(tools,'Ещё','more',()=>{
  if(active())window.mangoChatToolkit?.();
 },'Инструменты чата');
 more.id='chat-toolkit-button';
 // The full app provides optional tools. Older server bundles still work independently.
 const refreshTools=()=>{more.hidden=typeof window.mangoChatToolkit!=='function';};
 refreshTools();
 document.addEventListener('DOMContentLoaded',refreshTools,{once:true});
 // Keep the existing authenticated viewer and download flow, with no speculative video fetch.
 const baseView=attachmentView;
 attachmentView=function(a,message){
  const card=baseView(a,message);
  const ext=/^mango-clip-[0-9]{10,15}\.(webm|mp4)$/.exec(a.fileName||'')?.[1];
  if(!ext||a.mimeType!=='video/'+ext||card.classList.contains('cq-clip'))return card;
  const play=card.querySelector('.file-open');
  if(!play)return card;
  card.classList.add('cq-clip');
  play.title=a.fileName;
  play.replaceChildren(composeIcon('M9 6v12l9-6z'),node('span','Видеосообщение'));
  return card;
 };
 function callOptions(){
  if(!active())return;
  const group=selected.type==='GROUP',id=selected.id,session=epoch;
  const body=modal(group?'Групповой звонок':'Звонок в чате'),panel=node('div',undefined,'cq-panel');
  body.append(node('p',selected.title,'cq-subtitle'),panel);
  for(const [kind,token] of [['Аудиозвонок','calls'],['Видеозвонок','clip']]){
   const target=document.querySelector('.conversation-header .call-actions button[aria-label="'+kind+'"]');
   if(target)action(panel,kind,token,()=>{
    if(session!==epoch||selected?.id!==id||!active()||target.disabled)throw Error('Звонок недоступен');
    target.click();
   });
  }
  if(group&&window.openVoiceChannels)action(panel,'Голосовые каналы','note',()=>{
   if(session===epoch&&selected?.id===id&&active())window.openVoiceChannels();
  });
  body.append(node('p',panel.childElementCount?'Перед подключением проверьте камеру и микрофон на экране звонка.':'Звонки сейчас недоступны.','cq-note'));
 }
 async function aiOptions(){
  if(!active())return;
  const id=selected.id,session=epoch;
  const body=modal('Ассистент и перевод'),panel=node('div',undefined,'cq-panel');
  const current=()=>dialog.open&&panel.isConnected&&active()&&session===epoch&&selected?.id===id;
  const note=node('p','Проверяем доступность…','cq-note');
  body.append(note,panel);
  try{
   const secure=await protectedChatRequired(selected);
   if(!current())return;
   if(secure||selected.e2eeRequired){note.textContent='Для защищённой переписки серверный ИИ отключён.';return;}
   await window.mangoCheckTextAI?.();
   if(!current())return;
   if(!window.mangoTextAIReady){note.textContent='ИИ сейчас недоступен. Проверьте подключение модели на сервере.';return;}
   note.textContent='Выберите сообщение. Перед передачей текста провайдеру потребуется подтверждение.';
   const assistant=$('text-ai-entry');
   if(assistant)action(panel,'Задать вопрос ассистенту','ai',()=>{if(current())assistant.click();});
   const candidates=[...messages.values()].filter(m=>m.conversationId===id&&!m.encrypted&&!m.historyOrigin&&!m.deletedAt&&m.type!=='SYSTEM'&&m.body?.trim()).sort((a,b)=>b.seq-a.seq).slice(0,20);
   if(!candidates.length||!window.mangoMessageAI)return;
   const picker=choose(panel,'message','Недавние сообщения',candidates.map(m=>[m.id,
    (m.senderName||'Участник')+' · '+(chatSecurity.enabled('hidePreview')?date(m.createdAt):m.body.slice(0,84))
   ]),candidates[0].id);
   for(const [op,label] of [['translate','Перевести сообщение'],['reply','Подготовить ответ']]){
    action(panel,label,'ai',async()=>{
     if(!current())return;
     const secure=await protectedChatRequired(selected);
     if(!current())return;
     const m=messages.get(picker.value);
     if(secure||selected.e2eeRequired||!m||m.conversationId!==id||m.encrypted||m.historyOrigin||m.deletedAt||!m.body)throw Error('Сообщение недоступно');
     await window.mangoMessageAI(m,op);
    });
   }
  }catch{if(current())note.textContent='Не удалось проверить доступность ИИ. Попробуйте позже.';}
 }

 // A temporary local preview is never uploaded or sent by this recorder.
 let dismissCapture=null;
 function capture(video){
  if(!active()||dismissCapture)return;
  if(sending||pending||voiceFile||recording){toast('Сначала завершите отправку или запись');return;}
  const id=selected.id,session=epoch,generation=mediaGeneration;
  const body=modal(video?'Видеосообщение':'Голосовое сообщение');
  const panel=node('section',undefined,'cq-capture'),stage=node('div',undefined,'cq-stage');
  const preview=node(video?'video':'audio'),duration=node('strong','0:00','cq-time');
  preview.controls=true;preview.hidden=true;preview.playsInline=true;
  const symbol=composeIcon(paths[video?'clip':'note']);
  stage.append(symbol,preview);
  const status=node('p','','cq-note');status.setAttribute('role','status');
  const actions=node('div',undefined,'cq-buttons');
  const start=btn('Начать запись',begin,'primary'),stop=btn('Остановить',finish,'cq-stop');
  const pause=btn('Пауза',togglePause),attach=btn('В черновик',()=>{
   if(!current()||!file)return;
   if(!window.mangoAddDraftFiles)throw Error('Вложения пока недоступны');
   window.mangoAddDraftFiles([file]);
   close();toast('Запись в черновике. Отправьте её, когда будете готовы.');
  },'primary');
  const discard=btn('Отменить',close);
  pause.hidden=stop.hidden=attach.hidden=true;
  actions.append(start,pause,stop,attach,discard);
  panel.append(stage,duration,status,actions);body.append(panel);
  let stream=null,rec=null,parts=[],file=null,objectURL=null,disposed=false,timer=null,activeMs=0,since=0,bytes=0;
  const maxSeconds=video?90:300,byteLimit=(video?32:20)*1024*1024;
  const supported=window.MediaRecorder?.isTypeSupported&&navigator.mediaDevices?.getUserMedia;
  start.disabled=!supported;
  status.textContent=supported?(video?'Камера и микрофон · до 1 мин 30 с':'Микрофон · до 5 минут')+'. Перед отправкой можно просмотреть запись.':'Запись недоступна. Используйте HTTPS и браузер с поддержкой записи.';
  const current=()=>!disposed&&dialog.open&&panel.isConnected&&session===epoch&&generation===mediaGeneration&&selected?.id===id&&active();
  const changed=new MutationObserver(()=>{if(!current())dispose();});
  changed.observe(body,{childList:true});
  const listeners=new AbortController();
  const on=(source,event,fn)=>source.addEventListener(event,fn,{signal:listeners.signal});
  on(dialog,'close',dispose);
  on(window,'spaces-signout',close);
  on(window,'pagehide',close);
  on(document,'visibilitychange',()=>{
   if(document.hidden&&(stream||panel.dataset.state==='waiting'))close();
   else if(document.hidden)preview.pause();
  });
  dismissCapture=close;
  function release(){
   clearInterval(timer);timer=null;
   stream?.getTracks().forEach(track=>track.stop());stream=null;
   preview.pause();preview.srcObject=null;preview.removeAttribute('src');preview.load();
   if(objectURL)URL.revokeObjectURL(objectURL);
   objectURL=null;
  }
  function dispose(){
   if(disposed)return;
   disposed=true;listeners.abort();changed.disconnect();dismissCapture=null;
   if(rec?.state==='recording'||rec?.state==='paused')rec.stop();
   release();parts=[];file=null;
  }
  function close(){
   if(panel.isConnected&&dialog.open)dialog.close();
   dispose();
  }
  function finish(){
   if(rec?.state==='recording'||rec?.state==='paused')rec.stop();
   clearInterval(timer);pause.hidden=stop.hidden=true;
   status.textContent='Готовим запись…';
  }
  function togglePause(){
   if(rec?.state==='recording'){
    rec.pause();activeMs+=performance.now()-since;
    stream.getTracks().forEach(track=>{track.enabled=false;});
    pause.textContent='Продолжить';panel.dataset.state='paused';status.textContent='Запись приостановлена';
   }else if(rec?.state==='paused'){
    stream.getTracks().forEach(track=>{track.enabled=true;});
    since=performance.now();rec.resume();pause.textContent='Пауза';panel.dataset.state='live';status.textContent='Идёт запись';
   }
  }
  function fail(label){
   release();parts=[];file=null;rec=null;
   symbol.removeAttribute('hidden');preview.hidden=true;panel.dataset.state='failed';status.textContent=label;
   pause.hidden=stop.hidden=attach.hidden=true;start.hidden=false;start.textContent='Повторить';
   discard.textContent='Закрыть';
  }
  async function begin(){
   if(!current())return;
   release();parts=[];file=null;activeMs=bytes=0;
   duration.textContent='0:00';panel.dataset.state='waiting';
   preview.hidden=true;symbol.removeAttribute('hidden');
   attach.hidden=true;discard.textContent='Отменить';
   status.textContent='Разрешите доступ в браузере…';
   const mime=(video?['video/webm;codecs=vp8,opus','video/webm','video/mp4']:['audio/webm;codecs=opus','audio/ogg;codecs=opus','audio/mp4']).find(t=>MediaRecorder.isTypeSupported(t));
   if(!mime){fail('Нет поддерживаемого формата записи');return;}
   try{
    const tracks=await navigator.mediaDevices.getUserMedia({audio:true,video:video?{
     facingMode:{ideal:'user'},width:{ideal:720},height:{ideal:720},frameRate:{ideal:24}
    }:false});
    if(!current()||document.hidden){tracks.getTracks().forEach(t=>t.stop());close();return;}
    stream=tracks;
    if(video){preview.hidden=false;symbol.setAttribute('hidden','');preview.controls=false;preview.muted=true;preview.srcObject=stream;void preview.play().catch(()=>{});}
    rec=new MediaRecorder(stream,{mimeType:mime,...(video?{videoBitsPerSecond:1500000}:{audioBitsPerSecond:96000})});
    const instance=rec;
    rec.ondataavailable=e=>{
     if(disposed||rec!==instance||!e.data.size)return;
     bytes+=e.data.size;
     if(bytes>byteLimit){finish();return;}
     parts.push(e.data);
    };
    rec.onerror=()=>{if(current()&&rec===instance)fail('Ошибка записи. Проверьте устройство.');};
    rec.onstop=()=>{
     if(disposed||rec!==instance)return;
     if(!current()){close();return;}
     release();
     if(!parts.length||bytes>byteLimit){fail(bytes>byteLimit?'Запись слишком большая. Запишите более короткое сообщение.':'Пустая запись. Попробуйте ещё раз.');return;}
     const type=mime.split(';')[0],suffix=type==='audio/mp4'?'m4a':type.split('/')[1];
     file=new File(parts,(video?'mango-clip-':'voice-')+Date.now()+'.'+suffix,{type});parts=[];
     objectURL=URL.createObjectURL(file);preview.muted=false;preview.controls=true;
     preview.src=objectURL;preview.hidden=false;symbol.setAttribute('hidden','');
     panel.dataset.state='preview';status.textContent='Проверьте запись. Она ещё не отправлена.';
     start.hidden=false;start.textContent='Перезаписать';pause.hidden=stop.hidden=true;
     discard.textContent='Удалить';attach.hidden=false;
    };
    pause.hidden=stop.hidden=false;start.hidden=true;pause.textContent='Пауза';
    rec.start(500);since=performance.now();panel.dataset.state='live';status.textContent='Идёт запись';
    timer=setInterval(()=>{
     if(!current()){close();return;}
     const seconds=Math.floor((activeMs+(rec.state==='recording'?performance.now()-since:0))/1000);
     duration.textContent=Math.floor(seconds/60)+':'+String(seconds%60).padStart(2,'0');
     if(seconds>=maxSeconds)finish();
    },250);
   }catch(e){
    if(!disposed)fail(e.name==='NotAllowedError'?'Нет разрешения на запись. Проверьте настройки браузера.':'Не удалось начать запись. Проверьте камеру и микрофон.');
   }
  }
 }
 // Close a recorder on chat navigation before accepting further device input.
 const originalReset=resetMedia;
 resetMedia=function(){dismissCapture?.();return originalReset();};

 const tones={original:'Стандарт',sky:'Облака',dusk:'Сумерки',orchid:'Сирень',plain:'Бумага'};
 const root=$('chats-screen');
 const key=()=>me?.id?'mango.chat.look.v1.'+me.id:null;
 function read(){
  let prefs={};
  try{prefs=JSON.parse(localStorage.getItem(key())||'{}')||{};}catch{}
  root.dataset.cqTone=Object.hasOwn(tones,prefs.tone)?prefs.tone:'original';
  root.dataset.cqSize=['compact','normal','large'].includes(prefs.size)?prefs.size:'normal';
 }
 function save(){
  try{localStorage.setItem(key(),JSON.stringify({tone:root.dataset.cqTone,size:root.dataset.cqSize}));}
  catch{toast('Настройки применены до закрытия вкладки');}
 }
 function appearance(){
  if(!active())return;
  const body=modal('Оформление чатов'),grid=node('div',undefined,'cq-tones');
  const example=node('div',undefined,'cq-example');
  example.append(node('span','Как дела?'),node('span','Отлично!'));
  const draw=()=>{
   example.dataset.cqTone=root.dataset.cqTone;
   example.dataset.cqSize=root.dataset.cqSize;
   for(const item of grid.children)item.setAttribute('aria-pressed',String(item.dataset.cqTone===root.dataset.cqTone));
  };
  for(const [tone,name] of Object.entries(tones)){
   const choice=btn(name,()=>{root.dataset.cqTone=tone;draw();save();});
   choice.dataset.cqTone=tone;choice.prepend(node('i'));grid.append(choice);
  }
  const options=document.createElement('mango-motion-options');
  options.setAttribute('open','');
  body.append(example,grid);
  const size=choose(body,'size','Размер текста',[['compact','Компактный'],['normal','Обычный'],['large','Крупный']],root.dataset.cqSize);
  size.onchange=()=>{root.dataset.cqSize=size.value;draw();save();};
  body.append(options,node('p','Оформление сохраняется для вашего профиля в этом браузере.','cq-note'));
  draw();
 }
 window.addEventListener('mango:motion-change',read);
 window.addEventListener('storage',e=>{if(!e.key||e.key===key())read();});
 window.addEventListener('spaces-signout',()=>{delete root.dataset.cqTone;delete root.dataset.cqSize;});
 read();
})();
