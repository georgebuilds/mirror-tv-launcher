'use strict';
// Drives the phone editor in headless Chrome over its debugging protocol.
// Run `./gradlew :core:writeEditorFixture` first, then `node --test core/src/test/js/editor-view.test.js`.
// Set CHROME_BIN when Chrome is not on the PATH.
const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { launchChrome, until } = require('./chrome.js');
const Seal = require('../../main/resources/mirror-editor/sync-seal.js');

const fixture = path.join(__dirname, '../../../build/editor-fixture');
const read = (name) => fs.readFileSync(path.join(fixture, name), 'utf8');
const TOKEN = 'fixtureFixtureFixture1';
const SEAL_KEY_TEXT = 'AAECAwQFBgcICQoLDA0ODw';
const SEAL_KEY_BYTES = Seal.decodeKey(SEAL_KEY_TEXT);

let chrome;
const openPage = (url) => chrome.openPage(url);

before(async () => {
  chrome = await launchChrome();
});

after(async () => {
  if (chrome) await chrome.close();
});

/** A stand-in for the TV's server. Each test sets how it answers. */
function defaultSyncState() {
  return {
    configured: false,
    enabled: false,
    mode: 'auto',
    intervalMinutes: 15,
    source: null,
    credential: { state: 'none', kind: null, savedAt: null, protection: 'unknown' },
    status: { state: 'disabled', at: 0, lastSuccessAt: null, fingerprintShort: null, error: null },
    thisTv: { tvName: null, deviceCodename: 'lushan', matchedOverlay: null },
    unsyncedKeys: [],
    overlaySnippet: null,
    sealing: true,
  };
}

async function startTv(overrides = {}) {
  const model = JSON.parse(read('model.json'));
  const tv = {
    model,
    editorStatus: 200,
    keepalive: { status: 200, body: { remainingMs: 300000, capMs: 1200000, devices: 1 } },
    send: { status: 200, body: { ok: true } },
    syncState: defaultSyncState(),
    syncTestReply: { status: 200, body: { ok: true, http: 200, error: null, fingerprintShort: '3fa2c1d', bytes: 420, changes: ['Theme: Lumen -> Hearth'], unavailable: 0 } },
    syncSaveReply: { status: 200, body: { ok: true, message: 'Sent to TV for approval.' } },
    syncNowReply: { status: 200, body: { state: 'up_to_date', fingerprintShort: '3fa2c1d', error: null } },
    syncDisconnectReply: { status: 200, body: { ok: true, state: 'disabled' } },
    keepalives: 0,
    sent: [],
    sentFromEditor: [],
    unlocks: [],
    syncTests: [],
    syncSaves: [],
    syncNows: 0,
    syncDisconnects: [],
    thumbnails: {},
    ...overrides,
  };
  const reply = (response, status, type, body, headers = {}) => {
    response.writeHead(status, { 'Content-Type': type, 'Cache-Control': 'no-store', ...headers });
    response.end(body);
  };
  const json = (response, status, body) => reply(response, status, 'application/json', JSON.stringify(body));
  const page = (response, name) => {
    response.writeHead(200, JSON.parse(read(name + '-headers.json')));
    response.end(read(name + '.html'));
  };

  tv.server = http.createServer((request, response) => {
    const chunks = [];
    request.on('data', (chunk) => { chunks.push(chunk); });
    request.on('end', () => {
      const rawBuffer = Buffer.concat(chunks);
      const body = rawBuffer.toString('utf8');
      const route = request.method + ' ' + request.url;
      // The TV refuses a POST from any other origin, including the "null" that some pages send.
      if (request.method === 'POST' && request.headers.origin !== tv.origin) {
        return reply(response, 403, 'text/plain', 'Cross-origin request rejected.');
      }
      if (route === 'GET /') return page(response, 'code');
      if (route === 'POST /unlock') {
        tv.unlocks.push(body);
        return reply(response, 200, 'text/plain', 'unlocked');
      }
      if (route === `GET /t/${TOKEN}`) return page(response, 'editor');
      if (route === `GET /t/${TOKEN}/editor.json`) {
        return json(response, tv.editorStatus, tv.editorStatus === 200 ? tv.model : { ok: false });
      }
      if (route === `POST /t/${TOKEN}/keepalive`) {
        tv.keepalives++;
        if (tv.keepalive.drop) return request.socket.destroy();
        return json(response, tv.keepalive.status, tv.keepalive.body);
      }
      if (route === `POST /t/${TOKEN}/profile.json`) {
        tv.sent.push(body);
        tv.sentFromEditor.push(request.headers['x-mirror-editor'] === '1');
        if (tv.send.drop) return request.socket.destroy();
        return json(response, tv.send.status, tv.send.body);
      }
      if (route === `POST /t/${TOKEN}/thumbnail`) {
        const thumbId = '0123456789abcdef0123456789abcdef';
        tv.thumbnails[thumbId] = rawBuffer;
        return json(response, 200, { ok: true, id: thumbId, source: 'local:' + thumbId });
      }
      if (request.method === 'GET' && request.url.startsWith(`/t/${TOKEN}/thumbnail/`)) {
        const thumbId = request.url.slice(`/t/${TOKEN}/thumbnail/`.length);
        const bytes = tv.thumbnails[thumbId];
        if (!bytes) return reply(response, 404, 'text/plain', 'Not found.');
        return reply(response, 200, 'image/webp', bytes);
      }
      if (route === `GET /t/${TOKEN}/profile-sync.json`) {
        return json(response, 200, tv.syncState);
      }
      if (route === `POST /t/${TOKEN}/profile-sync/test`) {
        tv.syncTests.push(body);
        return json(response, tv.syncTestReply.status, tv.syncTestReply.body);
      }
      if (route === `POST /t/${TOKEN}/profile-sync/save`) {
        tv.syncSaves.push(body);
        return json(response, tv.syncSaveReply.status, tv.syncSaveReply.body);
      }
      if (route === `POST /t/${TOKEN}/profile-sync/now`) {
        tv.syncNows++;
        return json(response, tv.syncNowReply.status, tv.syncNowReply.body);
      }
      if (route === `POST /t/${TOKEN}/profile-sync/disconnect`) {
        tv.syncDisconnects.push(body);
        tv.syncState = defaultSyncState();
        return json(response, tv.syncDisconnectReply.status, tv.syncDisconnectReply.body);
      }
      return reply(response, 404, 'text/plain', 'Not found.');
    });
  });
  await new Promise((resolve) => tv.server.listen(0, '127.0.0.1', resolve));
  tv.origin = 'http://127.0.0.1:' + tv.server.address().port;
  return tv;
}

const id = (name) => `tv.example.${name.toLowerCase().replace(/ /g, '')}/.Main`;
const tile = (name) => 'tile:' + id(name);
const HDMI = 'tile:input:hdmi/1';
const FIRST_NAMES = ['Movies', 'Series', 'Kids Videos', 'HDMI 1', 'Music', 'Live TV', 'Weather', 'Photos', 'Games'];

/** Runs one test against a fresh TV and tab, then checks that the page stayed within its policy. */
function scenario(name, overrides, run) {
  test(name, async () => {
    const tv = await startTv(overrides);
    const page = await openPage(`${tv.origin}/t/${TOKEN}`);
    try {
      await run(page, tv);
      assert.deepEqual(page.errors, []);
      assert.deepEqual(await page.evaluate('window.__violations'), []);
      for (const url of page.requests) {
        assert.ok(url.startsWith(tv.origin) || url.startsWith('blob:') || url === 'about:blank', url);
      }
    } finally {
      await page.close();
      tv.server.closeAllConnections();
      tv.server.close();
    }
  });
}

const loaded = (page) => page.sees('TV connected');

