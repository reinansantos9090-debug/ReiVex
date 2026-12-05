const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname,
  '../../main/kotlin/com/reivex/browser/downloads/BrowserSelectedTextSearch.kt'), 'utf8');
const script = source.match(/val extractionScript: String = """([\s\S]*?)"""/)[1]
  .replaceAll('$MAX_INSPECTED_ELEMENTS', '2048')
  .replaceAll('$MAX_SELECTION_CODE_POINTS', '500');

function run({ value = 'selected words', tag = 'p', hidden = false, frame = false,
  collapsed = false, editable = false, selectedLength = value.length } = {}) {
  const body = element('body');
  const root = element(tag, body);
  root.hidden = hidden;
  root.isContentEditable = editable;
  const text = { nodeType: 3, parentElement: root, length: selectedLength };
  body.contains = node => node === body || node === root;
  const range = {
    startContainer: text, endContainer: text, startOffset: 0, endOffset: selectedLength,
    commonAncestorContainer: text, getClientRects: () => [{ x: 1 }], intersectsNode: () => true,
  };
  const doc = {
    body, activeElement: body, designMode: 'off',
    createTreeWalker: () => ({ nextNode: () => null }),
  };
  const window = {
    getSelection: () => ({ isCollapsed: collapsed, rangeCount: 1, getRangeAt: () => range,
      toString: () => value }),
    getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1' }),
  };
  window.self = window;
  window.top = frame ? {} : window;
  const raw = vm.runInNewContext(script, { window, document: doc, NodeFilter: { SHOW_ELEMENT: 1, SHOW_TEXT: 4 } });
  return raw === null ? null : JSON.parse(raw);
}

function element(tag, parentElement = null) {
  return { nodeType: 1, tagName: tag.toUpperCase(), parentElement,
    isContentEditable: false, hidden: false, hasAttribute: () => false, getAttribute: () => null };
}

test('extracts only a bounded current rendered selection', () => {
  assert.equal(run(), 'selected words');
  assert.equal(Array.from(run({ value: '😀'.repeat(610) })).length, 500);
  assert.equal(run({ selectedLength: 5000 }), null);
  assert.equal(run({ collapsed: true }), null);
  assert.equal(run({ value: 'a\nb' }), null);
});

test('refuses form, contenteditable, hidden element and nested document contexts', () => {
  for (const cfg of [{ tag: 'input' }, { tag: 'textarea' }, { tag: 'select' },
    { tag: 'iframe' }, { hidden: true }, { frame: true }, { editable: true }]) {
    assert.equal(run(cfg), null);
  }
});
