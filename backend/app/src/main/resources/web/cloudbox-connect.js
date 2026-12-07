'use strict';
const params = new URLSearchParams(location.search);
if ((params.get('scope') || '').split(' ').includes('messages')) document.getElementById('scope').textContent = 'CloudBox получит доступ к вашей адресной книге, чтению чатов и отправке текстовых сообщений от вашего имени.';
async function run(revoke) {
  const status = document.getElementById('status'), buttons = document.querySelectorAll('button');
  buttons.forEach(b => b.disabled = true);
  try {
    const session = await fetch('/v1/auth/refresh', {method:'POST', headers:{'X-Mango-Browser':'1'}, credentials:'same-origin'});
    if (!session.ok) throw new Error('Сначала войдите в Messenger по ссылке ниже, затем повторите подключение.');
    const auth = await session.json();
    const response = await fetch(revoke ? '/v1/cloudbox/grants' : '/v1/cloudbox/authorize', {method:revoke ? 'DELETE' : 'POST', headers:{Authorization:'Bearer '+auth.accessToken,'Content-Type':'application/json'}, body:revoke ? undefined : JSON.stringify(Object.fromEntries(params))});
    if (!response.ok) throw new Error('Не удалось выполнить запрос. Проверьте настройки интеграции.');
    if (revoke) {status.textContent='Подключения отозваны.';return;}
    const result = await response.json(); location.replace(result.redirect_uri);
  } catch (e) {status.textContent=e.message;} finally {buttons.forEach(b => b.disabled=false);}
}
document.getElementById('approve').onclick=()=>run(false);
document.getElementById('revoke').onclick=()=>run(true);
