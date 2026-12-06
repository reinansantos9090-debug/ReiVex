const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const code = fs.readFileSync(path.join(__dirname, '../../main/assets/reivex_generated_blob.js'), 'utf8');
const origin = 'https://files.example.test:8443';
const page = origin + '/document';
const href = 'blob:' + origin + '/1321c37f-43a6-47dd-963b-222ec999af40';
const token = '0123456789abcdef0123456789abcdef';
const wait = () => new Promise(resolve => setImmediate(resolve));

function fixture({ frame = false, noSink = false, protocol = 'https:' } = {}) {
  const doc = {
    visibilityState: 'visible', nodes: [], visited: 0,
    elementFromPoint: (_, y) => doc.nodes.find(n => n.front && y >= n.y && y < n.y + 10) ?? null,
    createTreeWalker(root) {
      assert.equal(root, doc);
      let i = 0;
      return { nextNode() { doc.visited++; return doc.nodes[i++]; } };
    },
  };
  class Anchor {
    constructor({ link = href, name = 'report.txt', label, y, hidden = false, root = doc } = {}) {
      this.y = y ?? 10 + doc.nodes.length * 12;
      this.ownerDocument = doc;
      this.isConnected = true;
      this.parentElement = null;
      this.front = true;
      this.root = root;
      this.attrs = new Map([['href', link]]);
      if (name !== null) this.attrs.set('download', name);
      if (label !== undefined) this.attrs.set('aria-label', label);
      if (hidden) this.attrs.set('hidden', '');
      doc.nodes.push(this);
    }
    hasAttribute(attr) { return this.attrs.has(attr); }
    getAttribute(attr) { return this.attrs.get(attr) ?? null; }
    getRootNode() { return this.root; }
    getBoundingClientRect() { return { left: 10, right: 40, top: this.y, bottom: this.y + 10 }; }
    contains(node) { return node === this; }
  }
  const messages = [];
  const requests = [];
  const listeners = {};
  const mockedTimers = new Map();
  let t = 10;
  let bytes = new Uint8Array([65, 66, 67]);
  let readCount = 0;
  let readerCreated = false;
  let canceled = false;
  let fail = false;
  let hold = false;
  let responseOptions = {};
  const env = {
    document: doc, location: { protocol, origin, href: page }, HTMLAnchorElement: Anchor, URL,
    isSecureContext: true, NodeFilter: { SHOW_ELEMENT: 1 }, innerWidth: 300, innerHeight: 1_000,
    Uint8Array, DataView, AbortController, performance: { now: () => t },
    setTimeout: job => { const id = Symbol(); mockedTimers.set(id, job); return id; },
    clearTimeout: id => mockedTimers.delete(id),
    getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1' }),
    addEventListener: (key, listener) => { listeners[key] = listener; },
    fetch: async (address, options) => {
      requests.push({ address, options });
      if (fail) throw new TypeError('unsupported Blob entry');
      return {
        url: address, status: 200, redirected: false,
        headers: { get: key => ({
          'Content-Type': 'text/plain; charset=UTF-8', 'Content-Length': String(bytes.byteLength),
          ...responseOptions.headers,
        })[key] },
        body: {
          cancel() { canceled = true; return Promise.resolve(); },
          getReader() {
            readerCreated = true;
            return {
              read() {
                readCount++;
                if (hold) return new Promise((_, reject) => {
                  options.signal.addEventListener('abort', () => reject(new Error('aborted')), { once: true });
                });
                return Promise.resolve(readCount === 1 ? { value: bytes } : { done: true });
              },
              cancel() { canceled = true; return Promise.resolve(); },
              releaseLock() {},
            };
          },
        },
        ...Object.fromEntries(Object.entries(responseOptions).filter(([key]) => key !== 'headers')),
      };
    },
  };
  if (!noSink) env.reiVexGeneratedBlobSink = { postMessage(value) { messages.push(value); } };
  env.window = env;
  env.top = frame ? {} : env;
  vm.runInNewContext(code, env);
  const controls = () => messages.filter(v => typeof v === 'string' && v !== 'ready').map(v => JSON.parse(v));
  const binary = () => messages.filter(v => typeof v !== 'string');
  return {
    doc, Anchor, api: env.__reiVexGeneratedBlob, loc: env.location, requests, messages,
    controls, binary, listeners, advance(delta) { t += delta; },
    timeout() { mockedTimers.values().next().value?.(); },
    response(opts) { responseOptions = opts; }, payload(value) { bytes = value; },
    rejectFetch() { fail = true; }, holdRead() { hold = true; },
    state() { return { readerCreated, canceled, readCount }; },
  };
}

