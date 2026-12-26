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

async function openInbox() {
  const tabs = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
  for (const tab of tabs) {
    if (new URL(tab.url).pathname !== '/web/' || tab.frameType === 'nested') continue;
    try {
      await tab.focus();
      tab.postMessage({ type: 'open-mango-inbox' });
      return;
    } catch {
      // This tab closed between matchAll and focus. Try another one.
    }
  }
  await self.clients.openWindow('/web/#notifications');
}

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  event.waitUntil(openInbox());
});
