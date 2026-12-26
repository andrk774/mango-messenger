'use strict';
(() => {
  const bell = $('notices-toggle'),
    badge = $('notices-total');
  const dialog = $('notices-inbox'),
    main = $('notices-main'),
    status = $('notices-status');
  let seq = 0,
    screenMode = 'all',
    rows = [],
    more = false,
    timer,
    owner = null,
    wantOpen = location.hash === '#notifications';
  const asleep = () => !access || !me || $('app').hidden;
  const supported = () =>
    window.isSecureContext &&
    'serviceWorker' in navigator &&
    'PushManager' in window &&
    'Notification' in window;
  function control(title, fn, cls = '') {
    const b = node('button', title, cls);
    b.type = 'button';
    b.onclick = async () => {
      if (b.disabled || asleep()) return;
      const who = owner;
      b.disabled = true;
      try {
        await fn();
      } catch (e) {
        if (owner === who) message(e.message || 'Не удалось выполнить действие.');
      } finally {
        b.disabled = false;
      }
    };
    return b;
  }
  function message(text) {
    status.textContent = text;
    status.hidden = !text;
  }
  function mark(n) {
    badge.hidden = !n;
    badge.textContent = n > 99 ? '99+' : String(n);
    bell.setAttribute('aria-label', n ? 'Уведомления, непрочитанных ' + n : 'Уведомления');
    $('notices-read').disabled = !n;
  }
  function hide() {
    clearTimeout(timer);
    owner = null;
    seq++;
    if (dialog.open) dialog.close();
    rows = [];
    more = false;
    main.replaceChildren();
    mark(0);
    message('');
  }
  async function action(action, id) {
    const who = owner;
    await api('/notifications/actions', { action, id });
    if (owner !== who) return;
    if (action === 'read' || action === 'readAll')
      rows.forEach((item) => {
        if (!id || item.id === id) item.read = true;
      });
    if (action === 'remove') rows = rows.filter((item) => item.id !== id);
    if (action === 'clearRead') rows = rows.filter((item) => !item.read);
    if (screenMode === 'unread') rows = rows.filter((item) => !item.read);
    if (dialog.open && screenMode !== 'settings') paint();
    await load();
  }
  async function visit(item) {
    const who = owner;
    if (!item.read) await action('read', item.id);
    if (who !== owner || asleep()) return;
    if (item.conversationId) {
      const chat =
        chats.find((c) => c.id === item.conversationId) ||
        (await api('/conversations/' + item.conversationId));
      if (who !== owner) return;
      dialog.close();
      showScreen('chats');
      await openChat(chat);
    } else if (item.taskId) {
      dialog.close();
      showScreen('tasks');
      await taskDetails(item.taskId);
    }
  }
  function renderRow(item) {
    const row = node('article', undefined, 'mn-entry' + (item.read ? '' : ' mn-new'));
    const open = control('', () => visit(item), 'mn-open');
    const avatar = node(
      'span',
      item.official ? 'M' : item.taskId ? '✓' : Array.from(item.title.trim())[0]?.toUpperCase() || '•',
      'mn-avatar',
    );
    const text = node('span', undefined, 'mn-text');
    const title = node('strong', item.title);
    if (item.official) {
      avatar.classList.add('mn-brand');
      const check = node('span', '✓', 'mn-official');
      check.setAttribute('aria-label', 'Официальное уведомление');
      title.append(check);
    }
    const date = new Date(item.createdAt);
    const stamp = node(
      'time',
      date.toLocaleString('ru-RU', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }),
    );
    stamp.dateTime = item.createdAt;
    const detail = node('span', item.body, 'mn-body');
    text.append(title, detail, stamp);
    open.append(avatar, text);
    const actions = node('div', undefined, 'mn-actions');
    if (!item.read) actions.append(control('Прочитать', () => action('read', item.id)));
    const remove = control('Убрать', () => action('remove', item.id));
    remove.title = 'Убрать только из уведомлений';
    actions.append(remove);
    row.append(open, actions);
    return row;
  }
  function paint() {
    const keep = main.scrollTop;
    main.replaceChildren();
    if (!rows.length) {
      const empty = node('div', undefined, 'mn-empty');
      empty.append(
        node('span', '✓'),
        node('strong', screenMode === 'unread' ? 'Всё прочитано' : 'Уведомлений пока нет'),
        node('p', 'Здесь появятся сообщения, задачи и новости Mango.'),
      );
      main.append(empty);
    }
    for (const read of [false, true]) {
      const entries = rows.filter((r) => r.read === read);
      if (!entries.length) continue;
      main.append(node('h3', read ? 'Просмотренные' : 'Новые'));
      for (const item of entries) main.append(renderRow(item));
    }
    if (more) main.append(control('Показать ещё', () => load(true), 'mn-wide'));
    if (rows.some((item) => item.read))
      main.append(
        control(
          'Очистить просмотренные',
          async () => {
            if (confirm('Убрать все просмотренные уведомления? Сообщения и задачи сохранятся.'))
              await action('clearRead');
          },
          'mn-wide mn-clear',
        ),
      );
    main.scrollTop = keep;
  }
  async function load(next = false) {
    if (asleep() || (dialog.open && screenMode === 'settings')) return;
    const run = ++seq,
      opened = dialog.open && screenMode !== 'settings';
    const params = new URLSearchParams();
    if (next && rows.length) params.set('before', rows[rows.length - 1].id);
    if (opened && screenMode === 'unread') params.set('unread', 'true');
    try {
      const data = await api('/notifications?' + params);
      if (run !== seq || asleep()) return;
      mark(data.unread);
      if (!opened || !dialog.open || screenMode === 'settings') return;
      message('');
      if (!next && rows.length > 30 && main.scrollTop > 0) {
        if (data.items[0]?.id !== rows[0]?.id) {
          message('Лента обновилась.');
          status.append(
            control('Показать', () => {
              main.scrollTop = 0;
              return load();
            }),
          );
        }
        return;
      }
      rows = next ? [...rows, ...data.items] : data.items;
      more = data.hasMore;
      paint();
    } catch {
      if (run !== seq || !opened) return;
      message('Не удалось получить уведомления.');
      status.append(control('Повторить', () => load(next)));
    }
  }
  function schedule() {
    if (asleep()) return;
    clearTimeout(timer);
    timer = setTimeout(() => load(), 250);
  }
  function checkbox(title, checked) {
    const input = node('input');
    input.type = 'checkbox';
    input.checked = checked;
    const label = node('label', undefined, 'mn-choice');
    label.append(node('span', title), input);
    return [label, input];
  }
  function timeOf(value) {
    const input = node('input');
    input.type = 'time';
    input.required = true;
    input.value = String(Math.floor(value / 60)).padStart(2, '0') + ':' + String(value % 60).padStart(2, '0');
    return input;
  }
  const minute = (field) => {
    const [h, m] = field.value.split(':').map(Number);
    return 60 * h + m;
  };
  async function registerPush() {
    if (!supported()) return;
    const worker = await navigator.serviceWorker.register('/web/notice-worker.js', { scope: '/web/' });
    return worker.active ? worker : navigator.serviceWorker.ready;
  }
  async function managePush(container, who) {
    const note = node('small', 'Проверяем разрешение браузера…');
    container.append(note);
    if (!supported()) {
      note.textContent = 'Этот браузер не поддерживает Web Push.';
      return;
    }
    try {
      const binding = await api('/notifications/web-push');
      if (who !== owner || !container.isConnected) return;
      const worker = await navigator.serviceWorker.getRegistration('/web/');
      let sub = await worker?.pushManager.getSubscription();
      let on = !!sub && binding.enabled && Notification.permission === 'granted';
      const toggle = control(
        '',
        async () => {
          if (on) {
            await api('/notifications/web-push', { enabled: false });
            if (sub) await sub.unsubscribe();
            sub = null;
            on = false;
          } else {
            const grant = await Notification.requestPermission();
            if (grant !== 'granted') {
              note.textContent = 'Разрешите уведомления для этого сайта в настройках браузера.';
              return;
            }
            const registration = await registerPush();
            if (who !== owner || !container.isConnected) return;
            const key = Uint8Array.from(atob(binding.key.replace(/-/g, '+').replace(/_/g, '/')), (c) =>
              c.charCodeAt(0),
            );
            sub =
              (await registration.pushManager.getSubscription()) ||
              (await registration.pushManager.subscribe({
                userVisibleOnly: true,
                applicationServerKey: key,
              }));
            if (who !== owner) return;
            await api('/notifications/web-push', { enabled: true, endpoint: sub.endpoint });
            on = true;
          }
          update();
        },
        'mn-wide',
      );
      function update() {
        toggle.disabled = !on && Notification.permission === 'denied';
        toggle.textContent = on ? 'Отключить на этом устройстве' : 'Включить в браузере';
        note.textContent = on
          ? 'Подписка активна. Текст остаётся внутри Messenger.'
          : Notification.permission === 'denied'
            ? 'Уведомления запрещены в настройках браузера.'
            : 'Без предварительного просмотра текста.';
      }
      update();
      container.append(toggle);
    } catch {
      note.textContent = 'Браузерная подписка временно недоступна.';
    }
  }
  async function settings() {
    const who = owner,
      version = ++seq;
    try {
      const data = await api('/notifications/settings');
      if (owner !== who || version !== seq || !dialog.open) return;
      message('');
      const browser = node('section', undefined, 'mn-browser');
      browser.append(node('h3', 'На этом устройстве'));
      const form = node('form', undefined, 'mn-settings');
      form.append(
        node('h3', 'Какие push получать'),
        node('small', 'Выбор действует на всех устройствах. События в ленте сохранятся.'),
      );
      const fields = {};
      for (const [key, title] of Object.entries({
        chats: 'Новые сообщения',
        tasks: 'Напоминания о задачах',
        service: 'Сервис Mango',
        team: 'Команда Mango',
        quiet: 'Тихие часы',
      })) {
        const [row, field] = checkbox(title, data[key]);
        fields[key] = field;
        form.append(row);
      }
      const range = node('div', undefined, 'mn-times');
      const from = timeOf(data.from),
        to = timeOf(data.to);
      const start = node('label', 'С'),
        end = node('label', 'До');
      start.append(from);
      end.append(to);
      const zone = node('select');
      const local = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
      for (const name of new Set([
        data.zone,
        local,
        'UTC',
        ...(Intl.supportedValuesOf?.('timeZone') || []),
      ])) {
        zone.append(new Option(name, name));
      }
      zone.value = data.zone;
      zone.setAttribute('aria-label', 'Часовой пояс');
      const sync = () => {
        range.hidden = zone.hidden = !fields.quiet.checked;
      };
      fields.quiet.onchange = () => {
        if (fields.quiet.checked && !data.quiet) zone.value = local;
        sync();
      };
      range.append(start, end);
      const save = node('button', 'Сохранить настройки', 'mn-save');
      save.type = 'submit';
      form.append(range, zone, save);
      sync();
      form.onsubmit = async (e) => {
        e.preventDefault();
        save.disabled = true;
        try {
          const values = Object.fromEntries(Object.entries(fields).map(([k, f]) => [k, f.checked]));
          await api('/notifications/settings', {
            ...values,
            from: minute(from),
            to: minute(to),
            zone: zone.value,
          });
          if (owner === who && form.isConnected) {
            message('Настройки сохранены');
            main.scrollTop = 0;
          }
        } catch (e) {
          if (owner === who) message(e.message);
        } finally {
          save.disabled = false;
        }
      };
      main.replaceChildren(browser, form);
      void managePush(browser, who);
    } catch {
      if (owner === who && dialog.open && screenMode === 'settings') {
        message('Не удалось загрузить настройки');
        status.append(control('Повторить', settings));
      }
    }
  }
  function choose(mode) {
    screenMode = mode;
    seq++;
    rows = [];
    more = false;
    main.replaceChildren();
    main.scrollTop = 0;
    message('Загрузка…');
    for (const b of dialog.querySelectorAll('[data-inbox]'))
      b.setAttribute('aria-pressed', String(mode === b.dataset.inbox));
    $('notices-read').hidden = mode === 'settings';
    if (mode === 'settings') void settings();
    else void load();
  }
  function open() {
    if (asleep()) {
      wantOpen = true;
      return;
    }
    wantOpen = false;
    if (!dialog.open) dialog.showModal();
    bell.setAttribute('aria-expanded', 'true');
    choose('all');
  }
  function session() {
    if (asleep()) {
      hide();
      return;
    }
    if (me.id !== owner) {
      hide();
      owner = me.id;
      void load();
    }
    if (wantOpen) open();
  }
  for (const b of dialog.querySelectorAll('[data-inbox]')) b.onclick = () => choose(b.dataset.inbox);
  $('notices-read').onclick = () =>
    action('readAll').catch(() => message('Не удалось отметить уведомления.'));
  $('notices-close').onclick = () => dialog.close();
  dialog.addEventListener('close', () => {
    seq++;
    screenMode = 'all';
    bell.setAttribute('aria-expanded', 'false');
    main.replaceChildren();
    rows = [];
  });
  dialog.addEventListener('click', (e) => {
    if (e.target === dialog && e.clientX < dialog.getBoundingClientRect().left) dialog.close();
  });
  bell.onclick = open;
  new MutationObserver(session).observe($('app'), { attributes: true, attributeFilter: ['hidden'] });
  window.addEventListener('spaces-signout', hide);
  window.addEventListener('mango-inbox-change', schedule);
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) schedule();
  });
  setInterval(() => {
    if (!document.hidden && !dialog.open) schedule();
  }, 45000);
  navigator.serviceWorker?.addEventListener('message', (event) => {
    if (event.data?.type === 'open-mango-inbox') open();
  });
  session();
})();