scenario('shows the Home screen as the TV lays it out, with targets a thumb can hit', {}, async (page) => {
  await loaded(page);
  assert.deepEqual(await page.tiles(), FIRST_NAMES);
  const text = await page.text();
  assert.match(text, /Changes stay on this phone until you send them\. You approve them on the TV\./);
  assert.match(text, /FIRST SCREEN/i);
  assert.match(text, /PAGE 2/i);
  assert.match(text, /NOT ON HOME \(3\)/i);
  assert.match(text, /Hidden by you/);
  assert.match(text, /Hidden until you add it\s*Standard/);
  assert.match(text, /3 saved entries for apps that are not installed are kept as they are\./);
  assert.match(text, /No changes yet/);
  assert.equal(await page.evaluate(`${page.element(HDMI)}.getAttribute('aria-label')`), 'HDMI 1, position 4 of 9, first screen');
  assert.equal(await page.evaluate(`${page.element('review')}.disabled`), true);

  const small = await page.evaluate(`[...document.querySelectorAll('button, a.btn, summary')]
    .filter((n) => n.offsetParent !== null)
    .map((n) => [n.textContent.trim(), Math.round(n.getBoundingClientRect().height)])
    .filter(([, height]) => height < 48)`);
  assert.deepEqual(small, []);
  const tileSizes = await page.evaluate(`[...document.querySelectorAll('button.tile')]
    .map((n) => n.getBoundingClientRect()).filter((r) => r.width < 86 || r.height < 86).length`);
  assert.equal(tileSizes, 0);
  assert.equal(await page.evaluate('document.documentElement.scrollWidth'), 320);

  await page.evaluate('document.getElementById("files").open = true');
  const smallFiles = await page.evaluate(`[...document.querySelectorAll('#files summary, #files .btn')]
    .map((n) => Math.round(n.getBoundingClientRect().height)).filter((height) => height < 48)`);
  assert.deepEqual(smallFiles, []);
  assert.equal(await page.evaluate('getComputedStyle(document.getElementById("json")).fontSize'), '16px');
  assert.match(await page.evaluate('getComputedStyle(document.getElementById("send")).fontFamily'), /Segoe|apple-system/);
});

scenario('renames, moves, hides and adds, then sends the whole profile', {}, async (page, tv) => {
  await loaded(page);
  await page.tap(HDMI);
  await page.sees('HDMI 1 · position 4 of 9 · Input');
  await page.tap('rename');
  await page.sees('TV name: HDMI 1');
  assert.equal(await page.focused(), 'rename-input');
  await page.type('Game console');
  await page.sees('12/32');
  await page.tap('rename-save');
  await page.sees('Game console · position 4 of 9');
  assert.equal(await page.focused(), HDMI);

  await page.tap('move');
  await page.sees('Tap where Game console should go.');
  await page.sees('Moving Game console · position 4');
  await page.tap(tile('Movies'));
  await page.waitFor('document.querySelector("button.tile .name").textContent === "Game console"');
  await page.sees('2 changes');

  await page.tap(tile('Weather'));
  await page.tap('hide');
  await page.sees('Weather hidden from Home. It is still installed and in All apps.');
  await page.sees('3 changes');
  await page.tap('undo');
  await page.waitFor(`!!${page.element(tile('Weather'))}`);
  await page.tap(tile('Weather'));
  await page.tap('hide');
  await page.sees('NOT ON HOME (4)');

  await page.tap('add:' + id('Browser'));
  await page.sees('Added at position 9 (Page 2).');
  await page.sees('4 changes');

  await page.tap('review');
  await page.sees('Nothing changes on the TV yet. You will see a preview there and choose Apply.');
  const review = await page.text();
  assert.match(review, /Renamed: HDMI 1 → Game console/);
  assert.match(review, /Moved: Game console to position 1\s*Was 4\./);
  assert.match(review, /Hidden: Weather\s*Still installed and in All apps\./);
  assert.match(review, /Added to Home: Browser\s*Position 9\./);
  await page.tap('send');
  await page.sees('Sent. Check your TV.');
  await page.sees('This page is finished. To edit again, choose Edit on your phone on the TV.');

  assert.equal(tv.sent.length, 1);
  assert.deepEqual(tv.sentFromEditor, [true]);
  const sent = JSON.parse(tv.sent[0]);
  const base = tv.model.base;
  assert.equal(sent.version, 1);
  assert.deepEqual(sent.items, { 'input:hdmi/1': { label: 'Game console' } });
  assert.equal(sent.home.order[0], 'input:hdmi/1');
  assert.deepEqual([...sent.home.order].sort(), [...base.home.order].sort());
  assert.deepEqual(sent.home.hidden.filter((item) => item.startsWith('gone.')), ['gone.two/.Main']);
  assert.ok(sent.home.shown.includes(id('Browser')));
  assert.ok(!sent.home.shown.includes(id('Weather')));
});

scenario('explains names the TV cannot show and warns about a name used twice', {}, async (page) => {
  await loaded(page);
  await page.tap(HDMI);
  await page.tap('rename');
  const disabled = () => page.evaluate(`${page.element('rename-save')}.disabled`);
  await page.type('x'.repeat(33));
  await page.sees('Use 32 characters or fewer (some emoji count as two).');
  assert.equal(await disabled(), true);
  await page.type('Family‍');
  await page.sees('This has a character the TV can’t show. Some combined emoji aren’t supported.');
  assert.equal(await disabled(), true);
  await page.type('Music');
  await page.sees('Another item is also called Music.');
  assert.equal(await disabled(), false);
  await page.press('Escape', 27);
  await page.waitFor('!document.querySelector("[role=dialog]")');
  assert.equal(await page.focused(), HDMI);
  assert.equal((await page.tiles())[3], 'HDMI 1');
});

scenario('moves with the keyboard and cancels with Escape', {}, async (page) => {
  await loaded(page);
  await page.evaluate(`${page.element(tile('Movies'))}.focus()`);
  await page.press('Enter', 13, '\r');
  await page.sees('Movies · position 1 of 9');
  await page.press('ArrowRight', 39);
  await page.waitFor('document.querySelector("button.tile .name").textContent === "Series"');
  await page.press('ArrowDown', 40);
  await page.sees('Movies · position 5 of 9');
  assert.equal(await page.focused(), tile('Movies'));
  await page.press('Escape', 27);
  await page.sees('No changes yet');
  assert.equal((await page.tiles())[0], 'Movies');

  await page.press('Enter', 13, '\r');
  await page.press('ArrowRight', 39);
  await page.press('Enter', 13, '\r');
  await page.sees('1 change');
  assert.equal((await page.tiles())[1], 'Movies');
});

scenario('warns when Home would be empty and lays out a list as one column', {}, async (page, tv) => {
  await loaded(page);
  await page.evaluate('sessionStorage.clear()');
  const everything = tv.model.entries.filter((entry) => entry.kind !== 'standard').map((entry) => entry.id);
  tv.model.base = {
    ...tv.model.base,
    home: { ...tv.model.base.home, hidden: everything, shown: [] },
    appearance: { ...tv.model.base.appearance, layout: 'list' },
  };
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.sees('Nothing on Home. Your apps stay in All apps.');
  await page.tap('add:' + id('Movies'));
  await page.waitFor('!!document.querySelector(".grid1 button.tile")');
  await page.tap(tile('Movies'));
  await page.tap('hide');
  await page.sees('Nothing on Home. Your apps stay in All apps.');
});

scenario('keeps the changes when the TV rejects them, does not answer, or another phone was first', {}, async (page, tv) => {
  await loaded(page);
  await page.tap(tile('Movies'));
  await page.tap('hide');
  await page.tap('review');
  tv.send = { status: 400, body: { ok: false } };
  await page.tap('send');
  await page.sees('The TV could not use these changes. Your changes are still here.');
  await page.sees('Try sending again');
  tv.send = { drop: true };
  await page.tap('send');
  await page.sees('Couldn’t send. The TV isn’t answering: the session may have ended, or another phone may have sent first.');
  await page.sees('Save a copy');
  tv.send = { status: 409, body: { ok: false } };
  await page.tap('send');
  await page.sees('Another phone sent just before you. Your changes were not sent.');
  await page.sees('Hidden: Movies');
  assert.equal(await page.chip(), 'Session closed');
  await page.sees('Save a copy');
});

scenario('keeps the session open only while the phone is in use', {}, async (page, tv) => {
  await loaded(page);
  await page.tap(tile('Movies'));
  await page.tap('done');
  assert.equal(tv.keepalives, 0, 'the first keepalive waits for the throttle window');
  await page.advance(20000);
  const answers = await page.evaluate('window.__answers');
  await page.tap(tile('Movies'));
  await page.tap('done');
  await until(() => tv.keepalives === 1, 'a keepalive');
  // The clock moves next, so the page has to have taken the answer first.
  await page.waitFor(`window.__answers > ${answers}`);
  await page.tap(tile('Series'));
  await page.tap('done');
  assert.equal(tv.keepalives, 1, 'interaction sends at most one keepalive per window');

  await page.advance(241000);
  await page.sees('Still editing?');
  await page.sees('The TV closes this session in 1 minute.');
  assert.match(await page.chip(), /^0:\d\d left$/);
  const before = tv.keepalives;
  await page.tap('still-editing');
  await until(() => tv.keepalives > before, 'the keepalive');
  await page.waitFor('!document.querySelector("[role=alertdialog]")');
  await page.sees('TV connected');
});

