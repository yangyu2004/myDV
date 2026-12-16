// Verifies the shipped pairing page's submission and sessionStorage token-recovery protocol
// without a browser or real credentials.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import { test } from 'node:test';

function loadPairingHtml() {
  return readFileSync(new URL('../core/src/main/resources/pairing/index.html', import.meta.url), 'utf8');
}

function loadPairingScript(serverNow, expiresAt) {
  const html = loadPairingHtml();
  const match = html.match(/<script\b[^>]*>([\s\S]*?)<\/script>/i);
  assert.ok(match, 'pairing/index.html must contain an inline <script>');
  return match[1]
    .replace('__SERVER_NOW_MS__', String(serverNow))
    .replace('__SERVER_EXPIRES_AT_MS__', String(expiresAt));
}

function createSessionStorage(backing = new Map()) {
  return {
    get length() {
      return backing.size;
    },
    key(index) {
      return Array.from(backing.keys())[index] ?? null;
    },
    getItem(key) {
      const normalized = String(key);
      return backing.has(normalized) ? backing.get(normalized) : null;
    },
    setItem(key, value) {
      backing.set(String(key), String(value));
    },
    removeItem(key) {
      backing.delete(String(key));
    },
    clear() {
      backing.clear();
    },
    get size() {
      return backing.size;
    },
    values() {
      return backing.values();
    },
  };
}

function mountPage(fetch, options = {}) {
  const elements = new Map();
  const listeners = new Map();
  const sessionStorage = options.sessionStorage ?? createSessionStorage();
  const location = {
    hash: options.hash ?? ('#' + 'ab'.repeat(32)),
    pathname: '/',
    search: '',
  };
  const history = {
    replaceState(_state, _title, url) {
      if (typeof url === 'string') {
        const hashIndex = url.indexOf('#');
        location.hash = hashIndex >= 0 ? url.slice(hashIndex) : '';
      }
    },
  };
  const document = {
    activeElement: null,
    getElementById(id) {
      if (!elements.has(id)) {
        const element = {
          value: '',
          disabled: false,
          textContent: '',
          onclick: null,
          focusCalls: 0,
          attributes: new Map(),
          setAttribute(name, value) { this.attributes.set(name, String(value)); },
          removeAttribute(name) { this.attributes.delete(name); },
          addEventListener(event, handler) {
            listeners.set(`${id}:${event}`, handler);
          },
          showModal() { element.open = true; },
          close() {
            element.open = false;
            listeners.get(`${id}:close`)?.();
          },
          focus() {
            element.focusCalls++;
            document.activeElement = element;
          },
        };
        elements.set(id, element);
      }
      return elements.get(id);
    },
  };
  const context = vm.createContext({
    document,
    location,
    history,
    sessionStorage,
    fetch,
    AbortController,
    AbortSignal: options.abortSignal ?? AbortSignal,
    setTimeout,
    clearTimeout,
  });
  context.window = context;
  const serverNow = options.serverNow ?? 0;
  let elapsed = 0;
  let tick;
  if (options.countdown) {
    // Exercise the countdown and progress indicators without waiting for a real timer.
    document.querySelector = () => null;
    const getElement = document.getElementById;
    document.getElementById = id => {
      const element = getElement(id);
      element.dataset ??= {};
      element.style ??= {};
      element.classList ??= { toggle() {}, remove() {}, contains: () => false };
      return element;
    };
    Object.assign(context, {
      matchMedia: () => ({ matches: true }),
      performance: { now: () => 1 + elapsed },
      requestAnimationFrame: callback => callback(),
      setInterval(callback) { tick = callback; return 1; },
      clearInterval() { tick = undefined; },
    });
  }
  vm.runInContext(loadPairingScript(serverNow, options.expiresAt ?? serverNow + 300_000), context);
  return {
    elements,
    location,
    sessionStorage,
    advance(ms) { elapsed += ms; tick?.(); },
    cancel: () => listeners.get('cancel:click')(),
    clean: () => listeners.get('clean-cookie:click')(),
    clickOpen: () => listeners.get('open:click')(),
    submit: () => listeners.get('form:submit')({ preventDefault() {} }),
  };
}

test('delayed pairing page stays expired after closing the input dialog', () => {
  const page = mountPage(undefined, { countdown: true, serverNow: 275_000, expiresAt: 300_000 });
  const get = id => page.elements.get(id);
  const digits = () => ['d0', 'd1', 'd2', 'd3'].map(id => get(id).textContent).join('');
  assert.equal(digits(), '0025');
  page.clickOpen();
  page.advance(25_000);
  assert.equal(digits(), '0000');
  assert.match(get('error').textContent, /配对已过期/);
  assert.equal(get('send').disabled, true);
  page.cancel();
  assert.equal(get('open').disabled, true);
  assert.match(get('status').textContent, /配对已过期/);
  assert.match(get('step-caption').textContent, /配对已过期/);
  assert.equal(get('step-pct').textContent, '0%');
});

test('cleaning line breaks preserves the input if the result exceeds the limit', () => {
  const page = mountPage(undefined, { countdown: true });
  page.clickOpen();
  const field = page.elements.get('cookie');
  const original = 'x=1\n'.repeat(16_000) + 'y=2';
  field.value = original;
  page.clean();
  assert.equal(field.value, original);
  assert.match(page.elements.get('error').textContent, /65,536 B/);
});

