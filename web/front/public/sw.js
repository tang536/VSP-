/* VSP 解析 Web 应用外壳 Service Worker
 * - 导航请求：网络优先，离线回退到缓存的 index.html / offline.html
 * - 静态资源：缓存优先 + 后台刷新
 * - /api：一律走网络，不做离线缓存（下载进度、解析结果必须是实时的）
 */
const CACHE_VERSION = 'vsp-shell-v1';
const CORE_ASSETS = [
  '/',
  '/index.html',
  '/offline.html',
  '/manifest.webmanifest',
  '/favicon.svg',
  '/icons.svg',
  '/icon-192.png',
  '/icon-512.png',
  '/icon-maskable-512.png',
  '/apple-touch-icon.png',
];

self.addEventListener('install', event => {
  event.waitUntil((async () => {
    const cache = await caches.open(CACHE_VERSION);
    await Promise.allSettled(
      CORE_ASSETS.filter(u => u !== '/index.html').map(u =>
        cache.add(new Request(u, { cache: 'reload' })),
      ),
    );
    // 首页和构建产物带哈希，安装时现取 HTML 并解析出 /assets/* 一起预缓存
    try {
      const res = await fetch('/index.html', { cache: 'no-store' });
      if (res && res.ok) {
        const html = await res.clone().text();
        await cache.put('/index.html', res);
        const assets = new Set();
        const re = /(?:src|href)=["'](\/[^"']+)["']/g;
        let m;
        while ((m = re.exec(html))) {
          const u = m[1];
          if (u.startsWith('/assets/') || /\.(?:js|css|png|svg|ico|woff2?)$/i.test(u)) {
            assets.add(u);
          }
        }
        await Promise.allSettled(
          [...assets].map(u => cache.add(new Request(u, { cache: 'reload' })).catch(() => {})),
        );
      }
    } catch {
      // 首次安装时若网络不可用，至少已缓存 offline.html，安装不失败
    }
    await self.skipWaiting();
  })());
});

self.addEventListener('activate', event => {
  event.waitUntil((async () => {
    const keys = await caches.keys();
    await Promise.all(
      keys.filter(k => k.startsWith('vsp-shell-') && k !== CACHE_VERSION).map(k => caches.delete(k)),
    );
    await self.clients.claim();
  })());
});

self.addEventListener('message', event => {
  const data = event.data || {};
  if (data.type === 'SKIP_WAITING') {
    self.skipWaiting();
  } else if (data.type === 'CLEAR_CACHE') {
    event.waitUntil(caches.keys().then(keys => Promise.all(keys.map(k => caches.delete(k)))));
  }
});

self.addEventListener('fetch', event => {
  const req = event.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (url.origin !== self.location.origin) return;
  if (url.pathname.startsWith('/api/')) return;
  if (url.pathname === '/sw.js') return;

  if (req.mode === 'navigate') {
    event.respondWith((async () => {
      try {
        const fresh = await fetch(req);
        if (fresh && fresh.ok) {
          const copy = fresh.clone();
          caches.open(CACHE_VERSION).then(c => c.put('/index.html', copy)).catch(() => {});
          return fresh;
        }
        throw new Error('offline');
      } catch {
        const cache = await caches.open(CACHE_VERSION);
        const cached = (await cache.match('/index.html')) || (await cache.match('/'));
        if (cached) return cached;
        const offline = await cache.match('/offline.html');
        if (offline) return offline;
        return new Response('当前处于离线状态', {
          status: 503,
          headers: { 'Content-Type': 'text/plain; charset=utf-8' },
        });
      }
    })());
    return;
  }

  event.respondWith((async () => {
    const cache = await caches.open(CACHE_VERSION);
    const cached = await cache.match(req);
    const network = fetch(req).then(res => {
      if (res && res.ok && res.type === 'basic') {
        cache.put(req, res.clone()).catch(() => {});
      }
      return res;
    }).catch(() => null);
    if (cached) {
      network.catch(() => {});
      return cached;
    }
    const res = await network;
    if (res) return res;
    return new Response('', { status: 504, statusText: 'Offline' });
  })());
});
