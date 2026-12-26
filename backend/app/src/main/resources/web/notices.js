'use strict';
(() => {
  const bell = $('notices-toggle'),
    badge = $('notices-total');
  const dialog = $('notices-inbox'),
    main = $('notices-main'),
    status = $('notices-status');
  const headingCount = node('span', '', 'mn-count');
  headingCount.hidden = true;
  $('notices-title').append(headingCount);
  let seq = 0,
    screenMode = 'all',
    rows = [],
    more = false,
    revision = 0,
    paging = false,
    updating = false,
    unread = 0,
    pendingRefresh = false,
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
      const current = revision;
      b.disabled = true;
      try {
        await fn();
      } catch (e) {
        if (owner === who && revision === current) {
          const detail = e.status ? e.message : 'Не удалось выполнить действие. Попробуйте ещё раз.';
          if (dialog.open) message(detail);
          else toast(detail);
        }
      } finally {
        b.disabled = b.dataset.unavailable === 'true';
      }
    };
    return b;
  }
  function message(text) {
    status.textContent = text;
    status.hidden = !text;
  }
  function mark(n) {
    unread = n;
    badge.hidden = !n;
    badge.textContent = n > 99 ? '99+' : String(n);
    headingCount.hidden = !n;
    headingCount.textContent = badge.textContent;
    headingCount.setAttribute('aria-label', 'Непрочитанных ' + n);
    bell.setAttribute('aria-label', n ? 'Уведомления, непрочитанных ' + n : 'Уведомления');
    $('notices-read').hidden = !n || screenMode === 'settings';
    $('notices-read').disabled = updating || paging;
    bell.title = bell.getAttribute('aria-label');
  }
  // An action cannot run during paging or another action. Keep unavailable
  // rows (for example, read announcements without a link) disabled afterwards.
  function lockActions(busy) {
    $('notices-read').disabled = busy;
    if (busy) {
      main.setAttribute('aria-busy', 'true');
      for (const button of main.querySelectorAll('button:enabled')) {
        button.dataset.locked = 'true';
        button.disabled = true;
      }
    } else {
      main.removeAttribute('aria-busy');
      for (const button of main.querySelectorAll('button[data-locked]')) {
        delete button.dataset.locked;
        button.disabled = false;
      }
    }
  }
  function resetView() {
    seq++;
    revision++;
    paging = updating = pendingRefresh = false;
    clearTimeout(timer);
    more = false;
    rows = [];
    main.replaceChildren();
    main.removeAttribute('aria-busy');
    message('');
  }
  function hide() {
    owner = null;
    resetView();
    if (dialog.open) dialog.close();
    mark(0);
  }
  async function action(verb, id) {
    if (updating || paging || asleep()) return false;
    const current = revision;
    updating = true;
    seq++;
    lockActions(true);
    try {
      const { changed } = await api('/notifications/actions', { action: verb, id });
      if (current !== revision || !dialog.open || asleep()) {
        schedule();
        return false;
      }
      const selected = rows.find((item) => item.id === id);
      if (verb === 'read' || verb === 'readAll') {
        rows.forEach((item) => {
          if (!id || item.id === id) item.read = true;
        });
      }
      if (verb === 'remove') rows = rows.filter((item) => item.id !== id);
      if (verb === 'clearRead') rows = rows.filter((item) => !item.read);
      if (screenMode === 'unread') rows = rows.filter((item) => !item.read);
      if (verb === 'readAll') mark(0);
      else if (verb === 'read' || (verb === 'remove' && !selected?.read)) mark(Math.max(0, unread - changed));
      if (!rows.length) more = false;
      message('');
      paint();
      schedule();
      return true;
    } finally {
      if (current === revision) {
        updating = false;
        lockActions(false);
        if (pendingRefresh) schedule();
      }
    }
  }
  async function openMessage(chat, messageId) {
    const alreadyOpen = selected?.id === chat.id && !$('messages').querySelector('.history-retry');
    const opening = openChat(chat);
    const page = historyPage, version = epoch;
    const current = () =>
      version === epoch && page === historyPage && selected?.id === chat.id &&
      screen === 'chats' && !dialog.open && !asleep();
    await opening;
    if (!messageId || !current() || $('messages').querySelector('.history-retry')) return;
    try {
      // A notification can arrive before the matching live chat update.
      if (alreadyOpen && !messages.has(messageId)) await loadMessages();
      // Keep a click on an old notification from downloading an entire conversation.
      for (let i = 0; i < 3 && current() && !messages.has(messageId) && page.hasMore; i++) {
        const before = page.oldest;
        if (before === null || page.loading) break;
        await loadMessages(false, before);
        if (page.oldest === before) break;
      }
    } catch {
      if (current()) toast('Не удалось загрузить сообщение. Попробуйте ещё раз.');
      return;
    }
    if (!current()) return;
    const target = $('messages').querySelector('[data-message-id="' + CSS.escape(messageId) + '"]');
    if (!target) {
      toast(page.hasMore ? 'Сообщение не найдено. Загрузите более ранние сообщения.' : 'Сообщение недоступно.');
      return;
    }
    target.scrollIntoView({ block: 'center' });
    target.classList.add('desk-found');
    setTimeout(() => target.classList.remove('desk-found'), 1700);
  }
  async function visit(item) {
    if (updating || paging) return;
    const current = revision;
    if (item.conversationId && sending) {
      message('Дождитесь отправки сообщения.');
      return;
    }
    const who = owner;
    const chat =
      item.conversationId &&
      (chats.find((c) => c.id === item.conversationId) ||
        (await api('/conversations/' + item.conversationId)));
    if (current !== revision || !dialog.open || asleep()) return;
    if (!item.read && !(await action('read', item.id))) return;
    if (current !== revision || !dialog.open || asleep()) return;
    if (chat) {
      dialog.close();
      showScreen('chats');
      await openMessage(chat, item.messageId);
    } else if (item.taskId) {
      dialog.close();
      showScreen('tasks');
      loadTasks().catch(() => {
        if (owner === who && screen === 'tasks') toast('Не удалось обновить список задач.');
      });
      try {
        await taskDetails(item.taskId);
      } catch (e) {
        const modal = $('modal');
        if (owner === who && modal.open && modal.dataset.task === item.taskId) {
          modal.close();
          toast(e.status ? e.message : 'Не удалось открыть задачу. Попробуйте ещё раз.');
        }
      }
    }
  }
  function renderRow(item) {
    const row = node('article', undefined, 'mn-entry' + (item.read ? '' : ' mn-new'));
    row.dataset.id = item.id;
    const open = control('', () => visit(item), 'mn-open');
    const avatar = node(
      'span',
      item.official ? 'M' : item.taskId ? '✓' : Array.from(item.title.trim())[0]?.toUpperCase() || '•',
      'mn-avatar',
    );
    avatar.setAttribute('aria-hidden', 'true');
    const text = node('span', undefined, 'mn-text');
    const title = node('strong', item.title);
    if (item.official) {
      avatar.classList.add('mn-brand');
      const check = node('span', '✓', 'mn-official');
      check.setAttribute('role', 'img');
      check.setAttribute('aria-label', 'Официальное уведомление');
      title.append(check);
    }
    const date = new Date(item.createdAt);
    const today = new Date();
    const day =
      date.toDateString() === today.toDateString()
        ? {}
        : {
            day: 'numeric',
            month: 'short',
            year: date.getFullYear() === today.getFullYear() ? undefined : 'numeric',
          };
    const stamp = node('time', date.toLocaleString('ru-RU', { ...day, hour: '2-digit', minute: '2-digit' }));
    stamp.title = date.toLocaleString('ru-RU');
    stamp.dateTime = item.createdAt;
    const detail = node('span', item.body, 'mn-body');
    text.append(title, stamp, detail);
    if (!item.read) row.setAttribute('aria-label', 'Непрочитанное уведомление');
    if (!item.conversationId && !item.taskId) open.disabled = item.read;
    open.append(avatar, text);
    const actions = node('div', undefined, 'mn-actions');
    if (!item.read) actions.append(control('Прочитать', () => action('read', item.id), 'mn-read'));
    const remove = control('Убрать', () => action('remove', item.id), 'mn-remove');
    remove.title = 'Убрать только из уведомлений';
    actions.append(remove);
    row.append(open, actions);
    return row;
  }
  function paint() {
    const keep = main.scrollTop;
    const focus = document.activeElement;
    const index = [...main.querySelectorAll('.mn-entry')].indexOf(focus?.closest('.mn-entry'));
    const moreFocused = focus?.classList.contains('mn-more');
    const count = main.querySelectorAll('.mn-entry').length;
    main.replaceChildren();
    if (!rows.length) {
      const empty = node('div', undefined, 'mn-empty');
      const icon = node('span', screenMode === 'unread' ? '✓' : '');
      if (screenMode !== 'unread') icon.append(bell.querySelector('svg').cloneNode(true));
      icon.setAttribute('aria-hidden', 'true');
      empty.append(
        icon,
        node('strong', screenMode === 'unread' ? 'Всё прочитано' : 'Уведомлений пока нет'),
        node(
          'p',
          screenMode === 'unread'
            ? 'Новые уведомления появятся здесь.'
            : 'Здесь появятся сообщения, задачи и новости Mango.',
        ),
      );
      main.append(empty);
    }
    // Keep the server order, so older unread entries never jump above the current page.
    for (const item of rows) main.append(renderRow(item));
    if (more) main.append(control('Показать ещё', () => load(true), 'mn-wide mn-more'));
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
    if (index >= 0 || moreFocused) {
      const next = main.querySelectorAll('.mn-open')[Math.min(moreFocused ? count : index, rows.length - 1)];
      (next || dialog.querySelector('[aria-pressed=true]')).focus({ preventScroll: !moreFocused });
    }
  }
  async function load(next = false, force = false) {
    if (asleep() || (dialog.open && screenMode === 'settings')) return;
    if (paging || updating) {
      pendingRefresh = true;
      return;
    }
    // An immediate reset covers the queued background refresh too.
    if (force) clearTimeout(timer);
    const run = ++seq;
    const opened = dialog.open;
    const params = new URLSearchParams();
    if (!opened) params.set('countOnly', 'true');
    if (next && rows.length) params.set('before', rows.at(-1).id);
    if (opened && screenMode === 'unread') params.set('unread', 'true');
    pendingRefresh = false;
    paging = next;
    if (next) lockActions(true);
    else if (opened) main.setAttribute('aria-busy', 'true');
    try {
      const data = await api('/notifications?' + params);
      if (run !== seq || asleep()) return;
      mark(data.unread);
      if (!opened || !dialog.open) return;
      message('');
      if (!next && !force && rows.length && (main.scrollTop > 0 || rows.length > data.items.length)) {
        // Never collapse a paginated list during automatic refresh or after a row action.
        if (
          JSON.stringify(data.items) !== JSON.stringify(rows.slice(0, data.items.length)) ||
          (!data.hasMore && rows.length > data.items.length)
        ) {
          message('Лента обновилась.');
          status.append(control('Показать', () => load(false, true)));
        }
        return;
      }
      if (
        !next &&
        !force &&
        rows.length &&
        more === data.hasMore &&
        JSON.stringify(data.items) === JSON.stringify(rows)
      )
        return;
      if (force) main.scrollTop = 0;
      rows = next ? [...rows, ...data.items] : data.items;
      more = data.hasMore;
      paint();
    } catch (e) {
      if (run !== seq || !opened || !dialog.open) return;
      if (next && e.status === 409) {
        // The cursor notification was removed on another device.
        paging = false;
        const current = revision;
        await load(false, true);
        if (current === revision && dialog.open && status.hidden)
          message('Список изменился. Показываем последние уведомления.');
        return;
      }
      message('Не удалось получить уведомления.');
      status.append(control('Повторить', () => load(next, force)));
    } finally {
      if (run === seq) {
        paging = false;
        lockActions(false);
        if (pendingRefresh) schedule();
      }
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
    input.setAttribute('role', 'switch');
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
      if (who !== owner || !container.isConnected) return;
      let on = !!sub && binding.enabled && Notification.permission === 'granted';
      const toggle = control(
        '',
        async () => {
          if (on || (binding.enabled && Notification.permission === 'denied')) {
            await api('/notifications/web-push', { enabled: false });
            binding.enabled = false;
            on = false;
            update();
            // Removing this session's binding already stops sends if the browser cannot unsubscribe.
            if (sub && who === owner) await sub.unsubscribe().catch(() => {});
            sub = null;
          } else {
            const grant = await Notification.requestPermission();
            if (who !== owner || !container.isConnected) return;
            if (grant !== 'granted') {
              update();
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
            if (who !== owner || !container.isConnected) return;
            await api('/notifications/web-push', { enabled: true, endpoint: sub.endpoint });
            binding.enabled = true;
            on = true;
          }
          update();
        },
        'mn-wide',
      );
      function update() {
        const denied = Notification.permission === 'denied';
        toggle.disabled = !binding.enabled && denied;
        toggle.dataset.unavailable = String(toggle.disabled);
        toggle.textContent =
          on || (binding.enabled && denied) ? 'Отключить на этом устройстве' : 'Включить в браузере';
        container.classList.toggle('mn-enabled', on);
        note.textContent = on
          ? 'Подписка активна. Текст остаётся внутри Messenger.'
          : Notification.permission === 'denied'
            ? 'Уведомления запрещены в настройках браузера.'
            : 'Без предварительного просмотра текста.';
      }
      update();
      container.append(toggle);
    } catch {
      if (who !== owner || !container.isConnected) return;
      note.textContent = 'Браузерная подписка временно недоступна.';
      container.append(
        control(
          'Проверить ещё раз',
          () => {
            container.replaceChildren(node('h3', 'На этом устройстве'));
            return managePush(container, who);
          },
          'mn-wide',
        ),
      );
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
      let useDeviceZone = !data.quiet && data.zone === 'UTC';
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
      const zoneField = node('label', 'Часовой пояс', 'mn-zone');
      zoneField.append(zone);
      const sync = () => {
        range.hidden = zoneField.hidden = !fields.quiet.checked;
        from.disabled = to.disabled = zone.disabled = !fields.quiet.checked;
        to.setCustomValidity(
          fields.quiet.checked && to.value === from.value ? 'Укажите разное время начала и окончания.' : '',
        );
      };
      fields.quiet.onchange = () => {
        if (fields.quiet.checked && useDeviceZone) {
          zone.value = local;
          useDeviceZone = false;
        }
        sync();
      };
      from.oninput = to.oninput = sync;
      range.append(start, end);
      const save = node('button', 'Сохранить настройки', 'mn-save');
      save.type = 'submit';
      form.append(range, zoneField, save);
      form.oninput = () => message('');
      sync();
      form.onsubmit = async (e) => {
        e.preventDefault();
        if (save.disabled || who !== owner) return;
        save.disabled = true;
        for (const input of form.elements) input.disabled = true;
        save.textContent = 'Сохраняем…';
        try {
          const values = Object.fromEntries(Object.entries(fields).map(([k, f]) => [k, f.checked]));
          // A hidden, incomplete time field must not block switching quiet hours off.
          const startTime = minute(from),
            endTime = minute(to);
          const validHours = Number.isFinite(startTime) && Number.isFinite(endTime) && startTime !== endTime;
          const saved = await api('/notifications/settings', {
            ...values,
            from: validHours ? startTime : data.from,
            to: validHours ? endTime : data.to,
            zone: zone.value,
          });
          Object.assign(data, saved);
          if (!validHours) {
            from.value = timeOf(data.from).value;
            to.value = timeOf(data.to).value;
          }
          if (owner === who && form.isConnected) {
            message('Настройки сохранены');
            main.scrollTop = 0;
          }
        } catch (e) {
          if (owner === who && form.isConnected)
            message(e.status ? e.message : 'Не удалось сохранить настройки. Повторите попытку.');
        } finally {
          for (const input of form.elements) input.disabled = false;
          save.textContent = 'Сохранить настройки';
          sync();
        }
      };
      main.replaceChildren(browser, form);
      void managePush(browser, who);
    } catch {
      if (owner === who && version === seq && dialog.open && screenMode === 'settings') {
        message('Не удалось загрузить настройки');
        status.append(control('Повторить', settings));
      }
    }
  }
  function choose(mode) {
    resetView();
    screenMode = mode;
    main.scrollTop = 0;
    message('Загрузка…');
    for (const b of dialog.querySelectorAll('[data-inbox]'))
      b.setAttribute('aria-pressed', String(mode === b.dataset.inbox));
    mark(unread);
    if (mode === 'settings') void settings();
    else void load();
  }
  function open() {
    if (asleep()) {
      wantOpen = true;
      return;
    }
    wantOpen = false;
    if (dialog.open) {
      schedule();
      return;
    }
    dialog.showModal();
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
      if (!wantOpen) void load();
    }
    if (wantOpen) open();
  }
  for (const b of dialog.querySelectorAll('[data-inbox]'))
    b.onclick = () => {
      if (b.dataset.inbox !== screenMode) choose(b.dataset.inbox);
    };
  $('notices-read').onclick = () => {
    const current = revision;
    action('readAll').catch(() => {
      if (current === revision) message('Не удалось отметить уведомления.');
    });
  };
  $('notices-close').onclick = () => dialog.close();
  dialog.addEventListener('close', () => {
    if (dialog.open) return;
    resetView();
    screenMode = 'all';
    bell.setAttribute('aria-expanded', 'false');
    if (location.hash === '#notifications') {
      history.replaceState(history.state, '', location.pathname + location.search);
    }
    schedule();
  });
  dialog.addEventListener('click', (e) => {
    if (e.target === dialog && e.clientX < dialog.getBoundingClientRect().left) dialog.close();
  });
  bell.onclick = open;
  window.addEventListener('hashchange', () => {
    if (location.hash === '#notifications') open();
    else wantOpen = false;
  });
  new MutationObserver(session).observe($('app'), { attributes: true, attributeFilter: ['hidden'] });
  window.addEventListener('spaces-signout', () => {
    wantOpen = false;
    hide();
  });
  window.addEventListener('mango-inbox-change', schedule);
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) schedule();
  });
  setInterval(() => {
    if (!document.hidden) schedule();
  }, 45000);
  navigator.serviceWorker?.addEventListener('message', (event) => {
    if (event.data?.type === 'open-mango-inbox') open();
  });
  session();
})();
