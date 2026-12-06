import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import vm from 'node:vm';

// Exercise the actual pager and cleanup templates, not a second implementation.
// Android-side eligibility, callback lifecycle, and dialog state are outside this fixture.
const path = new URL('../android/app/src/main/kotlin/com/reivex/browser/downloads/BrowserPackageLinkPaging.kt', import.meta.url);
const kotlin = readFileSync(path, 'utf8');
const constants = Object.fromEntries([...kotlin.matchAll(/const val (\w+) = (\d+)\b/g)]
    .map(([, name, value]) => [name, Number(value)]));
const stateKey = kotlin.match(/val key = JSONObject\.quote\("([^"]+)"\)/)?.[1];
assert.ok(stateKey, 'pager state key was not found');

function template(name) {
    const start = kotlin.indexOf(`fun ${name}(`);
    assert.notEqual(start, -1, `missing ${name}`);
    const match = kotlin.slice(start).match(/return\s+"""([\s\S]*?)"""\.trimIndent\(\)/);
    assert.ok(match, `missing template for ${name}`);
    return match[1];
}

const scanSource = template('buildScript');
const cleanupSource = template('cleanupScript');
const page = 'https://site.example.test/watch?id=1#episode';

function render(source, { session = 'session-a', expectedPage = page, position = 0 } = {}) {
    const values = { ...constants, key: JSON.stringify(stateKey), session: JSON.stringify(session),
        page: JSON.stringify(expectedPage), position };
    return source.replace(/\$([A-Za-z_]\w*)/g, (_, key) => {
        assert.ok(Object.hasOwn(values, key), `unexpected Kotlin interpolation: ${key}`);
        return values[key];
    });
}