scenario('warns before the hard cap, then shows the session as ended', { }, async (page, tv) => {
  await loaded(page);
  await page.evaluate('sessionStorage.clear()');
  tv.model.session = { remainingMs: 100000, capMs: 100000, devices: 1 };
  tv.keepalive = { status: 200, body: { remainingMs: 100000, capMs: 100000, devices: 1 } };
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.sees('The TV closes this session in 2 minutes. Send now or save a copy.');
  assert.match(await page.chip(), /^1:\d\d left$/);
  assert.ok(!(await page.text()).includes('Still editing?'));
  await page.tap(tile('Movies'));
  await page.tap('hide');
  await page.advance(101000);
  await page.sees('This session has ended.');
  await page.sees('Your changes are still on this phone.');
  await page.sees('To keep going: on the TV, choose Edit on your phone, then open the saved file under Work with the file.');
  await page.sees('Save a copy');
});

scenario('says when it cannot reach the TV and recovers', {}, async (page, tv) => {
  await loaded(page);
  await page.tap(tile('Movies'));
  await page.tap('hide');
  tv.keepalive = { drop: true };
  await page.advance(20000);
  await page.tap(tile('Series'));
  await page.sees('Can’t reach the TV. Your changes are safe on this phone. If the session was stopped on the TV, start a new one there.');
  assert.equal(await page.chip(), 'Not connected');
  await page.tap('done');
  assert.equal(await page.evaluate(`${page.element('review')}.disabled`), true);
  tv.keepalive = { status: 200, body: { remainingMs: 300000, capMs: 1200000, devices: 1 } };
  await page.tap('retry');
  await page.waitFor(`!${page.element('retry')}`);
  assert.equal(await page.evaluate(`${page.element('review')}.disabled`), false);

  tv.keepalive = { status: 410, body: { ok: false } };
  await page.advance(20000);
  await page.tap(tile('Series'));
  await page.sees('This session has ended.');
});

scenario('keeps the draft through a reload and after the session ends', {}, async (page, tv) => {
  await loaded(page);
  await page.tap(tile('Movies'));
  await page.tap('hide');
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.sees('1 change');
  assert.equal((await page.tiles())[0], 'Series');
  tv.editorStatus = 410;
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.sees('This session has ended.');
  await page.sees('Your changes are still on this phone.');
});

scenario('offers to try again when the Home screen does not load', { editorStatus: 500 }, async (page, tv) => {
  await page.sees('Couldn’t load your Home from the TV.');
  assert.equal(await page.chip(), 'Not loaded');
  tv.editorStatus = 200;
  await page.tap('reload');
  await loaded(page);
});

scenario('offers to continue with edits the TV did not apply', {}, async (page, tv) => {
  await loaded(page);
  await page.evaluate('sessionStorage.clear()');
  const draft = { ...tv.model.base, items: { 'input:hdmi/1': { label: 'Game console' } } };
  tv.model.carried = { draft, tvChanged: false };
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.sees('Pick up where you left off?');
  await page.sees('You sent 1 change that was not applied.');
  await page.press('Escape', 27);
  await page.sees('Pick up where you left off?');
  await page.tap('carried-continue');
  await page.sees('1 change');
  assert.equal((await page.tiles())[3], 'Game console');

  await page.evaluate('sessionStorage.clear()');
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.tap('carried-fresh');
  await page.sees('No changes yet');

  await page.evaluate('sessionStorage.clear()');
  tv.model.carried = { draft: null, tvChanged: true };
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.sees('The TV’s layout changed since then, so those edits were not carried over.');
});

scenario('still sends a profile file, then treats the editor as finished', {}, async (page, tv) => {
  await loaded(page);
  await page.evaluate(`document.getElementById('files').open = true;
    document.getElementById('json').value = '{"version":1,"home":{"order":[]}}';`);
  assert.equal(
    await page.evaluate(`document.querySelector('a[download]').getAttribute('href')`),
    `/t/${TOKEN}/profile.json`,
  );
  await page.evaluate(`document.getElementById('send').click()`);
  await page.sees('Sent. Check your TV.');
  await page.sees('Profile received on the TV.');
  assert.deepEqual(tv.sent, ['{"version":1,"home":{"order":[]}}']);
  assert.deepEqual(tv.sentFromEditor, [false]);
  assert.ok(!(await page.text()).includes('Save a copy'));
});

// Look and Screen rest

/** Loads the editor again, after the test has changed what the TV answers. */
async function reload(page, tv) {
  await page.evaluate('sessionStorage.clear(); window.__old = true');
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.waitFor('!window.__old && document.body.innerText.includes("TV connected")');
}

const rgb = (hex) => {
  const value = parseInt(hex.slice(1), 16);
  return `rgb(${value >> 16}, ${(value >> 8) & 255}, ${value & 255})`;
};
const background = (page) => page.evaluate('getComputedStyle(document.body).backgroundColor');
const pressed = (page) => page.evaluate(
  '[...document.querySelectorAll("#editor-panel [aria-pressed=true]")].map((n) => n.getAttribute("data-focus"))',
);
const PANELS = [
  { id: 'office', title: 'Office', template: 'agenda', source: 'http://10.0.0.2/agenda', refreshSeconds: 90 },
  { id: 'media', title: 'Media <b>', template: 'chips', source: 'http://10.0.0.2/chips', refreshSeconds: 90 },
];

/** Every control on screen is tall enough for a thumb, and nothing scrolls sideways. */
async function assertThumbSized(page) {
  const small = await page.evaluate(`[...document.querySelectorAll('#editor button')]
    .filter((n) => n.offsetParent !== null)
    .map((n) => [n.textContent.trim(), Math.round(n.getBoundingClientRect().height)])
    .filter(([, height]) => height < 48)`);
  assert.deepEqual(small, []);
  assert.equal(await page.evaluate('document.documentElement.scrollWidth'), 320);
}

scenario('has Apps, Look, Screen rest and Profile Sync tabs that the arrow keys move between', {}, async (page) => {
  await loaded(page);
  const tabs = () => page.evaluate(`[...document.querySelectorAll('[role=tablist] [role=tab]')]
    .map((n) => [n.textContent, n.getAttribute('aria-selected'), n.tabIndex])`);
  assert.deepEqual(await tabs(), [
    ['Apps', 'true', 0],
    ['Look', 'false', -1],
    ['Screen rest', 'false', -1],
    ['Profile Sync', 'false', -1],
  ]);
  const panel = () => page.evaluate('document.getElementById("editor-panel").getAttribute("aria-labelledby")');
  assert.equal(await panel(), 'tab-apps');

  await page.evaluate(`${page.element('tab:apps')}.focus()`);
  await page.press('ArrowRight', 39);
  assert.equal(await page.focused(), 'tab:look');
  assert.equal(await panel(), 'tab-look');
  await page.press('End', 35);
  assert.equal(await page.focused(), 'tab:sync');
  await page.press('ArrowRight', 39);
  assert.equal(await page.focused(), 'tab:apps');
  await page.press('ArrowLeft', 37);
  assert.equal(await page.focused(), 'tab:sync');
  await page.press('Home', 36);
  assert.deepEqual(await tabs(), [
    ['Apps', 'true', 0],
    ['Look', 'false', -1],
    ['Screen rest', 'false', -1],
    ['Profile Sync', 'false', -1],
  ]);

  // Leaving the Apps tab drops the selection, so the bar offers to send again.
  await page.tap(tile('Movies'));
  await page.tap('tab:look');
  await page.sees('No changes yet');
  assert.equal(await page.evaluate(`${page.element('review')}.disabled`), true);
  await page.tap('tab:apps');
  assert.equal(await page.evaluate('document.querySelectorAll("button.tile.on").length'), 0);
});

