'use strict';
// Drives the phone editor in headless Chrome over its debugging protocol.
// Run `./gradlew :core:writeEditorFixture` first, then `node --test core/src/test/js/editor-view.test.js`.
// Set CHROME_BIN when Chrome is not on the PATH.
const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const { launchChrome, until } = require('./chrome.js');

const fixture = path.join(__dirname, '../../../build/editor-fixture');
const read = (name) => fs.readFileSync(path.join(fixture, name), 'utf8');
const TOKEN = 'fixtureFixtureFixture1';

let chrome;
const openPage = (url) => chrome.openPage(url);

before(async () => {
  chrome = await launchChrome();
});

after(async () => {
  if (chrome) await chrome.close();
});

/** A stand-in for the TV's server. Each test sets how it answers. */
async function startTv(overrides = {}) {
  const model = JSON.parse(read('model.json'));
  const tv = {
    model,
    editorStatus: 200,
    keepalive: { status: 200, body: { remainingMs: 300000, capMs: 1200000, devices: 1 } },
    send: { status: 200, body: { ok: true } },
    keepalives: 0,
    sent: [],
    unlocks: [],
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
    let body = '';
    request.setEncoding('utf8');
    request.on('data', (chunk) => { body += chunk; });
    request.on('end', () => {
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
        if (tv.send.drop) return request.socket.destroy();
        return json(response, tv.send.status, tv.send.body);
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
  const sent = JSON.parse(tv.sent[0]);
  const base = tv.model.base;
  assert.equal(sent.version, 3);
  assert.deepEqual(sent.labels, { 'input:hdmi/1': 'Game console' });
  assert.equal(sent.order[0], 'input:hdmi/1');
  assert.deepEqual([...sent.order].sort(), [...base.order].sort());
  assert.deepEqual(sent.hidden.filter((item) => item.startsWith('gone.')), ['gone.two/.Main']);
  assert.ok(sent.shown.includes(id('Browser')));
  assert.ok(!sent.shown.includes(id('Weather')));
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
  tv.model.base = { ...tv.model.base, hidden: everything, shown: [], layout: 'list' };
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
  await page.sees('To keep going: on the TV, choose Edit on your phone, then send the saved file under Work with the file.');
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
  const draft = { ...tv.model.base, labels: { 'input:hdmi/1': 'Game console' } };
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
    document.getElementById('json').value = '{"version":3,"order":[]}';`);
  assert.equal(
    await page.evaluate(`document.querySelector('a[download]').getAttribute('href')`),
    `/t/${TOKEN}/profile.json`,
  );
  await page.evaluate(`document.getElementById('send').click()`);
  await page.sees('Sent. Check your TV.');
  await page.sees('Profile received on the TV.');
  assert.deepEqual(tv.sent, ['{"version":3,"order":[]}']);
  assert.ok(!(await page.text()).includes('Save a copy'));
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