test('pager and cleanup templates compile without a fetch, media-control or bridge call', () => {
    for (const source of [scanSource, cleanupSource]) {
        const script = render(source);
        assert.doesNotThrow(() => new vm.Script(script));
        assert.doesNotMatch(script, /\b(?:fetch|XMLHttpRequest|WebSocket|sendBeacon|postMessage|ReiVexMedia|addJavascriptInterface)\b/);
        assert.doesNotMatch(script, /\.\s*(?:click|load|play|pause)\s*\(/);
    }
});

function element(localName, attrs = {}, children = []) {
    const node = {
        localName, nodeType: 1, hidden: false, parentElement: null,
        style: { display: 'block', visibility: 'visible', opacity: '1' },
        bounds: { width: 40, height: 24 }, children,
        getAttribute(name) { return attrs[name] ?? null; },
        hasAttribute(name) { return Object.hasOwn(attrs, name); },
        getBoundingClientRect() { return this.bounds; },
        getClientRects() { return this.bounds.width > 0 && this.bounds.height > 0 ? [this.bounds] : []; },
    };
    children.forEach(child => { child.parentElement = node; });
    return node;
}

const anchor = (href, attrs) => element('a', { href, ...attrs });

function fixture(t, children, { href = page, isTop = true } = {}) {
    const attempts = [];
    const forbidden = name => function () {
        attempts.push(name);
        throw new Error(`Unexpected side effect: ${name}`);
    };
    const root = element('html', {}, children);
    function interceptControls(node) {
        for (const method of ['click', 'load', 'play', 'pause']) node[method] = forbidden(`${node.localName}.${method}`);
        if (node.localName === 'iframe') {
            Object.defineProperty(node, 'contentWindow', { get: forbidden('iframe.contentWindow') });
            Object.defineProperty(node, 'contentDocument', { get: forbidden('iframe.contentDocument') });
        }
        node.children.forEach(interceptControls);
    }
    interceptControls(root);

    const observers = [];
    let treeWalks = 0;
    const window = { postMessage: forbidden('postMessage'), ReiVexMedia: { postMessage: forbidden('ReiVexMedia.postMessage') } };
    window.top = isTop ? window : { postMessage: forbidden('top.postMessage') };
    const context = vm.createContext({
        window, location: { href, protocol: new URL(href).protocol }, URL,
        fetch: forbidden('fetch'), XMLHttpRequest: forbidden('XMLHttpRequest'),
        WebSocket: forbidden('WebSocket'), postMessage: forbidden('global.postMessage'),
        navigator: { sendBeacon: forbidden('sendBeacon') },
        document: {
            documentElement: root,
            createTreeWalker(node, mask) {
                assert.equal(mask, 1);
                treeWalks++;
                const entries = [...node.children].reverse();
                return {
                    nextNode() {
                        const next = entries.pop();
                        if (!next) return null;
                        for (let i = next.children.length - 1; i >= 0; i--) entries.push(next.children[i]);
                        return next;
                    },
                };
            },
        },
        NodeFilter: { SHOW_ELEMENT: 1 }, getComputedStyle: node => node.style,
        MutationObserver: class {
            constructor(callback) { this.callback = callback; observers.push(this); }
            observe(node) { assert.equal(node, root); this.connected = true; }
            disconnect() { this.connected = false; }
        },
    });
    // Scanner catches several DOM errors by design; do not let caught sentinel throws hide attempts.
    t.after(() => assert.deepEqual(attempts, [], 'local DOM read attempted a network/media/iframe action'));
    return {
        root, observers,
        treeWalks: () => treeWalks,
        scan: options => JSON.parse(vm.runInContext(render(scanSource, options), context, { timeout: 1000 })),
        cleanup: options => vm.runInContext(render(cleanupSource, options), context, { timeout: 1000 }),
    };
}

test('unmatched URL, plain HTTP and subframes fail before inspecting the DOM', t => {
    const changedFragment = fixture(t, [anchor('/movie.mp4')], { href: page.replace('#episode', '#next') });
    const changedQuery = fixture(t, [anchor('/movie.mp4')], { href: page.replace('id=1', 'id=2') });
    const http = 'http://site.example.test/watch?id=1#episode';
    const plainHttp = fixture(t, [anchor('/movie.mp4')], { href: http });
    const subframe = fixture(t, [anchor('/movie.mp4')], { isTop: false });
    for (const [dom, options] of [[changedFragment, {}], [changedQuery, {}], [plainHttp, { expectedPage: http }], [subframe, {}]]) {
        assert.equal(dom.scan(options).stale, true);
        assert.equal(dom.treeWalks(), 0);
        assert.equal(dom.observers.length, 0);
    }
});

test('reads only rendered eligible anchors, retaining signed query and fragment as delivered by the DOM', t => {
    const hidden = element('section', { 'aria-hidden': 'true' }, [anchor('/hidden.pdf')]);
    const transparent = element('section', {}, [anchor('/transparent.webm')]);
    transparent.style.opacity = '0';
    const zeroWidth = anchor('/zero.mp4');
    zeroWidth.bounds.width = 0;
    const dom = fixture(t, [
        anchor('/one.mp4?part=1&signature=demo%2Fvalue#time'),
        anchor('/one.mp4?signature=demo%2fvalue&part=1'),
        anchor('/attachment', { download: '' }),
        hidden, transparent, zeroWidth,
        anchor('/landing.html'), anchor('javascript:void(0)', { download: '' }),
        anchor('https://name@site.example.test/private.mp4'),
        element('iframe', { src: 'https://embedded.example.test/watch' }), element('video', { src: '/clip.mp4' }),
    ]);
    const block = dom.scan();
    assert.equal(block.stale, false);
    assert.equal(block.done, true);
    assert.deepEqual(block.links, [
        { url: 'https://site.example.test/one.mp4?part=1&signature=demo%2Fvalue#time', evidence: 'extension', bytes: null },
        { url: 'https://site.example.test/one.mp4?signature=demo%2fvalue&part=1', evidence: 'extension', bytes: null },
        { url: 'https://site.example.test/attachment', evidence: 'download-attribute', bytes: null },
    ]);
    assert.equal(dom.observers[0].connected, false, 'completed read should disconnect');
});

test('link and node budgets advance the cursor instead of declaring a partial scan finished', t => {
    assert.equal(constants.PAGE_SIZE, 48);
    assert.equal(constants.MAX_NODES_PER_CALL, 4096);
    const prepended = Array.from({ length: constants.MAX_NODES_PER_CALL }, () => element('span'));
    const links = Array.from({ length: constants.PAGE_SIZE + 1 }, (_, i) => anchor(`/audio-${i}.mp3`));
    const dom = fixture(t, [...prepended, ...links]);
    const cappedByNodes = dom.scan();
    assert.equal(cappedByNodes.done, false);
    assert.equal(cappedByNodes.scanned, constants.MAX_NODES_PER_CALL);
    assert.deepEqual(cappedByNodes.links, []);
    const cappedByLinks = dom.scan({ position: cappedByNodes.nextPosition });
    assert.equal(cappedByLinks.done, false);
    assert.equal(cappedByLinks.links.length, constants.PAGE_SIZE);
    const end = dom.scan({ position: cappedByLinks.nextPosition });
    assert.equal(end.done, true);
    assert.deepEqual(end.links.map(link => link.url), [`https://site.example.test/audio-${constants.PAGE_SIZE}.mp3`]);
    assert.equal(dom.treeWalks(), 1, 'same session continues the existing walker');
});

test('DOM mutation invalidates the old cursor; a fresh read sees only the new DOM', t => {
    const links = Array.from({ length: constants.PAGE_SIZE }, (_, i) => anchor(`/before-${i}.pdf`));
    const dom = fixture(t, links);
    const original = dom.scan();
    assert.equal(original.done, false);
    const replacement = anchor('/after.pdf');
    replacement.parentElement = dom.root;
    dom.root.children = [replacement];
    dom.observers[0].callback([{ type: 'childList', addedNodes: [replacement], removedNodes: links }]);
    assert.equal(dom.scan({ position: original.nextPosition }).stale, true);
    assert.equal(dom.observers[0].connected, false);
    const reread = dom.scan({ session: 'session-b' });
    assert.equal(reread.session, 'session-b');
    assert.equal(reread.position, 0);
    assert.equal(reread.done, true);
    assert.deepEqual(reread.links.map(link => link.url), ['https://site.example.test/after.pdf']);
});

test('late cleanup is scoped to its session, and a matching cleanup disconnects', t => {
    const links = Array.from({ length: constants.PAGE_SIZE + 1 }, (_, i) => anchor(`/clip-${i}.mp4`));
    const dom = fixture(t, links);
    assert.equal(dom.scan().done, false);
    assert.equal(dom.scan({ session: 'session-b' }).done, false);
    assert.equal(dom.observers[0].connected, false, 'new session disconnects previous walker');
    assert.equal(dom.cleanup(), false, 'old cleanup must not disconnect the new session');
    assert.equal(dom.observers[1].connected, true);
    assert.equal(dom.cleanup({ session: 'session-b', expectedPage: `${page}-other` }), false);
    assert.equal(dom.cleanup({ session: 'session-b' }), true);
    assert.equal(dom.observers[1].connected, false);
});
