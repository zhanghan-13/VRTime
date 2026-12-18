// Cache the phone shell only. Profile links, credentials, QR codes and API data stay out of Cache Storage.
const shell = [
  '/mobile/', '/favicon.ico', '/apple-touch-icon.png',
  ...['profile.js','profile.css','mobile.js','mobile.css','share.js','icon.svg',
      'icon-192.png','icon-512.png','manifest.webmanifest'].map(name=>'/assets/'+name)
];
const cacheName = 'vrtime-mobile-v1';
self.addEventListener('install', event => event.waitUntil(caches.open(cacheName).then(cache=>cache.addAll(shell))));
self.addEventListener('fetch', event => {
  const url = new URL(event.request.url);
  if (event.request.method !== 'GET' || url.origin !== self.location.origin || !shell.includes(url.pathname) || url.search) return;
  event.respondWith((async () => {
    const cache = await caches.open(cacheName);
    try {
      const response = await fetch(event.request);
      if (response.ok && !response.redirected) await cache.put(event.request, response.clone());
      return response;
    } catch(e) {
      return await cache.match(event.request) || Response.error();
    }
  })());
});
