'use strict';
(async () => {
  const host = document.createElement('div');
  host.id = 'federated-login';
  host.style.marginTop = '16px';
  const form = document.getElementById('auth-form');
  if (!form) return;
  form.after(host);
  try {
    const response = await fetch('/v1/auth/options', {credentials: 'same-origin', cache: 'no-store'});
    if (!response.ok) throw new Error('Настройки входа недоступны');
    const options = await response.json();
    form.hidden = !options.localLogin;
    document.querySelectorAll('.auth-links').forEach(el => { el.hidden = !options.localLogin; });
    for (const [id, label] of [['mango', 'Войти с Mango ID'], ['custom', 'Войти через организацию']]) {
      if (!options[id]) continue;
      const button = document.createElement('a');
      button.href = `/v1/auth/oidc/${id}/start`;
      button.textContent = label;
      button.className = 'primary';
      button.style.cssText = 'display:block;text-align:center;margin-bottom:16px;padding:14px;border-radius:12px;background:#ffb400;color:#171717;text-decoration:none;font-weight:700';
      host.append(button);
    }
    if (options.accountLinking) {
      const account = document.querySelector('.header-account');
      for (const [id, label] of [['mango', 'Связать Mango ID'], ['custom', 'Связать аккаунт организации']]) {
        if (!options[id] || !account) continue;
        const button = document.createElement('button');
        button.textContent = label;
        button.onclick = async () => {
          const dialog = document.createElement('dialog');
          const form = document.createElement('form');
          const label = document.createElement('label');
          label.textContent = 'Подтвердите текущий локальный пароль. Затем подтвердите вход у провайдера.';
          const password = document.createElement('input');
          password.type = 'password'; password.autocomplete = 'current-password'; password.required = true;
          const submit = document.createElement('button'); submit.textContent = 'Продолжить';
          const cancel = document.createElement('button'); cancel.type = 'button'; cancel.textContent = 'Отмена';
          const error = document.createElement('p'); error.setAttribute('role', 'alert');
          cancel.onclick = () => dialog.close();
          form.append(label, password, submit, cancel, error); dialog.append(form); document.body.append(dialog);
          dialog.addEventListener('close', () => { password.value = ''; dialog.remove(); });
          form.onsubmit = async event => {
            event.preventDefault(); submit.disabled = true;
            try {
              const result = await api(`/auth/oidc/${id}/link`, {password: password.value});
              password.value = ''; location.assign(result.redirect);
            } catch (e) { error.textContent = e.message || 'Не удалось связать аккаунт'; submit.disabled = false; }
          };
          dialog.showModal(); password.focus();
        };
        account.append(button);
      }
    }
    // Wait for the single cookie restore; never redirect on network/server failures.
    const restored = await window.mangoInitialSession;
    // This tab may have started sign-in from the admin panel. The only allowed
    // destination is fixed here; no URL, token or role is read from storage.
    try {
      const started = Number(sessionStorage.getItem('mango-admin-login-return'));
      if (started && restored !== 'error') {
        sessionStorage.removeItem('mango-admin-login-return');
        if (restored === 'authenticated' && Date.now() >= started && Date.now() - started < 600000) {
          location.replace('/admin'); return;
        }
      }
    } catch (_) { /* Keep the normal Messenger page if storage is unavailable. */ }
    if (options.autoLogin && restored === 'anonymous' && !new URLSearchParams(location.search).has('manual')) {
      try {
        if (!sessionStorage.getItem('mango-auto-login-attempted')) {
          sessionStorage.setItem('mango-auto-login-attempted', '1');
          location.assign('/v1/auth/oidc/' + (options.mango ? 'mango' : 'custom') + '/start');
        }
      } catch (_) { /* Storage unavailable: retain explicit buttons, avoiding redirect loops. */ }
    }
  } catch (error) {
    host.textContent = 'Не удалось проверить доступные способы входа. Обновите страницу.';
  }
})();
