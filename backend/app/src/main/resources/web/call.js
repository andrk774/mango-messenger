'use strict';
(() => {
 const $=id=>document.getElementById(id);let config=null,room=null,joining=false,finished=false,cameraBusy=false;
 const quality=document.createElement('select');quality.id='camera-quality';quality.setAttribute('aria-label','Качество моей камеры');
 for(const [value,text] of [['h360','Экономия · 360p'],['h720','HD · 720p'],['h1080','Full HD · 1080p']]){const option=document.createElement('option');option.value=value;option.textContent=text;quality.append(option);}quality.value='h720';
 const qualityLabel=document.createElement('label');qualityLabel.className='camera-quality';qualityLabel.append(document.createTextNode('Моя камера '),quality);document.querySelector('header').append(qualityLabel);
 let selectedQuality=quality.value;
 function cameraOptions(){return {resolution:LivekitClient.VideoPresets[selectedQuality].resolution};}
 async function applyCameraQuality(track){const {width,height,frameRate}=cameraOptions().resolution;await track.mediaStreamTrack.applyConstraints({width:{ideal:width},height:{ideal:height},frameRate:{ideal:frameRate,max:30}});}
 async function enableCamera(participant){const publication=await participant.setCameraEnabled(true,cameraOptions());if(publication?.track&&room?.localParticipant===participant)await applyCameraQuality(publication.track);return publication;}
 const status=text=>$('status').textContent=text;
 function participantTile(p){let tile=document.getElementById('p-'+p.identity);if(!tile){tile=document.createElement('article');tile.id='p-'+p.identity;tile.className='participant';const initial=document.createElement('span');initial.className='initial';initial.textContent=(p.name||'?').slice(0,1);const name=document.createElement('span');name.className='name';name.textContent=p.name||'Участник';tile.append(initial,name);$('participants').append(tile);}return tile;}
 function attach(track,p){if(!['audio','video'].includes(track.kind))return;const tile=participantTile(p),element=track.attach();element.dataset.sid=track.sid||track.mediaStreamTrack?.id; if(track.kind==='video'){element.playsInline=true;tile.querySelectorAll('video,.video-resolution').forEach(e=>e.remove());const badge=document.createElement('span');badge.className='video-resolution';const update=()=>{badge.textContent=(p===room?.localParticipant?'Моя камера':'Получаем')+(element.videoWidth?' · '+element.videoWidth+' × '+element.videoHeight:' · ожидание видео');};element.addEventListener('resize',update);element.addEventListener('loadedmetadata',update);update();tile.append(badge);}if(p===room?.localParticipant)element.muted=true;tile.append(element);}
 function remove(track){track.detach().forEach(e=>{if(track.kind==='video')e.parentElement?.querySelector('.video-resolution')?.remove();e.remove();});}
 function controlLabel(id,text){const b=$(id);b.classList.add('call-control');b.setAttribute('aria-label',text);b.replaceChildren();const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.setAttribute('viewBox','0 0 24 24');svg.setAttribute('aria-hidden','true');const p=document.createElementNS(svg.namespaceURI,'path');p.setAttribute('d',({mic:'M9 5a3 3 0 0 1 6 0v7a3 3 0 0 1-6 0z M5 10v2a7 7 0 0 0 14 0v-2 M12 19v3 M8 22h8',camera:'M3 5h12v14H3z M15 9l6-3v12l-6-3',leave:'M3 15l1-5q8-6 16 0l1 5-5 1-1-4H9l-1 4z',sound:'M3 9h4l5-5v16l-5-5H3z M16 7q6 5 0 10'})[id]);svg.append(p);b.append(svg,document.createTextNode(text));}
 const share=document.createElement('button'),quiet=document.createElement('button');
 const audioOption=$('share-audio'),limit=$('share-limit'),options=$('screen-options');
 const wholeScreen=$('share-monitor');
 share.id='share-screen';share.hidden=!navigator.mediaDevices?.getDisplayMedia;
 quiet.id='quiet-mode';quiet.textContent='Выключить камеру и микрофон';
 $('leave').before(share,quiet);
 let sharing=null,quietBusy=false;
 function endShare(reason){
  const session=sharing;
  if(!session)return;
  sharing=null;
  clearTimeout(session.timer);
  for(const track of session.tracks){
   // Stop capture synchronously even when the connection is already gone.
   track.stop();
   session.participant.unpublishTrack(track).catch(()=>{});
  }
  audioOption.checked=false;
  controls();
  if(reason)status(reason);
 }
 share.onclick=async()=>{
  if(sharing){endShare('Показ завершён');return;}
  const participant=room?.localParticipant;
  if(!participant||joining)return;
  const session={participant,tracks:[],timer:null};
  sharing=session;
  const minutes=Number(limit.value),audio=audioOption.checked;
  const allowMonitor=!!wholeScreen?.checked;
  if(wholeScreen)wholeScreen.checked=false;
  controls();
  try{
   const tracks=await LivekitClient.createLocalScreenTracks({
    audio,video:{displaySurface:'window'},preferCurrentTab:false,
    monitorTypeSurfaces:allowMonitor?'include':'exclude',
    systemAudio:audio?'include':'exclude',selfBrowserSurface:'exclude',surfaceSwitching:'exclude'
   });
   if(session!==sharing){tracks.forEach(track=>track.stop());return;}
   session.tracks=tracks.filter(track=>{
    if(!audio&&track.kind==='audio'){track.stop();return false;}
    return true;
   });
   const video=session.tracks.find(track=>track.kind==='video');
   if(!video)throw Error('no screen');
   if(!allowMonitor&&!['window','browser'].includes(video.mediaStreamTrack.getSettings?.().displaySurface)){
    endShare('Показ не начат. Выберите окно или вкладку. Браузер должен подтвердить тип источника.');
    return;
   }
   video.mediaStreamTrack.addEventListener('ended',()=>{
    if(session===sharing)endShare('Показ завершён');
   },{once:true});
   for(const track of session.tracks){
    await participant.publishTrack(track);
    if(session!==sharing){await participant.unpublishTrack(track);return;}
   }
   if(minutes>0)session.timer=setTimeout(()=>{
    if(session===sharing)endShare('Время показа истекло. Звонок продолжается.');
   },minutes*60000);
   status('Вы показываете экран'+(session.tracks.some(track=>track.kind==='audio')?' со звуком':' без звука'));
  }catch{if(session===sharing)endShare('Демонстрация не начата');}
 };
 quiet.onclick=async()=>{
  closePreview();
  const current=room;
  if(!current||joining||quietBusy)return;
  const p=current.localParticipant;
  quietBusy=true;controls();
  try{
   const result=await Promise.allSettled([p.setCameraEnabled(false),p.setMicrophoneEnabled(false)]);
   if(current===room)status(result.some(item=>item.status==='rejected')||p.isCameraEnabled||p.isMicrophoneEnabled?
    'Проверьте камеру и микрофон. Не удалось выключить оба устройства.':'Микрофон и камера выключены. Вы слышите участников.');
  }finally{quietBusy=false;controls();}
 };
 function controls(){
  share.disabled=!room||joining;
  tryCamera.hidden=!room||joining||!!config?.voice||!navigator.mediaDevices?.getUserMedia;
  if(!room&&preview.open)closePreview();
  share.setAttribute('aria-pressed',String(!!sharing));
  options.hidden=share.hidden||!room||joining||!!sharing;
  quiet.disabled=!room||joining||quietBusy||!(room.localParticipant.isMicrophoneEnabled||room.localParticipant.isCameraEnabled);
  share.textContent=sharing?'Завершить показ':'Показать экран';const p=room?.localParticipant;for(const id of ['mic','camera','leave'])$(id).disabled=!room||joining||quietBusy;const mic=!!p?.isMicrophoneEnabled,cam=!!p?.isCameraEnabled;controlLabel('mic',mic?'Выключить микрофон':'Включить микрофон');controlLabel('camera',cam?'Выключить камеру':'Включить камеру');$('mic').setAttribute('aria-pressed',String(mic));$('camera').setAttribute('aria-pressed',String(cam));}
 function stop(){endShare();finished=true;joining=false;const old=room;room=null;old?.disconnect(true);$('participants').replaceChildren();$('join').disabled=true;$('sound').hidden=true;controls();status('Звонок завершён. Закройте окно, чтобы вернуться в чат.');}
 window.startMangoCall=value=>{if(config||finished)return;if(!value||typeof value.token!=='string'||typeof value.url!=='string')return;config=value;$('join').disabled=false;if(value.autoJoin)queueMicrotask(()=>$('join').click());status(value.video?'Видеозвонок':'Аудиозвонок');};
 window.addEventListener('message',e=>{if(e.origin===location.origin&&e.source===parent&&e.data?.type==='mango-call')window.startMangoCall(e.data.config);});
 // Capture a local, muted preview only. The SDK never receives this stream.
 const preview=document.createElement('dialog'),sample=document.createElement('video');
 const tryCamera=document.createElement('button'),done=document.createElement('button'),caption=document.createElement('p');
 tryCamera.id='try-camera';tryCamera.textContent='Проверить кадр';
 tryCamera.hidden=!navigator.mediaDevices?.getUserMedia;
 qualityLabel.append(tryCamera);
 preview.className='camera-preview';preview.setAttribute('aria-label','Проверка камеры');
 sample.muted=true;sample.playsInline=true;
 done.textContent='Закрыть и выключить камеру';
 preview.append(caption,sample,done);document.body.append(preview);
 let previewId=0,previewTimer;
 function closePreview(){
  previewId++;clearTimeout(previewTimer);
  sample.srcObject?.getTracks().forEach(t=>t.stop());sample.srcObject=null;
  preview.close();
 }
 done.onclick=closePreview;
 preview.oncancel=e=>{e.preventDefault();closePreview();};
 document.addEventListener('visibilitychange',()=>{if(document.hidden)closePreview();});
 window.addEventListener('pagehide',closePreview);
 tryCamera.onclick=async()=>{
  if(room?.localParticipant.isCameraEnabled)return status('Выключите передачу видео перед проверкой кадра.');
  const check=++previewId;
  caption.textContent='Только на этом устройстве. Проверка завершится через 30 секунд.';
  preview.showModal();previewTimer=setTimeout(closePreview,30000);
  try{
   const stream=await navigator.mediaDevices.getUserMedia({video:true,audio:false});
   if(check!==previewId||!preview.open||finished){stream.getTracks().forEach(t=>t.stop());return;}
   sample.srcObject=stream;
   await sample.play();
  }catch{
   if(check===previewId){closePreview();status('Камера недоступна. Проверьте разрешения.');}
  }
 };
 navigator.mediaDevices?.addEventListener?.('devicechange',async()=>{
  closePreview();
  const current=room,p=current?.localParticipant;
  if(!p?.isMicrophoneEnabled)return;
  try{
   const track=p.getTrackPublication?.(LivekitClient.Track.Source.Microphone)?.track;
   if(track?.mediaStreamTrack)track.mediaStreamTrack.enabled=false;
   await p.setMicrophoneEnabled(false);
   if(room!==current)return;
   if(p.isMicrophoneEnabled)throw Error();
   status('Устройства изменились. Микрофон выключен.');
  }catch{
   if(room===current){stop();status('Не удалось выключить микрофон при смене устройства. Звонок завершён.');}
  }finally{controls();}
 });
 $('join').onclick=async()=>{if(!config||joining||finished)return;joining=true;$('join').disabled=true;status('Подключаемся…');try{
   if(config.relayOnly&&!config.iceServers?.some(s=>[s.urls].flat().some(url=>/^turns?:/i.test(url)))){
    config.token='';stop();status('TURN не настроен. Прямое подключение не выполнялось.');return;
   }
   const {Room,RoomEvent}=LivekitClient;room=new Room({adaptiveStream:true,dynacast:true,publishDefaults:{simulcast:true,videoEncoding:LivekitClient.VideoPresets.h1080.encoding}});const current=room;
   room.on(RoomEvent.ParticipantConnected,p=>{if(room!==current)return;endShare('Подключился новый участник. Для продолжения запустите показ снова.');participantTile(p);}).on(RoomEvent.ParticipantDisconnected,p=>document.getElementById('p-'+p.identity)?.remove())
   .on(RoomEvent.TrackSubscribed,(t,publication,p)=>attach(t,p)).on(RoomEvent.TrackUnsubscribed,t=>remove(t))
   .on(RoomEvent.LocalTrackPublished,p=>{if(p.track?.kind==='video')attach(p.track,current.localParticipant);controls();}).on(RoomEvent.LocalTrackUnpublished,p=>{if(p.track)remove(p.track);controls();})
   .on(RoomEvent.ActiveSpeakersChanged,ps=>{document.querySelectorAll('.participant').forEach(e=>e.classList.remove('speaking'));ps.forEach(p=>participantTile(p).classList.add('speaking'));})
   .on(RoomEvent.Reconnecting,()=>{if(room===current){endShare();status('Соединение прервано. Показ экрана остановлен.');}}).on(RoomEvent.Reconnected,()=>status('Соединение восстановлено'))
   .on(RoomEvent.Disconnected,()=>{if(room===current)stop();}).on(RoomEvent.AudioPlaybackStatusChanged,()=>{$('sound').hidden=current.canPlaybackAudio;});
   await room.connect(config.url,config.token,config.iceServers?.length?{rtcConfig:{iceServers:config.iceServers,iceTransportPolicy:config.relayOnly?"relay":"all"}}:{});config.token='';if(finished){current.disconnect(true);return;}participantTile(room.localParticipant);room.remoteParticipants.forEach(participantTile);
   status('Вы в звонке. Микрофон и камера выключены.');
   $('join').hidden=true;$('notice').textContent='Чтобы выйти из звонка, нажмите «Завершить». Запись звонка не ведётся приложением.';
 }catch{stop();status('Не удалось подключиться. Проверьте сеть и настройки сервера звонков; откройте звонок заново.');}finally{joining=false;controls();}};
 for(const [id,property,method] of [['mic','isMicrophoneEnabled','setMicrophoneEnabled'],['camera','isCameraEnabled','setCameraEnabled']])$(id).onclick=async()=>{const current=room;if(!current||cameraBusy)return;$(id).disabled=true;try{if(id==='camera'&&!current.localParticipant[property])await enableCamera(current.localParticipant);else await current.localParticipant[method](!current.localParticipant[property]);}catch{status('Не удалось включить устройство. Проверьте разрешение браузера.');}finally{controls();}};
 quality.onchange=async()=>{const previous=selectedQuality;selectedQuality=quality.value;const current=room;if(!current)return;const participant=current.localParticipant;const track=participant.getTrackPublication(LivekitClient.Track.Source.Camera)?.track;if(!track||!participant.isCameraEnabled)return;cameraBusy=true;quality.disabled=true;$('camera').disabled=true;try{await applyCameraQuality(track);if(room===current)status('Настройка камеры применена. Фактическое разрешение показано на видео.');}catch{selectedQuality=previous;quality.value=previous;if(room===current){try{await applyCameraQuality(track);}catch{}status('Не удалось изменить качество камеры. Попробуйте HD или экономию.');}}finally{cameraBusy=false;quality.disabled=finished;controls();}};
 $('sound').onclick=()=>room?.startAudio().catch(()=>status('Разрешите воспроизведение звука в браузере.'));
 controlLabel('leave',$('leave').textContent);controlLabel('sound',$('sound').textContent);controls();
 $('leave').onclick=stop;window.addEventListener('pagehide',stop);
})();
