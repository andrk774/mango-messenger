// Servers run in the current product session. No access tokens or SDP in browser storage.
const icons = {
  hash: 'M10 3 6 21M18 3l-4 18M4 9h17M3 15h17',
  cloud: 'M7 18H6a4 4 0 1 1 .4-8A6 6 0 0 1 18 9a4.5 4.5 0 1 1 .5 9H17M12 20V10m-4 4 4-4 4 4',
  forum: 'M4 4h16v12H9l-5 4zM8 8h8m-8 4h5',
  voice: 'M3 9v6h4l5 4V5L7 9ZM16 8q4 4 0 8m3-11q7 7 0 14',
  close: 'M6 6l12 12M6 18 18 6',
  add: 'M5 12h14M12 5v14',
  back: 'm14 5-7 7 7 7',
  menu: 'M4 6h16M4 12h16M4 18h16',
  screen: 'M3 4h18v13H3zM8 21h8M12 17v4',
  mail: 'M3 5h18v14H3zM3 6l9 7 9-7',
  send: 'm3 4 18 8-18 8 4-8zM7 12h9',
  people: 'M15 21v-2q0-4-6-4t-6 4v2M9 4a4 4 0 1 0 .01 0M16 5q6 3 0 7m1 3q5 1 4 6',
  settings: 'M4 7h5m5 0h6M4 17h9m5 0h2M9 5h5v4H9zM13 15h5v4h-5z',
  home: 'M3 11l9-8 9 8v10h-6v-7H9v7H3z',
  check: 'm4 12 5 5L20 6',
};
function icon(k) {
  const ns = 'http://www.w3.org/2000/svg',
    svg = document.createElementNS(ns, 'svg'),
    p = document.createElementNS(ns, 'path');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  p.setAttribute('d', icons[k]);
  svg.append(p);
  return svg;
}
function el(tag, cls, ...children) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  e.append(...children.filter((x) => x !== null && x !== undefined && x !== false));
  return e;
}
const box = (cls, ...items) => el('div', cls, ...items),
  hint = (t) => el('p', 'hint', t);
const title = (t) => el('h2', '', t),
  label = (t) => el('span', 'label', t);
