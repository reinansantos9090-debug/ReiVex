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
    constructor(url, parent, { attrs = {}, style, box, interactive = false } = {}) {
        Object.assign(this, element('none', { tag: 'img', parent, style, box }));
        this.currentSrc = url;
        this.naturalWidth = 850;
        this.naturalHeight = 550;
        this.attrs = attrs;
        this.alt = attrs.alt || '';
        this.interactive = interactive;
    }
    closest(selector) { return selector !== 'picture' && this.interactive ? this.parentElement : null; }
    getAttribute(name) { return this.attrs[name] ?? null; }
}

function scan(elements, { imgUrl, images = [], iframe = false, at = page, throwWalker = false } = {}) {
    const root = element('none', { tag: 'html', box: bounds(0, 0, 1080, 700) });
    const body = element('none', { tag: 'body', parent: root, box: bounds(0, 0, 1080, 700) });
    elements.forEach(el => { el.parentElement ||= body; });
    const loaded = imgUrl ? [new LoadedImage(imgUrl, body)] :
        images.map(img => new LoadedImage(img.url, body, img));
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

test('a decorative hint is explicit, local and limited to unlabelled visible noninteractive images', () => {
    const images = [
        {url:'/presentation.png', attrs:{role:'presentation', alt:''}},
        {url:'/none.png', attrs:{role:'None'}},
        {url:'/aria.png', attrs:{'aria-hidden':'true'}},
        {url:'/empty-alt.png', attrs:{alt:''}},
        {url:'/labelled.png', attrs:{role:'none', alt:'street scene'}},
        {url:'/alt-via-aria.png', attrs:{role:'none', 'aria-label':'label'}},
        {url:'/referenced.png', attrs:{'aria-hidden':'true', 'aria-labelledby':'caption'}},
        {url:'/title.png', attrs:{'aria-hidden':'true', title:'Map'}},
        {url:'/map.png', attrs:{'aria-hidden':'true', usemap:'#markers'}},
        {url:'/linked.png', attrs:{role:'none'}, interactive:true},
        {url:'/mixed.png', attrs:{role:'presentation img'}},
        {url:'/not-hidden.png', attrs:{'aria-hidden':'false'}},
        {url:'/avatar.png', box:bounds(0, 0, 24, 24)},
        {url:'/offscreen.png', box:bounds(5000, 0, 500, 500), attrs:{role:'presentation'}},
    ];
    const { rows } = scan([], { images });
    assert.equal(rows.length, 13); // the out-of-viewport row stays out of capture
    assert.deepEqual(rows.filter(row => row.declaredDecorative === true).map(row => new URL(row.url).pathname),
        ['/presentation.png', '/none.png', '/aria.png']);
    assert.ok(scan([], { images, iframe:true }).rows.every(row => row.declaredDecorative === undefined));
});

test('observed reuse keeps a URL visible while exact signed URLs and srcset grouping stay distinct', () => {
    const images = [
        {url:'/texture.png', attrs:{role:'none'}},
        {url:'/shared.png?key=1', attrs:{'aria-hidden':'true'}},
        {url:'/shared.png?key=1', attrs:{alt:'product'}},
        {url:'/shared.png?key=2', attrs:{role:'presentation'}},
        {url:'/ornament-1x.png', attrs:{role:'none', srcset:'/ornament-1x.png 1x, /ornament-2x.png 2x'}},
    ];
    const { rows } = scan([element('url(/texture.png)')], { images });
    const byPath = path => rows.find(row => row.url === new URL(path, page).href);
    assert.equal(byPath('/texture.png').declaredDecorative, undefined); // CSS duplicate, no new row
    assert.equal(byPath('/shared.png?key=1').declaredDecorative, undefined);
    assert.equal(byPath('/shared.png?key=2').declaredDecorative, true);
    assert.equal(byPath('/ornament-1x.png').declaredDecorative, true);
    assert.equal(byPath('/ornament-2x.png').declaredDecorative, true);
    assert.equal(byPath('/ornament-1x.png').variantGroup, byPath('/ornament-2x.png').variantGroup);
    assert.equal(byPath('/ornament-2x.png').descriptorValue, 2);
    assert.equal(rows.length, 5);
});

test('optional hints do not push a previously reviewable image snapshot beyond its size limit', () => {
    const images = (length, attrs) => Array.from({length: 32}, (_, i) =>
        ({url:'/large-' + i + '.png?q=' + 'x'.repeat(length), attrs}));
    const payloadSize = rows => JSON.stringify({page, images:rows}).length;
    const first = scan([], {images:images(15000, {})}).rows;
    const length = 15000 + Math.floor((511700 - payloadSize(first)) / 32);
    const baseline = scan([], {images:images(length, {})}).rows;
    assert.ok(payloadSize(baseline) > 511660 && payloadSize(baseline) < 512000);
    const decorated = scan([], {images:images(length, {role:'presentation'})}).rows;
    assert.equal(payloadSize(decorated), payloadSize(baseline));
    assert.deepEqual(decorated, baseline);
});
