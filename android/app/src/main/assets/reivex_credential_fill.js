// Runs exclusively in the AndroidX WebView isolated world, for one HTTPS
// origin. The page does not get a bridge handle. Nothing is sent until a
// browser-initiated probe and a separate authenticated write.
(() => {
  if (window.top !== window || !window.isSecureContext || location.protocol !== 'https:') return;
  let pending = null;
  const valueSetter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
  const token = () => Array.from(crypto.getRandomValues(new Uint8Array(16)),
    n => n.toString(16).padStart(2, '0')).join('');
  const visible = (input) => {
    if (!(input instanceof HTMLInputElement) || !input.isConnected || input.ownerDocument !== document ||
        input.disabled || input.readOnly || input.matches(':disabled') || input.value !== '' ||
        input.closest('[hidden],[inert],[aria-hidden="true"]')) return false;
    const rect = input.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0 || rect.right <= 0 || rect.bottom <= 0 ||
        rect.left >= innerWidth || rect.top >= innerHeight) return false;
    for (let node = input; node instanceof Element; node = node.parentElement) {
      const style = getComputedStyle(node);
      if (style.display === 'none' || style.visibility !== 'visible' || Number(style.opacity) <= 0) return false;
    }
    const x = Math.min(innerWidth - 1, Math.max(0, rect.left + rect.width / 2));
    const y = Math.min(innerHeight - 1, Math.max(0, rect.top + rect.height / 2));
    return document.elementFromPoint(x, y) === input;
  };
  function inspect() {
    if (window.top !== window || !window.isSecureContext || document.visibilityState !== 'visible' ||
        location.protocol !== 'https:' || document.forms.length > 64) return null;
    const candidates = [];
    const baseTarget = document.querySelector('base[target]');
    if (baseTarget && !['', '_self'].includes(baseTarget.target.toLowerCase())) return null;
    for (const form of document.forms) {
      if (!form.isConnected || typeof form.action !== 'string' || typeof form.method !== 'string' ||
          form.method.toUpperCase() !== 'POST' || typeof form.target !== 'string' ||
          !['', '_self'].includes(form.target.toLowerCase()) || form.elements.length > 64) continue;
      const action = new URL(form.action, location.href);
      if (action.protocol !== 'https:' || action.origin !== location.origin || action.username || action.password) continue;
      const elements = Array.from(form.elements);
      if (elements.some(el => ['formaction','formmethod','formtarget'].some(attr => el.hasAttribute(attr)))) continue;
      const inputs = elements.filter(el => el instanceof HTMLInputElement);
      const passwords = inputs.filter(el => el.type === 'password');
      if (passwords.length !== 1 || passwords[0].autocomplete.split(/\s+/).includes('new-password')) continue;
      const pass = passwords[0];
      const users = inputs.filter(el => ['text','email'].includes(el.type) &&
        !el.autocomplete.split(/\s+/).some(v => ['new-password','one-time-code'].includes(v)));
      if (users.length !== 1 || !visible(users[0]) || !visible(pass)) continue;
      if (users[0].form !== form || pass.form !== form) continue;
      candidates.push({form, user: users[0], pass, action: action.href, url: location.href});
    }
    return candidates.length === 1 ? candidates[0] : null;
  }
  const report = (data) => ({ token: data.token, url: data.url, action: data.action });
  const same = (candidate, nonce) => pending && candidate && pending.token === nonce &&
    performance.now() < pending.expires && candidate.form === pending.form &&
    candidate.user === pending.user && candidate.pass === pending.pass &&
    candidate.url === pending.url && candidate.action === pending.action;
  const api = Object.freeze({
    probe: () => {
      pending = null;
      const candidate = inspect();
      if (!candidate) return null;
      pending = { ...candidate, token: token(), expires: performance.now() + 120000 };
      return report(pending);
    },
    recheck: nonce => {
      const candidate = inspect();
      return same(candidate, nonce) ? report(pending) : null;
    },
    fill: (nonce, expectedOrigin, expectedUrl, username, password) => {
      const candidate = inspect();
      const allowed = same(candidate, nonce) && location.origin === expectedOrigin &&
        location.href === expectedUrl && typeof username === 'string' && typeof password === 'string' &&
        username.length > 0 && password.length > 0;
      pending = null;
      if (!allowed) return false;
      // Native setters inside the isolated world; no submit, focus, click
      // or programmatically dispatched input event.
      valueSetter.call(candidate.user, username);
      valueSetter.call(candidate.pass, password);
      return true;
    }
  });
  Object.defineProperty(globalThis, '__reiVexCredentialFill', {value: api, configurable: false});
  globalThis.reiVexFillReady.postMessage('ready');
})();
