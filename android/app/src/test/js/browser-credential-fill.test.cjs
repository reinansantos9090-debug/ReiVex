const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const { webcrypto } = require('node:crypto');
const path = require('node:path');

const code = fs.readFileSync(path.join(__dirname, '../../main/assets/reivex_credential_fill.js'), 'utf8');
function fixture({ frame = false } = {}) {
  const loc = new URL('https://login.example:8443/sign-in');
  const doc = {
    visibilityState: 'visible', forms: [], querySelector: () => null,
    elementFromPoint: (x, y) => y < 50 ? form.elements[0] : form.elements[1],
  };
  class Element {
    constructor() { this.parentElement = null; this.isConnected = true; this.attrs = new Set(); }
    hasAttribute(attr) { return this.attrs.has(attr); }
  }
  class Input extends Element {
    constructor(type, y) { super(); this.type = type; this.y = y; this.autocomplete = ''; this._value = ''; this.ownerDocument = doc; }
    get value() { return this._value; }
    set value(value) { this._value = value; }
    getBoundingClientRect() { return { width: 30, height: 20, right: 40, bottom: this.y + 20, left: 10, top: this.y }; }
    closest() { return this.hidden ? this : null; }
    matches() { return false; }
  }
  const user = new Input('email', 20);
  const pass = new Input('password', 70);
  const form = new Element();
  form.method = 'post';
  form.target = '_self';
  form.action = new URL('/session', loc).href;
  form.elements = [user, pass];
  user.form = pass.form = form;
  doc.forms = [form];
  let received = 0;
  const global = {
    document: doc, location: loc, HTMLInputElement: Input, Element, URL, crypto: webcrypto, performance,
    isSecureContext: true, innerWidth: 300, innerHeight: 300,
    getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1' }),
    reiVexFillReady: { postMessage: value => { assert.equal(value, 'ready'); received++; } },
  };
  global.window = global;
  global.top = frame ? {} : global;
  vm.runInNewContext(code, global);
  return { loc, user, pass, form, doc, api: global.__reiVexCredentialFill, received, Input };
}

test('does not expose the isolated operation in a subframe', () => {
  const f = fixture({ frame: true });
  assert.equal(f.api, undefined);
  assert.equal(f.received, 0);
});

test('fills only the previously reviewed exact form and does not return secrets', () => {
  const f = fixture();
  const result = f.api.probe();
  assert.deepEqual(Object.keys(result).sort(), ['action', 'token', 'url']);
  assert.equal(f.received, 1);
  assert.equal(f.api.recheck(result.token).action, f.form.action);
  assert.equal(f.api.fill(result.token, f.loc.origin, f.loc.href, 'synthetic-user', 'synthetic-pass'), true);
  assert.equal(f.user.value, 'synthetic-user');
  assert.equal(f.pass.value, 'synthetic-pass');
  assert.equal(f.api.fill(result.token, f.loc.origin, f.loc.href, 'no', 'no'), false);
});

test('rejects cross-origin, cross-port, GET, hidden inputs and other browsing targets', () => {
  for (const change of [
    f => f.form.action = 'https://login.example/session',
    f => f.form.action = 'https://foreign.example:8443/session',
    f => f.form.method = 'get',
    f => f.form.target = '_blank',
    f => f.pass.hidden = true,
    f => f.pass.autocomplete = 'new-password',
    f => f.pass.attrs.add('formaction')
  ]) {
    const f = fixture();
    change(f);
    assert.equal(f.api.probe(), null);
  }
});

test('rejects a changed document, action or field after the review', () => {
  for (const change of [
    f => f.loc.pathname = '/other',
    f => f.form.action = new URL('/elsewhere', f.loc).href,
    f => { const p = new f.Input('password', 70); p.form = f.form; f.form.elements[1] = p; },
  ]) {
    const f = fixture();
    const proof = f.api.probe();
    const before = f.loc.href;
    change(f);
    assert.equal(f.api.fill(proof.token, f.loc.origin, before, 'synthetic-user', 'synthetic-pass'), false);
    assert.equal(f.user.value, '');
    assert.equal(f.pass.value, '');
  }
});