test('the byte limit counts UTF-8 even when the character count fits', async () => {
  let requests = 0;
  const page = mountPage(async () => { requests++; return { ok: false }; });
  const field = page.elements.get('cookie');
  field.value = '字'.repeat(21_846);
  await page.submit();
  assert.equal(requests, 0);
  assert.match(page.elements.get('error').textContent, /65,536 B/);
  field.value = 'a'.repeat(65_536);
  await page.submit();
  assert.equal(requests, 1);
});

test('receipt is sent only after success is read and its failure does not contradict receipt', async () => {
  const calls = [];
  let successRead = false;
  const page = mountPage(async (url, options) => {
    calls.push({ url, options });
    if (url === '/api/submit') {
      return {
        ok: true,
        async json() {
          successRead = true;
          return { success: true };
        },
      };
    }
    assert.equal(url, '/api/acknowledge');
    assert.equal(successRead, true);
    throw new Error('Server closed the receipt response');
  });
  page.elements.get('cookie').value = 'sessionid=synthetic-page';
  await page.submit();
  assert.equal(calls.length, 2);
  assert.equal(calls[1].options.headers['X-Pairing-Token'], 'ab'.repeat(32));
  assert.equal(calls[1].options.credentials, 'omit');
  assert.equal(calls[1].options.keepalive, true);
  assert.equal(page.elements.get('cookie').value, '');
  assert.equal(page.elements.get('open').disabled, true);
  assert.match(page.elements.get('status').textContent, /电视已收到/);
});

test('failed submission remains retryable and never confirms a receipt', async () => {
  const calls = [];
  const page = mountPage(async (url) => {
    calls.push(url);
    return { ok: false };
  });
  page.elements.get('cookie').value = 'sessionid=synthetic-page';
  await page.submit();
  assert.deepEqual(calls, ['/api/submit']);
  assert.equal(page.elements.get('send').disabled, false);
  assert.equal(page.elements.get('cancel').disabled, false);
  assert.match(page.elements.get('status').textContent, /发送未成功/);
});

test('reloaded page restores token from sessionStorage, submits successfully, and clears stored token', async () => {
  const storage = createSessionStorage();
  const expectedToken = 'cd'.repeat(32);

  // 1. Initial load from QR code URL with #token fragment.
  const initial = mountPage(async () => {
    throw new Error('No network call expected on initial mount');
  }, { hash: '#' + expectedToken, sessionStorage: storage });
  assert.equal(initial.location.hash, '');
  assert.equal(initial.elements.get('open').disabled, false);
  assert.equal(storage.size, 1);
  assert.ok([...storage.values()].some((value) => value.includes(expectedToken)));

  // 2. Page reload after URL fragment was cleared: token must recover from sessionStorage.
  const calls = [];
  const reloaded = mountPage(async (url, options) => {
    calls.push({ url, options });
    if (url === '/api/submit') {
      return {
        ok: true,
        async json() {
          return { success: true };
        },
      };
    }
    assert.equal(url, '/api/acknowledge');
    return { ok: true };
  }, { hash: '', sessionStorage: storage });

  assert.equal(reloaded.elements.get('open').disabled, false);
  reloaded.elements.get('cookie').value = 'sessionid=restored-after-reload';
  await reloaded.submit();

  assert.equal(calls.length, 2);
  const submitPayload = JSON.parse(calls[0].options.body);
  assert.equal(submitPayload.token, expectedToken);
  assert.equal(submitPayload.cookie, 'sessionid=restored-after-reload');
  assert.equal(calls[1].options.headers['X-Pairing-Token'], expectedToken);
  assert.equal(storage.size, 0);
  assert.equal(reloaded.elements.get('open').disabled, true);

  // 3. Subsequent reload after completion must no longer have a token in sessionStorage.
  const afterCompletion = mountPage(async () => {
    throw new Error('No network call expected');
  }, { hash: '', sessionStorage: storage });
  assert.equal(afterCompletion.elements.get('open').disabled, true);
});

test('pairing HTML preserves no-referrer policy, vh fallback, compatible backdrop, and dialog focus fallback', () => {
  const html = loadPairingHtml();
  assert.match(html, /<meta\s+name="referrer"\s+content="no-referrer">/i);
  assert.match(html, /margin:12vh auto;margin:12dvh auto/);
  assert.match(html, /dialog::backdrop\{background:rgba\(0,0,0,\.6\)\}/);

  const page = mountPage(async () => ({ ok: false }));
  page.clickOpen();
  assert.equal(page.elements.get('cookie').focusCalls, 1);
});

test('AbortSignal.timeout TimeoutError surfaces timeout message and keeps form retryable', async () => {
  let receivedSignal = null;
  const fakeSignal = { aborted: false };
  const page = mountPage(async (_url, options) => {
    receivedSignal = options.signal;
    const err = new Error('The operation was aborted due to timeout');
    err.name = 'TimeoutError';
    throw err;
  }, {
    abortSignal: {
      timeout(ms) {
        assert.equal(ms, 10000);
        return fakeSignal;
      },
    },
  });
  page.elements.get('cookie').value = 'sessionid=timeout-test';
  await page.submit();
  assert.equal(receivedSignal, fakeSignal);
  assert.match(page.elements.get('error').textContent, /连接电视超时/);
  assert.equal(page.elements.get('send').disabled, false);
  assert.equal(page.elements.get('cancel').disabled, false);
});
