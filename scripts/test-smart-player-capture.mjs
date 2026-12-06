import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import vm from 'node:vm';

const file = new URL('../android/app/src/main/kotlin/com/reivex/browser/downloads/BrowserMediaCapture.kt', import.meta.url);
const raw = readFileSync(file, 'utf8').split('val SCRIPT="""')[1].split('"""')[0];
const script = raw.replaceAll("$" + "{'$'}", '$');

test('compiled browser script parses as JavaScript', () => {
    assert.doesNotThrow(() => new vm.Script(script));
});

function harness() {
    const selected = { tagName: 'VIDEO', readyState: 2, duration: 8, videoWidth: 1080, videoHeight: 1920,
        rect: { width: 90, height: 160 }, currentSrc: 'https://media.example/clip.mp4', isConnected: true };
    const shadowRoot = { children: [selected] };
    const sandbox = {
        selected,
        document: {
            children: [{ tagName: 'CUSTOM-PLAYER', shadowRoot }],
            querySelectorAll: () => [],
            createTreeWalker: root => ({ nextNode: () => (root.children || []).slice(0)[Symbol.iterator]().next().value }),
        },
    };
    // A fresh iterator per walker, as in a real TreeWalker.
    sandbox.document.createTreeWalker = root => {
        const entries = (root.children || [])[Symbol.iterator]();
        return { nextNode: () => entries.next().value || null };
    };
    const helpers = script.slice(script.indexOf('  const renderedParent=e=>'), script.indexOf('  const renderedBox=e=>'));
    vm.runInNewContext([
        'const frame={allowed:true,width:240,height:400,interactionAllowed:true};',
        'const rect=v=>v.rect; const adElement=v=>Boolean(v.ad);',
        helpers,
        'this.api={playerEvidence,rememberInteraction,mediaVideos,matchesDuration};',
    ].join('\n'), sandbox);
    return sandbox;
}

test('short portrait player needs interaction; source changes and ads do not inherit it', () => {
    const { api, selected: v } = harness();
    assert.equal(api.playerEvidence(v, v.rect), 0);
    api.rememberInteraction(v);
    assert.equal(api.playerEvidence(v, v.rect), 2);
    v.ad = true;
    assert.equal(api.playerEvidence(v, v.rect), 0);
    v.ad = false;
    v.currentSrc = 'https://media.example/different.mp4';
    assert.equal(api.playerEvidence(v, v.rect), 0);
    assert.equal(api.matchesDuration(8, 7.7), true);
    assert.equal(api.matchesDuration(8, 2.5), false);
});

test('open Shadow DOM adds connected media without dereferencing closed roots', () => {
    const { api, selected } = harness();
    assert.equal(api.mediaVideos()[0], selected);
    selected.isConnected = false;
    assert.equal(api.mediaVideos().length, 0);
});
