const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../../main/kotlin/com/reivex/browser/downloads/BrowserPackageLinkPaging.kt'), 'utf8');
const script = source.split('private fun buildScript(cursor: Cursor): String {')[1].split('"""')[1];
const constants = Object.fromEntries([...source.matchAll(/const val ([A-Z_]+) = (\d+)/g)].map(([, key, value]) => [key, Number(value)]));
const href = 'https://example.test/files';
const key = '__reivexPackageLinkPagingState';
const session = 'synthetic';
function launch(nodes) {
    const observers = [];
    const root = { nodeType: 1, localName: 'html' };
    const window = {};
    window.top = window;
    const context = vm.createContext({
        window, URL, location: {href, protocol: 'https:'},
        NodeFilter: { SHOW_ELEMENT: 1 },
        document: {
            documentElement: root,
            createTreeWalker: (start) => {
                let index = 0;
                const source = start === root ? nodes : [];
                return { nextNode: () => source[index++] ?? null };
            },
        },
        MutationObserver: class {
            constructor(listener) { this.listener = listener; observers.push(this); }
            observe() {}
            disconnect() { this.closed = true; }
        },
        getComputedStyle: el => ({ display: el.hidden ? 'none' : 'block', visibility: 'visible', opacity: '1' }),
    });
    return {
        observers, window,
        page(position) {
            const values = { ...constants, key: JSON.stringify(key), session: JSON.stringify(session),
                page: JSON.stringify(href), position };
            return JSON.parse(vm.runInContext(script.replace(/\$(\w+)/g, (_, name) => {
                assert.ok(name in values, 'Unknown substitution: ' + name);
                return values[name];
            }), context));
        },
    };
}
function anchor(url, { hidden = false, download = false } = {}) {
    return {
        nodeType: 1, localName: 'a', hidden,
        getAttribute(name) { return name === 'href' ? url : null; },
        hasAttribute(name) { return name === 'download' && download; },
        getBoundingClientRect: () => ({ width: 14, height: 12 }),
        getClientRects: () => [{}],
    };
}
test('reads 237 HTTP(S) links from the top page over bounded chunks only', () => {
    const rows = Array.from({ length: 237 }, (_, i) => anchor('/posters/file-' + i + '.pdf?pick=' + i));
    rows.splice(100, 0, anchor('/hidden.zip', { hidden: true }), anchor('javascript:noop()'),
        anchor('https://someone:secret@example.test/hidden.pdf'), anchor('/page.html'));
    const { page, observers, window } = launch(rows);
    const results = [];
    let i = 0;
    let cursor = 0;
    for (; i < 12; i++) {
        const segment = page(cursor);
        assert.ok(segment.links.length <= 48);
        results.push(...segment.links.map(link => link.url));
        cursor = segment.nextPosition;
        if (segment.done) break;
    }
    assert.equal(results.length, 237);
    assert.equal(new Set(results).size, 237);
    assert.ok(results[236].endsWith('?pick=236'));
    assert.ok(i < 12);
    assert.ok(observers[0].closed);
    assert.equal(window[key], undefined);
});
test('continues after a chunk with only non-eligible nodes', () => {
    const rows = Array.from({ length: constants.MAX_NODES_PER_CALL }, () => ({ localName: 'div' }));
    const { page } = launch([...rows, anchor('/last.epub')]);
    const first = page(0);
    assert.equal(first.links.length, 0);
    assert.equal(first.done, false);
    const last = page(first.nextPosition);
    assert.equal(last.links[0].url, href.replace('/files', '/last.epub'));
    assert.equal(last.done, true);
});
test('invalidates an anchor mutation and disconnects the observer', () => {
    const nodes = Array.from({ length: 60 }, (_, i) => anchor('/doc-' + i + '.zip'));
    const { page, observers, window } = launch(nodes);
    const first = page(0);
    observers[0].listener([{type: 'attributes', target: nodes[1], attributeName: 'href'}]);
    assert.equal(page(first.nextPosition).stale, true);
    assert.equal(window[key], undefined);
});
