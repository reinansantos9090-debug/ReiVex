const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const base = path.join(__dirname, '../../main/kotlin/com/reivex/browser/downloads');
const pager = fs.readFileSync(path.join(base, 'BrowserPackageLinkPaging.kt'), 'utf8');
const oneShot = fs.readFileSync(path.join(base, 'BrowserGuideCollectionJavascript.kt'), 'utf8').split('"""')[1];
const scan = pager.split('private fun buildScript(cursor: Cursor): String {')[1].split('"""')[1];
const cleanup = pager.split('fun cleanupScript(cursor: Cursor): String {')[1].split('"""')[1];
const constants = Object.fromEntries([...pager.matchAll(/const val ([A-Z_]+) = (\d+)/g)]
    .map(([, key, value]) => [key, Number(value)]));
const page = 'https://example.test/files';
const state = '__reivexPackageLinkPagingState';
const bindings = { ...constants, key: JSON.stringify(state), session: '"fixture"', page: JSON.stringify(page), position: 0 };
const bind = (body, values) => body.replace(/\$(\w+)/g, (_, name) => {
    assert.ok(name in values, 'Unknown substitution: ' + name);
    return values[name];
});
const wrapper = bind(oneShot, { scan: bind(scan, bindings), cleanup: bind(cleanup, bindings) });

function fixture(location = page) {
    const window = {};
    window.top = window;
    const root = { localName: 'html' };
    const observers = [];
    let anchorsRead = 0;
    const context = vm.createContext({
        window, location: { href: location, protocol: 'https:' },
        URL, NodeFilter: { SHOW_ELEMENT: 1 },
        document: {
            documentElement: root,
            createTreeWalker: () => ({
                nextNode: () => {
                    const index = ++anchorsRead;
                    return {
                        localName: 'a', nodeType: 1,
                        getAttribute: name => name === 'href' ? 'book-' + index + '.pdf' : null,
                        hasAttribute: () => false,
                        getBoundingClientRect: () => ({width: 16, height: 16}),
                        getClientRects: () => [{}],
                    };
                },
            }),
        },
        getComputedStyle: () => ({display:'block', visibility:'visible', opacity:'1'}),
        MutationObserver: class {
            constructor() { this.closed = false; observers.push(this); }
            observe() {}
            disconnect() { this.closed = true; }
        },
        fetch: () => { throw new Error('unexpected fetch'); },
        XMLHttpRequest: class { constructor() { throw new Error('unexpected XHR'); } },
    });
    return { context, window, observers, reads: () => anchorsRead };
}

test('reads one local result page and tears down paging without another callback', () => {
    const site = fixture();
    const result = JSON.parse(vm.runInContext(wrapper, site.context));
    assert.equal(result.links.length, constants.PAGE_SIZE);
    assert.equal(site.reads(), constants.PAGE_SIZE);
    assert.equal(result.done, false);
    assert.equal(site.observers.length, 1);
    assert.ok(site.observers[0].closed);
    assert.equal(site.window[state], undefined);
});

test('a redirected or changed document is not scanned or mutated', () => {
    const site = fixture('https://example.test/other');
    const result = JSON.parse(vm.runInContext(wrapper, site.context));
    assert.equal(result.stale, true);
    assert.equal(site.reads(), 0);
    assert.equal(site.observers.length, 0);
    assert.equal(site.window[state], undefined);
});
