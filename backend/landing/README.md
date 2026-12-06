# Главная страница Mango Messenger

Обновляет существующий маршрут `/`. Сам веб-клиент остаётся на `/web/`,
админ-панель — на `/admin/`. Сохранены зелёная тема, системный шрифт и ссылки.
Новая страница содержит один визуальный акцент: карточку примера чата и задачи.

## Реализация

- React 19, TypeScript, Vite и Tailwind CSS 4.
- shadcn/ui на Radix: Button, Input, Dialog и DropdownMenu. Конфигурация и алиасы
  в `components.json`; стили темы — `src/styles.css`.
- Один Sonner Toaster в корне `src/App.tsx`, привязанный к светлой/тёмной теме.
  Действие «Поделиться ссылкой» ожидает завершения Clipboard API. При отказе
  предлагает ручное копирование, не показывает ложный успех.
- Aceternity 3D Card: `src/components/ui/3d-card.tsx`.
  Источник: [реестр Aceternity / Manu Arora](https://ui.aceternity.com/registry/3d-card.json).
  Перед установкой просмотрены код, зависимости и изменения через `--dry-run`.
  В компоненте нет дополнительных runtime-зависимостей. Наклон ограничен
  пятью градусами, выключен для touch, клавиатурного фокуса и reduced motion.
- Дополнительные зависимости компонентов: `radix-ui`, `lucide-react`,
  `class-variance-authority`, `clsx`, `tailwind-merge`, `cn`.
  Точные версии фиксирует `package-lock.json`.

Для строгой CSP Sonner использует отдельный CSS без динамической вставки стилей.
Адаптер в `vite.config.ts` останавливает сборку при изменении ожидаемого кода
Sonner. Radix получает nonce из метаданных страницы; nonce создаёт сервер для
каждого ответа. `unsafe-inline` для скриптов не добавлен.

В проект установлен только навык `pick-ui-library` из `emilkowalski/skills`:
`.agents/skills/pick-ui-library/SKILL.md` от корня репозитория. Использовать его
в будущих задачах по явному запросу. Автоматическое применение отключено.

## Запуск

Нужны Node.js 24+ и npm. Из `backend/landing`:

```powershell
npm ci
npm run build
npm run preview
```

Открыть `http://127.0.0.1:4187/`. Preview воспроизводит CSP серверного маршрута.
Клиент `/web/` и подарки доступны как статические файлы; без API в preview
нельзя войти в настоящий аккаунт. Не использовать этот сервер в production.

Обычная backend-сборка сама запускает npm ci/build. Из корня репозитория:

```powershell
.\backend\gradlew.bat -p backend :app:installDist
```

`-PlandingPrebuilt=true` допускается только после актуального `npm run build`.
В Docker отдельная стадия Node собирает страницу и передаёт результат стадии
Java. Готовые `index.html`, `landing.js`, `landing.css` включаются в ресурсы backend.
Полная сборка Docker-образа в этой проверке не запускалась.

## Проверки 4 декабря 2026

```powershell
npm run typecheck
npm run lint
npm run build
npm run test:browser
```

TypeScript, ESLint и production-сборка прошли. Playwright: 10 из 10 — шесть
проверок главной страницы и четыре проверки подарков. Проверены реальные ссылки,
светлая/тёмная тема, клавиатура и возврат фокуса диалога, touch, reduced motion,
успех и отказ Clipboard API без повторного уведомления и без ошибок CSP.
В тестах подарков API и канал Android подменяются контролируемыми ответами.

По умолчанию используется установленный Chrome на Windows. На другой машине
передать `CHROME_PATH` с путём к совместимому браузеру. Скриншоты сохраняются
в `test-results/`; это локальные артефакты тестов.

Зависимости проверены `npm audit`: уязвимости на момент проверки не найдены.
Это не заменяет общий аудит приложения. Изменение пока не опубликовано на сервере.
