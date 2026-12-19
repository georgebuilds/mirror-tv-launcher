/*
 * First-party SyncSeal v1 for the plain-HTTP phone editor (where crypto.subtle is unavailable).
 * Wire format (canonical unpadded base64url):
 *   nonce (16) || ciphertext (n) || tag (32)
 * where:
 *   keystream block i = HMAC-SHA256(key, "ctr" || nonce || uint32be(i)), i from 0
 *   ciphertext = plaintext XOR keystream
 *   tag = HMAC-SHA256(key, "mac" || nonce || ciphertext)
 * Shared test vectors live in core/src/test/resources/profilesync/seal-vectors.tsv.
 */
(function (root, factory) {
  'use strict';
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.MirrorSyncSeal = factory();
}(this, function () {
  'use strict';

  var KEY_BYTES = 16;
  var KEY_TEXT_LENGTH = 22;
  var NONCE_BYTES = 16;
  var TAG_BYTES = 32;
  var MAX_PLAINTEXT_BYTES = 4096;
  var CTR_PREFIX = new Uint8Array([0x63, 0x74, 0x72]); // "ctr"
  var MAC_PREFIX = new Uint8Array([0x6d, 0x61, 0x63]); // "mac"
  var B64_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
  var B64_LOOKUP = new Int8Array(128).fill(-1);
  for (var idx = 0; idx < B64_CHARS.length; idx++) {
    B64_LOOKUP[B64_CHARS.charCodeAt(idx)] = idx;
  }

  var SHA256_K = new Uint32Array([
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
  ]);

  function rotr(value, bits) {
    return (value >>> bits) | (value << (32 - bits));
  }

  function sha256(input) {
    var bytes = input instanceof Uint8Array ? input : new Uint8Array(input);
    var len = bytes.length;
    var paddedLen = ((len + 9 + 63) >> 6) << 6;
    var padded = new Uint8Array(paddedLen);
    padded.set(bytes);
    padded[len] = 0x80;
    var bitLen = len * 8;
    var hi = Math.floor(bitLen / 0x100000000);
    var lo = bitLen >>> 0;
    padded[paddedLen - 8] = (hi >>> 24) & 0xff;
    padded[paddedLen - 7] = (hi >>> 16) & 0xff;
    padded[paddedLen - 6] = (hi >>> 8) & 0xff;
    padded[paddedLen - 5] = hi & 0xff;
    padded[paddedLen - 4] = (lo >>> 24) & 0xff;
    padded[paddedLen - 3] = (lo >>> 16) & 0xff;
    padded[paddedLen - 2] = (lo >>> 8) & 0xff;
    padded[paddedLen - 1] = lo & 0xff;

    var h0 = 0x6a09e667;
    var h1 = 0xbb67ae85;
    var h2 = 0x3c6ef372;
    var h3 = 0xa54ff53a;
    var h4 = 0x510e527f;
    var h5 = 0x9b05688c;
    var h6 = 0x1f83d9ab;
    var h7 = 0x5be0cd19;
    var w = new Uint32Array(64);

    for (var offset = 0; offset < paddedLen; offset += 64) {
      for (var i = 0; i < 16; i++) {
        var base = offset + (i << 2);
        w[i] = ((padded[base] << 24) | (padded[base + 1] << 16) | (padded[base + 2] << 8) | padded[base + 3]) >>> 0;
      }
      for (var j = 16; j < 64; j++) {
        var s0 = rotr(w[j - 15], 7) ^ rotr(w[j - 15], 18) ^ (w[j - 15] >>> 3);
        var s1 = rotr(w[j - 2], 17) ^ rotr(w[j - 2], 19) ^ (w[j - 2] >>> 10);
        w[j] = (w[j - 16] + s0 + w[j - 7] + s1) >>> 0;
      }
      var a = h0, b = h1, c = h2, d = h3, e = h4, f = h5, g = h6, h = h7;
      for (var r = 0; r < 64; r++) {
        var S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
        var ch = (e & f) ^ (~e & g);
        var t1 = (h + S1 + ch + SHA256_K[r] + w[r]) >>> 0;
        var S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
        var maj = (a & b) ^ (a & c) ^ (b & c);
        var t2 = (S0 + maj) >>> 0;
        h = g; g = f; f = e; e = (d + t1) >>> 0;
        d = c; c = b; b = a; a = (t1 + t2) >>> 0;
      }
      h0 = (h0 + a) >>> 0;
      h1 = (h1 + b) >>> 0;
      h2 = (h2 + c) >>> 0;
      h3 = (h3 + d) >>> 0;
      h4 = (h4 + e) >>> 0;
      h5 = (h5 + f) >>> 0;
      h6 = (h6 + g) >>> 0;
      h7 = (h7 + h) >>> 0;
    }

    var out = new Uint8Array(32);
    var words = [h0, h1, h2, h3, h4, h5, h6, h7];
    for (var k = 0; k < 8; k++) {
      out[k * 4] = (words[k] >>> 24) & 0xff;
      out[k * 4 + 1] = (words[k] >>> 16) & 0xff;
      out[k * 4 + 2] = (words[k] >>> 8) & 0xff;
      out[k * 4 + 3] = words[k] & 0xff;
    }
    return out;
  }

  function hmacSha256(key, data) {
    var keyBytes = key instanceof Uint8Array ? key : new Uint8Array(key);
    var dataBytes = data instanceof Uint8Array ? data : new Uint8Array(data);
    var k = keyBytes.length > 64 ? sha256(keyBytes) : keyBytes;
    var inner = new Uint8Array(64 + dataBytes.length);
    var outer = new Uint8Array(64 + 32);
    for (var i = 0; i < 64; i++) {
      var kb = i < k.length ? k[i] : 0;
      inner[i] = kb ^ 0x36;
      outer[i] = kb ^ 0x5c;
    }
    inner.set(dataBytes, 64);
    outer.set(sha256(inner), 64);
    return sha256(outer);
  }

  function concat() {
    var total = 0;
    for (var i = 0; i < arguments.length; i++) total += arguments[i].length;
    var out = new Uint8Array(total);
    var offset = 0;
    for (var j = 0; j < arguments.length; j++) {
      out.set(arguments[j], offset);
      offset += arguments[j].length;
    }
    return out;
  }

  function encodeBase64Url(bytes) {
    var out = '';
    var i = 0;
    for (; i + 2 < bytes.length; i += 3) {
      var n = (bytes[i] << 16) | (bytes[i + 1] << 8) | bytes[i + 2];
      out += B64_CHARS[(n >>> 18) & 63] + B64_CHARS[(n >>> 12) & 63] +
        B64_CHARS[(n >>> 6) & 63] + B64_CHARS[n & 63];
    }
    var rem = bytes.length - i;
    if (rem === 1) {
      var a = bytes[i];
      out += B64_CHARS[(a >>> 2) & 63] + B64_CHARS[(a << 4) & 63];
    } else if (rem === 2) {
      var b = (bytes[i] << 8) | bytes[i + 1];
      out += B64_CHARS[(b >>> 10) & 63] + B64_CHARS[(b >>> 4) & 63] + B64_CHARS[(b << 2) & 63];
    }
    return out;
  }

  function decodeBase64Url(text) {
    if (typeof text !== 'string' || text.length % 4 === 1) return null;
    var vals = new Uint8Array(text.length);
    for (var i = 0; i < text.length; i++) {
      var code = text.charCodeAt(i);
      if (code >= 128) return null;
      var v = B64_LOOKUP[code];
      if (v < 0) return null;
      vals[i] = v;
    }
    var full = Math.floor(text.length / 4);
    var rem = text.length % 4;
    var outLen = full * 3 + (rem === 2 ? 1 : rem === 3 ? 2 : 0);
    var out = new Uint8Array(outLen);
    var p = 0;
    var q = 0;
    for (var f = 0; f < full; f++) {
      var n = (vals[p] << 18) | (vals[p + 1] << 12) | (vals[p + 2] << 6) | vals[p + 3];
      out[q++] = (n >>> 16) & 0xff;
      out[q++] = (n >>> 8) & 0xff;
      out[q++] = n & 0xff;
      p += 4;
    }
    if (rem === 2) {
      out[q] = ((vals[p] << 2) | (vals[p + 1] >>> 4)) & 0xff;
    } else if (rem === 3) {
      out[q++] = ((vals[p] << 2) | (vals[p + 1] >>> 4)) & 0xff;
      out[q] = ((vals[p + 1] << 4) | (vals[p + 2] >>> 2)) & 0xff;
    }
    return encodeBase64Url(out) === text ? out : null;
  }

  function decodeKey(text) {
    if (typeof text !== 'string' || text.length !== KEY_TEXT_LENGTH) return null;
    var key = decodeBase64Url(text);
    return key && key.length === KEY_BYTES ? key : null;
  }

  function parseFragment(hash) {
    var result = { key: null, tab: null };
    if (typeof hash !== 'string' || !hash) return result;
    var body = hash.charAt(0) === '#' ? hash.slice(1) : hash;
    var parts = body.split('&');
    for (var i = 0; i < parts.length; i++) {
      var part = parts[i];
      if (part.indexOf('k=') === 0) {
        var candidate = part.slice(2);
        if (decodeKey(candidate)) result.key = candidate;
      } else if (part.indexOf('tab=') === 0) {
        var tab = part.slice(4);
        if (tab === 'apps' || tab === 'look' || tab === 'rest' || tab === 'sync') result.tab = tab;
      }
    }
    return result;
  }

  function newNonce() {
    var nonce = new Uint8Array(NONCE_BYTES);
    var cryptoObj = typeof globalThis !== 'undefined' ? globalThis.crypto : null;
    if (!cryptoObj || typeof cryptoObj.getRandomValues !== 'function') {
      throw new Error('Secure random source unavailable.');
    }
    cryptoObj.getRandomValues(nonce);
    return nonce;
  }

  function xorKeystream(key, nonce, input) {
    var output = new Uint8Array(input.length);
    var counter = 0;
    var offset = 0;
    var counterBuf = new Uint8Array(4);
    while (offset < input.length) {
      counterBuf[0] = (counter >>> 24) & 0xff;
      counterBuf[1] = (counter >>> 16) & 0xff;
      counterBuf[2] = (counter >>> 8) & 0xff;
      counterBuf[3] = counter & 0xff;
      var block = hmacSha256(key, concat(CTR_PREFIX, nonce, counterBuf));
      var end = Math.min(offset + block.length, input.length);
      for (var i = offset; i < end; i++) {
        output[i] = input[i] ^ block[i - offset];
      }
      offset = end;
      counter++;
    }
    return output;
  }

  function computeTag(key, nonce, ciphertext) {
    return hmacSha256(key, concat(MAC_PREFIX, nonce, ciphertext));
  }

  function constantTimeEquals(a, b) {
    if (a.length !== b.length) return false;
    var diff = 0;
    for (var i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
    return diff === 0;
  }

  function seal(key, nonce, plaintext) {
    var k = key instanceof Uint8Array ? key : new Uint8Array(key);
    var n = nonce instanceof Uint8Array ? nonce : new Uint8Array(nonce);
    var p = plaintext instanceof Uint8Array ? plaintext : new Uint8Array(plaintext);
    if (k.length !== KEY_BYTES || n.length !== NONCE_BYTES || p.length > MAX_PLAINTEXT_BYTES) {
      throw new Error('Invalid SyncSeal inputs.');
    }
    var ciphertext = xorKeystream(k, n, p);
    var tag = computeTag(k, n, ciphertext);
    return concat(n, ciphertext, tag);
  }

  function unseal(key, sealed) {
    var k = key instanceof Uint8Array ? key : new Uint8Array(key);
    var s = sealed instanceof Uint8Array ? sealed : new Uint8Array(sealed);
    if (k.length !== KEY_BYTES) throw new Error('Invalid SyncSeal key.');
    var length = s.length - NONCE_BYTES - TAG_BYTES;
    if (length < 0 || length > MAX_PLAINTEXT_BYTES) return null;
    var nonce = s.subarray(0, NONCE_BYTES);
    var ciphertext = s.subarray(NONCE_BYTES, NONCE_BYTES + length);
    var tag = s.subarray(NONCE_BYTES + length);
    if (!constantTimeEquals(tag, computeTag(k, nonce, ciphertext))) return null;
    return xorKeystream(k, nonce, ciphertext);
  }

  function sealText(key, nonce, plaintext) {
    return encodeBase64Url(seal(key, nonce, plaintext));
  }

  function unsealText(key, text) {
    var sealed = decodeBase64Url(text);
    if (!sealed) return null;
    return unseal(key, sealed);
  }

  function sealString(key, text, nonce) {
    var keyBytes = typeof key === 'string' ? decodeKey(key) : key;
    if (!keyBytes) throw new Error('Invalid SyncSeal key.');
    var encoded = new TextEncoder().encode(text);
    try {
      return sealText(keyBytes, nonce || newNonce(), encoded);
    } finally {
      encoded.fill(0);
    }
  }

  return {
    KEY_BYTES: KEY_BYTES,
    KEY_TEXT_LENGTH: KEY_TEXT_LENGTH,
    NONCE_BYTES: NONCE_BYTES,
    TAG_BYTES: TAG_BYTES,
    MAX_PLAINTEXT_BYTES: MAX_PLAINTEXT_BYTES,
    sha256: sha256,
    hmacSha256: hmacSha256,
    encodeBase64Url: encodeBase64Url,
    decodeBase64Url: decodeBase64Url,
    decodeKey: decodeKey,
    parseFragment: parseFragment,
    newNonce: newNonce,
    seal: seal,
    unseal: unseal,
    sealText: sealText,
    unsealText: unsealText,
    sealString: sealString
  };
}));
