const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname,
    '../../main/kotlin/com/reivex/browser/downloads/BrowserImageCapture.kt'), 'utf8');
const script = source.split('private val SCRIPT = """')[1].split('"""')[0].replace(
    /\$(MAX_CSS_[A-Z_]+)/g, (_, name) => {
        const declaration = source.match(new RegExp('const val ' + name + ' = (\\d+)'));
        assert.ok(declaration, 'missing shared native limit ' + name);
        return declaration[1];
    });
const page = 'https://example.test/gallery';
const html = 'http://www.w3.org/1999/xhtml';
const bounds = (left = 12, top = 24, width = 300, height = 172) =>
    ({ left, top, right: left + width, bottom: top + height, width, height });

function element(background = 'none', options = {}) {
    const optionsStyle = options.style || {};
    return {
        nodeType: 1,
        namespaceURI: options.namespace || html,
        localName: options.tag || 'div',
        parentElement: options.parent || null,
        getBoundingClientRect: () => options.box || bounds(),
        style: { display: 'block', visibility: 'visible', opacity: '1', backgroundImage: background, ...optionsStyle },
    };
}

class LoadedImage {
    constructor(url, parent) {
        Object.assign(this, element('none', { tag: 'img', parent }));
        this.currentSrc = url;
        this.naturalWidth = 850;
        this.naturalHeight = 550;
    }
    closest() { return null; }
    getAttribute() { return null; }
}

function scan(elements, { imgUrl, iframe = false, at = page, throwWalker = false } = {}) {
    const root = element('none', { tag: 'html', box: bounds(0, 0, 1080, 700) });
    const body = element('none', { tag: 'body', parent: root, box: bounds(0, 0, 1080, 700) });
    elements.forEach(el => { el.parentElement ||= body; });
    const loaded = imgUrl ? [new LoadedImage(imgUrl, body)] : [];
    const calls = { styles: 0, nodes: 0, network: 0, mutation: 0, canvas: 0 };
    const window = {};
    window.top = iframe ? {} : window;
    const context = vm.createContext({
        window, URL, location: { href: at, protocol: new URL(at).protocol },
        innerWidth: 1080, innerHeight: 700, HTMLImageElement: LoadedImage,
        NodeFilter: { SHOW_ELEMENT: 1 },
        fetch: () => { calls.network++; throw new Error('network forbidden'); },
        scrollTo: () => { calls.mutation++; throw new Error('scroll forbidden'); },
        getComputedStyle(el) { calls.styles++; return el.style; },
        document: {
            body, images: loaded,
            createElement(tag) {
                if (tag === 'canvas') calls.canvas++;
                throw new Error('legacy preview unavailable in the fixture');
            },
            createTreeWalker(start, filter) {
                assert.equal(start, body);
                assert.equal(filter, 1);
                if (throwWalker) throw new Error('CSS scan unavailable');
                let cursor = 0;
                return { nextNode() { calls.nodes++; return elements[cursor++] || null; } };
            },
        },
    });
    const snapshot = JSON.parse(vm.runInContext(script, context, { timeout: 1000 }));
    assert.equal(snapshot.page, at);
    assert.equal(calls.network, 0);
    assert.equal(calls.mutation, 0);
    return { rows: snapshot.images, calls };
}

test('finds one simple visible raster CSS link with no image metadata or preview', () => {
    const target = 'https://cdn.example.test/hero.WEBP?sig=A%2Bb';
    const { rows, calls } = scan([element('url("' + target + '")')]);
    assert.deepEqual(rows, [{ url: target, source: 'css-background' }]);
    assert.equal(calls.canvas, 0);
});

test('ignores hidden, tiny, clipped, out-of-viewport, non-HTML and complex CSS backgrounds', () => {
    const hiddenParent = element('none', { style: { opacity: '0' } });
    const clipParent = element('none', { style: { overflowX: 'hidden' }, box: bounds(0, 0, 42, 200) });
    const rows = scan([
        element('url(/hidden.png)', { parent: hiddenParent }),
        element('url(/clipped.png)', { parent: clipParent }),
        element('url(/small.png)', { box: bounds(0, 0, 64, 64) }),
        element('url(/barely-visible.png)', { box: bounds(1000, 0, 400, 210) }),
        element('url(/canvas.png)', { tag: 'canvas' }),
        element('url(/frame.png)', { tag: 'iframe' }),
        element('url(/svg-child.png)', { namespace: 'http://www.w3.org/2000/svg' }),
        element('url(/a.png), url(/b.png)'),
        element('image-set(url(/image.png) 1x)'),
        element('linear-gradient(red, blue)'),
        element('url("space in.png")'),
        element('url(/escaped\\29 .jpg)'),
        element('url(https://cdn.example.test/too-long.png?q=' + 'a'.repeat(4096) + ')'),
        element('url(/asset?format=.jpeg)'),
        element('url(/vector.svg)'),
        element('url(data:image/png;base64,abc)'),
        element('url(blob:https://example.test/local.png)'),
        element('url(https://user:pass@example.test/private.png)'),
        element('url(/fragment.png#x)'),
        element('url(\'/cover.png\')'),
    ]).rows;
    assert.deepEqual(rows, [{ url: 'https://example.test/cover.png', source: 'css-background' }]);
});

test('keeps loaded IMG evidence while deduplicating only exact CSS addresses', () => {
    const imgUrl = 'https://cdn.example.test/cover.png?sig=1';
    const other = 'https://cdn.example.test/cover.png?sig=2';
    const { rows, calls } = scan([
        element('url("' + imgUrl + '")'), element('url("' + other + '")'), element('url("' + other + '")'),
    ], { imgUrl });
    assert.equal(rows.length, 2);
    assert.equal(rows[0].url, imgUrl);
    assert.equal(rows[0].width, 850);
    assert.equal(rows[0].source, undefined);
    assert.deepEqual(rows[1], { url: other, source: 'css-background' });
    assert.equal(calls.canvas, 1); // The existing IMG preview only.
});

test('bounds the CSS traversal, computed style calls and returned background count', () => {
    const tooSmall = Array.from({ length: 300 }, (_, i) => element('url(/img-' + i + '.png)', { box: bounds(0, 0, 16, 16) }));
    const boundedNodes = scan(tooSmall);
    assert.equal(boundedNodes.rows.length, 0);
    assert.equal(boundedNodes.calls.nodes, 240);
    assert.equal(boundedNodes.calls.styles, 0);
    const aboveFoldEmpty = scan(Array.from({ length: 300 }, () => element()));
    assert.equal(aboveFoldEmpty.calls.styles, 192);
    const valid = scan(Array.from({ length: 300 }, (_, i) => element('url(/img-' + i + '.jpg)')));
    assert.equal(valid.rows.length, 24);
    assert.equal(valid.calls.canvas, 0);
});

test('does not collect from a child frame or erase IMG results when CSS is unavailable', () => {
    const css = [element('url(/img.jpg)')];
    assert.deepEqual(scan(css, { iframe: true }).rows, []);
    const fallback = scan(css, { imgUrl: 'https://cdn.example.test/fallback.png', throwWalker: true }).rows;
    assert.equal(fallback.length, 1);
    assert.equal(fallback[0].source, undefined);
});
