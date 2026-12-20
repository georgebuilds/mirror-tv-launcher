'use strict';
// The phone half of test-tv-phone-editor.py: drives the editor that the TV serves, in headless Chrome.
// Prints one JSON line. The TV is reached through `adb forward` on the same port number.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { launchChrome } = require(path.join(__dirname, '../core/src/test/js/chrome.js'));

const WAIT_MS = 60000;
const evidence = process.env.PILOT_EVIDENCE || 'build/tv-evidence';

const tile = (page, id) => page.element('tile:' + id);
const tileName = (page, id) => page.evaluate(`${tile(page, id)}.querySelector('.name').textContent`);
const tileIds = (page) => page.evaluate(
  "[...document.querySelectorAll('button.tile')].map((n) => n.getAttribute('data-focus').slice(5))",
);

async function screenshot(page, name) {
  const { data } = await page.send('Page.captureScreenshot', { format: 'png' });
  fs.mkdirSync(evidence, { recursive: true });
  fs.writeFileSync(path.join(evidence, name + '.png'), Buffer.from(data, 'base64'));
}

async function rename(page, id, name) {
  await page.tap('tile:' + id);
  await page.tap('rename');
  await page.waitFor("document.activeElement.getAttribute('data-focus') === 'rename-input'");
  await page.type(name);
  await page.tap('rename-save');
  await page.waitFor(`${tile(page, id)}.querySelector('.name').textContent === ${JSON.stringify(name)}`);
  await page.tap('done');
}

// Picks a saved copy in the file controls and opens it in the editor.
async function openCopy(page, text) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'mirror-copy-'));
  try {
    const file = path.join(directory, 'mirror-layout.json');
    fs.writeFileSync(file, text);
    await page.evaluate("document.getElementById('files').open = true");
    await page.choose('#file', file);
    await page.sees('Loaded mirror-layout.json.');
    await page.tap('open-copy');
    await page.sees('Saved copy opened.');
  } finally {
    fs.rmSync(directory, { recursive: true, force: true });
  }
}

async function send(page) {
  await page.tap('review');
  await page.sees('Nothing changes on the TV yet.');
  await screenshot(page, 'phone-review');
  await page.tap('send');
  await page.sees('Sent. Check your TV.');
}

const modes = {
  async unlock(page, [code]) {
    await page.waitFor("!!document.querySelector('input[name=code]')");
    await page.evaluate(`(() => {
      document.querySelector('input[name=code]').value = ${JSON.stringify(code)};
      document.querySelector('#unlock button').click();
    })()`);
    await page.sees('TV connected');
    await screenshot(page, 'phone-home');
    return { editorUrl: await page.evaluate('location.href') };
  },

  // Rename one app, move it to the front, hide another, send, and save a copy of what was sent.
  async arrange(page, [renameId, name, hideId]) {
    await page.sees('TV connected');
    const from = await tileName(page, renameId);
    const hidden = await tileName(page, hideId);
    await rename(page, renameId, name);
    const before = await tileIds(page);
    const target = before[0] === renameId ? before[1] : before[0];
    await page.tap('tile:' + renameId);
    await page.tap('move');
    await page.tap('tile:' + target);
    await page.waitFor(`document.querySelector('button.tile').getAttribute('data-focus') !== ${JSON.stringify('tile:' + before[0])}`);
    await page.tap('tile:' + hideId);
    await page.tap('hide');
    await page.waitFor(`!${tile(page, hideId)}`);
    const tiles = await tileIds(page);
    await send(page);
    await page.tap('save-copy');
    await page.waitFor('!!window.__saved');
    return { from, hidden, tiles, copy: await page.evaluate('window.__saved') };
  },

  async rename(page, [id, name]) {
    await page.sees('TV connected');
    const from = await tileName(page, id);
    await rename(page, id, name);
    await send(page);
    return { from };
  },

  async color(page, [theme, color, sync]) {
    await page.sees('TV connected');
    await page.tap('tab:look');
    await page.waitFor(`${page.element('theme:' + theme)}.getAttribute('aria-pressed') === 'true'`);
    await page.tap('colorMode:' + color);
    if (sync === 'sync') {
      await page.tap('tab:sync');
      await page.tap('sync-now');
      await page.waitFor(`(() => {
        const result = document.querySelector('.sync-card .toast.ok')?.textContent;
        const status = document.querySelectorAll('.sync-card .sync-meta')[1]?.textContent;
        return result?.startsWith('Up to date · blob') && status === result;
      })()`);
      await page.tap('tab:look');
    }
    await send(page);
    return {};
  },

  // Open the copy saved in an earlier session, choose a look and screen rest settings, and send.
  async restyle(page, [theme, mode, layout, rail, minutes, display, copy]) {
    await page.sees('TV connected');
    await openCopy(page, copy);
    await screenshot(page, 'phone-saved-copy');
    const background = () => page.evaluate('getComputedStyle(document.body).backgroundColor');
    const before = await background();
    await page.tap('tab:look');
    await page.tap('theme:' + theme);
    await page.tap('colorMode:' + mode);
    await page.tap('layout:' + layout);
    await page.tap('railPosition:' + rail);
    assert.notEqual(await background(), before, 'the page did not take the chosen look');
    await screenshot(page, 'phone-look');
    await page.tap('tab:rest');
    await page.tap('timer:' + minutes);
    await page.tap('display:' + display);
    await screenshot(page, 'phone-rest');
    await send(page);
    return {};
  },

  // Take up the edits that the TV did not apply last time, and send them again.
  async continue(page, [id, name]) {
    await page.sees('Pick up where you left off?');
    await screenshot(page, 'phone-continue');
    await page.tap('carried-continue');
    await page.waitFor(`${tile(page, id)}.querySelector('.name').textContent === ${JSON.stringify(name)}`);
    await send(page);
    return {};
  },
};

async function main() {
  const [mode, url, ...args] = process.argv.slice(2);
  assert.ok(modes[mode] && url, 'Usage: tv-phone-editor-browser.js <unlock|arrange|rename|restyle|continue> <url> [arguments]');
  const chrome = await launchChrome(WAIT_MS);
  try {
    const page = await chrome.openPage(url);
    let result;
    try {
      result = await modes[mode](page, args);
    } catch (error) {
      // Say what the phone was showing, or the failure cannot be read from a CI log.
      await screenshot(page, 'phone-failure');
      console.error('The page showed: ' + JSON.stringify((await page.text()).slice(0, 600)));
      console.error('Page errors: ' + JSON.stringify(page.errors));
      throw error;
    }
    assert.deepEqual(page.errors, []);
    assert.deepEqual(await page.evaluate('window.__violations'), []);
    console.log(JSON.stringify(result));
    await page.close();
  } finally {
    await chrome.close();
  }
}

main().catch((error) => {
  console.error(error.message);
  process.exit(1);
});
