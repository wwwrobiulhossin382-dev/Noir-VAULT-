/* NOIR VAULT v2.1.0 — Offline Service Worker
 * Caches only static application shell files.
 * Never intercepts or stores vault secrets or external Google/HIBP API requests.
 */
'use strict';

const APP_VERSION = '2.1.0';
const APP_BUILD = '5';
const CACHE_NAME = 'noir-vault-cache-v' + APP_VERSION + '-b' + APP_BUILD;
const CORE_ASSETS = [
  './',
  './index.html',
  './manifest.json',
  './sw.js',
  './assets/aistudio/1797777740326_02305739.jpg'
];

self.addEventListener('install', function (event) {
  event.waitUntil(
    caches.open(CACHE_NAME).then(function (cache) {
      return cache.addAll(CORE_ASSETS);
    }).then(function () {
      return self.skipWaiting();
    })
  );
});

self.addEventListener('activate', function (event) {
  event.waitUntil(
    caches.keys().then(function (names) {
      return Promise.all(
        names.map(function (name) {
          if (name.indexOf('noir-vault-cache-') === 0 && name !== CACHE_NAME) {
            return caches.delete(name);
          }
          return Promise.resolve();
        })
      );
    }).then(function () {
      return self.clients.claim();
    })
  );
});

self.addEventListener('fetch', function (event) {
  const req = event.request;
  if (!req || req.method !== 'GET') return;

  let reqUrl;
  try {
    reqUrl = new URL(req.url);
  } catch (_e) {
    return;
  }

  // Never intercept cross-origin OAuth, Drive, HIBP, or relay requests
  if (reqUrl.origin !== self.location.origin) {
    return;
  }

  event.respondWith(
    caches.match(req, { ignoreSearch: true }).then(function (cached) {
      if (cached) {
        fetch(req).then(function (networkRes) {
          if (networkRes && networkRes.ok && networkRes.type === 'basic') {
            caches.open(CACHE_NAME).then(function (cache) {
              cache.put(req, networkRes.clone());
            }).catch(function () {});
          }
        }).catch(function () {});
        return cached;
      }

      return fetch(req).then(function (networkRes) {
        if (networkRes && networkRes.ok && networkRes.type === 'basic') {
          const copy = networkRes.clone();
          caches.open(CACHE_NAME).then(function (cache) {
            cache.put(req, copy);
          }).catch(function () {});
        }
        return networkRes;
      }).catch(function () {
        if (req.mode === 'navigate') {
          return caches.match('./index.html');
        }
        return new Response('Offline', { status: 503, statusText: 'Offline' });
      });
    })
  );
});
