'use strict';
// Verifies the browser JS SyncSeal implementation against the shared Kotlin test vectors.
// Run with: node --test core/src/test/js/sync-seal.test.js
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const Seal = require('../../main/resources/mirror-editor/sync-seal.js');

function hexToBytes(hex) {
  if (!hex) return new Uint8Array(0);
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) {
    out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

function loadVectors() {
  const file = path.join(__dirname, '../resources/profilesync/seal-vectors.tsv');
  const rows = fs.readFileSync(file, 'utf8')
    .split('\n')
    .filter((line) => line.length > 0 && !line.startsWith('#'))
    .map((line) => {
      const [name, key, nonceHex, plaintextHex, sealed] = line.split('\t');
      return {
        name,
        key,
        nonce: hexToBytes(nonceHex),
        plaintext: hexToBytes(plaintextHex),
        sealed,
      };
    });
  assert.equal(rows.length, 6);
  return rows;
}

test('matches all 6 shared SyncSeal vectors byte-for-byte for seal and unseal', () => {
  const vectors = loadVectors();
  for (const v of vectors) {
    const key = Seal.decodeKey(v.key);
    assert.ok(key, `key decoded for ${v.name}`);
    assert.equal(Seal.encodeBase64Url(key), v.key, v.name);
    assert.equal(Seal.sealText(key, v.nonce, v.plaintext), v.sealed, `sealText ${v.name}`);
    const unsealed = Seal.unsealText(key, v.sealed);
    assert.ok(unsealed, `unsealText ${v.name}`);
    assert.deepEqual([...unsealed], [...v.plaintext], `plaintext ${v.name}`);
  }
  const utf8 = vectors.find((v) => v.name === 'utf8');
  const key = Seal.decodeKey(utf8.key);
  assert.equal(Seal.sealString(key, 'tök€n-✓', utf8.nonce), utf8.sealed);
  assert.equal(new TextDecoder('utf-8', { fatal: true }).decode(Seal.unsealText(key, utf8.sealed)), 'tök€n-✓');
});

test('rejects tampered ciphertext, nonce, tag, wrong key, and non-canonical base64url', () => {
  const key = new Uint8Array(16);
  for (let i = 0; i < 16; i++) key[i] = i;
  const nonce = new Uint8Array(16);
  for (let i = 0; i < 16; i++) nonce[i] = 0x10 + i;
  const sealed = Seal.seal(key, nonce, new TextEncoder().encode('github_pat_example_secret'));
  assert.equal(sealed.length, 16 + 25 + 32);

  for (let i = 0; i < sealed.length; i++) {
    const tampered = sealed.slice();
    tampered[i] ^= 1;
    assert.equal(Seal.unseal(key, tampered), null, `tampered byte ${i}`);
  }

  const wrongKey = new Uint8Array(16).fill(9);
  assert.equal(Seal.unseal(wrongKey, sealed), null);
  assert.equal(Seal.unseal(key, sealed.slice(0, 47)), null);

  const text = Seal.encodeBase64Url(sealed);
  assert.equal(Seal.unsealText(key, text + '='), null);
  assert.equal(Seal.unsealText(key, '+' + text.slice(1)), null);
  assert.equal(Seal.unsealText(key, text.slice(0, -1) + 'B'), null);
});

test('parses QR URL fragments for key and initial tab cleanly', () => {
  const validKey = 'AAECAwQFBgcICQoLDA0ODw';
  assert.deepEqual(Seal.parseFragment(`#k=${validKey}`), { key: validKey, tab: null });
  assert.deepEqual(Seal.parseFragment(`#tab=sync&k=${validKey}`), { key: validKey, tab: 'sync' });
  assert.deepEqual(Seal.parseFragment(`#k=${validKey}&tab=sync`), { key: validKey, tab: 'sync' });
  assert.deepEqual(Seal.parseFragment('#tab=sync'), { key: null, tab: 'sync' });
  assert.deepEqual(Seal.parseFragment('#k=short&tab=unknown'), { key: null, tab: null });
  assert.deepEqual(Seal.parseFragment(''), { key: null, tab: null });
  assert.equal(Seal.decodeKey('AAECAwQFBgcICQoLDA0ODx'), null);
});

test('sealString generates fresh random nonces when nonce is omitted', () => {
  const validKey = 'AAECAwQFBgcICQoLDA0ODw';
  const a = Seal.sealString(validKey, 'secret-token');
  const b = Seal.sealString(validKey, 'secret-token');
  assert.notEqual(a, b);
  const key = Seal.decodeKey(validKey);
  assert.equal(new TextDecoder().decode(Seal.unsealText(key, a)), 'secret-token');
  assert.equal(new TextDecoder().decode(Seal.unsealText(key, b)), 'secret-token');
});