scenario('restyles the page and the rough preview as the look is chosen, and sends it', {}, async (page, tv) => {
  await loaded(page);
  const palettes = tv.model.palettes;
  await page.tap('tab:look');
  assert.deepEqual(await pressed(page), [
    'theme:lumen', 'colorMode:dark', 'layout:grid', 'railPosition:left',
    'font:theme-default', 'tileRadius:theme-default', 'tileShadow:theme-default', 'tileLabels:show',
  ]);
  const text = await page.text();
  assert.match(text, /Inter on TV\. See on Home shows the packaged face/);
  assert.match(text, /Grid is three across\. List is one column\./);
  assert.match(text, /The column with Device settings and All apps\./);
  assert.ok(!text.includes('Panel position'), 'a profile without panels has no panel position');
  const preview = () => page.evaluate(`(() => {
    const mini = document.querySelector('.mini');
    const tiles = [...mini.querySelectorAll('.mini-tile')];
    return {
      label: mini.getAttribute('aria-label'),
      parts: [...mini.querySelector('.mini-body').children].map((n) => n.className),
      rail: [...mini.querySelectorAll('.mini-rail b')].map((n) => n.textContent),
      tiles: tiles.map((n) => n.querySelector('.mini-name')?.textContent),
      columns: new Set(tiles.map((n) => Math.round(n.getBoundingClientRect().left))).size,
    };
  })()`);
  assert.deepEqual(await preview(), {
    label: 'Draft Home preview. Focused on ' + FIRST_NAMES[0],
    parts: ['mini-rail', 'mini-apps'],
    rail: ['Device settings', 'All apps', 'Layout profile'],
    tiles: FIRST_NAMES.slice(0, 6),
    columns: 3,
  });
  await assertThumbSized(page);

  await page.tap('theme:hearth');
  await page.waitFor(`getComputedStyle(document.body).backgroundColor === '${rgb(palettes['hearth-dark'].bg)}'`);
  assert.equal(await page.focused(), 'theme:hearth');
  await page.sees('1 change');
  await page.tap('colorMode:light');
  assert.equal(await background(page), rgb(palettes['hearth-light'].bg));
  // Light themes put button text on the deeper accent.
  assert.equal(
    await page.evaluate(`getComputedStyle(${page.element('review')}).backgroundColor`),
    rgb(palettes['hearth-light'].accentDeep),
  );
  // Each swatch shows its own theme in the chosen mode.
  assert.equal(
    await page.evaluate(`getComputedStyle(${page.element('theme:glade')}.querySelector('.sw')).backgroundColor`),
    rgb(palettes['glade-light'].bg),
  );
  await page.tap('layout:list');
  await page.tap('railPosition:right');
  await page.tap('font:atkinson');
  await page.tap('tileRadius:soft');
  await page.tap('tileShadow:medium');
  await page.tap('tileLabels:hide');
  const slider = page.element('cardOpacityPercent');
  assert.equal(await page.evaluate(`${slider}.valueAsNumber`), 100);
  await page.evaluate(`(() => {
    const slider = ${slider};
    slider.valueAsNumber = 60;
    slider.dispatchEvent(new Event('input', { bubbles: true }));
    slider.dispatchEvent(new Event('change', { bubbles: true }));
  })()`);
  assert.equal(await page.evaluate(`${slider}.getAttribute('aria-valuetext')`), '60%');
  assert.match(await page.evaluate('getComputedStyle(document.querySelector(".mini-rail b")).backgroundColor'), /, 0\.6\)$/);
  assert.equal(await page.evaluate('getComputedStyle(document.querySelector(".mini-tile:not(.mini-focused)")).boxShadow'), 'none');
  await page.sees('9 changes');
  const after = await preview();
  assert.deepEqual(after.parts, ['mini-apps', 'mini-rail']);
  assert.equal(after.columns, 1);
  assert.deepEqual(after.tiles, FIRST_NAMES.slice(0, 6));
  assert.deepEqual(await pressed(page), [
    'theme:hearth', 'colorMode:light', 'layout:list', 'railPosition:right',
    'font:atkinson', 'tileRadius:soft', 'tileShadow:medium', 'tileLabels:hide',
  ]);
  await page.tap('tab:apps');
  assert.ok(await page.evaluate('!!document.querySelector(".grid1 button.tile")'), 'Apps follows the layout');

  await page.tap('review');
  const review = await page.text();
  for (const line of [
    'Theme: Lumen → Hearth', 'Mode: Dark → Light', 'Layout: Grid → List', 'Rail side: Left → Right',
    'Font: Theme default → Atkinson Hyperlegible Next', 'Tile corners: Theme default → Soft', 'Tile shadow: Theme default → Medium', 'Tile labels: Show → Hide',
    'Card opacity: 100% → 60%',
  ]) {
    assert.ok(review.includes(line), line);
  }
  await page.tap('send');
  await page.sees('Sent. Check your TV.');
  assert.deepEqual(
    JSON.parse(tv.sent[0]),
    {
      ...tv.model.base,
      appearance: {
        theme: 'hearth',
        colorMode: 'light',
        layout: 'list',
        railPosition: 'right',
        cardOpacityPercent: 60,
        font: 'atkinson',
        tiles: { radius: 'soft', shadow: 'medium', showLabels: false },
      },
    },
  );
});

scenario('sends theme resets as omitted styles and keeps the TV schedule', {}, async (page, tv) => {
  const appearance = { theme: 'hearth', layout: 'grid', colorMode: 'dark', railPosition: 'left' };
  const schedule = [{ id: 'evening', from: '20:00', to: '22:00', set: { theme: 'glade' } }];
  tv.model.base = {
    ...tv.model.base,
    appearance: { ...appearance, font: 'system', tiles: { radius: 'rounded', shadow: 'none' } },
    schedule,
  };
  await reload(page, tv);
  await page.tap('tab:look');
  await page.tap('font:theme-default');
  await page.tap('tileRadius:theme-default');
  await page.tap('tileShadow:theme-default');
  await page.tap('review');
  await page.tap('send');
  await page.sees('Sent. Check your TV.');
  assert.deepEqual(tv.sentFromEditor, [true]);
  assert.deepEqual(JSON.parse(tv.sent[0]), { ...tv.model.base, appearance, schedule });
});

scenario('offers the panel position only when the profile has panels', {}, async (page, tv) => {
  await loaded(page);
  tv.model.base = { ...tv.model.base, panels: PANELS };
  await reload(page, tv);
  await page.tap('tab:look');
  await page.sees('Panel position');
  await page.sees('Edit them in the profile file.');
  assert.deepEqual(
    await page.evaluate('[...document.querySelectorAll(".panel-names li")].map((n) => n.textContent)'),
    ['Office', 'Media <b>'],
  );
  const panelsIn = (part) => page.evaluate(`[...document.querySelectorAll('.${part} .mini-panels i')].map((n) => n.textContent)`);
  assert.deepEqual(await panelsIn('mini-apps'), ['Office', 'Media <b>']);
  await page.tap('panelPlacement:rail');
  assert.deepEqual(await panelsIn('mini-rail'), ['Office', 'Media <b>']);
  assert.deepEqual(await panelsIn('mini-apps'), []);
  await page.sees('1 change');
  await assertThumbSized(page);
  await page.tap('panelPlacement:top');
  await page.sees('No changes yet');
  await page.tap('panelPlacement:rail');
  await page.tap('review');
  await page.sees('Panel position: Top → In rail');
  await page.tap('send');
  await page.sees('Sent. Check your TV.');
  assert.deepEqual(JSON.parse(tv.sent[0]), {
    ...tv.model.base,
    appearance: { ...tv.model.base.appearance, panelPlacement: 'rail' },
  });
});

scenario('sets the screen rest timer and what the resting screen shows', {}, async (page, tv) => {
  await loaded(page);
  await page.tap('tab:rest');
  await page.sees('After the remote has been idle on Home, Mirror dims to a resting screen.');
  const texts = (label) => page.evaluate(`[...document.querySelectorAll('[aria-labelledby="label-${label}"] button')]
    .map((n) => n.textContent)`);
  assert.deepEqual(await texts('timer'), ['Off', '5 min', '10', '15', '30']);
  assert.deepEqual(await texts('display'), ['Clock & panels', 'Clock only', 'Blackout']);
  assert.equal(await page.evaluate(`${page.element('timer:30')}.getAttribute('aria-label')`), '30 minutes');
  assert.deepEqual(await pressed(page), ['timer:0', 'display:panels']);
  await assertThumbSized(page);

  await page.tap('timer:10');
  await page.sees('1 change');
  assert.equal(await page.focused(), 'timer:10');
  await page.tap('display:blackout');
  await page.sees('2 changes');
  // Going back to the defaults leaves nothing to send.
  await page.tap('timer:0');
  await page.tap('display:panels');
  await page.sees('No changes yet');
  await page.tap('timer:15');
  await page.tap('display:clock');
  await page.tap('review');
  await page.sees('Start after: Off → 15 min');
  await page.sees('While resting, show: Clock & panels → Clock only');
  await page.tap('send');
  await page.sees('Sent. Check your TV.');
  assert.deepEqual(
    JSON.parse(tv.sent[0]),
    { ...tv.model.base, screenRest: { idleMinutes: 15, showClock: true, showPanels: false } },
  );
});

scenario('keeps a panels-only rest screen from the profile file as a choice', {}, async (page, tv) => {
  await loaded(page);
  tv.model.base = { ...tv.model.base, screenRest: { idleMinutes: 5, showClock: false, showPanels: true } };
  await reload(page, tv);
  await page.tap('tab:rest');
  await page.sees('Panels only (from your file)');
  assert.deepEqual(await pressed(page), ['timer:5', 'display:panelsOnly']);
  await assertThumbSized(page);
  await page.tap('display:blackout');
  await page.sees('1 change');
  await page.tap('display:panelsOnly');
  await page.sees('No changes yet');
});

