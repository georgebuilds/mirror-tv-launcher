'use strict';
// A headless Chrome tab driven over its debugging protocol, shared by the editor tests and
// scripts/tv-phone-editor-browser.js. Set CHROME_BIN when Chrome is not on the PATH.
const assert = require('node:assert/strict');
const { spawn, spawnSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

async function until(check, message, waitMs = 10000) {
  const deadline = Date.now() + waitMs;
  for (;;) {
    const value = await check();
    if (value) return value;
    assert.ok(Date.now() < deadline, 'Timed out waiting for ' + message);
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
}

function chromeBinary() {
  const candidates = [process.env.CHROME_BIN, 'google-chrome', 'google-chrome-stable', 'chromium', 'chromium-browser'];
  const found = candidates.filter(Boolean).find((name) => spawnSync(name, ['--version']).status === 0);
  assert.ok(found, 'Chrome is required. Set CHROME_BIN to its path.');
  return found;
}

/** Starts Chrome with an empty profile. Close it to remove the profile. */
async function launchChrome(waitMs) {
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'mirror-editor-chrome-'));
  const chrome = spawn(chromeBinary(), [
    '--headless=new', '--no-sandbox', '--disable-gpu', '--no-first-run', '--remote-debugging-port=0',
    '--user-data-dir=' + profile, 'about:blank',
  ], { stdio: 'ignore' });
  const portFile = path.join(profile, 'DevToolsActivePort');
  const debugPort = await until(
    () => fs.existsSync(portFile) && fs.readFileSync(portFile, 'utf8').split('\n')[0],
    'Chrome to start',
    60000,
  );
  return {
    openPage: (url) => openPage(debugPort, url, waitMs),
    async close() {
      const exited = new Promise((resolve) => chrome.once('exit', resolve));
      chrome.kill();
      await exited;
      try {
        fs.rmSync(profile, { recursive: true, force: true, maxRetries: 10 });
      } catch {
        // Chrome's helper processes can outlive it and still write here. The directory is temporary.
      }
    },
  };
}

/** One Chrome tab at a phone's size, with a clock the test can move. */
async function openPage(debugPort, url, waitMs) {
  const target = await (await fetch(`http://127.0.0.1:${debugPort}/json/new?about:blank`, { method: 'PUT' })).json();
  const socket = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => {
    socket.onopen = resolve;
    socket.onerror = reject;
  });
  let nextId = 0;
  const pending = new Map();
  const errors = [];
  const requests = [];
  socket.onmessage = (event) => {
    const message = JSON.parse(event.data);
    if (message.id) {
      const { resolve, reject } = pending.get(message.id);
      pending.delete(message.id);
      if (message.error) reject(new Error(message.error.message));
      else resolve(message.result);
    } else if (message.method === 'Runtime.exceptionThrown') {
      errors.push(message.params.exceptionDetails.exception?.description || message.params.exceptionDetails.text);
    } else if (message.method === 'Network.requestWillBeSent') {
      requests.push(message.params.request.url);
    }
  };
  const send = (method, params = {}) => new Promise((resolve, reject) => {
    pending.set(++nextId, { resolve, reject });
    socket.send(JSON.stringify({ id: nextId, method, params }));
  });
  await send('Runtime.enable');
  await send('Page.enable');
  await send('Network.enable');
  await send('Emulation.setDeviceMetricsOverride', { width: 320, height: 640, deviceScaleFactor: 2, mobile: true });
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source: `window.__clockOffset = 0;
      window.mirrorEditorEnv = { now: function () { return Date.now() + window.__clockOffset; } };
      window.__violations = [];
      // Keeps the text of the last file the page offered to save.
      var createObjectURL = URL.createObjectURL;
      URL.createObjectURL = function (blob) {
        blob.text().then(function (text) { window.__saved = text; });
        return createObjectURL.call(URL, blob);
      };
      window.__answers = 0;
      // Counts a JSON answer once the page's own handler for it has run.
      var json = Response.prototype.json;
      Response.prototype.json = function () {
        return json.call(this).then(function (value) {
          setTimeout(function () { window.__answers++; }, 0);
          return value;
        });
      };
      document.addEventListener('securitypolicyviolation', function (e) { window.__violations.push(e.violatedDirective); });`,
  });

  const page = { send, errors, requests };
  page.evaluate = async (expression) => {
    const result = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
    if (result.exceptionDetails) throw new Error(result.exceptionDetails.exception?.description || expression);
    return result.result.value;
  };
  page.waitFor = (expression, message = expression) => until(() => page.evaluate(expression).catch(() => false), message, waitMs);
  page.text = () => page.evaluate('document.body.innerText');
  page.sees = (text) => page.waitFor(`document.body.innerText.includes(${JSON.stringify(text)})`, `"${text}"`);
  page.element = (key) => `document.querySelector('[data-focus="' + ${JSON.stringify(key)} + '"]')`;
  page.tap = async (key) => {
    const box = await page.waitFor(`(() => {
      const node = ${page.element(key)};
      if (!node || node.disabled) return null;
      node.scrollIntoView({ block: 'center' });
      const r = node.getBoundingClientRect();
      return { x: r.x + r.width / 2, y: r.y + r.height / 2 };
    })()`, 'control ' + key);
    for (const type of ['mousePressed', 'mouseReleased']) {
      await send('Input.dispatchMouseEvent', { type, x: box.x, y: box.y, button: 'left', clickCount: 1 });
    }
  };
  page.press = async (key, keyCode, text) => {
    await send('Input.dispatchKeyEvent', { type: 'keyDown', key, code: key, windowsVirtualKeyCode: keyCode, text });
    await send('Input.dispatchKeyEvent', { type: 'keyUp', key, code: key, windowsVirtualKeyCode: keyCode });
  };
  page.type = (value) => page.evaluate(`(() => {
    const input = document.activeElement;
    input.value = ${JSON.stringify(value)};
    input.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  page.advance = (ms) => page.evaluate(`window.__clockOffset += ${ms}`);
  page.chip = () => page.evaluate('document.getElementById("chip").innerText.trim()');
  page.focused = () => page.evaluate('document.activeElement && document.activeElement.getAttribute("data-focus")');
  page.tiles = () => page.evaluate('[...document.querySelectorAll("button.tile .name")].map((n) => n.textContent)');
  // Chooses a file on this machine in a file input, as the phone's file picker would.
  page.choose = async (selector, file) => {
    const { result } = await send('Runtime.evaluate', { expression: `document.querySelector(${JSON.stringify(selector)})` });
    await send('DOM.setFileInputFiles', { files: [file], objectId: result.objectId });
  };
  page.navigate = (to) => send('Page.navigate', { url: to });
  page.close = async () => {
    socket.close();
    await fetch(`http://127.0.0.1:${debugPort}/json/close/${target.id}`);
  };
  if (url) await page.navigate(url);
  return page;
}

module.exports = { launchChrome, until };
