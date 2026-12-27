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
