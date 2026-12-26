'use strict';

// Created before app.js, mounted after the existing browser / Android session handlers.
const desk = (() => {
  const paths = {
    overview: 'M3 3h7v7H3zM14 3h7v5h-7zM3 14h7v7H3zM14 12h7v9h-7z',
    analytics: 'M4 19V9m8 10V4m8 15v-7',
    users: 'M3 20v-1a6 6 0 0 1 12 0v1M13 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0M16 4a3 3 0 0 1 0 6m2 4q3 1 3 6',
    reports: 'M5 21V4m0 0q4-3 8 0t7 0v10q-3 3-7 0t-8 0',
    support: 'M3 14v-2a9 9 0 1 1 18 0v5q0 4-8 4M3 11h4v7H5q-2 0-2-2zM21 11h-4v6h4',
    calls: 'M4 4l4-1 3 5-3 3q1 3 5 5l3-3 5 3-1 4q-1 3-8-1A20 20 0 0 1 4 4z',
    smtp: 'M3 5h18v14H3zM3 6l9 7 9-7',
    settings: 'M3 6h5m4 0h9M3 12h10m4 0h4M3 18h3m4 0h11M8 4h4v4H8zM13 10h4v4h-4zM6 16h4v4H6z',
    promos: 'M4 12v9h16v-9M2 7h20v5H2zM12 7v14M12 7Q9 0 6 3T12 7Q15 0 18 3T12 7',
    audit: 'M3 11a9 9 0 1 1 2 7M3 5v6h6M12 7v5l4 2',
    search: 'M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0M15 15l6 6',
    menu: 'M3 6h18M3 12h18M3 18h18',
    next: 'M9 6l6 6-6 6',
    refresh: 'M3 10a9 9 0 0 1 16-4l2 3m0-6v6h-6M21 14a9 9 0 0 1-16 4l-2-3m0 6v-6h6',
    logout: 'M11 4H4v16h7m-1-8h11m-4-4 4 4-4 4',
    conversations: 'M18 15H9l-5 4V6q0-2 2-2h12q2 0 2 2v7q0 2-2 2zM8 8h8M8 11h4',
    messages: 'M3 11l18-8-7 18-3-7-8-3zm8 3L21 3',
    tasks: 'M20 11v7a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V7a3 3 0 0 1 3-3h8M8 11l4 4 9-11',
    network: 'M3 3h7v7H3zM14 14h7v7h-7zM10 6h7v8M6 10v7h8',
    server: 'M3 4h18v6H3zM3 14h18v6H3zM7 7h.5M7 17h.5',
    copy: 'M9 9h12v12H9zM5 15H3V3h12v2',
  };
  const roleNames = {
    OWNER: 'Владелец',
    ADMIN: 'Администратор',
    ANALYST: 'Аналитик',
    MODERATOR: 'Модератор',
    BOARD: 'Совет директоров',
    MANAGER: 'Менеджер',
    USER: 'Пользователь',
  };
  const num = (n) => (Number.isFinite(n) ? n.toLocaleString('ru-RU') : '—');
  const fresh = () => ({ filter: 'ALL', q: '', order: 'new' });
  const searches = new Map();
  const counters = {};
  let series = 'messages',
    days = 14;
  let sidebar, toggle, synced, quick, antivirus;
  function svg(tag, attrs) {
    const node = document.createElementNS('http://www.w3.org/2000/svg', tag);
    for (const [name, value] of Object.entries(attrs)) node.setAttribute(name, String(value));
    return node;
  }
  function icon(name) {
    const node = svg('svg', {
      'aria-hidden': true,
      viewBox: '0 0 24 24',
      width: 20,
      height: 20,
      fill: 'none',
      stroke: 'currentColor',
      'stroke-width': 1.7,
      'stroke-linecap': 'round',
      'stroke-linejoin': 'round',
    });
    node.append(svg('path', { d: paths[name] }));
    return node;
  }
  function block(cls, ...children) {
    const box = el('div', undefined, cls);
    box.append(...children);
    return box;
  }
  function setMenu(open) {
    sidebar.classList.toggle('is-open', open);
    toggle.setAttribute('aria-expanded', String(open));
  }
  function go(next, filter) {
    if (!access || !allowedTabs().includes(next)) return;
    if (filter) searches.set(next, { ...fresh(), ...filter });
    setMenu(false);
    tab = next;
    page = 0;
    window.scrollTo(0, 0);
    return render();
  }
  function find() {
    const body = modal('Быстрый переход');
    const input = el('input');
    const users = allowedTabs().includes('users');
    input.type = 'search';
    input.maxLength = 120;
    input.placeholder = users ? 'Раздел, имя или почта' : 'Название раздела';
    input.setAttribute('aria-label', input.placeholder);
    input.autocomplete = 'off';
    const results = block('md-options');
    body.append(input, results);
    function update() {
      const text = input.value.trim();
      results.replaceChildren();
      const option = (key, label, params) => {
        const b = button(
          '',
          () => {
            $('dialog').close();
            return go(key, params);
          },
          'md-option',
        );
        b.append(icon(key), el('span', label), icon('next'));
        results.append(b);
      };
      for (const key of allowedTabs()) {
        const b = sidebar.querySelector('[data-tab="' + key + '"]');
        if ((b.textContent + ' ' + titles[key][0]).toLowerCase().includes(text.toLowerCase()))
          option(key, titles[key][0]);
      }
      if (text && users) option('users', 'Найти пользователя «' + text + '»', { q: text });
      if (!results.childElementCount) results.append(el('p', 'Такого раздела нет', 'muted'));
    }
    input.oninput = update;
    body.addEventListener('keydown', (e) => {
      const entries = [input, ...results.querySelectorAll('button')];
      if (e.key === 'Enter' && e.target === input) {
        e.preventDefault();
        entries[1]?.click();
      }
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault();
        entries[
          (entries.indexOf(e.target) + (e.key === 'ArrowDown' ? 1 : -1) + entries.length) % entries.length
        ].focus();
      }
    });
    update();
    input.focus();
  }
  function init() {
    sidebar = document.querySelector('#workspace .sidebar');
    quick = button('', find, 'md-quick');
    quick.setAttribute('aria-label', 'Быстрый переход');
    quick.append(icon('search'), el('span', 'Поиск'), el('kbd', 'Ctrl K'));
    const brand = sidebar.querySelector('.brand');
    const name = el('span', 'Mango');
    name.append(el('small', 'Messenger'));
    brand.replaceChildren(brand.querySelector('img'), name);
    toggle = button('', () => setMenu(!sidebar.classList.contains('is-open')), 'md-menu');
    toggle.setAttribute('aria-label', 'Меню разделов');
    toggle.setAttribute('aria-controls', 'md-nav');
    toggle.append(icon('menu'));
    setMenu(false);
    brand.append(quick, toggle);
    sidebar.querySelector('.sidebar-caption').remove();
    const nav = sidebar.querySelector('nav');
    nav.id = 'md-nav';
    const buttons = Object.fromEntries([...nav.children].map((b) => [b.dataset.tab, b]));
    nav.replaceChildren();
    for (const [title, keys] of [
      ['Рабочая область', ['overview', 'analytics', 'users', 'reports', 'support']],
      ['Сервис', ['promos', 'calls', 'smtp', 'audit', 'settings']],
    ]) {
      const group = block('md-group', el('div', title, 'md-caption'));
      for (const key of keys) {
        const b = buttons[key];
        const label = { overview: 'Обзор', calls: 'Звонки', smtp: 'Почта и SMTP' }[key] || b.textContent;
        b.replaceChildren(icon(key), el('span', label));
        b.onclick = () => go(key);
        if (['reports', 'support'].includes(key)) {
          const counter = el('span', '', 'md-count');
          counter.hidden = true;
          counters[key] = counter;
          b.append(counter);
        }
        group.append(b);
      }
      nav.append(group);
    }
    const profile = block('md-account', $('account-label'), el('small', '', 'md-role'));
    $('logout').setAttribute('title', 'Выйти из панели');
    $('logout').setAttribute('aria-label', 'Выйти из панели');
    $('logout').replaceChildren(icon('logout'));
    sidebar.querySelector('.sidebar-bottom').prepend(profile);
    const heading = document.querySelector('#workspace .page-header');
    antivirus = heading.querySelector('a');
    antivirus?.remove();
    heading.querySelector('.eyebrow').remove();
    synced = el('span', '', 'md-time');
    const tools = block('md-actions', synced, $('refresh'));
    heading.append(tools);
    $('refresh').replaceChildren(icon('refresh'), el('span', 'Обновить'));
    $('refresh').title = 'Обновить данные';
    $('refresh').setAttribute('aria-label', 'Обновить данные');
    document.addEventListener('keydown', (e) => {
      if (!access || $('workspace').hidden || document.querySelector('dialog[open]')) return;
      if ((e.ctrlKey || e.metaKey) && (e.code === 'KeyK' || e.key.toLowerCase() === 'k')) {
        e.preventDefault();
        find();
      }
      if (e.key === 'Escape' && sidebar.classList.contains('is-open')) {
        setMenu(false);
        toggle.focus();
      }
    });
    titles.overview = ['Обзор', ''];
  }
  function reset() {
    noticeAdmin.reset();
    searches.clear();
    series = 'messages';
    days = 14;
    auditArchived = false;
    serviceRole = 'USER';
    if (!sidebar) return;
    setMenu(false);
    for (const item of Object.values(counters)) {
      item.hidden = true;
      item.textContent = '';
    }
    $('account-label').textContent = '';
    sidebar.querySelector('.md-role').textContent = '';
    $('dialog-title').textContent = '';
    clearTimeout(noticeTimer);
    $('notice').classList.remove('visible');
    $('notice').textContent = '';
    synced.textContent = '';
    $('view').removeAttribute('aria-busy');
    $('refresh').disabled = false;
  }
  function busy() {
    const groupList = sidebar.querySelectorAll('.md-group');
    groupList.forEach((g) => (g.hidden = !g.querySelector('button:not([hidden])')));
    sidebar.querySelector('.md-role').textContent = roleNames[serviceRole] || '';
    $('workspace').dataset.section = tab;
    $('view').setAttribute('aria-busy', 'true');
    $('refresh').disabled = true;
    synced.textContent = 'Обновление…';
    if (tab === 'overview')
      $('page-description').textContent = new Date().toLocaleDateString('ru-RU', {
        weekday: 'long',
        day: 'numeric',
        month: 'long',
        year: 'numeric',
      });
  }
  function done(ok) {
    $('view').setAttribute('aria-busy', 'false');
    $('refresh').disabled = false;
    synced.textContent = ok
      ? 'Обновлено в ' + new Date().toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })
      : 'Нет данных';
  }
  function failure(error) {
    const message =
      error.status === 403
        ? 'Доступ к разделу изменился. Войдите заново.'
        : error.status >= 500
          ? 'Сервис временно недоступен. Повторите запрос позже.'
          : error.message || 'Не удалось получить данные.';
    return block(
      'md-empty',
      el('strong', 'Не удалось загрузить раздел'),
      el('span', message, 'muted'),
      button('Повторить', render),
    );
  }
  function badge(key, n) {
    counters[key].textContent = num(n);
    counters[key].hidden = !n;
  }
  function pending(key, counts) {
    return (counts.OPEN || 0) + (counts[key === 'support' ? 'IN_PROGRESS' : 'REVIEWING'] || 0);
  }
  function heading(name, title) {
    const h = el('h2');
    h.append(icon(name), title);
    return h;
  }
  function queue(d) {
    const card = block('md-panel md-queue', heading('reports', 'В работе'));
    for (const [key, title, subtitle] of [
      ['reports', 'Жалобы', 'На проверке'],
      ['support', 'Поддержка', 'В работе'],
    ]) {
      const counts = d[key];
      const n = pending(key, counts);
      const row = button('', () => go(key, { filter: 'PENDING' }), 'md-work');
      const copy = block(
        'md-row-copy',
        el('strong', title),
        el(
          'small',
          n
            ? 'Новые ' +
                num(counts.OPEN || 0) +
                ' · ' +
                subtitle.toLowerCase() +
                ' ' +
                num(n - (counts.OPEN || 0))
            : 'Нет открытых обращений',
        ),
      );
      row.append(copy, el('b', num(n)), icon('next'));
      card.append(row);
    }
    card.append(el('p', 'Обращения в ожидании ответа пользователя сюда не входят.', 'md-hint'));
    return card;
  }
  function stats(name, title, data) {
    const box = block('md-panel md-stats', heading(name, title));
    const dl = el('dl');
    for (const [label, value] of data) dl.append(block('md-stat', el('dt', label), el('dd', value)));
    box.append(dl);
    return box;
  }
  function community(d) {
    return stats('network', 'Сообщества', [
      ['Серверы', num(d.spaces)],
      ['Каналы', num(d.channels)],
      ['Из них форумы', num(d.forums)],
      ['Сейчас в голосовых каналах', num(d.voice)],
    ]);
  }
  function uptime(seconds) {
    if (!Number.isFinite(seconds)) return '—';
    const hours = Math.floor(seconds / 3600);
    return [
      hours >= 24 ? Math.floor(hours / 24) + ' дн.' : '',
      hours ? (hours % 24) + ' ч' : '',
      Math.floor((seconds % 3600) / 60) + ' мин',
    ]
      .filter(Boolean)
      .join(' ');
  }
  function system(d) {
    const card = stats('server', 'Состояние системы', [
      ['PostgreSQL', d.database === 'ready' ? 'Доступна' : 'Ошибка'],
      ['Время работы', uptime(d.uptimeSeconds)],
      [
        'Свободно на диске',
        Number.isFinite(d.freeStorageBytes)
          ? (d.freeStorageBytes / 1073741824).toLocaleString('ru-RU', { maximumFractionDigits: 1 }) + ' ГБ'
          : '—',
      ],
      ['Лимит файла', num(d.maxUploadMb) + ' МБ'],
    ]);
    const details = el('details');
    details.append(el('summary', 'Конфигурация и показатели'));
    for (const [key, val] of [
      ['Среда', d.environment],
      ['Redis', d.redisConfigured ? 'Настроен' : 'Отключён'],
      ['Firebase', d.firebaseConfigured ? 'Настроен' : 'Нет ключа'],
      ['Блокировки', num(d.user_blocks)],
      ['Всего жалоб', num(d.user_reports)],
    ]) {
      details.append(block('md-pair', el('span', key), el('strong', val)));
    }
    if (allowedTabs().includes('settings') && antivirus) details.append(antivirus);
    card.append(details);
    return card;
  }
  async function overview(v, generation) {
    const [d, extra] = await Promise.all([
      api('/admin/overview'),
      api('/admin/desk').catch((error) => {
        if (error.status === 403) throw error;
        return null;
      }),
    ]);
    if (!access || loading !== generation) return;
    if (extra && serviceRole !== extra.role) {
      serviceRole = extra.role;
      updateRoleTabs();
      busy();
      noticeAdmin.reset();
      searches.clear();
      for (const key in counters) badge(key, 0);
    }
    const totals = block('md-kpis');
    for (const [key, title] of [
      ['users', 'Пользователи'],
      ['conversations', 'Чаты'],
      ['messages', 'Сообщения'],
      ['tasks', 'Задачи'],
    ]) {
      const item = block(
        'md-kpi',
        block('md-emblem', icon(key)),
        block('md-numbers', el('span', title), el('strong', num(d[key]))),
      );
      totals.append(item);
    }
    v.append(totals);
    const bottom = block('md-bottom');
    if (extra) {
      const trend = extra.daily?.length && allowedTabs().includes('analytics');
      const cases = extra.reports && extra.support && allowedTabs().includes('reports');
      const group = community(extra.community);
      if (cases) for (const k of ['reports', 'support']) badge(k, pending(k, extra[k]));
      if (trend || cases) {
        const focus = block('md-focus' + (trend ? '' : ' md-even'));
        if (trend) focus.append(chart(extra.daily));
        if (cases) focus.append(queue(extra));
        if (!trend || !cases) focus.append(group);
        else bottom.append(group);
        v.append(focus);
      } else bottom.append(group);
    } else {
      for (const key in counters) badge(key, 0);
      v.append(
        block(
          'md-partial',
          el('span', 'Подробная статистика временно недоступна.'),
          button('Повторить', render),
        ),
      );
    }
    bottom.prepend(system(d));
    v.append(bottom);
    if (allowedTabs().includes('settings')) {
      const guide = el('details', undefined, 'md-guide');
      guide.append(el('summary', 'Быстрая настройка Messenger'));
      setupGuide(guide);
      v.append(guide);
    }
  }

  function dropdown(label, opts, value) {
    const node = el('select');
    node.setAttribute('aria-label', label);
    for (const [key, text] of Object.entries(opts)) {
      const opt = el('option', text);
      opt.value = key;
      node.append(opt);
    }
    node.value = value;
    return node;
  }
  function chart(data) {
    const card = block('md-panel md-chart');
    const period = dropdown('Период графика', { 7: '7 дней', 14: '14 дней' }, String(days));
    const head = block('md-head', heading('analytics', 'Активность'), period);
    const buttons = block('md-series');
    const graph = block('md-graph');
    const details = el('output');
    const label = el('span', 'UTC');
    const footer = block('md-chart-foot', details, label);
    card.append(head, buttons, graph, footer);
    const options = { messages: 'Сообщения', active: 'Отправители', users: 'Регистрации', tasks: 'Задачи' };
    for (const [key, text] of Object.entries(options)) {
      const choice = el('button', text);
      choice.type = 'button';
      choice.dataset.series = key;
      choice.onclick = () => {
        series = key;
        draw();
      };
      buttons.append(choice);
    }
    function draw() {
      for (const choice of buttons.children)
        choice.setAttribute('aria-pressed', String(choice.dataset.series === series));
      const rows = data.slice(-days);
      const max = Math.max(1, ...rows.map((row) => row[series]));
      const step = Math.max(1, 10 ** (Math.floor(Math.log10(max)) - 1));
      const ceiling = Math.ceil(max / (4 * step)) * 4 * step;
      const axis = block('md-axis'),
        ticks = block('md-ticks');
      const plot = svg('svg', { viewBox: '0 0 600 156', preserveAspectRatio: 'none', 'aria-hidden': true });
      const gradient = svg('linearGradient', { id: 'md-fill', x2: 0, y2: 1 });
      for (const [offset, opacity] of [
        ['0%', 0.29],
        ['100%', 0.015],
      ])
        gradient.append(svg('stop', { offset, 'stop-color': 'currentColor', 'stop-opacity': opacity }));
      plot.append(gradient);
      for (let i = 0; i < 5; i++) {
        const y = i * 39;
        const tick = (ceiling * (4 - i)) / 4;
        const t = el(
          'span',
          tick >= 10000 ? tick.toLocaleString('ru-RU', { notation: 'compact' }) : num(tick),
        );
        axis.append(t);
        plot.append(
          svg('path', { d: 'M0 ' + y + ' H600', class: 'md-line', 'vector-effect': 'non-scaling-stroke' }),
        );
      }
      const short = (date) => date.slice(8, 10) + '.' + date.slice(5, 7);
      const points = rows.map((row, i) => [(i * 600) / (rows.length - 1), 156 * (1 - row[series] / ceiling)]);
      for (let i = 0; i < 5; i++) {
        const index = Math.round((i * (rows.length - 1)) / 4);
        const mark = el('span', short(rows[index].date));
        mark.style.left = (100 * index) / (rows.length - 1) + '%';
        ticks.append(mark);
      }
      // Straight segments avoid implying unobserved peaks between daily counts.
      const line = 'M' + points.map((p) => p.join(' ')).join(' L');
      plot.append(
        svg('path', { d: line + ' V156 H0 Z', fill: 'url(#md-fill)' }),
        svg('path', {
          d: line,
          stroke: 'currentColor',
          fill: 'none',
          'stroke-width': 2.7,
          'stroke-linejoin': 'round',
          'stroke-linecap': 'round',
          'vector-effect': 'non-scaling-stroke',
        }),
      );
      const cursor = svg('path', { stroke: 'currentColor', 'stroke-dasharray': '4 4', opacity: 0.6 });
      plot.append(cursor);
      const control = el('input');
      control.type = 'range';
      control.min = 0;
      control.max = rows.length - 1;
      control.step = 1;
      control.setAttribute('aria-label', options[series] + ' по дням UTC');
      const area = block('md-area', plot, control);
      const dot = el('span', undefined, 'md-point');
      area.append(dot);
      function pick(i) {
        const [x, y] = points[i],
          row = rows[i];
        const stamp = new Date(row.date + 'T00:00:00Z').toLocaleDateString('ru-RU', {
          day: 'numeric',
          month: 'long',
          timeZone: 'UTC',
        });
        cursor.setAttribute('d', 'M' + x + ' 0V156');
        dot.style.left = x / 6 + '%';
        dot.style.top = y / 1.56 + '%';
        details.replaceChildren(
          el('span', stamp + ' · ' + options[series].toLowerCase() + ' '),
          el('strong', num(row[series])),
        );
        control.value = i;
        control.setAttribute('aria-valuetext', details.textContent);
      }
      graph.replaceChildren(axis, area, ticks);
      control.oninput = () => pick(Number(control.value));
      control.onpointermove = (e) => {
        if (e.pointerType === 'mouse') {
          const rect = area.getBoundingClientRect();
          pick(
            Math.max(
              0,
              Math.min(
                rows.length - 1,
                Math.round(((e.clientX - rect.left) / rect.width) * (rows.length - 1)),
              ),
            ),
          );
        }
      };
      pick(rows.length - 1);
    }
    period.onchange = () => {
      days = Number(period.value);
      draw();
    };
    draw();
    return card;
  }

  const accounts = {
    ALL: 'Все пользователи',
    ACTIVE: 'Подтверждённые',
    BLOCKED: 'Заблокированные',
    UNVERIFIED: 'Без подтверждения',
    STAFF: 'Сотрудники',
    PREMIUM: 'Premium',
  };
  function filters(key, state) {
    const users = key === 'users';
    const form = el('form', undefined, 'md-filters');
    const input = el('input');
    input.type = 'search';
    input.value = state.q;
    input.maxLength = 120;
    input.autocomplete = 'off';
    input.placeholder = {
      users: 'Имя, @логин, почта или ID',
      reports: 'Причина, @логин или ID',
      support: 'Тема, @логин или ID',
    }[key];
    input.setAttribute('aria-label', input.placeholder);
    const search = el('label', undefined, 'md-input');
    search.append(icon('search'), input);
    const statusesForView = key === 'reports' ? statuses : ticketStatuses;
    const filter = dropdown(
      users ? 'Группа пользователей' : 'Статус',
      users ? accounts : { ALL: 'Все статусы', PENDING: 'В очереди', ...statusesForView },
      state.filter,
    );
    const order = dropdown('Порядок записей', { new: 'Сначала новые', old: 'Сначала старые' }, state.order);
    const submit = el('button', 'Найти', 'primary');
    submit.type = 'submit';
    const reset = button('Сбросить', () => go(key, {}), 'md-reset');
    const apply = () => go(key, { q: input.value.trim(), filter: filter.value, order: order.value });
    filter.onchange = order.onchange = apply;
    form.onsubmit = (e) => {
      e.preventDefault();
      apply();
    };
    form.append(search, filter, order, submit, reset);
    return form;
  }
  function stateTag(text, tone) {
    return el('span', text, 'md-tag ' + (tone || ''));
  }
  function time(value) {
    const stamp = new Date(value);
    return el(
      'time',
      stamp.toLocaleString('ru-RU', {
        day: '2-digit',
        month: 'short',
        year: 'numeric',
        hour: '2-digit',
        minute: '2-digit',
      }),
    );
  }
  async function openUser(id) {
    const version = loading;
    const u = await api('/admin/users/' + encodeURIComponent(id));
    if (version === loading && access && allowedTabs().includes('users')) userDialog(u);
  }
  function handle(id, name, caption) {
    const who = button(name ? '@' + name : id, () => openUser(id), 'md-link');
    who.setAttribute('aria-label', caption + ' ' + (name ? '@' + name : id));
    return who;
  }
  function userRow(u) {
    const copy = block('md-id', el('strong', u.name), el('small', '@' + u.username), el('small', u.email));
    const initial = Array.from(u.name || u.username || '?')[0].toUpperCase();
    const name = block('md-identity', el('span', initial, 'md-avatar'), copy);
    const status = block(
      'md-id',
      stateTag(
        u.blocked ? 'Заблокирован' : u.verified ? 'Подтверждён' : 'Без подтверждения',
        u.blocked ? 'danger' : u.verified ? 'ok' : 'pending',
      ),
      el('small', roleNames[u.role] || u.role),
    );
    const balance = block(
      'md-id',
      el('strong', num(u.points)),
      el(
        'small',
        !(u.subscriptionUntil && new Date(u.subscriptionUntil) > new Date())
          ? 'Без Premium'
          : 'Premium · ' + subscription(u.subscriptionUntil),
      ),
    );
    const action = button('Управлять', () => openUser(u.id), 'md-open');
    return [name, status, balance, time(u.createdAt), noticeAdmin.addRow(u, name, action)];
  }
  function review(x) {
    const body = modal('Рассмотрение жалобы');
    body.append(el('p', x.reason, 'md-reason'), el('small', date(x.createdAt), 'muted'));
    const form = el('form');
    select(form, 'status', 'Статус', Object.entries(statuses), x.status);
    field(form, 'resolution', 'Решение / комментарий', x.resolution, 'textarea').maxLength = 2000;
    formSubmit(form, 'Сохранить решение', async (data) => {
      await api('/admin/reports/' + x.id, data);
      if (!form.isConnected || !access) return;
      $('dialog').close();
      note('Решение сохранено');
      await render();
    });
    body.append(form);
  }
  function caseRow(x, reports) {
    const label = (reports ? statuses : ticketStatuses)[x.status] || x.status;
    const tag = stateTag(
      label,
      { OPEN: 'pending', REVIEWING: 'blue', IN_PROGRESS: 'blue', RESOLVED: 'ok', CLOSED: 'ok' }[x.status],
    );
    if (!reports)
      return [
        el('strong', x.subject),
        handle(x.userId, x.author, 'Автор'),
        tag,
        time(x.updatedAt),
        button('Открыть', () => supportDialog(x), 'md-open'),
      ];
    const parties = block('md-id');
    for (const [caption, id, name] of [
      ['От', x.reporter_id, x.author],
      ['На', x.target_id, x.target],
    ]) {
      parties.append(block('md-party', el('small', caption), handle(id, name, caption)));
    }
    const reason = el('span', x.reason, 'md-ellipsis');
    return [reason, parties, tag, time(x.createdAt), button('Рассмотреть', () => review(x), 'md-open')];
  }
  function pages(hasMore, count) {
    const actions = el('div', undefined, 'md-pages');
    const previous = button('Назад', () => {
      page--;
      window.scrollTo(0, 0);
      return render();
    });
    const next = button('Далее', () => {
      page++;
      window.scrollTo(0, 0);
      return render();
    });
    previous.disabled = page === 0;
    next.disabled = !hasMore || page >= 20000;
    const range = count ? page * 50 + 1 + '–' + (page * 50 + count) : 'Нет записей';
    actions.append(el('span', range, 'muted'), previous, el('span', 'Стр. ' + (page + 1)), next);
    return actions;
  }
  async function list(v, generation) {
    const key = tab;
    const state = searches.get(key) || fresh();
    const data = await api('/admin/desk/' + key, {
      ...state,
      q: state.q.replace(/^@(?=.)/, ''),
      offset: page * 50,
    });
    if (generation !== loading || !access) return;
    const users = key === 'users';
    const reports = key === 'reports';
    v.classList.add('md-list');
    v.append(filters(key, state));
    if (users) noticeAdmin.toolbar(v);
    if (data.counts) {
      badge(key, pending(key, data.counts));
      const summary = block('md-summary', el('span', 'Во всей очереди'));
      for (const [id, title] of Object.entries(reports ? statuses : ticketStatuses)) {
        const item = button(title + ' ' + num(data.counts[id] || 0), () =>
          go(key, { ...state, q: '', filter: id }),
        );
        item.setAttribute('aria-pressed', String(state.filter === id));
        summary.append(item);
      }
      v.append(summary);
    }
    if (data.items.length) {
      const columns = users
        ? ['Пользователь', 'Доступ', 'Баллы и подписка', 'Регистрация', '']
        : [
            reports ? 'Причина' : 'Тема',
            reports ? 'Участники' : 'Автор',
            'Статус',
            reports ? 'Создана' : 'Обновлено',
            '',
          ];
      const grid = table(
        columns,
        data.items.map((item) => (users ? userRow(item) : caseRow(item, reports))),
      );
      for (const row of grid.querySelectorAll('tbody tr')) {
        [...row.cells].forEach((cell, i) => {
          cell.dataset.title = columns[i];
        });
      }
      v.append(grid);
    } else {
      v.append(
        block(
          'md-empty',
          icon('search'),
          el('strong', 'Записей не найдено'),
          el('span', 'Измените запрос или выберите другой фильтр.', 'muted'),
          button('Показать всё', () => go(key, {})),
        ),
      );
    }
    if (users) noticeAdmin.sync();
    if (page || data.hasMore) v.append(pages(data.hasMore, data.items.length));
  }
  function profile(u) {
    const row = block('md-profile', el('small', 'Регистрация · ' + date(u.createdAt)), el('code', u.id));
    if (navigator.clipboard?.writeText) {
      const copy = button('', async () => {
        await navigator.clipboard.writeText(u.id);
        note('ID скопирован');
      });
      copy.title = 'Скопировать ID';
      copy.setAttribute('aria-label', copy.title);
      copy.append(icon('copy'));
      row.append(copy);
    }
    return row;
  }
  return { init, reset, busy, done, failure, overview, list, profile };
})();