scenario('stays readable on all eight palettes', {}, async (page, tv) => {
  await loaded(page);
  await page.tap('tab:look');
  const contrast = (selector) => page.evaluate(`(() => {
    const node = document.querySelector(${JSON.stringify(selector)});
    const channel = (v) => (v / 255 <= 0.03928 ? v / 255 / 12.92 : ((v / 255 + 0.055) / 1.055) ** 2.4);
    const parse = (color) => color.match(/[\\d.]+/g).map(Number);
    const light = ([r, g, b]) => 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
    let behind = node;
    while (parse(getComputedStyle(behind).backgroundColor)[3] === 0) behind = behind.parentElement;
    const a = light(parse(getComputedStyle(node).color));
    const b = light(parse(getComputedStyle(behind).backgroundColor));
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  })()`);
  const pairs = [
    '.tab[aria-selected="true"]', '.tab[aria-selected="false"]', '.segment[aria-pressed="true"]',
    '.segment[aria-pressed="false"]', '.label', '.hint', '.swatch', '.mini b', '.mini-focused .mini-name', '.bar .count', '#chip',
  ];
  const seen = new Set();
  for (const mode of ['dark', 'light']) {
    await page.tap('colorMode:' + mode);
    for (const theme of ['lumen', 'hearth', 'glade', 'filament']) {
      await page.tap('theme:' + theme);
      const palette = tv.model.palettes[`${theme}-${mode}`];
      assert.equal(await background(page), rgb(palette.bg), `${theme}-${mode}`);
      seen.add(palette.bg + palette.ring);
      for (const selector of pairs) {
        const ratio = await contrast(selector);
        assert.ok(ratio >= 4.5, `${theme}-${mode} ${selector} is ${ratio.toFixed(2)}:1`);
      }
    }
  }
  assert.equal(seen.size, 8);
});

const themeFixture = JSON.parse(read('model.json'));
const firstFixtureId = 'com.georgebuilds.tvhome.fixture/com.georgebuilds.tvhome.fixture.FixtureScreen';
const secondFixtureId = 'com.georgebuilds.tvhome.fixture/com.georgebuilds.tvhome.fixture.SecondFixture';
const longFixtureLabel = 'Weekend cinema · 映画とニュース';
themeFixture.entries = [
  { id: firstFixtureId, tvName: 'TV Pilot Return Fixture', name: longFixtureLabel, kind: 'app' },
  { id: secondFixtureId, tvName: 'TV Pilot Second Fixture', name: 'TV Pilot Second Fixture', kind: 'app' },
];
themeFixture.base = {
  version: 1,
  home: {
    sections: [{ id: 'watch', title: 'Watch', items: [firstFixtureId, secondFixtureId] }],
    startFocus: firstFixtureId,
    newApps: { tv: 'hide' },
    shown: [firstFixtureId, secondFixtureId],
    header: { title: 'Living room', showSubtitle: false },
  },
  items: { [firstFixtureId]: { label: longFixtureLabel } },
};

scenario('renders the TV theme fixture in every theme and honors Grid and List label visibility',
  { model: themeFixture }, async (page, tv) => {
    await loaded(page);
    await page.tap('tab:look');
    const evidence = process.env.MIRROR_THEME_BROWSER_EVIDENCE;
    async function capture(name) {
      if (!evidence) return;
      fs.mkdirSync(evidence, { recursive: true });
      await page.evaluate('window.scrollTo(0, 0)');
      const { data } = await page.send('Page.captureScreenshot', { format: 'png' });
      fs.writeFileSync(path.join(evidence, name + '.png'), Buffer.from(data, 'base64'));
    }
    for (const [width, height, size] of [[320, 640, 'phone'], [740, 460, 'landscape']]) {
      await page.send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 2, mobile: true });
      for (const mode of ['dark', 'light']) {
        await page.tap('colorMode:' + mode);
        for (const theme of ['lumen', 'hearth', 'glade', 'filament']) {
          await page.tap('theme:' + theme);
          const id = theme + '-' + mode;
          const palette = tv.model.palettes[id];
          const preview = await page.evaluate(`(() => {
            const mini = document.querySelector('.mini');
            const focus = mini.querySelector('.mini-focused');
            return {
              backdrop: getComputedStyle(mini).backgroundImage,
              ring: getComputedStyle(focus).borderColor,
              fill: getComputedStyle(focus.querySelector('.mini-name')).backgroundColor,
              title: mini.querySelector('.mini-title').textContent,
              section: mini.querySelector('.mini-section').textContent,
              label: focus.querySelector('.mini-name').textContent,
              radius: getComputedStyle(focus).borderTopLeftRadius,
            };
          })()`);
          assert.match(preview.backdrop, new RegExp(palette.backdrop.split('(')[0]));
          assert.equal(preview.ring, rgb(palette.ring));
          assert.equal(preview.fill, rgb(palette.focusFill));
          assert.equal(preview.title, 'Living room');
          assert.equal(preview.section, 'Watch');
          assert.equal(preview.label, longFixtureLabel);
          assert.equal(preview.radius, tv.model.limits.tileRadii.find((style) =>
            style.value === palette.tileRadius).outerDp / 2 + 'px');
          await capture(`${id}-${size}`);
        }
      }
    }
    await page.tap('theme:hearth');
    await page.tap('tileLabels:hide');
    assert.equal(await page.evaluate('document.querySelectorAll(".mini-name").length'), 0);
    assert.equal(await page.evaluate('document.querySelector(".mini-subtitle").textContent'), longFixtureLabel);
    await capture('hearth-light-grid-hidden');
    await page.tap('layout:list');
    await page.tap('railPosition:right');
    assert.equal(await page.evaluate('document.querySelector(".mini-focused .mini-name").textContent'), longFixtureLabel);
    assert.equal(await page.evaluate('document.querySelector(".mini-body").lastElementChild.className'), 'mini-rail');
    await capture('hearth-light-list-right');
  });

scenario('shows the preview beside the controls in landscape without reloading', {}, async (page) => {
  await loaded(page);
  await page.tap('tab:look');
  await page.tap('theme:glade');
  const boxes = () => page.evaluate(`[...document.querySelector('.look').children]
    .map((n) => n.getBoundingClientRect()).map((r) => ({ left: r.left, right: r.right, top: r.top }))`);
  let [preview, controls] = await boxes();
  assert.ok(controls.top > preview.top, 'one column in portrait');
  await page.send('Emulation.setDeviceMetricsOverride', { width: 740, height: 360, deviceScaleFactor: 2, mobile: true });
  await page.waitFor('window.innerWidth === 740');
  [preview, controls] = await boxes();
  assert.equal(controls.top, preview.top);
  assert.ok(controls.left >= preview.right);
  await page.sees('1 change');
  assert.equal(await page.evaluate('document.documentElement.scrollWidth'), 740);
});

scenario('takes the look back when changes are discarded and keeps it through a reload', {}, async (page, tv) => {
  await loaded(page);
  const { palettes } = tv.model;
  await page.tap('tab:look');
  await page.tap('theme:filament');
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.sees('1 change');
  await page.waitFor(`getComputedStyle(document.body).backgroundColor === '${rgb(palettes['filament-dark'].bg)}'`);
  await page.tap('review');
  await page.tap('discard');
  await page.sees('No changes yet');
  assert.equal(await background(page), rgb(palettes['lumen-dark'].bg));

  await page.evaluate('sessionStorage.clear()');
  tv.model.carried = {
    draft: {
      ...tv.model.base,
      appearance: { ...tv.model.base.appearance, theme: 'glade' },
      screenRest: { idleMinutes: 30 },
    },
    tvChanged: false,
  };
  await page.navigate(`${tv.origin}/t/${TOKEN}`);
  await page.sees('You sent 2 changes that were not applied.');
  await page.tap('carried-continue');
  await page.sees('2 changes');
  assert.equal(await background(page), rgb(palettes['glade-dark'].bg));
  await page.tap('tab:rest');
  assert.deepEqual(await pressed(page), ['timer:30', 'display:panels']);
});

// A second phone

const SECOND_PHONE = 'Another phone is also editing. Whoever sends first wins.';
const answered = (devices) => ({ status: 200, body: { remainingMs: 300000, capMs: 1200000, devices } });

scenario('says that another phone is editing as soon as it loads', {}, async (page, tv) => {
  await loaded(page);
  assert.ok(!(await page.text()).includes(SECOND_PHONE));
  tv.model.session = { remainingMs: 300000, capMs: 1200000, devices: 2 };
  tv.keepalive = answered(2);
  await reload(page, tv);
  await page.sees(SECOND_PHONE);
  await page.tap(tile('Movies'));
  await page.tap('hide');
  await page.tap('review');
  await page.waitFor(`document.querySelector('.sheet').innerText.includes(${JSON.stringify(SECOND_PHONE)})`);
  await page.tap('send');
  await page.sees('Sent. Check your TV.');
  assert.ok(!(await page.text()).includes(SECOND_PHONE));
});