const tags = { question: 'Вопрос', discussion: 'Обсуждение', idea: 'Идея' };
const kinds = { chat: 'Чат', forum: 'Форум', voice: 'Голосовая комната' };
function pretty(date) {
  return new Date(date).toLocaleString('ru-RU', {
    day: 'numeric',
    month: 'short',
    hour: '2-digit',
    minute: '2-digit',
  });
}
// Requests are plain text. Reveal invisible direction overrides instead of applying them.
function plainRequest(text) {
  return String(text || '').replace(/[\u061c\u200b-\u200f\u202a-\u202e\u2060-\u206f\ufeff]/gu,
    ch => '[U+' + ch.codePointAt(0).toString(16).toUpperCase().padStart(4, '0') + ']');
}
const reasons = ['Спам', 'Незнакомый профиль', 'Подозрительная ссылка', 'Похожее имя'];
function privateReasons(account) {
  const key = 'mango.inbox.reasons.v1.' + account;
  const read = () => {
    if (!account) return [];
    try {
      const rows = JSON.parse(localStorage.getItem(key));
      return Array.isArray(rows) ? rows.filter(x => typeof x?.name === 'string' && reasons.includes(x.reason)).slice(0, 30) : [];
    } catch { return []; }
  };
  return {
    read,
    clear: () => localStorage.removeItem(key),
    add(name, reason) {
      if (!account || !reasons.includes(reason)) return;
      const rows = read().filter(x => x.name !== name);
      rows.unshift({name, reason});
      localStorage.setItem(key, JSON.stringify(rows.slice(0, 30)));
    },
  };
}
function field(name, caption, extra = {}) {
  const input = el(extra.options ? 'select' : extra.long ? 'textarea' : 'input');
  if (extra.options)
    for (const [value, name] of Object.entries(extra.options)) input.append(new Option(name, value));
  const check = extra.type === 'checkbox';
  if (check) {
    input.type = 'checkbox';
    input.checked = !!extra.value;
  } else {
    input.value = extra.value ?? '';
    input.placeholder = extra.hint || '';
    input.required = !extra.optional;
    if (!extra.options) input.maxLength = extra.max || 64;
  }
  input.name = name;
  return el(
    'label',
    check ? 'check' : 'field',
    check ? input : el('span', '', caption),
    check ? caption : input,
  );
}
function messageText(text) {
  if (!window.mangoCloudBox || !text) return el('p', 'copy', text);
  const body = el('p', 'copy');
  for (const part of text.split(/(\s+)/)) {
    if (!window.mangoCloudBox.isLink(part)) {
      body.append(part);
      continue;
    }
    const link = el('a', 'link', part);
    link.href = part;
    link.target = '_blank';
    link.rel = 'noopener noreferrer';
    body.append(link);
  }
  return body;
}
let instance;
export async function openSpaces(opt) {
  if (instance?.isConnected || !opt.valid()) return;
  const modal = el('dialog');
  instance = modal;
  modal.setAttribute('aria-label', 'Серверы и запросы');
  const host = box('');
  modal.append(host);
  const ui = host.attachShadow({ mode: 'open' }),
    css = el('link');
  css.rel = 'stylesheet';
  css.href = opt.css;
  const frame = box('privateSpaceRoot ' + (opt.name === 'Mango' ? 'mango' : 'social'));
  const nav = el('aside', ''),
    main = el('main', ''),
    alerts = box('alert'),
    stage = box('stage');
  alerts.setAttribute('role', 'status');
  alerts.hidden = true;
  stage.hidden = true;
  const header = el('header', ''),
    body = box('view');
  ui.append(css, frame);
  main.append(header, stage, body);
  frame.append(nav, main, alerts);
  document.body.append(modal);
  // Use a small external style sheet for the native dialog as well as its shadow content.
  const shell = el('link');
  shell.rel = 'stylesheet';
  shell.href = opt.css;
  modal.id = 'community-spaces';
  document.head.append(shell);
  modal.showModal();
  let home,
    srv,
    ch,
    topic = 0,
    page = 'home',
    q = '',
    filter = '',
    rev = 0,
    noticeTimer,
    voice,
    privateVoice = false,
    feedTimer,
    disposed = false,
    lastNav = '';
  let drafts = new Map();
  const valid = () => !disposed && modal.open && opt.valid();
  function notice(text) {
    alerts.textContent = text;
    alerts.hidden = false;
    clearTimeout(noticeTimer);
    noticeTimer = setTimeout(() => (alerts.hidden = true), 5000);
  }
  function fail(err) {
    if (valid()) notice(err?.message || 'Не удалось подключиться');
  }
  function guard(fn) {
    return async () => {
      try {
        await fn();
      } catch (e) {
        fail(e);
      }
    };
  }
  function btn(text, fn, cls = '', sym) {
    const b = el('button', cls, sym && icon(sym), el('span', '', text));
    b.type = 'button';
    b.title = text;
    if (cls.split(' ').includes('icon') || cls.includes('server ')) b.setAttribute('aria-label', text);
    b.onclick = async () => {
      if (b.disabled) return;
      b.disabled = true;
      try {
        await fn();
      } catch (e) {
        fail(e);
      } finally {
        b.disabled = false;
      }
    };
    return b;
  }
  const small = (name, sym, fn, cls = '') => btn(name, fn, 'icon ' + cls, sym);
  function form(items, caption, fn, cls = 'form') {
    const ok = el('button', 'primary', caption),
      f = el('form', cls, ...items, ok);
    f.onsubmit = async (e) => {
      e.preventDefault();
      if (ok.disabled) return;
      ok.disabled = true;
      const data = Object.fromEntries(new FormData(f));
      for (const c of f.querySelectorAll('[type=checkbox]')) data[c.name] = c.checked;
      try {
        await fn(data, f);
      } catch (err) {
        fail(err);
      } finally {
        ok.disabled = false;
      }
    };
    return f;
  }
  async function request(p) {
    if (!valid()) throw Error('Сеанс закрыт');
    const result = await opt.request(p);
    if (!valid()) throw Error('Сеанс закрыт');
    return result;
  }
  function run(op, data = {}) {
    return request({ op, sid: srv?.id, ch: ch?.id, ...data });
  }
  function stop() {
    if (!voice) return;
    const previous = voice;
    voice = null;
    previous.stop();
    stage.hidden = true;
    stage.replaceChildren();
  }
  function cleanup() {
    if (disposed) return;
    stop();
    disposed = true;
    ++rev;
    clearInterval(loop);
    clearInterval(watch);
    clearTimeout(noticeTimer);
    clearTimeout(feedTimer);
    window.removeEventListener('pagehide', close);
    window.removeEventListener('spaces-signout', close);
    modal.remove();
    shell.remove();
    drafts.clear();
    if (instance === modal) instance = null;
  }
  function close() {
    if (modal.open) modal.close();
    cleanup();
  }
  modal.addEventListener('close', cleanup);
  window.addEventListener('spaces-signout', close);
  window.addEventListener('pagehide', close);
  const watch = setInterval(() => {
    if (!valid()) close();
  }, 900);
  function head(name, sub, ...tools) {
    header.replaceChildren(
      small('Навигация', 'menu', () => frame.classList.toggle('open'), 'mobile'),
      box('heading', el('strong', '', name), el('span', '', sub)),
      ...tools.filter(Boolean),
      small('Закрыть', 'close', close),
    );
  }
  function setPage(next) {
    ++rev;
    frame.classList.remove('open');
    clearTimeout(feedTimer);
    page = next;
    body.className = 'view';
    body.replaceChildren();
    body.scrollTop = 0;
    lastNav = '';
    drawNav();
    return rev;
  }
  async function loadHome() {
    const v = rev,
      data = await run('home');
    if (rev !== v) return false;
    home = data;
    lastNav = '';
    drawNav();
    return true;
  }
  function drawNav() {
    if (!home) return;
    const key = JSON.stringify([
      page,
      srv?.id,
      srv?.channels,
      srv?.topics,
      ch?.id,
      home.spaces,
      home.inbox.length,
    ]);
    if (key === lastNav) return;
    lastNav = key;
    const rail = box('rail', btn('Серверы', landing, 'top ' + (!srv ? 'selected' : ''), 'home'));
    for (const x of home.spaces) {
      const b = btn(x.title, () => enter(x.id), 'server ' + (srv?.id === x.id ? 'selected' : ''));
      b.prepend(el('b', 'avatar', Array.from(x.title)[0].toUpperCase()));
      rail.append(b);
    }
    rail.append(btn('Добавить сервер', landing, 'top', 'add'));
    const list = box('navlist');
    if (srv) {
      list.append(
        box(
          'row',
          el('strong', 'grow', srv.title),
          small('Участники', 'people', members),
          srv.owner && small('Управление', 'settings', settings),
        ),
      );
      if (srv.owner) list.append(btn('Добавить канал', () => makeChannel(), 'soft', 'add'));
      const groups = [...new Set(srv.channels.map((x) => x.group))];
      groups.sort((a, b) => Number(srv.topics.includes(b)) - Number(srv.topics.includes(a)));
      for (const g of groups) {
        list.append(label((srv.topics.includes(g) ? '★ ' : '') + g));
        for (const x of srv.channels.filter((a) => a.group === g)) {
          const b = btn(
            x.name,
            () => channel(x),
            'navitem ' + (page === 'feed' && ch?.id === x.id ? 'selected' : ''),
            x.kind === 'chat' ? 'hash' : x.kind,
          );
          if (x.live.length) b.append(el('i', 'counter', String(x.live.length)));
          list.append(b);
          if (x.live.length) list.append(el('small', 'online', x.live.map((n) => '@' + n).join(' · ')));
        }
      }
      list.append(btn('Мои интересы', interests, 'muted', 'settings'));
    } else {
      list.append(label('Мои серверы'));
      for (const x of home.spaces) list.append(btn(x.title, () => enter(x.id), 'navitem', 'hash'));
      if (!home.spaces.length) list.append(hint('Создайте сервер или введите код приглашения.'));
    }
    const inbox = btn('Запросы', requests, 'navitem ' + (page === 'inbox' ? 'selected' : ''), 'mail');
    if (home.inbox.length) inbox.append(el('i', 'counter', String(home.inbox.length)));
    nav.replaceChildren(
      rail,
      box(
        'sidebar',
        box(
          'brand',
          el('i', 'mark'),
          opt.name,
          small('Скрыть меню', 'close', () => frame.classList.remove('open'), 'mobile'),
        ),
        list,
        box('profile', inbox, el('span', 'handle', '@' + home.me)),
      ),
    );
  }
  async function landing() {
    stop();
    srv = ch = null;
    topic = 0;
    const v = setPage('home');
    head('Серверы', 'Общение по интересам', small('Запросы на переписку', 'mail', requests));
    if (!(await loadHome()) || v !== rev) return;
    const list = box('cards');
    for (const x of home.spaces) list.append(btn(x.title, () => enter(x.id), 'tile', 'hash'));
    body.append(
      box(
        'content',
        label(opt.name + '  /  Общение'),
        title(home.spaces.length ? 'Ваши серверы' : 'Соберите свою команду'),
        hint('На сервере есть чаты, форум и голосовые комнаты. Вход по приглашению.'),
        list,
        box(
          'halves',
          box(
            'panel',
            el('h3', '', 'Новый сервер'),
            form([field('name', 'Название', { hint: 'Клуб друзей' })], 'Создать сервер', async (data) => {
              const result = await run('create', data);
              if (await loadHome()) await enter(result.sid);
            }),
          ),
          box(
            'panel',
            el('h3', '', 'По приглашению'),
            form(
              [field('code', 'Код приглашения', { hint: 'Вставьте код' })],
              'Присоединиться',
              async ({ code }) => {
                const result = await run('join', { code: code.trim() });
                if (await loadHome()) await enter(result.sid);
              },
            ),
          ),
        ),
        btn('Запросы на переписку · ' + home.inbox.length, requests, 'link', 'mail'),
      ),
    );
  }
  async function requests() {
    stop();
    srv = ch = null;
    const v = setPage('inbox');
    head('Запросы', 'Личные сообщения', small('Обновить запросы', 'mail', requests), small('К серверам', 'home', landing));
    if (!(await loadHome()) || rev !== v) return;
    const notes = privateReasons(opt.account);
    const status = el('strong', 'request-policy', home.approval ? 'Согласие включено' : 'Согласие выключено');
    const preset = field('enabled', 'Запрашивать согласие на новый диалог', {
      type: 'checkbox', value: home.approval,
    });
    const setting = form([preset], 'Сохранить', async ({enabled}) => {
      const toggle = preset.querySelector('input');
      toggle.disabled = true;
      try {
        await run('approval', {enabled});
        if (rev !== v) return;
        home.approval = enabled;
        status.textContent = enabled ? 'Согласие включено' : 'Согласие выключено';
        notice('Настройка сохранена');
      } catch (e) {
        toggle.checked = home.approval;
        throw e;
      } finally { toggle.disabled = false; }
    }, 'actions');
    const list = box(
      'content',
      title('Запросы на переписку'),
      box('panel request-settings', status,
        hint('Включите согласие, чтобы незнакомые люди сначала отправляли сюда короткий текст. Начатые диалоги и принятые знакомства сохраняются.'),
        setting,
      ),
      el('h3', '', 'Входящие · ' + home.inbox.length),
      hint('Можно посмотреть текст без отметки о прочтении. Ссылки и вложения не открываются.'),
    );
    let answering = false;
    // Clamp the previous UTC month to its last day (31 March → 28/29 February).
    const cutoff = new Date();
    const day = cutoff.getUTCDate();
    cutoff.setUTCDate(0);
    cutoff.setUTCDate(Math.min(day, cutoff.getUTCDate()));
    const old = home.inbox.filter(x => Date.parse(x.created) < cutoff.getTime()).slice(-20);
    const unchanged = (list, x) => list.some(r =>
      r.name === x.name && r.created === x.created && r.note === x.note);
    if (old.length) {
      const count = old.length;
      const review = el('details', 'panel',
        el('summary', '', 'Старше месяца · ' + count),
        hint('До 20 самых ранних из загруженных запросов. Скрытие не откроет переписку. Отменить действие нельзя.'),
        ...old.map(x => box('row', el('bdi', '', '@' + plainRequest(x.name)), hint(pretty(x.created)))),
      );
      const discard = btn('Скрыть старые запросы', async () => {
        if (answering || rev !== v || !valid()) return;
        if (!confirm('Скрыть перечисленные запросы старше месяца (' + count + ')? Свежие останутся во входящих.')) return;
        answering = true;
        let done = 0, failed = false;
        try {
          for (const x of old) {
            if (rev !== v || !valid() || !review.open) break;
            const fresh = await run('home');
            if (rev !== v || !valid() || !review.open) break;
            if (!unchanged(fresh.inbox, x)) continue;
            await run('answer', {name:x.name, yes:false});
            done++;
          }
        } catch { failed = true; }
        finally { answering = false; }
        if (rev !== v || !valid()) return;
        await requests();
        notice('Скрыто ' + done + ' из ' + count + (failed ? '. Ошибка, проверьте список.' :
          done < count ? '. Остальные пропущены.' : '.'));
      }, 'danger');
      review.append(discard);
      list.append(review);
    }
    for (const x of home.inbox) {
      const handle = '@' + plainRequest(x.name);
      const summary = el('summary', 'intro-head',
        el('span', 'intro-initial', Array.from(plainRequest(x.name))[0]?.toUpperCase() || '?'),
        box('grow', el('bdi', '', handle), hint('Личный профиль · ' + pretty(x.created))),
        el('span', 'intro-toggle', 'Текст'),
      );
      const card = el('details', 'panel intro', summary);
      const note = plainRequest(x.note);
      const review = box('intro-text', el('p', 'copy', note));
      if (note !== x.note || /(?:https?:|www\.|t\.me\/|[\p{L}\d-]+\.[\p{L}]{2,})/iu.test(note))
        review.append(hint('В тексте есть адрес или невидимые символы. Не сообщайте коды и пароли.'));
      if (opt.matches?.(x.name)) {
        const check = hint('Псевдоним похож на имя из ваших чатов. Сверьте логины.');
        review.append(check, btn('Сверить с чатами', async () => {
          const found = await opt.compare(x.name);
          if (rev !== v || !valid()) return;
          check.textContent = found.length
            ? 'В чатах с таким именем (до 5) · ' + found.map(name => '@' + plainRequest(name)).join(', ') +
              (found.some(name => name.toLowerCase() !== x.name.toLowerCase()) ? '. Есть другой логин.' : '')
            : 'Не удалось сверить логины.';
        }, 'link'));
      }
      const choice = box('actions');
      const decide = yes => {
        const reason = !yes && opt.account && field('reason', 'Причина только в этом браузере', {
          options: {'': 'Не сохранять', ...Object.fromEntries(reasons.map(r => [r, r]))}, optional: true,
        });
        const submit = btn(yes ? 'Разрешить чат' : 'Скрыть запрос', async () => {
          if (answering || rev !== v || !valid()) return;
          answering = true;
          const selectedReason = reason && reason.querySelector('select').value;
          try {
            // The existing API addresses a request by login. Check the snapshot again before changing it.
            const fresh = await run('home');
            if (rev !== v || !submit.isConnected || !card.open) return;
            if (!unchanged(fresh.inbox, x)) {
              await requests();
              notice('Запрос изменился. Проверьте список заново.');
              return;
            }
            await run('answer', {name: x.name, yes});
            let result = yes ? 'Теперь можно начать личный чат' : 'Запрос скрыт';
            if (selectedReason) {
              try { notes.add(x.name, selectedReason); }
              catch { result += '. Не удалось сохранить причину в браузере.'; }
            }
            if (rev === v) {
              await requests();
              notice(result);
            }
          } finally { answering = false; }
        }, yes ? 'primary' : 'danger');
        choice.replaceChildren(box('intro-decision',
          el('strong', '', (yes ? 'Открыть доступ к переписке с ' : 'Скрыть запрос от ') + handle + '?'),
          hint(yes ? 'Собеседник увидит, что вы приняли запрос.' : 'Отправитель не получит уведомления об отказе.'),
          reason || null, box('actions', submit, btn('Отмена', reset, 'soft'))));
        choice.querySelector('button:last-child').focus();
      };
      const reset = () => {
        choice.replaceChildren(btn('Принять', () => decide(true), 'primary'), btn('Игнорировать', () => decide(false), 'soft'));
      };
      reset();
      card.ontoggle = () => { if (!card.open) reset(); };
      card.append(review, choice);
      list.append(card);
    }
    if (!home.inbox.length) list.append(hint('Пока нет новых запросов.'));
    const saved = notes.read();
    if (saved.length) {
      const journal = el('details', 'panel intro local-reasons',
        el('summary', '', 'Мои причины отказа · ' + saved.length),
        hint('До 30 записей в этом браузере. Их может увидеть тот, кто откроет здесь ваш аккаунт.'),
        ...saved.map(x => box('row', el('bdi', '', '@' + plainRequest(x.name)), hint(x.reason))),
        btn('Очистить причины', () => {
          if (!confirm('Удалить все сохранённые причины в этом браузере?')) return;
          notes.clear();
          journal.remove();
        }, 'danger'));
      list.append(journal);
    }
    list.append(
      box(
        'panel',
        el('h3', '', 'Отправить запрос'),
        form(
          [
            field('name', 'Имя пользователя', { hint: '@username' }),
            field('text', 'Представьтесь', { long: true, max: 320 }),
          ],
          'Отправить запрос',
          async ({name, text}) => {
            name = name.trim().replace(/^@+/, '');
            if (!name || !text.trim() || plainRequest(name) !== name) throw Error('Проверьте логин и текст запроса.');
            if (!confirm('Передать текст пользователю @' + name + '?\n\n' + plainRequest(text))) return;
            await run('request', {name, text});
            if (rev !== v) return;
            await requests();
            notice('Запрос учтён');
          },
        ),
      ),
    );
    if (home.outbox.length)
      list.append(
        el('h3', '', 'Исходящие'),
        ...home.outbox.map((x) =>
          box(
            'row',
            el('strong', 'grow', '@' + x.name),
            hint(x.status === 'accepted' ? 'Принято' : 'Отправлено'),
          ),
        ),
      );
    body.append(list);
  }
  async function enter(id, preferred) {
    if (srv?.id !== id) stop();
    const v = ++rev;
    const data = await run('state', { sid: id });
    if (v !== rev) return;
    srv = data;
    ch =
      srv.channels.find((x) => x.id === preferred) ||
      srv.channels.find((x) => srv.topics.includes(x.group)) ||
      srv.channels[0];
    if (!srv.ready) interests();
    else channel(ch);
  }
  async function sync() {
    if (!srv) return;
    const v = rev;
    try {
      const data = await run('state');
      if (rev !== v) return;
      const refresh =
        JSON.stringify([srv.canPost, srv.muted, srv.share, srv.speak, srv.moderate]) !==
        JSON.stringify([data.canPost, data.muted, data.share, data.speak, data.moderate]);
      srv = data;
      const fresh = data.channels.find((x) => x.id === ch?.id);
      if (!fresh || refresh) {
        stop();
        channel(fresh || data.channels[0]);
      } else {
        ch = fresh;
        body.querySelector('.bot-operator')?.refreshOperator();
        const roster = body.querySelector('.room-roster');
        if (roster && fresh.kind === 'voice') roster.textContent = audience(fresh);
        drawNav();
      }
    } catch (e) {
      if (e.status === 403 || /Нет доступа/.test(e.message)) {
        stop();
        await landing();
      } else fail(e);
    }
  }
  function section(name, sub) {
    setPage('section');
    head(
      name,
      sub,
      small('К каналу', 'back', () => channel(ch)),
    );
    const content = box('content');
    body.append(content);
    return content;
  }
  function interests() {
    const view = section('Ваши интересы', srv.title);
    view.append(
      label('Знакомство'),
      title('Что вам интересно?'),
      hint(
        srv.intro || 'Выбранные категории появятся в начале списка. Вы сможете изменить их в любой момент.',
      ),
    );
    const f = form([], 'Продолжить', async (_, form) => {
      const topics = [...form.querySelectorAll('input:checked')].map((x) => x.value);
      await run('interests', { topics });
      await enter(srv.id);
    });
    for (const g of [...new Set(srv.channels.map((x) => x.group))]) {
      const l = field('topic', g, { type: 'checkbox', value: srv.topics.includes(g) });
      l.querySelector('input').value = g;
      f.insertBefore(l, f.lastChild);
    }
    view.append(f);
  }
  function makeChannel() {
    const view = section('Добавить канал', srv.title);
    view.append(
      title('Новый канал'),
      form(
        [
          field('name', 'Название', { max: 46 }),
          field('category', 'Категория', { value: ch.group, max: 42 }),
          field('kind', 'Тип канала', { options: kinds }),
        ],
        'Добавить',
        async (data) => {
          const result = await run('channel', data);
          await enter(srv.id, result.ch);
        },
      ),
    );
  }
  function members() {
    const view = section('Участники', srv.title);
    view.append(title('Участники · ' + srv.members.length));
    const show = async (op, data) => {
      await run(op, data);
      await sync();
      if (srv) members();
    };
    for (const m of srv.members) {
      const name = m.name;
      const line = box(
        'panel row',
        box(
          'grow',
          el('strong', '', '@' + name),
          hint((m.owner ? 'Владелец' : m.badge) + (m.muted ? ' · пауза' : '')),
        ),
      );
      if (!m.owner && home.me !== name && srv.moderate) {
        if (srv.owner)
          line.append(
            form(
              [
                field('badge', 'Роль', {
                  value: m.badge,
                  options: Object.fromEntries(srv.roles.map((x) => [x.title, x.title])),
                }),
              ],
              'Назначить',
              (data) => show('assign', { ...data, name }),
              'actions',
            ),
          );
        line.append(
          btn(
            m.muted ? 'Снять паузу' : 'Пауза 10 мин',
            () => show('mute', { name, enabled: !m.muted }),
            'soft',
          ),
          btn(
            'Исключить',
            () => {
              if (confirm('Исключить @' + name + ' с сервера?')) return show('kick', { name });
            },
            'danger',
          ),
        );
      }
      view.append(line);
    }
    if (srv.owner)
      for (const name of srv.banned)
        view.append(btn('Снять запрет для @' + name, () => show('unban', { name }), 'soft'));
    if (!srv.owner)
      view.append(
        btn(
          'Покинуть сервер',
          async () => {
            if (confirm('Покинуть сервер?')) {
              await run('leave');
              await landing();
            }
          },
          'danger',
        ),
      );
  }
  function settings() {
    if (!srv.owner) return;
    const view = section('Управление', srv.title);
    const code = el('input');
    code.value = srv.invite;
    code.readOnly = true;
    code.setAttribute('aria-label', 'Код приглашения');
    code.onclick = () => code.select();
    view.append(title('Настройки сервера'));
    if (!srv.invite)
      view.append(hint('Вход доступен участникам со страницы сообщества. Пригласите их в само сообщество.'));
    else
      view.append(
        el('h3', '', 'Пригласить участников'),
        hint('Код действует до ' + pretty(srv.expires) + '. Его можно передать друзьям в личном чате.'),
        code,
        box(
          'actions',
          btn(
            'Копировать код',
            async () => {
              code.select();
              await navigator.clipboard.writeText(code.value);
              notice('Код скопирован');
            },
            'primary',
          ),
          btn(
            'Заменить код',
            async () => {
              if (confirm('Старый код перестанет действовать. Продолжить?')) {
                await run('rotate');
                await sync();
                settings();
              }
            },
            'soft',
          ),
        ),
      );
    view.append(
      el('h3', '', 'Правила и помощник'),
      form(
        [
          field('intro', 'Приветствие при входе', { long: true, value: srv.intro, max: 400, optional: true }),
          field('links', 'Запрещать ссылки участникам', { type: 'checkbox', value: srv.links }),
          field('keywords', 'Запрещённые фразы через запятую', {
            value: srv.keywords,
            max: 500,
            optional: true,
          }),
          field('bot', 'Имя бота', { value: srv.bot, max: 24 }),
          field('command', 'Команда без /, латиницей', { value: srv.command, max: 16 }),
          field('reply', 'Ответ бота', { long: true, value: srv.reply, max: 800 }),
        ],
        'Сохранить правила',
        async (d) => {
          await run('rules', d);
          await sync();
          notice('Правила сохранены');
        },
      ),
      el('h3', '', 'Роли и права'),
      hint('Введите новое название или выберите созданную роль. Назначить роль можно в разделе «Участники».'),
    );
    const editor = box('panel');
    function editRole(r = { post: true, speak: true, share: false }) {
      editor.replaceChildren(
        form(
          [
            field('name', 'Название роли', { value: r.title, max: 30 }),
            ...Object.entries({
              post: 'Отправка сообщений',
              speak: 'Вход в голосовые комнаты',
              share: 'Показ экрана',
              moderate: 'Модерация участников и записей',
            }).map(([k, t]) => field(k, t, { type: 'checkbox', value: r[k] })),
          ],
          'Сохранить роль',
          async (data) => {
            await run('role', data);
            await sync();
            settings();
            notice('Роль сохранена');
          },
        ),
      );
    }
    editRole();
    view.append(
      box(
        'actions',
        ...srv.roles
          .slice()
          .filter((x) => !['Участник', 'Читатель', 'Модератор'].includes(x.title))
          .map((r) => btn(r.title, () => editRole(r), 'soft')),
      ),
      editor,
    );
    if (srv.channels.length > 1)
      view.append(
        btn(
          'Архивировать канал «' + ch.name + '»',
          async () => {
            if (confirm('Скрыть канал для всех участников?')) {
              await run('archive');
              await enter(srv.id);
            }
          },
          'danger',
        ),
      );
  }

  function channel(x, t = 0) {
    ch = x;
    topic = t;
    q = '';
    filter = '';
    const v = setPage('feed');
    const forum = x.kind === 'forum' && !t;
    head(
      x.name,
      (srv.bot && !forum ? 'Бот · ' : '') + srv.title + ' · ' + kinds[x.kind],
      t && small('Все темы', 'back', () => channel(x)),
      small('Участники', 'people', members),
      srv.owner && small('Управление', 'settings', settings),
    );
    body.className = 'view room';
    const feed = box('feed'),
      options = box('tools'),
      editor = box('composer');
    body.append(options, feed, editor);
    if (srv.bot && !forum) {
      const describe = () => {
        const owner = srv.members.find(m => m.owner);
        return 'Бот «' + plainRequest(srv.bot) + '» · ' +
          (owner ? 'владелец сервера @' + plainRequest(owner.name) : 'владелец не указан');
      };
      const operator = el('summary', '', describe());
      const details = el('details', 'bot-operator', operator,
        hint('Команда и ответ видны участникам канала. Для связи с владельцем отправьте ему запрос на переписку по логину.'),
        btn('Запросы на переписку', requests, 'link'));
      editor.append(details);
      details.refreshOperator = () => { operator.textContent = describe(); };
    }
    const key = srv.id + '-' + x.id + '-' + t;
    const search = el('input');
    search.type = 'search';
    search.placeholder = forum ? 'Поиск по темам' : 'Поиск сообщений';
    search.setAttribute('aria-label', search.placeholder);
    let prev = '',
      before = null,
      older = false,
      loading = false,
      missed = false;
    const refresh = async () => {
      if (loading) {
        missed = true;
        return;
      }
      if (rev !== v) return;
      loading = true;
      const start = before;
      try {
        const data = await run('feed', { thread: t, before, q, tag: filter });
        if (rev !== v || before !== start) return;
        const hash = JSON.stringify(data);
        if (hash === prev) return;
        prev = hash;
        const bottom = feed.scrollTop + feed.clientHeight >= feed.scrollHeight - 90;
        const initial = !feed.childElementCount;
        const elements = [];
        if (data.root)
          elements.push(
            box(
              'root',
              label('@' + (data.root.name || 'Автор')),
              el('h3', '', data.root.title),
              messageText(data.root.body),
            ),
          );
        if (older)
          elements.push(
            btn(
              'К новым сообщениям',
              () => {
                before = null;
                older = false;
                prev = '';
                feed.replaceChildren();
                return refresh();
              },
              'link',
            ),
          );
        if (data.posts.length === 50)
          elements.push(
            btn(
              'Загрузить предыдущие',
              () => {
                before = data.posts[0].id;
                older = true;
                prev = '';
                feed.replaceChildren();
                return refresh();
              },
              'link',
            ),
          );
        if (!data.posts.length)
          elements.push(
            box(
              'empty',
              icon(forum ? 'forum' : 'hash'),
              title(
                q || filter
                  ? 'Ничего не найдено'
                  : forum
                    ? 'Новая тема'
                    : t
                      ? 'Ответов пока нет'
                      : 'Начало общения',
              ),
              hint(
                q || filter
                  ? 'Измените условия поиска.'
                  : forum
                    ? 'Задайте вопрос или предложите идею.'
                    : 'Здесь появятся сообщения участников.',
              ),
            ),
          );
        const rows = forum
          ? data.posts.slice().sort((a, b) => Number(b.pinned) - Number(a.pinned) || b.id - a.id)
          : data.posts;
        for (const m of rows) {
          const name = m.name || 'Удалённый пользователь';
          const controls = box('actions');
          const mutate = async (op, more = {}) => {
            await run(op, { mid: m.id, ...more });
            await refresh();
          };
          const badge = m.bot
            ? el('i', 'flag', 'Бот · ' + m.bot)
            : m.tag && tags[m.tag]
              ? el('i', 'flag', tags[m.tag])
              : null;
          const info = box(
            'row',
            el('strong', '', '@' + name),
            badge,
            el('time', '', pretty(m.created)),
            m.pinned && label('Закреплено'),
            m.solved && label('Решено'),
          );
          const item = el(
            'article',
            (forum ? 'thread ' : '') + (data.root?.solved === m.id ? 'solution' : ''),
            info,
          );
          if (forum) item.append(btn(m.title, () => channel(x, m.id), 'posttitle'));
          if (data.root?.solved === m.id) item.append(label('✓ Решение'));
          item.append(messageText(m.body));
          if (forum) controls.append(btn('Ответы · ' + m.replies, () => channel(x, m.id), 'link'));
          if (forum && srv.moderate)
            controls.append(btn(m.pinned ? 'Открепить' : 'Закрепить', () => mutate('pin'), 'muted'));
          if (data.root && (srv.moderate || data.root.mine))
            controls.append(
              btn(data.root.solved === m.id ? 'Снять отметку' : 'Решение', () => mutate('solution'), 'muted'),
            );
          if (m.tag === 'poll') {
            item.append(hint('Участники видят итоги. Ваш выбор хранится на сервере с привязкой к аккаунту.'));
            for (const b of [true, false])
              controls.append(
                btn(
                  (b ? 'Да · ' : 'Нет · ') + (b ? m.agree : m.disagree),
                  () => mutate('vote', { yes: b }),
                  m.vote === b ? 'selected' : 'soft',
                ),
              );
          }
          if (srv.moderate || m.mine)
            controls.append(
              btn(
                'Удалить',
                () => {
                  if (confirm('Удалить публикацию?')) return mutate('hide');
                },
                'muted',
              ),
            );
          if (controls.childElementCount) item.append(controls);
          elements.push(item);
        }
        feed.replaceChildren(...elements);
        if (!forum && !q && !older && (initial || bottom)) feed.scrollTop = feed.scrollHeight;
      } finally {
        loading = false;
        if (missed && rev === v) {
          missed = false;
          void guard(refresh)();
        }
      }
    };
    search.oninput = () => {
      q = search.value;
      before = null;
      older = false;
      prev = '';
      clearTimeout(search._timer);
      search._timer = setTimeout(guard(refresh), 240);
    };
    options.append(search);
    if (forum) {
      const sel = el('select');
      sel.setAttribute('aria-label', 'Темы по тегу');
      sel.append(new Option('Все теги', ''));
      for (const [k, name] of Object.entries(tags)) sel.append(new Option(name, k));
      sel.onchange = guard(() => {
        filter = sel.value;
        before = null;
        older = false;
        return refresh();
      });
      options.append(sel);
    }
    if (x.kind === 'voice') {
      const relay = field('relay', 'Только через TURN', {type:'checkbox', value:privateVoice || opt.relayOnly?.()});
      const toggle = relay.querySelector('input');
      toggle.disabled = !!opt.relayOnly?.();
      toggle.onchange = () => { privateVoice = toggle.checked; };
      const audienceInfo = box('voice-preview', el('p', 'room-roster', audience(x)), relay,
        hint('При прямом подключении участникам может быть виден ваш IP. Выбор действует при следующем входе.'));
      options.after(audienceInfo);
      const join = btn(
        voice?.channel === x.id ? 'Вы в комнате' : 'Войти в комнату',
        async () => {
          if (voice?.channel === x.id) {
            stage.scrollTop = 0;
            return;
          }
          const latest = await run('state');
          if (rev !== v || !valid()) return;
          const current = latest.channels.find(item => item.id === x.id && item.kind === 'voice');
          if (!current || !latest.speak || latest.muted) throw Error('Вход в комнату сейчас недоступен');
          if (srv.share !== latest.share) {
            await sync();
            notice('Права изменились. Проверьте настройки и войдите заново.');
            return;
          }
          const roster = audienceInfo.querySelector('.room-roster');
          if (roster.textContent !== audience(current)) {
            roster.textContent = audience(current);
            notice('Состав комнаты изменился. Проверьте участников перед входом.');
            return;
          }
          await joinVoice(current, v, toggle.checked);
          if (rev === v && voice) join.querySelector('span').textContent = 'Вы в комнате';
        },
        'primary',
        'voice',
      );
      join.id = 'join-voice';
      join.disabled = !srv.speak || srv.muted;
      options.append(join);
    }
    if (!srv.canPost || srv.muted)
      editor.append(hint(srv.muted ? 'Временная пауза на отправку сообщений' : 'Доступно только чтение'));
    else {
      const draft = drafts.get(key) || {};
      let id = draft.nonce || crypto.randomUUID();
      const input = el('textarea');
      input.rows = 2;
      input.maxLength = 2000;
      input.required = true;
      input.placeholder = forum ? 'Описание темы' : 'Сообщение или /команда';
      input.setAttribute('aria-label', input.placeholder);
      input.name = 'text';
      opt.prepareInput?.(input);
      input.onfocus = () => opt.prepareInput?.(input);
      input.value = draft.text || '';
      const fields = forum
        ? [
            box(
              'topicform',
              field('name', 'Название темы', { max: 96, value: draft.name }),
              field('tag', 'Тег', { options: tags, value: draft.tag || 'question' }),
            ),
          ]
        : [];
      const f = form(
        [...fields, input],
        forum ? 'Создать тему' : 'Отправить',
        async (data) => {
          if (!data.text.trim()) return;
          const snapshot = id;
          await run('send', { ...data, nonce: snapshot, thread: t });
          if (id === snapshot) {
            drafts.delete(key);
            f.reset();
            input.value = '';
            id = crypto.randomUUID();
          }
          if (v !== rev) return;
          search.value = q = '';
          before = null;
          older = false;
          if (forum) {
            filter = '';
            options.querySelector('select').value = '';
          }
          prev = '';
          await refresh();
          if (!forum) feed.scrollTop = feed.scrollHeight;
          input.focus();
        },
        'write',
      );
      if (window.mangoCloudBox) {
        const editable = () => valid() && v === rev && srv.canPost && !srv.muted && !f.querySelector('.primary').disabled;
        input.before(small('Добавить ссылку из CloudBox', 'cloud', () => {
          if (input.value.trimStart().startsWith('/')) return notice('Завершите команду перед добавлением ссылки.');
          window.mangoCloudBox.pick(input, () => editable() && !input.value.trimStart().startsWith('/'), notice);
        }));
      }
      f.oninput = () => {
        id = crypto.randomUUID();
        drafts.set(key, { ...Object.fromEntries(new FormData(f)), nonce: id });
      };
      input.onkeydown = (e) => {
        if (e.key === 'Enter' && !e.shiftKey && !e.isComposing && !opt.buttonOnly?.()) {
          e.preventDefault();
          f.requestSubmit();
        }
      };
      if (!forum) {
        const palette = box('commands');
        palette.hidden = true;
        for (const cmd of ['help', srv.command, 'who', 'poll', 'roll'])
          palette.append(
            btn(
              '/' + cmd,
              () => {
                input.value = '/' + cmd + ' ';
                input.dispatchEvent(new Event('input', { bubbles: true }));
                input.focus();
                palette.hidden = true;
              },
              'soft',
            ),
          );
        editor.append(palette);
        f.prepend(
          btn(
            '/',
            () => {
              palette.hidden = !palette.hidden;
            },
            'slash',
          ),
        );
      }
      editor.append(f);
    }
    const tick = async () => {
      try {
        await refresh();
      } catch (e) {
        fail(e);
      } finally {
        if (valid() && rev === v) feedTimer = setTimeout(tick, document.hidden ? 10000 : 2400);
      }
    };
    void tick();
  }
  let refreshing = false;
  const loop = setInterval(async () => {
    if (!valid() || refreshing || document.hidden) return;
    refreshing = true;
    try {
      if (srv) await sync();
      else if (page === 'home') await loadHome();
    } catch (e) {
      fail(e);
    } finally {
      refreshing = false;
    }
  }, 6500);

  function audience(room) {
    return room.live.length
      ? 'В комнате · ' + room.live.length + ' · ' + room.live.map(name => '@' + plainRequest(name)).join(', ')
      : 'В комнате пока никого нет';
  }
  async function joinVoice(x, v, relayRequested) {
    stop();
    const sid = srv.id,
      ch = x.id,
      call = (op, more = {}) => request({ op, sid, ch, ...more });
    const settings = opt.ice ? await opt.ice() : null;
    if (rev !== v) return;
    const data = await call('connect');
    const peer = data.peer,
      leave = () => opt.request({ op: 'disconnect', peer, sid, ch }).catch(() => {});
    if (rev !== v || !valid()) {
      if (valid()) void leave();
      return;
    }
    const iceServers = settings?.ice_servers || data.iceServers || [];
    const relay = data.relayOnly || relayRequested || opt.relayOnly?.();
    if (relay && !iceServers.some(s => [s.urls].flat().some(url => /^turns?:/i.test(url)))) {
      void leave();
      throw Error('Сервер TURN не настроен. Прямое подключение не выполнялось.');
    }
    const rtc = { iceServers, iceTransportPolicy: relay ? 'relay' : 'all' };
    const peers = new Map(),
      tracks = [null, null, null];
    let active = true,
      timer,
      ack = 0,
      failures = 0,
      screenVersion = 0,
      screenStream,
      localMic,
      lastNames = '',
      pendingSignals = Promise.resolve();
    const names = box('voices'),
      screens = box('screens'),
      controls = box('actions'),
      media = box('media');
    names.setAttribute('aria-live', 'polite');
    const mic = btn(
      'Включить микрофон',
      async () => {
        if (localMic) {
          offMic();
          return;
        }
        const stream = await navigator.mediaDevices.getUserMedia({
          audio: { echoCancellation: true, noiseSuppression: true },
        });
        if (!active) {
          stream.getTracks().forEach((t) => t.stop());
          return;
        }
        localMic = stream;
        const track = stream.getAudioTracks()[0];
        track.onended = () => { if (localMic === stream) offMic(); };
        await replace(0, track);
        if (!active || localMic !== stream) return;
        mic.querySelector('span').textContent = 'Выключить микрофон';
        mic.classList.add('selected');
      },
      'soft',
    );
    function offMic() {
      localMic?.getTracks().forEach((t) => t.stop());
      localMic = null;
      void replace(0, null);
      mic.querySelector('span').textContent = 'Включить микрофон';
      mic.classList.remove('selected');
    }
    function changedDevice() {
      if (!active || !localMic) return;
      offMic();
      notice('Список устройств изменился. Микрофон выключен.');
    }
    navigator.mediaDevices?.addEventListener?.('devicechange', changedDevice);
    const audioChoice = field('systemSound', 'Передать звук экрана', {type:'checkbox'});
    const displayChoice = field('allowMonitor', 'Разрешить весь экран или неизвестный источник один раз', {type:'checkbox'});
    const monitor = displayChoice.querySelector('input');
    const includeSound = audioChoice.querySelector('input');
    const share = btn(
      'Показать экран',
      async () => {
        if (screenStream) {
          offScreen();
          return;
        }
        if (!navigator.mediaDevices?.getDisplayMedia) throw Error('Демонстрация недоступна в этом браузере');
        const version = screenVersion, withSound = includeSound.checked, allowMonitor = monitor.checked;
        includeSound.checked = monitor.checked = false;
        const stream = await navigator.mediaDevices.getDisplayMedia({
          audio: withSound,
          monitorTypeSurfaces: allowMonitor ? 'include' : 'exclude',
          surfaceSwitching: 'exclude',
          systemAudio: withSound ? 'include' : 'exclude',
          video: { displaySurface:'window', width: { ideal: 1280 }, frameRate: { ideal: 12, max: 24 } },
        });
        if (!active || version !== screenVersion || !stream.getVideoTracks().length) {
          stream.getTracks().forEach((t) => t.stop());
          if (active) notice('Показ не начался. Проверьте участников и выберите окно заново.');
          return;
        }
        if (!allowMonitor && !['window','browser'].includes(stream.getVideoTracks()[0].getSettings?.().displaySurface)) {
          stream.getTracks().forEach(t => t.stop());
          notice('Показ не начат. Выберите окно или вкладку. Браузер должен подтвердить тип источника.');
          return;
        }
        screenStream = stream;
        const [video] = stream.getVideoTracks(), sound = withSound && stream.getAudioTracks()[0];
        for (const t of stream.getAudioTracks()) if (t !== sound) t.stop();
        includeSound.disabled = monitor.disabled = true;
        video.onended = () => { if (screenStream === stream) offScreen(); };
        await Promise.all([replace(1, video), replace(2, sound || null)]);
        if (!active || screenStream !== stream) return;
        share.querySelector('span').textContent = 'Завершить показ';
        share.classList.add('selected');
        notice(
          sound
            ? 'Идёт показ со звуком'
            : 'Экран передаётся без звука.',
        );
      },
      'soft',
      'screen',
    );
    function offScreen() {
      ++screenVersion;
      includeSound.disabled = monitor.disabled = false;
      includeSound.checked = monitor.checked = false;
      screenStream?.getTracks().forEach((t) => t.stop());
      screenStream = null;
      void replace(1, null);
      void replace(2, null);
      share.querySelector('span').textContent = 'Показать экран';
      share.classList.remove('selected');
    }
    async function replace(index, track) {
      tracks[index] = track;
      for (const p of peers.values()) {
        if (tracks[index] !== track) break;
        const trans = p.pc.getTransceivers()[index];
        if (trans) await trans.sender.replaceTrack(track).catch(fail);
      }
    }
    const sound = btn(
      'Включить звук',
      async () => {
        await Promise.all([...media.querySelectorAll('audio')].map((a) => a.play()));
        sound.hidden = true;
      },
      'soft',
    );
    sound.hidden = true;
    controls.append(mic);
    if (srv.share) controls.append(share, audioChoice, displayChoice,
      hint('Проверьте участников. Новые знакомые могут увидеть пароли и уведомления. Выберите одно окно.'));
    controls.append(
      sound,
      btn(
        'Выйти из комнаты',
        () => {
          stop();
          void sync();
        },
        'danger',
      ),
    );
    stage.replaceChildren(
      box(
        'row',
        btn(x.name, () => channel(x), 'link', 'voice'),
        names,
        hint(relay ? 'Только через TURN' : 'Разрешено прямое соединение'),
      ),
      controls,
      screens,
      media,
    );
    stage.hidden = false;
    function drop(id) {
      const p = peers.get(id);
      if (!p) return;
      peers.delete(id);
      p.pc.close();
      p.nodes.forEach((n) => {
        n.srcObject = null;
        n.remove();
      });
    }
    voice = {
      channel: ch,
      stop() {
        active = false;
        navigator.mediaDevices?.removeEventListener?.('devicechange', changedDevice);
        clearTimeout(timer);
        offMic();
        offScreen();
        for (const id of peers.keys()) drop(id);
        const join = ui.querySelector('#join-voice span');
        if (join) join.textContent = 'Войти в комнату';
        if (opt.valid()) void leave();
      },
    };
    function transmit(to, packet) {
      pendingSignals = pendingSignals
        .then(async () => {
          if (active && peers.has(to)) await call('signal', { peer, to, packet });
        })
        .catch(fail);
      return pendingSignals;
    }
    function showTracks(p) {
      const info = p.info;
      for (const [index, item] of p.nodes.entries()) {
        const enabled = index === 0 ? info.mic : info.share && info.screen;
        item.hidden = index !== 1 || !enabled;
        item.muted = !enabled || index === 1;
        if (enabled && item.paused)
          item.play().catch(() => {
            if (index !== 1) sound.hidden = false;
          });
      }
    }
    async function add(info) {
      const id = info.peer,
        pc = new RTCPeerConnection(rtc);
      const p = { pc, info, nodes: new Map(), queue: [], ice: [], ready: false };
      peers.set(id, p);
      pc.onicecandidate = ({ candidate }) => {
        if (!candidate) return;
        const packet = { type: 'ice', candidate: candidate.toJSON() };
        if (p.ready) void transmit(id, packet);
        else p.ice.push(packet);
      };
      pc.onconnectionstatechange = () => {
        if (pc.connectionState === 'failed' && active)
          notice('Связь с @' + info.name + ' прервалась. Перезайдите в комнату.');
      };
      pc.ontrack = ({ track, transceiver }) => {
        if (!active || peers.get(id) !== p) return;
        const index = pc.getTransceivers().indexOf(transceiver);
        if (
          index < 0 ||
          index > 2 ||
          (index !== 0 && !p.info.share) ||
          track.kind !== (index === 1 ? 'video' : 'audio')
        )
          return;
        const tag = el(track.kind);
        tag.autoplay = true;
        tag.playsInline = true;
        tag.srcObject = new MediaStream([track]);
        tag.title = '@' + info.name;
        tag.muted = true;
        if (index === 1) {
          tag.controls = true;
          tag.disableRemotePlayback = true;
          tag.setAttribute('aria-label', 'Экран @' + info.name);
        }
        p.nodes.set(index, tag);
        (index === 1 ? screens : media).append(tag);
        showTracks(p);
      };
      if (peer < id) {
        for (const [i, kind] of ['audio', 'video', 'audio'].entries()) {
          const tr = pc.addTransceiver(kind, { direction: i === 0 || srv.share ? 'sendrecv' : 'recvonly' });
          if (tracks[i]) await tr.sender.replaceTrack(tracks[i]);
        }
        await local(p, await pc.createOffer());
      }
      return p;
    }
    async function local(p, description) {
      await p.pc.setLocalDescription(description);
      await transmit(p.info.peer, { type: description.type, sdp: description.sdp });
      p.ready = true;
      for (const packet of p.ice) void transmit(p.info.peer, packet);
      p.ice = [];
    }
    async function process(data) {
      // Stop the source before creating a sender for anyone who just joined.
      if (data.peers.some(p => p.peer !== peer && !peers.has(p.peer))) {
        const sharing = !!screenStream;
        offScreen();
        if (sharing) notice('Новый участник. Показ остановлен. Проверьте состав комнаты перед повторным запуском.');
      }
      const visible = new Set(data.peers.map((i) => i.peer));
      for (const id of peers.keys()) if (!visible.has(id)) drop(id);
      const line = data.peers
        .map((i) => (i.mic ? '● ' : '○ ') + '@' + i.name + (i.screen ? ' · экран' : ''))
        .join('   ');
      if (lastNames !== line) {
        names.textContent = lastNames = line;
      }
      for (const info of data.peers) {
        if (info.peer === peer) continue;
        if (!active) return;
        const p = peers.get(info.peer) || (await add(info));
        p.info = info;
        showTracks(p);
      }
      for (const m of data.packets) {
        if (m.id <= ack) continue;
        ack = m.id;
        const p = peers.get(m.src);
        if (!p) continue;
        const { pc } = p,
          packet = m.packet;
        try {
          if (packet.type === 'ice') {
            if (pc.remoteDescription) await pc.addIceCandidate(packet.candidate);
            else p.queue.push(packet.candidate);
          } else {
            if ((packet.type === 'offer' && peer < m.src) || (packet.type === 'answer' && peer > m.src))
              continue;
            await pc.setRemoteDescription(packet);
            if (packet.type === 'offer') {
              for (const [i, tr] of pc.getTransceivers().entries()) {
                tr.direction = i === 0 || srv.share ? 'sendrecv' : 'recvonly';
                if (tracks[i]) await tr.sender.replaceTrack(tracks[i]);
              }
              await local(p, await pc.createAnswer());
            }
            for (const packet of p.queue) await pc.addIceCandidate(packet);
            p.queue = [];
          }
        } catch (e) {
          if (active) fail(e);
        }
      }
    }
    async function tick(snapshot) {
      if (!active) return;
      if (!valid()) {
        close();
        return;
      }
      try {
        const result =
          snapshot || (await call('pulse', { peer, ack, mic: !!tracks[0], screen: !!tracks[1] }));
        if (active) await process(result);
        failures = 0;
      } catch (e) {
        if (active && (screenStream || share.disabled)) {
          offScreen();
          notice('Состав комнаты недоступен. Показ остановлен.');
        }
        if (++failures >= 3 || [401, 403].includes(e.status)) {
          if (voice?.channel === ch && active) stop();
          fail(e);
          return;
        }
      }
      if (active) timer = setTimeout(() => tick(), 1100);
    }
    void tick(data);
  }
  head('Серверы', 'Подключение…');
  try {
    if (opt.community) {
      const result = await run('community', { community: opt.community });
      if (await loadHome()) await enter(result.sid);
    } else if (opt.initial === 'inbox') await requests();
    else await landing();
  } catch (e) {
    head('Серверы', opt.name);
    body.append(
      box(
        'content',
        title('Не удалось загрузить серверы'),
        hint(e.message),
        btn('К моим серверам', landing, 'primary'),
      ),
    );
  }
}
