'use strict';

// Selection lives only in this signed-in workspace. Delivery progress always comes from the server.
const noticeAdmin = (() => {
  const selection = new Set();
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
    selection.clear();
    current = null;
    revision++;
  }
  function sync() {
    if (!current) return;
    const { selected, clear, boxes, pageSelect } = current;
    selected.disabled = !selection.size;
    selected.textContent = selection.size
      ? 'Отправить выбранным · ' + fmt(selection.size)
      : 'Отправить выбранным';
    clear.hidden = !selection.size;
    for (const [id, box] of boxes) box.checked = selection.has(id);
    const n = [...boxes.values()].filter((b) => b.checked).length;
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
    if (!canSend() || !current || user.blocked || user.official) return manage;
    const box = el('input', undefined, 'na-select');
    box.type = 'checkbox';
    box.setAttribute('aria-label', 'Выбрать @' + user.username);
    box.onchange = () => {
      if (box.checked && selection.size >= 1000) {
        box.checked = false;
        note('Можно выбрать до 1000 получателей.');
        return;
      }
      if (box.checked) selection.add(user.id);
      else selection.delete(user.id);
      sync();
    };
    current.boxes.set(user.id, box);
    identity.prepend(box);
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
    const n = batch.saved + batch.skipped;
    const state = batch.stopped
      ? 'Остановлена'
      : n < batch.total
        ? 'Отправляется'
        : batch.awaiting
          ? 'Письма в очереди'
          : 'Завершена';
    const meter = el('progress');
    meter.max = batch.total;
    meter.value = n;
    meter.setAttribute('aria-label', 'Обработано получателей');
    row.append(
      el('strong', state + ' · ' + from(batch.kind)),
      el('small', date(batch.createdAt)),
      meter,
      el(
        'span',
        'Сохранено ' + fmt(batch.saved) + ' из ' + fmt(batch.total) + ' · пропущено ' + fmt(batch.skipped),
      ),
    );
    if (batch.email)
      row.append(
        el(
          'span',
          'SMTP принял ' +
            fmt(batch.mailed) +
            ' · в очереди ' +
            fmt(batch.awaiting) +
            ' · пропущено ' +
            fmt(batch.omitted) +
            ' · ошибок ' +
            fmt(batch.failed),
        ),
      );
    return row;
  }
  function watch(target, all = false) {
    const run = ++revision;
    clearTimeout(timer);
    const valid = () => canSend() && run === revision && target.isConnected && (!all || $('dialog').open);
    const load = async () => {
      if (!valid()) return;
      try {
        const list = await api(path);
        if (!valid()) return;
        const active = list.filter((x) => x.saved + x.skipped < x.total || x.awaiting);
        target.replaceChildren(...(all ? list : active.slice(0, 2)).map(progress));
        if (all && !list.length) target.append(el('p', 'Вы ещё не запускали рассылки.', 'muted'));
        if (active.length) timer = setTimeout(load, 2300);
      } catch {
        if (valid()) target.replaceChildren(button('Повторить загрузку рассылок', load));
      }
    };
    timer = setTimeout(load, 0);
  }
  function history() {
    const host = modal('Мои рассылки');
    host.append(
      el(
        'p',
        'Последние 15 рассылок. Сохранение в Messenger и приём письма почтовым сервером не подтверждают прочтение.',
        'muted',
      ),
    );
    const list = el('div', undefined, 'na-history');
    host.append(list);
    watch(list, true);
  }
  function toolbar(host) {
    if (!canSend()) return;
    const bar = el('div', undefined, 'na-bar');
    const [check, pageSelect] = choice('Эта страница', '');
    const selected = button('', () => compose([...selection]), 'primary');
    const clear = button(
      'Снять выбор',
      () => {
        selection.clear();
        sync();
      },
      'na-clear',
    );
    const all = button('Уведомить всех', () => compose([]), 'na-all');
    const recent = button('Мои рассылки', history);
    all.prepend(bell());
    const running = el('div', undefined, 'na-history');
    current = { selected, clear, pageSelect, boxes: new Map(), running };
    pageSelect.onchange = () => {
      for (const id of current.boxes.keys()) {
        if (!pageSelect.checked) selection.delete(id);
        else if (selection.size < 1000) selection.add(id);
        else {
          note('Можно выбрать до 1000 получателей.');
          break;
        }
      }
      sync();
    };
    bar.append(check, selected, clear, all, recent);
    host.append(bar, running);
    watch(running);
    sync();
  }
  async function compose(ids, person) {
    if (!canSend()) return;
    const everyone = !ids.length;
    const audience = { ids, everyone };
    const version = authEpoch;
    const body = modal(everyone ? 'Уведомить всех' : 'Новое уведомление');
    const form = el('form', undefined, 'na-form');
    const count = el('p', person || 'Проверяем получателей…', 'na-audience');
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
    let data = null,
      busy = false,
      last = '',
      requestId = '';
    const valid = () => version === authEpoch && body.isConnected && $('dialog').open && canSend();
    function update() {
      const value = content.value.trim();
      text.textContent = value || 'Здесь появится текст сообщения.';
      title.textContent = from(kind.value);
      meter.textContent = fmt(content.value.length) + ' / 4 000';
      submit.disabled = busy || !data?.total || !value || (everyone && !confirm.checked);
      submit.textContent = busy ? 'Отправляем…' : data ? 'Отправить · ' + fmt(data.total) : 'Отправить';
    }
    async function previewCount() {
      data = null;
      confirm.checked = false;
      error.textContent = '';
      update();
      try {
        const result = await api(path + '/preview', audience);
        if (!valid()) return;
        data = result;
        count.textContent =
          (person ? person + ' · ' : '') +
          'Получателей ' +
          fmt(data.total) +
          (everyone ? ' · вся аудитория' : '');
        if (!everyone && data.total < ids.length)
          count.textContent += ' · недоступно ' + fmt(ids.length - data.total);
        email.disabled = !data.mailReady || !data.verified;
        if (email.disabled) email.checked = false;
        info.textContent = data.mailReady
          ? 'Подтверждённых адресов ' + fmt(data.verified)
          : 'Сначала настройте почту в разделе SMTP.';
        update();
      } catch (e) {
        if (valid()) {
          error.textContent = e.message;
          error.append(button('Повторить', previewCount));
        }
      }
    }
    form.append(meter, preview, copy, info, warning, error, submit);
    form.oninput = update;
    form.onchange = update;
    body.append(count, form);
    body.append(
      el(
        'p',
        'В личном чате и в уведомлениях появится сообщение. Push зависит от разрешений и тихих часов.',
        'muted small',
      ),
    );
    form.onsubmit = async (e) => {
      e.preventDefault();
      if (!valid() || submit.disabled || busy) return;
      const payload = {
        ...audience,
        expected: data.total,
        confirmAll: confirm.checked,
        kind: kind.value,
        body: content.value.trim(),
        email: email.checked,
      };
      const key = JSON.stringify(payload);
      if (last !== key) {
        requestId = crypto.randomUUID();
        last = key;
      }
      busy = true;
      error.textContent = '';
      update();
      try {
        await api(path, { ...payload, requestId });
        if (version !== authEpoch) return;
        if (!everyone) for (const id of ids) selection.delete(id);
        sync();
        if (valid()) {
          history();
          note('Рассылка принята');
        } else if (current?.running.isConnected) watch(current.running);
      } catch (e) {
        if (!valid()) return;
        if (e.status === 409) {
          await previewCount();
          error.textContent = 'Получатели изменились. Проверьте количество перед отправкой.';
        } else error.textContent = e.message || 'Не удалось подтвердить отправку. Повторите попытку.';
      } finally {
        busy = false;
        update();
      }
    };
    content.focus();
    update();
    await previewCount();
  }
  document.addEventListener('DOMContentLoaded', () => {
    $('dialog').addEventListener('close', () => {
      if (current?.running.isConnected && canSend()) watch(current.running);
    });
  });
  return { toolbar, addRow, reset, sync };
})();
