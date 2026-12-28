// End-to-end encryption for pairing messages. The key travels in the QR (after '#') and is never sent to the server.
const hexOf = a => [...a].map(b => b.toString(16).padStart(2, '0')).join('');
const bytesOf = h => new Uint8Array(h.match(/../g).map(x => parseInt(x, 16)));
const randomHex = n => hexOf(crypto.getRandomValues(new Uint8Array(n)));
const importKey = h => crypto.subtle.importKey('raw', bytesOf(h), 'AES-GCM', false, ['encrypt', 'decrypt']);
async function seal(key, kid, from, obj) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: new TextEncoder().encode(from + kid) }, key, new TextEncoder().encode(JSON.stringify(obj)));
  return { kid, iv: hexOf(iv), ct: hexOf(new Uint8Array(ct)) };
}
async function unseal(key, from, box) {
  const pt = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: bytesOf(box.iv), additionalData: new TextEncoder().encode(from + box.kid) }, key, bytesOf(box.ct));
  return JSON.parse(new TextDecoder().decode(pt));
}
const socketURL = () => `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws`;

// Typed codes: the code unlocks the same link the QR holds. The server only sees a hash-like id and a locked box.
const CODE_CHARS = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'; // no 0/O or 1/I to mix up
const cleanCode = t => [...String(t).toUpperCase()].filter(c => CODE_CHARS.includes(c)).join('').slice(0, 8);
const showCode = c => (c.length > 4 ? c.slice(0, 4) + '-' + c.slice(4) : c);
const newShortCode = () => [...crypto.getRandomValues(new Uint8Array(8))].map(b => CODE_CHARS[b % 32]).join('');
async function fromCode(code) {
  const enc = new TextEncoder();
  const base = await crypto.subtle.importKey('raw', enc.encode(code), 'PBKDF2', false, ['deriveBits']);
  const bits = new Uint8Array(await crypto.subtle.deriveBits({ name: 'PBKDF2', hash: 'SHA-256', salt: enc.encode('mirrorlink-code-v1'), iterations: 300000 }, base, 384));
  return { id: hexOf(bits.slice(0, 16)), key: await importKey(hexOf(bits.slice(16))) };
}
