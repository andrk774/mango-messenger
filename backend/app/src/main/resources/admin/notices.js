'use strict';

// Selection lives only in this signed-in workspace. Delivery progress always comes from the server.
const noticeAdmin = (() => {
  const selection = new Map();
  // Keep ambiguous requests in memory only, including when the dialog is reopened.
  const retries = new Map();
  const limit = 1000;
  let session = 0;
  let sending = null;
  const running = (batch) => batch.saved + batch.skipped < batch.total || batch.awaiting > 0;
  const path = '/admin/notifications';
  const canSend = () => access && ['OWNER', 'ADMIN'].includes(serviceRole);
  let current = null,
    timer,
    revision = 0;
  const fmt = (n) => n.toLocaleString('ru-RU');
  const from = (kind) => (kind === 'team' ? 'Команда Mango' : 'Сервис Mango');
  function bell() {
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg');
    for (const [k, v] of Object.entries({
      viewBox: '0 0 24 24',
      width: 20,
      height: 20,
      fill: 'none',
      stroke: 'currentColor',
      'stroke-width': 1.8,
      'stroke-linejoin': 'round',
      'stroke-linecap': 'round',
      'aria-hidden': true,
    }))
      svg.setAttribute(k, v);
    const shape = document.createElementNS(ns, 'path');
    shape.setAttribute('d', 'M5 10a7 7 0 0 1 14 0q0 4 2 6H3q2-2 2-6M10 20q2 2 4 0M12 1v2');
    svg.append(shape);
    return svg;
  }
  function reset() {
    clearTimeout(timer);
    session++;
    selection.clear();
    retries.clear();
    sending = null;
    current = null;
    revision++;
  }
  function sync() {
    if (!current) return;
    const { selected, clear, boxes, pageSelect } = current;
    selected.disabled = !selection.size || !!sending;
    selected.textContent = selection.size
      ? 'Отправить выбранным · ' + fmt(selection.size)
      : 'Отправить выбранным';
    clear.hidden = !selection.size;
    for (const [id, box] of boxes) box.checked = selection.has(id);
    const n = [...boxes.values()].filter((b) => b.checked).length;
    const outside = selection.size - n;
    current.details.hidden = !outside;
    current.details.textContent = outside
      ? 'Выбрано на других страницах или за пределами фильтра · ' + fmt(outside)
      : '';
    pageSelect.indeterminate = !!n && n < boxes.size;
    pageSelect.checked = !!n && n === boxes.size;
    pageSelect.disabled = !boxes.size;
  }
  function choice(text, cls) {
    const label = el('label', undefined, 'na-check ' + cls);
    const input = el('input');
    input.type = 'checkbox';
    label.append(input, el('span', text));
    return [label, input];
  }
  function addRow(user, identity, manage) {
    if (!canSend() || !current) return manage;
    if (user.blocked || user.official) {
      selection.delete(user.id);
      return manage;
    }
    if (selection.has(user.id)) selection.set(user.id, user.username);
    const box = el('input', undefined, 'na-select');
    box.type = 'checkbox';
    box.value = user.username;
    box.setAttribute('aria-label', 'Выбрать @' + user.username);
    box.onchange = () => {
      if (box.checked && selection.size >= limit) {
        box.checked = false;
        note('Можно выбрать до 1000 получателей.');
        return;
      }
      if (box.checked) selection.set(user.id, user.username);
      else selection.delete(user.id);
      sync();
    };
    current.boxes.set(user.id, box);
    const hit = el('label', undefined, 'na-pick');
    hit.append(box);
    identity.prepend(hit);
    const controls = el('div', undefined, 'na-controls');
    const one = button('', () => compose([user.id], '@' + user.username), 'na-one');
    one.title = 'Уведомить @' + user.username;
    one.setAttribute('aria-label', one.title);
    one.append(bell());
    controls.append(one, manage);
    return controls;
  }
  function progress(batch) {
    const row = el('article', undefined, 'na-progress');
    const handled = batch.saved + batch.skipped;
    const state = batch.stopped
      ? 'Остановлена'
      : handled < batch.total
        ? 'Отправляется'
        : batch.awaiting
          ? 'Письма в очереди'
          : batch.failed
            ? 'Есть ошибки почты'
            : batch.skipped || batch.omitted
              ? 'Есть пропуски'
              : 'Завершена';
    const caution = batch.stopped || batch.failed || batch.skipped || batch.omitted;
    const status = el('span', state, 'na-status');
    status.dataset.state = caution ? 'warning' : running(batch) ? 'pending' : 'done';
    row.append(el('strong', from(batch.kind)), status, el('small', date(batch.createdAt)));
    const line = (label, value, processed, detail) => {
      const title = el('div', undefined, 'na-line');
      title.append(el('span', label), el('strong', fmt(value) + ' из ' + fmt(batch.total)));
      const meter = el('progress');
      meter.max = batch.total;
      meter.value = processed;
      meter.setAttribute('aria-label', label + ' · обработано');
      row.append(title, meter);
      if (detail.length) row.append(el('small', detail.filter(Boolean).join(' · ')));
    };
    line(
      'Сохранено в Messenger',
      batch.saved,
      handled,
      batch.skipped ? ['Пропущено ' + fmt(batch.skipped)] : [],
    );
    if (batch.email) {
      const detail = [];
      if (batch.awaiting) detail.push('В очереди ' + fmt(batch.awaiting));
      if (batch.omitted) detail.push('Пропущено ' + fmt(batch.omitted));
      if (batch.failed) detail.push('Ошибок ' + fmt(batch.failed));
      line('Принято почтовым сервером', batch.mailed, batch.total - batch.awaiting, detail);
    }
    return row;
  }

  function watch(target, all = false, latest = null) {
    const run = ++revision;
    clearTimeout(timer);
    const valid = () => canSend() && run === revision && target.isConnected && (!all || $('dialog').open);
    let failures = 0;
    const load = async () => {
      if (!valid()) return;
      clearTimeout(timer);
      target.setAttribute('aria-busy', 'true');
      try {
        const list = await api(path);
        if (!valid()) return;
        const active = list.filter(running);
        target.replaceChildren(...(all ? list : active.slice(0, 2)).map(progress));
        if (all && !list.length) target.append(el('p', 'Вы ещё не запускали рассылки.', 'muted'));
        failures = 0;
        if (active.length) timer = setTimeout(load, 2300);
      } catch (e) {
        if (!valid()) return;
        if (e.status === 403) {
          reset();
          target.replaceChildren(el('p', 'Для рассылок требуются права администратора.'));
          return;
        }
        if (!failures++) {
          const alert = el('div', undefined, 'na-retry');
          alert.setAttribute('role', 'status');
          alert.append(
            el('span', 'Статус временно недоступен. Данные могли измениться.'),
            button('Обновить', load),
          );
          target.prepend(alert);
        }
        timer = setTimeout(load, Math.min(30000, 2500 * 2 ** failures));
      } finally {
        if (valid()) target.removeAttribute('aria-busy');
      }
    };
    if (all) target.append(latest ? progress(latest) : el('p', 'Загружаем рассылки…', 'muted'));
    timer = setTimeout(load, 0);
  }

  function history(latest = null) {
    const host = modal('Мои рассылки');
    $('dialog').scrollTop = 0;
    if (latest) {
      const accepted = el('p', 'Рассылка принята. Можно закрыть окно.', 'na-accepted');
      accepted.setAttribute('role', 'status');
      host.append(accepted);
    }
    host.append(
      el(
        'p',
        'Последние 15 рассылок. Счётчики показывают сохранение сообщений и приём писем сервером. Прочтение здесь не отображается.',
        'muted na-caption',
      ),
    );
    const list = el('div', undefined, 'na-history');
    host.append(list);
    watch(list, true, latest);
    $('dialog-title').focus();
  }

  function toolbar(host) {
    if (!canSend()) return;
    const bar = el('div', undefined, 'na-bar');
    const [check, pageSelect] = choice('Эта страница', '');
    const selected = el('button', '', 'primary');
    selected.type = 'button';
    selected.onclick = () => {
      if (selection.size) compose([...selection.keys()]);
    };
    const clear = button(
      'Снять выбор',
      () => {
        selection.clear();
        sync();
      },
      'na-clear',
    );
    const all = button('Уведомить всех', () => compose([]), 'na-all');
    const recent = button('Мои рассылки', () => history(), 'na-recent');
    all.prepend(bell());
    recent.prepend(adminIcon('history'));
    const running = el('div', undefined, 'na-history');
    const details = el('small', undefined, 'na-outside');
    details.setAttribute('role', 'status');
    const boxes = new Map();
    current = { selected, clear, pageSelect, boxes, running, details };
    pageSelect.onchange = () => {
      if (pageSelect.checked && new Set([...selection.keys(), ...boxes.keys()]).size > limit) {
        sync();
        note('Вся страница не помещается в выбор. Можно выбрать до 1 000 получателей.');
        return;
      }
      for (const [id, box] of boxes) {
        if (pageSelect.checked) selection.set(id, box.value);
        else selection.delete(id);
      }
      sync();
    };
    bar.append(check, selected, clear, all, recent, details);
    host.append(bar, running);
    watch(running);
    sync();
  }
  async function compose(ids, person) {
    if (!canSend()) return;
    if (sending) return note('Подождите подтверждения предыдущей рассылки.');
    const everyone = !ids.length;
    const owner = session;
    const audience = { ids, everyone };
    const version = authEpoch;
    const body = modal(everyone ? 'Уведомить всех' : 'Новое уведомление');
    $('dialog').scrollTop = 0;
    const form = el('form', undefined, 'na-form');
    body.className = 'na-compose';
    const count = el('p', person || 'Проверяем получателей…', 'na-audience');
    count.setAttribute('role', 'status');
    body.append(count);
    if (!everyone && !person) {
      const recipients = el('details', undefined, 'na-recipients');
      const names = ids.map((id) => '@' + selection.get(id)).join(', ');
      recipients.append(el('summary', 'Проверить выбор · ' + fmt(ids.length)), el('p', names));
      body.append(recipients);
    }
    const kind = select(
      form,
      'kind',
      'От кого',
      [
        ['service', 'Сервис Mango'],
        ['team', 'Команда Mango'],
      ],
      'service',
    );
    const content = field(form, 'body', 'Текст уведомления', '', 'textarea');
    content.maxLength = 4000;
    content.rows = 4;
    content.placeholder = 'Что нужно сообщить пользователям?';
    const meter = el('small', '0 / 4 000', 'na-meter');
    const preview = el('div', undefined, 'na-preview');
    const title = el('strong'),
      text = el('p');
    preview.append(el('small', 'Предпросмотр'), title, text);
    const [copy, email] = choice('Также отправить по почте', '');
    email.disabled = true;
    const info = el('small', 'Копия придёт только на подтверждённые адреса.', 'muted');
    const [warning, confirm] = choice(
      'Подтверждаю отправку всем доступным пользователям, независимо от поиска и страницы.',
      'na-warning',
    );
    warning.hidden = !everyone;
    const submit = el('button', 'Отправить', 'primary');
    submit.type = 'submit';
    submit.disabled = true;
    const error = el('div', undefined, 'dialog-error');
    error.setAttribute('role', 'alert');
    let data = null;
    let busy = false;
    const sameLogin = () => version === authEpoch && session === owner && canSend();
    const valid = () => sameLogin() && body.isConnected && $('dialog').open;
    function update() {
      const value = content.value.trim();
      text.textContent = value || 'Здесь появится текст сообщения.';
      title.textContent = from(kind.value);
      meter.textContent = fmt(content.value.length) + ' / 4 000';
      content.readOnly = kind.disabled = busy;
      confirm.disabled = busy || !data?.total;
      email.disabled = busy || !data?.mailReady || !data.verified;
      submit.disabled = busy || !data?.total || !value || (everyone && !confirm.checked);
      submit.textContent = busy
        ? 'Отправляем…'
        : data?.total
          ? 'Отправить · ' + fmt(data.total)
          : 'Отправить';
    }
    async function previewCount(revised = false) {
      data = null;
      confirm.checked = false;
      count.textContent = 'Проверяем получателей…';
      error.textContent = '';
      update();
      try {
        const result = await api(path + '/preview', audience);
        if (!valid()) return;
        data = result;
        if (!data.total) count.textContent = 'Нет доступных получателей';
        else
          count.textContent =
            (person ? person + ' · ' : '') +
            'Получателей ' +
            fmt(data.total) +
            (everyone ? ' · вся аудитория' : '');
        if (!everyone && data.total < ids.length)
          count.textContent += ' · недоступно ' + fmt(ids.length - data.total);
        if (!data.mailReady || !data.verified) email.checked = false;
        info.textContent = !data.mailReady
          ? 'Сначала настройте почту в разделе SMTP.'
          : data.verified
            ? 'Подтверждённых адресов ' + fmt(data.verified) + ' из ' + fmt(data.total)
            : 'У получателей нет подтверждённых адресов.';
        if (revised) error.textContent = 'Состав получателей изменился. Проверьте выбор и отправьте снова.';
        update();
      } catch (e) {
        if (valid()) {
          data = null;
          count.textContent = 'Не удалось проверить получателей';
          error.textContent = e.message;
          error.append(button('Повторить', () => previewCount(revised)));
        }
      }
    }
    const mail = el('div', undefined, 'na-mail');
    mail.append(copy, info);
    form.append(meter, preview, mail, warning, error, submit);
    const edited = (event) => {
      if (event.target !== confirm) confirm.checked = false;
      update();
    };
    form.oninput = edited;
    form.onchange = edited;
    body.append(
      form,
      el(
        'p',
        'Сообщение появится в личном чате и в уведомлениях. Push зависит от разрешений и тихих часов.',
        'muted na-caption',
      ),
    );
    form.onsubmit = async (e) => {
      e.preventDefault();
      if (!valid() || submit.disabled || busy || sending) return;
      const payload = {
        ...audience,
        expected: data.total,
        audienceKey: data.audienceKey,
        confirmAll: confirm.checked,
        kind: kind.value,
        body: content.value.trim(),
        email: email.checked,
      };
      // A retry uses the same identifier even if the preview total changed in the meantime.
      const key = JSON.stringify([[...ids].sort(), payload.kind, payload.body, payload.email]);
      const requestId = retries.get(key) || crypto.randomUUID();
      sending = requestId;
      busy = true;
      error.textContent = '';
      sync();
      update();
      let timeout;
      try {
        const accepted = await Promise.race([
          api(path, { ...payload, requestId }),
          new Promise((_, reject) => {
            timeout = setTimeout(() => reject(new Error('Нет подтверждения от сервера.')), 45000);
          }),
        ]);
        if (!sameLogin()) return;
        if (accepted?.id !== requestId) throw new Error('Сервер не подтвердил номер рассылки.');
        retries.delete(key);
        if (!everyone && !person) for (const id of ids) selection.delete(id);
        if (valid()) history(accepted);
        else {
          note('Рассылка принята. Ход отправки доступен в «Моих рассылках».');
          if (current?.running.isConnected && !$('dialog').open) watch(current.running);
        }
      } catch (e) {
        if (!sameLogin()) return;
        if (!e.status || e.status >= 500) retries.set(key, requestId);
        if (!valid()) {
          note('Рассылка не подтверждена. Проверьте «Мои рассылки» перед повтором.');
          return;
        }
        if (e.status === 409) {
          await previewCount(true);
        } else {
          error.textContent = retries.has(key)
            ? 'Нет подтверждения. Проверьте «Мои рассылки» или повторите отправку с тем же текстом и получателями.'
            : e.message || 'Не удалось подтвердить отправку. Повторите попытку.';
        }
      } finally {
        clearTimeout(timeout);
        busy = false;
        if (sending === requestId) sending = null;
        sync();
        if (valid()) update();
      }
    };
    content.focus({ preventScroll: true });
    update();
    await previewCount();
  }
  document.addEventListener('DOMContentLoaded', () => {
    $('dialog').addEventListener('close', () => {
      if (!$('dialog').open && current?.running.isConnected && canSend()) watch(current.running);
    });
  });
  return { toolbar, addRow, reset, sync };
})();
