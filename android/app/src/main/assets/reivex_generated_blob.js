// Requires a separately registered AndroidX WebView isolated execution world for the
// exact HTTPS origin. Never install this script, or its listener, in the page world.
(() => {
  "use strict";
  if (window.top !== window || !window.isSecureContext || location.protocol !== "https:") return;
  const sink = globalThis.reiVexGeneratedBlobSink;
  if (!sink || typeof sink.postMessage !== "function") return;
  const post = sink.postMessage.bind(sink);
  const localFetch = globalThis.fetch.bind(globalThis);
  const maxLinks = 32;
  const maxManifest = 24 * 1024;
  const maxBytes = 4 * 1024 * 1024;
  const maxChunk = 64 * 1024;
  const maxURL = 512;
  const maxLabel = 160;
  // Native must check all limits independently before accepting any control or binary packet.
  const control = (type, token, fields) => post(JSON.stringify({ type, token, ...fields }));
  let offered = null;
  let active = null;

  function documentMatches(origin, page) {
    return window.top === window && window.isSecureContext && location.protocol === "https:" &&
      document.visibilityState === "visible" && location.origin === origin && location.href === page;
  }
  function blobHref(anchor, origin) {
    if (!(anchor instanceof HTMLAnchorElement) || anchor.ownerDocument !== document ||
        !anchor.isConnected || anchor.getRootNode() !== document || !anchor.hasAttribute("download")) return null;
    const raw = anchor.getAttribute("href");
    if (typeof raw !== "string" || raw.length > maxURL || !raw.startsWith("blob:")) return null;
    try {
      const link = new URL(raw);
      if (link.protocol !== "blob:" || link.origin !== origin || raw !== link.href ||
          link.search || link.hash || !link.pathname.startsWith(origin + "/")) return null;
      const id = link.pathname.slice(origin.length + 1);
      return /^[a-zA-Z0-9_-]{1,128}$/.test(id) ? raw : null;
    } catch (_) {
      return null;
    }
  }
  function visible(anchor) {
    const r = anchor.getBoundingClientRect();
    const left = Math.max(0, r.left);
    const top = Math.max(0, r.top);
    const right = Math.min(innerWidth, r.right);
    const bottom = Math.min(innerHeight, r.bottom);
    if (!(right > left && bottom > top)) return false;
    let depth = 0;
    for (let node = anchor; node; node = node.parentElement) {
      if (++depth > 64 || node.hasAttribute("hidden") || node.hasAttribute("inert") ||
          node.getAttribute("aria-hidden") === "true") return false;
      const style = getComputedStyle(node);
      if (style.display === "none" || style.visibility !== "visible" || !(Number(style.opacity) > 0)) return false;
    }
    const front = document.elementFromPoint((left + right) / 2, (top + bottom) / 2);
    return front === anchor || (front !== null && anchor.contains(front));
  }
  function probe(origin, page) {
    offered = null;
    if (active || !documentMatches(origin, page)) return null;
    const walker = document.createTreeWalker(document, NodeFilter.SHOW_ELEMENT);
    const result = [];
    const anchors = new Map();
    const seen = new Set();
    let node;
    let visited = 0;
    while (++visited <= 3_000 && result.length < maxLinks && (node = walker.nextNode())) {
      const href = blobHref(node, origin);
      if (!href || seen.has(href) || !visible(node)) continue;
      const suggestedName = (node.getAttribute("download") || "").slice(0, maxLabel) || null;
      const label = ((node.getAttribute("aria-label") || "").slice(0, maxLabel) ||
        suggestedName || "Arquivo da página");
      const id = result.length + 1;
      anchors.set(id, { anchor: node, href });
      seen.add(href);
      result.push({ id, href, label, suggestedName });
      if (JSON.stringify({ offers: result }).length > maxManifest) {
        result.pop();
        anchors.delete(id);
        break;
      }
    }
    if (result.length === 0) return null;
    offered = { anchors, origin, page, expiresAt: performance.now() + 60_000 };
    return { offers: result };
  }

  function packet(token, offset, payload) {
    const bytes = new Uint8Array(21 + payload.byteLength);
    bytes[0] = 1; // protocol version; the offset occupies 4 network-order bytes.
    for (let i = 0; i < 16; i++) bytes[1 + i] = Number.parseInt(token.slice(i * 2, i * 2 + 2), 16);
    new DataView(bytes.buffer).setUint32(17, offset, false);
    bytes.set(payload, 21);
    return bytes.buffer;
  }
  function matchesActive(job) {
    return active === job && !job.abort.signal.aborted && documentMatches(job.origin, job.page) &&
      blobHref(job.anchor, job.origin) === job.href;
  }
  function accept(token) {
    const job = active;
    if (!job || job.token !== token || !matchesActive(job) || !job.release) return false;
    const release = job.release;
    job.release = null;
    release(true);
    return true;
  }
  function cancel(token) {
    if (token === null) {
      const hadOffer = offered !== null;
      offered = null;
      return hadOffer;
    }
    const job = active;
    if (!job || job.token !== token) return false;
    job.abort.abort();
    if (job.release) {
      const release = job.release;
      job.release = null;
      release(false);
    }
    return true;
  }

  async function read(job) {
    const { href, token } = job;
    let reader;
    let response;
    let finished = false;
    const timeout = setTimeout(() => cancel(token), 15_000);
    try {
      response = await localFetch(href, {
        method: "GET", mode: "same-origin", credentials: "omit", redirect: "error",
        cache: "no-store", signal: job.abort.signal,
      });
      if (!matchesActive(job) || !response || response.status !== 200 || response.redirected ||
          response.url !== href || !response.body) return;
      const declaredLength = response.headers.get("Content-Length") || "";
      if (!/^[1-9][0-9]{0,6}$/.test(declaredLength)) return;
      const size = Number(declaredLength);
      if (size > maxBytes) return;
      const rawType = response.headers.get("Content-Type") || "";
      if (!rawType || rawType.length > 128) return;
      const contentType = /^text\/plain; *charset=utf-8$/i.test(rawType) ? "text/plain" : rawType;
      // Native applies its MIME allowlist and opts in before any payload bytes reach the bridge.
      const authorized = new Promise(resolve => { job.release = resolve; });
      control("start", token, { href, contentType, size });
      if (!await authorized || !matchesActive(job)) return;
      reader = response.body.getReader();
      let offset = 0;
      while (true) {
        const { done, value } = await reader.read();
        if (!matchesActive(job)) return;
        if (done) break;
        if (!(value instanceof Uint8Array) || value.byteLength < 1 || value.byteLength > size - offset) return;
        for (let i = 0; i < value.byteLength; i += maxChunk) {
          const part = value.subarray(i, i + maxChunk);
          post(packet(token, offset, part));
          offset += part.byteLength;
        }
      }
      if (offset !== size || !matchesActive(job)) return;
      control("finish", token);
      finished = true;
    } catch (_) {
      // Includes revoked objects, partition/MediaSource failures and cancellation.
    } finally {
      clearTimeout(timeout);
      if (!finished) {
        job.abort.abort();
        // Cleanup must not delay revoking the selection, even if a stream's cancel never settles.
        try {
          const draining = reader ? reader.cancel() : response?.body?.cancel();
          draining?.catch(() => {});
        } catch (_) {}
      }
      if (reader) {
        try { reader.releaseLock(); } catch (_) {}
      }
      if (active === job) active = null;
      if (!finished) {
        try { control("abort", token); } catch (_) {}
      }
    }
  }

  function start(id, href, token, origin, page) {
    const selection = offered;
    offered = null; // consume even an invalid native selection; the user must reopen the picker.
    if (!selection || active || typeof token !== "string" || !/^[0-9a-f]{32}$/.test(token) ||
        selection.origin !== origin || selection.page !== page ||
        performance.now() >= selection.expiresAt || !documentMatches(origin, page)) return false;
    const selected = selection.anchors.get(id);
    if (!selected || selected.href !== href || blobHref(selected.anchor, origin) !== href ||
        !visible(selected.anchor)) return false;
    const job = { anchor: selected.anchor, href, token, origin, page, abort: new AbortController(), release: null };
    active = job;
    void read(job);
    return true;
  }

  Object.defineProperty(globalThis, "__reiVexGeneratedBlob", {
    value: Object.freeze({ probe, start, accept, cancel }),
  });
  globalThis.addEventListener("pagehide", () => {
    offered = null;
    if (active) cancel(active.token);
  });
  post("ready");
})();
