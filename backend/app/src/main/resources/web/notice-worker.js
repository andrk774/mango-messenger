'use strict';

// Payload-free Web Push. Keep private content and account identifiers off the lock screen.
self.addEventListener('push', (event) => {
  event.waitUntil(
    self.registration.showNotification('Mango Messenger', {
      body: 'Откройте Messenger, чтобы посмотреть новые уведомления.',
      icon: '/web/mango-mark.svg',
      tag: 'mango-inbox',
      renotify: true,
    }),
  );
});
self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  event.waitUntil(
    (async () => {
      const tabs = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
      const tab = tabs.find((c) => new URL(c.url).pathname === '/web/');
      if (tab) {
        await tab.focus();
        tab.postMessage({ type: 'open-mango-inbox' });
      } else await self.clients.openWindow('/web/#notifications');
    })(),
  );
});