scenario('learns of another phone while the person is editing, without closing what is open', {}, async (page, tv) => {
  await loaded(page);
  await page.tap(tile('Movies'));
  await page.tap('hide');
  await page.advance(20000);
  tv.keepalive = answered(2);
  // The tap that opens Review is also the use that asks the TV.
  await page.tap('review');
  await page.waitFor(`document.querySelector('.sheet').innerText.includes(${JSON.stringify(SECOND_PHONE)})`);
  assert.equal(await page.focused(), 'send');
  await page.sees('Hidden: Movies');
  await page.tap('keep-editing');
  await page.sees(SECOND_PHONE);
  await page.sees('1 change');
  await page.sees('TV connected');
});

// Saved copies

/** Writes a file that the phone could pick, and removes it when the test ends. */
function savedFile(context, text) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'mirror-copy-'));
  context.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  const file = path.join(directory, 'mirror-layout.json');
  fs.writeFileSync(file, text);
  return file;
}

const openFiles = (page) => page.evaluate("document.getElementById('files').open = true");
const status = (page) => page.evaluate("document.getElementById('status').textContent");

/** Puts text in the file controls, as pasting does, and opens it in the editor. */
async function openText(page, text) {
  await openFiles(page);
  await page.evaluate(`document.getElementById('json').value = ${JSON.stringify(text)}`);
  await page.tap('open-copy');
}

test('opens in a new session the copy saved from one that ended, and sends it', async (context) => {
  const first = await startTv();
  const second = await startTv();
  const page = await openPage(`${first.origin}/t/${TOKEN}`);
  try {
    await loaded(page);
    await page.tap(tile('Movies'));
    await page.tap('hide');
    first.editorStatus = 410;
    first.keepalive = { status: 410, body: { ok: false } };
    await page.advance(20000);
    await page.tap(tile('Series'));
    await page.sees('This session has ended.');
    await openText(page, JSON.stringify(first.model.base));
    assert.match(await status(page), /This session is closed\./);
    await page.tap('save-copy');
    await page.waitFor('!!window.__saved');
    const copy = await page.evaluate('window.__saved');

    // A new session is a new origin, so only the file carries the edits across.
    await page.navigate(`${second.origin}/t/${TOKEN}`);
    await loaded(page);
    await page.sees('No changes yet');
    await openFiles(page);
    await page.choose('#file', savedFile(context, copy));
    await page.sees('Loaded mirror-layout.json. Open it in the editor, or send it to the TV.');
    await page.tap('open-copy');
    await page.sees('Saved copy opened. Nothing changes on the TV until you send it.');
    assert.equal(await status(page), 'Opened in the editor above. Nothing is sent until you choose Review & send.');
    assert.equal((await page.tiles())[0], 'Series');
    assert.equal(await page.focused(), 'tab:apps');
    await page.sees('1 change');
    assert.deepEqual(second.sent, [], 'opening a copy sends nothing');
    await page.tap('review');
    await page.sees('Hidden: Movies');
    await page.tap('send');
    await page.sees('Sent. Check your TV.');
    assert.deepEqual(second.sent.map(JSON.parse), [JSON.parse(copy)]);
    assert.deepEqual(page.errors, []);
    assert.deepEqual(await page.evaluate('window.__violations'), []);
  } finally {
    await page.close();
    for (const tv of [first, second]) {
      tv.server.closeAllConnections();
      tv.server.close();
    }
  }
});

scenario('asks before a saved copy replaces other changes', {}, async (page, tv) => {
  await loaded(page);
  await page.tap(tile('Movies'));
  await page.tap('hide');
  const copy = JSON.stringify({ ...tv.model.base, appearance: { ...tv.model.base.appearance, theme: 'glade' } });
  await openText(page, copy);
  await page.sees('Opening the saved copy replaces the changes on this phone.');
  assert.equal(await page.focused(), 'open-keep');
  assert.equal(await status(page), '');
  await page.press('Escape', 27);
  await page.waitFor('!document.querySelector("[role=alertdialog]")');
  assert.equal(await page.focused(), 'open-copy');
  assert.equal((await page.tiles())[0], 'Series');
  await openText(page, copy);
  await page.tap('open-keep');
  assert.equal(await page.focused(), 'open-copy');
  assert.equal((await page.tiles())[0], 'Series');
  await page.sees('1 change');
  await openText(page, copy);
  await page.tap('open-replace');
  await page.sees('Saved copy opened.');
  assert.equal((await page.tiles())[0], 'Movies');
  await page.sees('1 change');
  assert.equal(await background(page), rgb(tv.model.palettes['glade-dark'].bg));
  // The same copy again replaces nothing, so it does not ask.
  await openText(page, copy);
  await page.sees('Opened in the editor above.');
  assert.equal(await page.evaluate('!!document.querySelector("[role=alertdialog]")'), false);
});

scenario('keeps the changes when a file cannot be opened', {}, async (page, tv) => {
  await loaded(page);
  await page.tap(tile('Movies'));
  await page.tap('hide');
  await openText(page, '');
  assert.equal(await status(page), 'Choose a JSON file or paste profile JSON first.');
  await openText(page, '{"version":1,"home":{"order":[]},}');
  assert.equal(await status(page), 'The editor can’t open this file. Send it to the TV to see what is wrong with it.');
  await openText(page, '{"version":1,"appearance":{"cardOpacityPercent":60.0}}');
  assert.match(await status(page), /The editor can’t open this file/);
  await openText(page, '{"version":1,"devices":[{"id":"office","match":{"tvName":"office"},"set":{"appearance":{"wallpaper":{"source":"assets/bright.png","dimPercent":6e1}}}}]}');
  assert.match(await status(page), /The editor can’t open this file/);
  await openText(page, '{"version":4,"order":[]}');
  assert.match(await status(page), /This file uses an older format/);
  assert.equal((await page.tiles())[0], 'Series');
  await page.sees('1 change');
  await openText(page, JSON.stringify(tv.model.base));
  await page.tap('open-replace');
  await page.sees('Saved copy opened. It matches the TV’s layout.');
  await page.sees('No changes yet');
  assert.deepEqual(tv.sent, []);
});

scenario('shows the card opacity hint only for the configured wallpaper and keeps low values editable', {}, async (page, tv) => {
  const hint = 'For clearer text, raise card opacity or wallpaper dimming.';
  const slider = page.element('cardOpacityPercent');
  const isHidden = () => page.evaluate('document.getElementById("card-opacity-hint").hidden');
  const editOpacity = (opacity, event) => page.evaluate(`(() => {
    const slider = ${slider};
    slider.valueAsNumber = ${opacity};
    slider.dispatchEvent(new Event(${JSON.stringify(event)}, { bubbles: true }));
  })()`);

  await loaded(page);
  await page.tap('tab:look');
  await editOpacity(5, 'input');
  assert.equal(await isHidden(), true);

  tv.model.base.appearance = {
    ...tv.model.base.appearance,
    cardOpacityPercent: 60,
    wallpaper: { source: 'assets/bright.png', dimPercent: 55 },
  };
  await reload(page, tv);
  await page.tap('tab:look');
  assert.equal(await isHidden(), true);
  await editOpacity(20, 'input');
  await page.sees(hint);

  tv.model.base.appearance.wallpaper.dimPercent = 25;
  await reload(page, tv);
  await page.tap('tab:look');
  await page.sees(hint);
  assert.equal(await page.evaluate(`${slider}.getAttribute('aria-describedby')`), 'card-opacity-hint');
  const evidence = process.env.MIRROR_THEME_BROWSER_EVIDENCE;
  if (evidence) {
    fs.mkdirSync(evidence, { recursive: true });
    await page.evaluate('document.getElementById("card-opacity-hint").scrollIntoView({ block: "center" })');
    const { data } = await page.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(evidence, 'card-opacity-hint-phone.png'), Buffer.from(data, 'base64'));
  }
  await editOpacity(100, 'input');
  assert.equal(await isHidden(), true);
  await editOpacity(0, 'change');
  await page.sees(hint);
  await page.tap('review');
  await page.tap('send');
  await page.sees('Sent. Check your TV.');
  assert.equal(JSON.parse(tv.sent[0]).appearance.cardOpacityPercent, 0);
});