function pick(f) {
  const offers = f.api.probe(origin, page)?.offers;
  assert.equal(offers.length, 1);
  return f.api.start(offers[0].id, offers[0].href, token, origin, page);
}

test('ordinary page world without a sink, subframes, and HTTP expose no channel', () => {
  for (const options of [{ noSink: true }, { frame: true }, { protocol: 'http:' }]) {
    const f = fixture(options);
    assert.equal(f.api, undefined);
    assert.deepEqual(f.messages, []);
  }
});

test('only a native chooser probe lists explicit visible top-document links; no automatic capture', () => {
  const f = fixture();
  new f.Anchor({ label: 'Baixar arquivo' });
  new f.Anchor({ link: href + '_cross', root: {} });
  new f.Anchor({ link: href + '_hidden', hidden: true });
  new f.Anchor({ link: href + '_offscreen', y: 2000 });
  new f.Anchor({ link: href + '_nonDownload', name: null });
  new f.Anchor({ link: 'blob:https://elsewhere.example/hash' });
  new f.Anchor({ link: 'blob:null/hash' });
  new f.Anchor({ link: href + '?query' });
  new f.Anchor({ link: href + '#heading' });
  new f.Anchor({ link: href + '/path' });
  new f.Anchor({ link: href + ' ' });
  new f.Anchor({ link: href + 'x'.repeat(512) });
  new f.Anchor({ link: href, label: 'duplicate' });
  assert.deepEqual(f.messages, ['ready']);
  assert.equal(f.api.start(1, href, token, origin, page), false);
  assert.equal(f.api.probe(origin, origin + '/other'), null);
  assert.equal(f.api.probe('https://elsewhere.example', page), null);
  const offers = JSON.parse(JSON.stringify(f.api.probe(origin, page))).offers;
  assert.deepEqual(offers, [{ id: 1, href, label: 'Baixar arquivo', suggestedName: 'report.txt' }]);
  assert.deepEqual(f.requests, []);
  assert.deepEqual(f.messages, ['ready']);
});

test('bounds both DOM work and the offer result', () => {
  const manyNodes = fixture();
  for (let i = 0; i < 3_003; i++) new manyNodes.Anchor({ link: 'https://example.test/' + i });
  assert.equal(manyNodes.api.probe(origin, page), null);
  assert.equal(manyNodes.doc.visited, 3_000);

  const manyOffers = fixture();
  for (let i = 0; i < 40; i++) new manyOffers.Anchor({ link: href + i });
  assert.equal(manyOffers.api.probe(origin, page).offers.length, 32);

  const oversized = fixture();
  for (let i = 0; i < 40; i++) new oversized.Anchor({
    link: href + i, label: '\n'.repeat(160), name: '\u0001'.repeat(160),
  });
  const manifest = oversized.api.probe(origin, page);
  assert.ok(manifest.offers.length > 1 && manifest.offers.length < 32);
  assert.ok(JSON.stringify(manifest).length <= 24 * 1024);
});

test('selection is single-use and rejects a mutated, covered, stale or replaced anchor', () => {
  for (const change of [
    (a) => a.attrs.set('href', href + 'a'),
    (a) => a.front = false,
    (a) => a.isConnected = false,
    (_, f) => f.advance(60_001),
    (_, f) => f.loc.href = page + '#changed',
    (_, f) => { f.doc.visibilityState = 'hidden'; },
    (a, f) => { a.isConnected = false; new f.Anchor(); },
  ]) {
    const f = fixture();
    const a = new f.Anchor();
    assert.equal(f.api.probe(origin, page).offers.length, 1);
    change(a, f);
    assert.equal(f.api.start(1, href, token, origin, page), false);
    assert.equal(f.api.start(1, href, token, origin, page), false);
    assert.deepEqual(f.requests, []);
  }
});

test('explicit dismissal clears offers, but a stale transfer token cannot clear a newer chooser', () => {
  const f = fixture();
  new f.Anchor();
  assert.equal(f.api.probe(origin, page).offers.length, 1);
  assert.equal(f.api.cancel('stale-token'), false);
  assert.equal(f.api.cancel(null), true);
  assert.equal(f.api.cancel(null), false);
  assert.equal(f.api.start(1, href, token, origin, page), false);
  assert.deepEqual(f.requests, []);
});

