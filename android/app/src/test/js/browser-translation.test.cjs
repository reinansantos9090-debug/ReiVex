const {test} = require('node:test');
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const path = require('node:path');
const scripts = process.env.REIVEX_TRANSLATION_SCRIPT || path.join(__dirname,
  '../../main/kotlin/com/reivex/browser/downloads/translation/BrowserTranslationScripts.kt');
const template = readFileSync(scripts, 'utf8').split('return """')[1].split('""".trimIndent()')[0];
const limits = {token: '0123456789abcdef0123456789abcdef', maxNodes: 200, maxNodeChars: 1200, maxTotalChars: 24000};
const script = template.replace(/\$(token|maxNodes|maxNodeChars|maxTotalChars)\b/g, (_, key) => limits[key]);
function extract(nodes) {
  const window = {};
  let cursor = 0;
  const context = {
    window,
    NodeFilter: {SHOW_TEXT: 4},
    getComputedStyle: () => ({display: 'block', visibility: 'visible', opacity: '1'}),
    document: {body: {}, documentElement: {lang: 'en-US'},
      createTreeWalker: () => ({nextNode: () => nodes[cursor++] ?? null})},
  };
  const snapshot = JSON.parse(vm.runInNewContext(script, context));
  return [snapshot, window['__rvx_translation_' + limits.token]];
}
function text(value, excluded = false) {
  return {isConnected: true, nodeValue: value, parentElement: {closest: () => excluded, parentElement: null}};
}
test('translates visible nodes as text, does not replace changed nodes and restores exact whitespace', () => {
  const visible = text('  Hello  '), hidden = text('hidden text', true), changed = text('Changes');
  const [snapshot, controls] = extract([visible, hidden, changed]);
  assert.equal(snapshot.nodes.length, 2);
  assert.equal(snapshot.language, 'en-US');
  assert.equal(snapshot.bounded, false);
  changed.nodeValue = 'New';
  assert.equal(controls.apply({n0: '<b>Olá</b>', n1: 'Velho'}), 1);
  assert.equal(visible.nodeValue, '  <b>Olá</b>  ');
  assert.equal(changed.nodeValue, 'New');
  assert.equal(hidden.nodeValue, 'hidden text');
  assert.equal(controls.undo(), 1);
  assert.equal(visible.nodeValue, '  Hello  ');
});
test('bounds visited nodes even when no visible text is found', () => {
  const [snapshot] = extract(Array.from({length: 3000}, () => text('Excluded', true)));
  assert.equal(snapshot.bounded, true);
  assert.equal(snapshot.nodes.length, 0);
});