scenario('does not open a copy before the Home screen has loaded', { editorStatus: 500 }, async (page) => {
  await page.sees('Couldn’t load your Home from the TV.');
  await openText(page, '{"version":1,"home":{"order":[]}}');
  assert.equal(await status(page), 'The editor has not loaded your TV’s Home yet.');
});

scenario('says that another phone was first when a profile file loses the race', {}, async (page, tv) => {
  await loaded(page);
  await page.tap(tile('Movies'));
  await page.tap('hide');
  tv.send = { status: 409, body: { ok: false } };
  await openFiles(page);
  await page.evaluate(`document.getElementById('json').value = '{"version":1,"home":{"order":[]}}';
    document.getElementById('send').click()`);
  await page.sees('Another phone sent just before you. This file was not sent.');
  await page.sees('Another phone sent just before you. Your changes were not sent.');
  await page.sees('Hidden: Movies');
  await page.sees('Save a copy');
  assert.equal(await page.evaluate("document.getElementById('send').disabled"), true);
});

test('the code page refuses letters that codes never use before the TV counts a try', async () => {
  const tv = await startTv();
  const page = await openPage(`${tv.origin}/`);
  try {
    await page.waitFor('document.querySelector("h2")?.textContent === "Enter the code on your TV"');
    assert.ok((await page.evaluate('document.querySelector("button").getBoundingClientRect().height')) >= 48);
    const submit = (code) => page.evaluate(`(() => {
      document.querySelector('input.code').value = ${JSON.stringify(code)};
      document.querySelector('button').click();
    })()`);
    await submit('K7M4-P9O2');
    await page.sees("Codes don't use 0, 1, I or O. Check the TV again.");
    assert.deepEqual(tv.unlocks, []);
    await submit('K7M4-P9W2');
    await page.sees('unlocked');
    assert.deepEqual(tv.unlocks, ['code=K7M4-P9W2']);
    assert.deepEqual(page.errors, []);
  } finally {
    await page.close();
    tv.server.closeAllConnections();
    tv.server.close();
  }
});

scenario('edits a v1 pkg: and newApps profile, shows New tags, and preserves pkg: keys on send', {}, async (page, tv) => {
  await loaded(page);
  tv.model.base = {
    version: 1,
    home: {
      order: ['pkg:tv.example.movies', id('Series'), 'input:hdmi/1'],
      shown: ['pkg:tv.example.movies', id('Series')],
      newApps: { tv: 'hide', standard: 'hide', position: 'end' },
    },
    items: { 'pkg:tv.example.movies': { label: 'Cinema' } },
    appearance: { theme: 'lumen', colorMode: 'dark', layout: 'grid', railPosition: 'left' },
  };
  await reload(page, tv);
  assert.deepEqual(await page.tiles(), ['Cinema', 'Series', 'HDMI 1', 'HDMI 2']);
  const text = await page.text();
  assert.match(text, /Hidden until you add it\s*New/);

  // Promote policy-hidden TV app (Kids Videos) -> writes pkg:tv.example.kidsvideos into shown.
  await page.tap('add:' + id('Kids Videos'));
  await page.sees('Added at position 4 (First screen).');

  // Rename Cinema -> preserves pkg:tv.example.movies in items.
  await page.tap(tile('Movies'));
  await page.tap('rename');
  await page.type('Films');
  await page.tap('rename-save');

  // Move Series ahead of Films -> preserves pkg:tv.example.movies in home.order.
  await page.tap(tile('Series'));
  await page.tap('move');
  await page.tap(tile('Movies'));
  await page.waitFor('document.querySelector("button.tile .name").textContent === "Series"');

  await page.tap('review');
  await page.tap('send');
  await page.sees('Sent. Check your TV.');

  assert.equal(tv.sent.length, 1);
  const sent = JSON.parse(tv.sent[0]);
  assert.equal(sent.version, 1);
  assert.deepEqual(sent.items, { 'pkg:tv.example.movies': { label: 'Films' } });
  assert.equal(sent.home.order[0], id('Series'));
  assert.equal(sent.home.order[1], 'pkg:tv.example.movies');
  assert.ok(sent.home.shown.includes('pkg:tv.example.kidsvideos'));
  assert.deepEqual(sent.home.newApps, { tv: 'hide', standard: 'hide', position: 'end' });
});

scenario('adds sections, sets startFocus, and creates a schedule window', {}, async (page, tv) => {
  await loaded(page);
  await page.tap('add-section');
  await page.type('Watch');
  await page.tap('section-save');
  await page.sees('WATCH 1/2');
  await page.tap('start-focus');
  await page.tap('focus-opt:section:watch');
  await page.sees('Focus: section:watch');

  await page.tap('home-header');
  await page.type('Living Room');
  await page.tap('hdr-show-sub:hide');
  await page.tap('hdr-save');

  await page.tap('tab:rest');
  await page.tap('add-schedule');
  await page.tap('sched-save');
  await page.sees('night');
  await page.tap('review');
  await page.sees('Sections updated (1)');
  await page.sees('Start focus: section:watch');
  await page.sees('Home header changed');
  await page.sees('Schedule updated (1 window)');
  await page.tap('send');
  await page.sees('Sent. Check your TV.');
  const sent = JSON.parse(tv.sent[0]);
  assert.equal(sent.home.sections[0].id, 'watch');
  assert.equal(sent.home.startFocus, 'section:watch');
  assert.deepEqual(sent.home.header, { title: 'Living Room', showSubtitle: false });
  assert.equal(sent.schedule[0].id, 'night');
});

test('Profile Sync tab auto-selects from #tab=sync&k= fragment, strips hash, smart-pastes, seals token, tests and saves', async () => {
  const tv = await startTv();
  const page = await openPage(`${tv.origin}/t/${TOKEN}#tab=sync&k=${SEAL_KEY_TEXT}`);
  try {
    await loaded(page);
    await page.sees('Device codename: lushan');
    // Fragment is stripped immediately and seal key stays in sessionStorage only.
    assert.equal(await page.evaluate('window.location.hash'), '');
    assert.equal(await page.evaluate(`sessionStorage.getItem('mirror-sync-seal:/t/${TOKEN}/')`), SEAL_KEY_TEXT);
    assert.equal(await page.evaluate('document.getElementById("tab-sync").getAttribute("aria-selected")'), 'true');
    assert.equal(await page.evaluate('document.documentElement.scrollWidth'), 320);

    // Smart paste parses a GitHub blob URL into provider fields automatically.
    await page.evaluate(`${page.element('sync-paste-url')}.focus()`);
    await page.type('https://github.com/georgebuilds/home-config/blob/main/tvs/office.json');
    await page.sees('Filled from GitHub URL.');
    assert.equal(await page.evaluate(`${page.element('sync-gh-owner')}.value`), 'georgebuilds');
    assert.equal(await page.evaluate(`${page.element('sync-gh-repo')}.value`), 'home-config');
    assert.equal(await page.evaluate(`${page.element('sync-gh-ref')}.value`), 'main');
    assert.equal(await page.evaluate(`${page.element('sync-gh-path')}.value`), 'tvs/office.json');
    await assertThumbSized(page);

    // This TV name validation + valid input.
    await page.evaluate(`${page.element('sync-tv-name')}.focus()`);
    await page.type('Invalid Name');
    await page.sees('Use 1 to 32 lowercase letters, numbers, or hyphens starting with a letter.');
    await page.type('office');

    // Enter a read-only access token; test connection seals it with QR key and shows TV diff lines.
    const secretToken = 'github_pat_11TEST_SECRET_TOKEN_999';
    await page.sees('Read-only access token (saved on this TV only)');
    assert.equal(await page.evaluate(`${page.element('sync-token')}.disabled`), false);
    assert.equal(await page.evaluate(`${page.element('sync-token')}.type`), 'password');
    await page.evaluate(`${page.element('sync-token')}.focus()`);
    await page.type(secretToken);

    await page.tap('sync-test');
    await page.sees('Connection OK · blob 3fa2c1d · 420 B');
    await page.sees('Theme: Lumen -> Hearth');

    assert.equal(tv.syncTests.length, 1);
    assert.ok(!tv.syncTests[0].includes(secretToken), 'plaintext secret must never appear on the wire');
    const testBody = JSON.parse(tv.syncTests[0]);
    assert.equal(testBody.tvName, 'office');
    assert.equal(testBody.credential.action, 'replace');
    const unsealedTest = new TextDecoder().decode(Seal.unsealText(SEAL_KEY_BYTES, testBody.credential.sealed));
    assert.equal(unsealedTest, secretToken);

    // Save to TV performs terminal handoff, seals token, clears seal key, and directs user to TV remote.
    await page.tap('sync-mode:review');
    await page.tap('sync-interval:30');
    await page.tap('sync-save');
    await page.sees('Sent. Check your TV.');
    await page.sees('Review the sync source and layout preview on the TV.');

    assert.equal(tv.syncSaves.length, 1);
    assert.ok(!tv.syncSaves[0].includes(secretToken), 'plaintext secret must never appear on the wire');
    const saveBody = JSON.parse(tv.syncSaves[0]);
    assert.equal(saveBody.enabled, true);
    assert.equal(saveBody.mode, 'review');
    assert.equal(saveBody.intervalMinutes, 30);
    assert.equal(saveBody.tvName, 'office');
    assert.equal(saveBody.credential.action, 'replace');
    const unsealedSave = new TextDecoder().decode(Seal.unsealText(SEAL_KEY_BYTES, saveBody.credential.sealed));
    assert.equal(unsealedSave, secretToken);
    assert.equal(await page.evaluate(`sessionStorage.getItem('mirror-sync-seal:/t/${TOKEN}/')`), null);
    assert.deepEqual(page.errors, []);
  } finally {
    await page.close();
    tv.server.closeAllConnections();
    tv.server.close();
  }
});