test('reads exact approved Blob with no credentials or redirects; frames chunks with nonce and offset', async () => {
  const f = fixture();
  const bytes = new Uint8Array(65_541).map((_, i) => i % 256);
  f.payload(bytes);
  new f.Anchor();
  assert.equal(pick(f), true);
  assert.equal(f.api.start(1, href, token, origin, page), false);
  await wait();
  assert.equal(f.requests.length, 1);
  assert.equal(f.requests[0].address, href);
  const opts = f.requests[0].options;
  assert.equal(opts.method, 'GET');
  assert.equal(opts.mode, 'same-origin');
  assert.equal(opts.credentials, 'omit');
  assert.equal(opts.redirect, 'error');
  assert.equal(opts.cache, 'no-store');
  assert.equal(opts.body, undefined);
  assert.deepEqual(f.controls(), [{ type: 'start', token, href, contentType: 'text/plain', size: bytes.length }]);
  assert.equal(f.state().readerCreated, false);
  assert.equal(f.api.accept('wrong'), false);
  assert.equal(f.api.accept(token), true);
  assert.equal(f.api.accept(token), false);
  await wait();
  assert.deepEqual(f.controls().at(-1), { type: 'finish', token });
  const [first, second] = f.binary().map(buf => Buffer.from(buf));
  for (const packet of [first, second]) {
    assert.equal(packet[0], 1);
    assert.equal(packet.subarray(1, 17).toString('hex'), token);
    assert.ok(packet.length <= 21 + 65_536);
  }
  assert.equal(first.readUInt32BE(17), 0);
  assert.equal(second.readUInt32BE(17), 65_536);
  assert.deepEqual(Buffer.concat([first.subarray(21), second.subarray(21)]), Buffer.from(bytes));
});

test('never reads revoked/non-Blob, oversized, malformed, redirected, or unapproved responses', async () => {
  for (const change of [
    f => f.rejectFetch(), // Fetch rejects revoked and non-Blob entries (e.g. MediaSource).
    f => f.response({ headers: { 'Content-Length': '4194305' } }),
    f => f.response({ headers: { 'Content-Length': '1e2' } }),
    f => f.response({ headers: { 'Content-Length': '' } }),
    f => f.response({ url: 'https://other.example/file' }),
    f => f.response({ redirected: true }),
    f => f.response({ status: 206 }),
    f => f.response({ body: null }),
  ]) {
    const f = fixture();
    new f.Anchor();
    change(f);
    assert.equal(pick(f), true);
    await wait();
    assert.deepEqual(f.controls(), [{ type: 'abort', token }]);
    assert.equal(f.state().readerCreated, false);
    assert.deepEqual(f.binary(), []);
  }
  const denied = fixture();
  new denied.Anchor();
  denied.response({ headers: { 'Content-Type': 'application/dash+xml' } });
  assert.equal(pick(denied), true);
  await wait();
  assert.equal(denied.controls()[0].contentType, 'application/dash+xml');
  assert.equal(denied.api.cancel(token), true); // Native policy never accepts this type.
  await wait();
  assert.equal(denied.state().readerCreated, false);
  assert.deepEqual(denied.binary(), []);
});

test('aborts on timeout, pagehide or mismatched payload length instead of publishing a file', async () => {
  const timeout = fixture();
  new timeout.Anchor();
  assert.equal(pick(timeout), true);
  await wait();
  timeout.timeout();
  await wait();
  assert.deepEqual(timeout.controls().at(-1), { type: 'abort', token });
  assert.equal(timeout.state().readerCreated, false);

  const navigated = fixture();
  new navigated.Anchor();
  navigated.holdRead();
  assert.equal(pick(navigated), true);
  await wait();
  assert.equal(navigated.api.accept(token), true);
  await wait();
  navigated.listeners.pagehide();
  await wait();
  assert.equal(navigated.requests[0].options.signal.aborted, true);
  assert.deepEqual(navigated.controls().at(-1), { type: 'abort', token });
  assert.deepEqual(navigated.binary(), []);

  for (const length of ['2', '4']) {
    const wrong = fixture();
    new wrong.Anchor();
    wrong.response({ headers: { 'Content-Length': length } });
    assert.equal(pick(wrong), true);
    await wait();
    assert.equal(wrong.api.accept(token), true);
    await wait();
    assert.deepEqual(wrong.controls().at(-1), { type: 'abort', token });
    assert.equal(wrong.controls().some(event => event.type === 'finish'), false);
  }
});