scenario('disables token entry without QR seal key while allowing public and private LAN URL sources', {}, async (page, tv) => {
  await loaded(page);
  await page.tap('tab:sync');
  await page.sees('Device codename: lushan');

  // Switch to GitHub without a QR fragment key: token input is disabled with QR prompt.
  await page.tap('sync-provider:github');
  await page.sees('Scan the QR code on the TV to send a token');
  assert.equal(await page.evaluate(`${page.element('sync-token')}.disabled`), true);

  // Switch to HTTPS URL: helper text explains private LAN HTTP address and unauthenticated save works.
  await page.tap('sync-provider:http');
  await page.sees('or a private LAN address (http://192.168.x.x)');
  await page.evaluate(`${page.element('sync-http-url')}.focus()`);
  await page.type('http://192.168.0.201:8789/home.json');
  await page.tap('sync-test');
  await page.sees('Connection OK');
  assert.equal(tv.syncTests.length, 1);
  assert.deepEqual(JSON.parse(tv.syncTests[0]).credential, { action: 'none' });

  await page.tap('sync-save');
  await page.sees('Sent. Check your TV.');
  assert.equal(tv.syncSaves.length, 1);
  assert.deepEqual(JSON.parse(tv.syncSaves[0]).source, {
    kind: 'http',
    url: 'http://192.168.0.201:8789/home.json',
    auth: { type: 'none' },
  });
});

scenario('shows saved token metadata, Copy as overlay snippet, Sync now, and Disconnect', {
  syncState: {
    configured: true,
    enabled: true,
    mode: 'auto',
    intervalMinutes: 15,
    source: { kind: 'github', owner: 'georgebuilds', repo: 'home-config', ref: 'main', path: 'fleet.json' },
    credential: { state: 'stored', kind: 'github_fine_grained', savedAt: Date.UTC(2026, 11, 18, 12, 0, 0), protection: 'hardware' },
    status: { state: 'up_to_date', at: Date.UTC(2026, 11, 18, 12, 5, 0), lastSuccessAt: Date.UTC(2026, 11, 18, 12, 5, 0), fingerprintShort: '1b031ca', error: null },
    thisTv: { tvName: 'office', deviceCodename: 'lushan', matchedOverlay: 'office' },
    unsyncedKeys: ['Theme'],
    overlaySnippet: '{"id":"office","match":{"tvName":"office"},"set":{"theme":"hearth"}}',
    sealing: true,
  },
}, async (page, tv) => {
  await loaded(page);
  await page.tap('tab:sync');
  await page.sees('Saved on TV · Dec 18 · hardware keystore');
  assert.match(await page.text(), /Unsynced changes on this TV/i);
  await page.sees('Changed on this TV: Theme.');
  await page.sees('{"id":"office","match":{"tvName":"office"},"set":{"theme":"hearth"}}');

  // Copy as overlay button works cleanly even in plain HTTP insecure contexts.
  await page.tap('sync-copy-overlay');
  await page.sees('Overlay snippet copied.');

  // Sync now triggers POST /profile-sync/now and keeps session open.
  tv.syncState.status.fingerprintShort = '3fa2c1d';
  await page.tap('sync-now');
  await until(() => tv.syncNows === 1, 'sync now request');
  // Wait for the status refresh to render the new controls before interacting with them.
  await page.waitFor("document.querySelectorAll('.sync-card .sync-meta')[1]?.textContent === 'Up to date · blob 3fa2c1d'");

  // Disconnect opens keep/discard confirmation when unsynced keys exist and stays non-terminal.
  await page.tap('sync-disconnect');
  await page.sees('Disconnect Profile Sync?');
  await page.tap('sync-disconnect-keep');
  await until(() => tv.syncDisconnects.length === 1, 'disconnect request');
  assert.deepEqual(JSON.parse(tv.syncDisconnects[0]), { keepChanges: true });
  await page.sees('Profile Sync is off.');
});

test('guards oversized or non-ASCII tokens without throwing, clears stale paste notes, and drops keep when scope diverges', async () => {
  const tv = await startTv({
    syncState: {
      configured: true,
      enabled: true,
      mode: 'auto',
      intervalMinutes: 15,
      source: { kind: 'github', owner: 'georgebuilds', repo: 'home-config', ref: 'main', path: 'fleet.json' },
      credential: { state: 'stored', kind: 'github_fine_grained', savedAt: Date.UTC(2026, 11, 18, 12, 0, 0), protection: 'hardware' },
      status: { state: 'up_to_date', at: Date.UTC(2026, 11, 18, 12, 5, 0), lastSuccessAt: Date.UTC(2026, 11, 18, 12, 5, 0), fingerprintShort: '3fa2c1d', error: null },
      thisTv: { tvName: 'office', deviceCodename: 'lushan', matchedOverlay: 'office' },
      unsyncedKeys: [],
      overlaySnippet: null,
      sealing: true,
    },
  });
  const page = await openPage(`${tv.origin}/t/${TOKEN}#tab=sync&k=${SEAL_KEY_TEXT}`);
  try {
    await loaded(page);
    await page.sees('Saved on TV · Dec 18 · hardware keystore');

    // Smart paste shows the note, then manually editing a field clears the paste note and paste input.
    await page.evaluate(`${page.element('sync-paste-url')}.focus()`);
    await page.type('https://github.com/georgebuilds/home-config/blob/main/tvs/office.json');
    await page.sees('Filled from GitHub URL.');
    await page.evaluate(`${page.element('sync-gh-path')}.focus()`);
    await page.type('tvs/living-room.json');
    assert.equal(await page.evaluate('document.getElementById("sync-paste-input").value'), '');
    assert.equal(await page.evaluate('document.getElementById("sync-paste-note")?.textContent || ""'), '');
    // Same owner/repo still keeps the saved token.
    await page.sees('Saved on TV · Dec 18 · hardware keystore');

    // Editing repository changes the credential scope: drops stale Saved on TV UI and switches to token entry.
    await page.evaluate(`${page.element('sync-gh-repo')}.focus()`);
    await page.type('another-repo');
    await page.sees('Source changed. Enter a read-only access token for this source, or leave empty for a public source.');
    assert.equal(await page.evaluate(`${page.element('sync-token')}.getAttribute('maxlength')`), '1024');
    assert.ok(!(await page.text()).includes('Saved on TV · Dec 18'));

    // Pasting >4096 bytes or non-ASCII/space characters shows a clean inline error instead of throwing.
    await page.evaluate(`${page.element('sync-token')}.focus()`);
    await page.type('a'.repeat(5000));
    await page.tap('sync-test');
    await page.sees('Token contains unsupported characters or is too long.');
    await page.tap('sync-save');
    await page.sees('Token contains unsupported characters or is too long.');
    assert.equal(tv.syncTests.length, 0);
    assert.equal(tv.syncSaves.length, 0);

    await page.evaluate(`${page.element('sync-token')}.focus()`);
    await page.type('bad token with spaces');
    await page.tap('sync-test');
    await page.sees('Token contains unsupported characters or is too long.');
    assert.equal(tv.syncTests.length, 0);

    // Leaving token empty on the new public repo sends action: "clear" (never stale "keep").
    await page.evaluate(`${page.element('sync-token')}.focus()`);
    await page.type('');
    await page.tap('sync-save');
    await page.sees('Sent. Check your TV.');
    assert.equal(tv.syncSaves.length, 1);
    assert.deepEqual(JSON.parse(tv.syncSaves[0]).credential, { action: 'clear' });
    assert.deepEqual(page.errors, []);
  } finally {
    await page.close();
    tv.server.closeAllConnections();
    tv.server.close();
  }
});
