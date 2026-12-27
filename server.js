// Static files + blind relay. Pairing messages are encrypted in the browsers; nothing is stored.
const http = require('http'), fs = require('fs'), path = require('path'), crypto = require('crypto');
const { WebSocketServer } = require('ws');
const PORT = process.env.PORT || 3000, MAX_VIEWERS = +process.env.MAX_VIEWERS || 6, MAX_PER_IP = +process.env.MAX_PER_IP || 40;
const env = process.env;

const files = {
  '/': ['public/home.html', 'text/html'], '/share': ['public/index.html', 'text/html'],
  '/jsqr.js': [require.resolve('jsqr'), 'text/javascript'], '/view': ['public/view.html', 'text/html'],
  '/style.css': ['public/style.css', 'text/css'], '/secure.js': ['public/secure.js', 'text/javascript'],
  '/qr.js': [require.resolve('qrcode-generator'), 'text/javascript'],
};

let cached, cachedAt = 0, turn = env.TURN_URL ? 'ready' : 'off';
async function iceServers() {
  const ice = [{ urls: ['stun:stun.l.google.com:19302', 'stun:stun.cloudflare.com:3478'] }];
  if (env.TURN_URL) ice.push({ urls: env.TURN_URL.split(','), username: env.TURN_USER, credential: env.TURN_PASS });
  if (!env.CF_TURN_KEY_ID || !env.CF_TURN_API_TOKEN) return ice;
  if (cached && Date.now() - cachedAt < 3600e3) return cached;
  try {
    const r = await fetch(`https://rtc.live.cloudflare.com/v1/turn/keys/${env.CF_TURN_KEY_ID}/credentials/generate-ice-servers`, {
      method: 'POST', signal: AbortSignal.timeout(5000),
      headers: { Authorization: `Bearer ${env.CF_TURN_API_TOKEN}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({ ttl: 14400 }),
    });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    const list = (await r.json()).iceServers.map(s => ({ ...s, urls: [].concat(s.urls).filter(u => !/:53(\?|$)/.test(u)) }));
    cached = [...ice, ...list]; cachedAt = Date.now(); turn = 'ready';
    return cached;
  } catch (e) { console.error('TURN unavailable:', e.message); turn = env.TURN_URL ? 'ready' : 'error'; return ice; }
}

const server = http.createServer(async (req, res) => {
  const url = req.url.split('?')[0];
  if (url === '/config') {
    const body = JSON.stringify({ ice: await iceServers(), turn, max: MAX_VIEWERS });
    res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    return res.end(body);
  }
  const f = Object.hasOwn(files, url) && files[url];
  if (!f) { res.writeHead(404); return res.end('Not found'); }
  res.writeHead(200, { 'Content-Type': f[1] + '; charset=utf-8', 'Referrer-Policy': 'no-referrer', 'X-Content-Type-Options': 'nosniff',
    'Content-Security-Policy': "frame-ancestors 'none'", 'Cache-Control': 'no-cache' });
  fs.createReadStream(path.resolve(__dirname, f[0])).pipe(res);
});

const rooms = new Map(); // room -> { host, owner, viewers: Map }
const ips = new Map();
const send = (ws, m) => ws && ws.readyState === 1 && ws.send(JSON.stringify(m));
const bye = (ws, type) => { send(ws, { type }); ws.close(); };
const hex = s => typeof s === 'string' && /^[a-f0-9]{32}$/.test(s);
const wss = new WebSocketServer({ server, path: '/ws', maxPayload: 128 * 1024 });

wss.on('connection', (ws, req) => {
  const ip = String(req.headers['x-forwarded-for'] || req.socket.remoteAddress).split(',').pop().trim();
  ips.set(ip, (ips.get(ip) || 0) + 1);
  let room, role, id, count = 0;
  ws.alive = true;
  ws.on('pong', () => (ws.alive = true));
  const limiter = setInterval(() => (count = 0), 1000);
  ws.on('error', () => {});
  ws.on('close', () => {
    clearInterval(limiter);
    ips.set(ip, ips.get(ip) - 1); if (!ips.get(ip)) ips.delete(ip);
    const r = rooms.get(room); if (!r) return;
    if (role === 'host' && r.host === ws) { r.viewers.forEach(v => bye(v, 'away')); rooms.delete(room); }
    if (role === 'viewer' && r.viewers.delete(id)) send(r.host, { type: 'left', id });
  });
  if (ips.get(ip) > MAX_PER_IP) return ws.close();
  ws.on('message', raw => {
    if (++count > 200) return ws.close();
    let m; try { m = JSON.parse(raw); } catch { return; }
    if (!m || typeof m !== 'object') return;
    if (!role) {
      if (!hex(m.room)) return ws.close();
      let r = rooms.get(m.room);
      if (m.type === 'host' && hex(m.owner)) {
        if (r && r.owner !== m.owner) return ws.close();
        if (r) { r.viewers.forEach(v => bye(v, 'away')); r.host.terminate(); }
        role = 'host'; room = m.room; rooms.set(room, { host: ws, owner: m.owner, viewers: new Map() });
        return send(ws, { type: 'ready' });
      }
      if (m.type === 'join') {
        if (!r) return bye(ws, 'away');
        // headroom for a phone reconnecting before its old socket has timed out
        if (r.viewers.size >= MAX_VIEWERS * 2) return bye(ws, 'full');
        role = 'viewer'; room = m.room; id = crypto.randomBytes(8).toString('hex'); r.viewers.set(id, ws);
        return send(r.host, { type: 'join', id, box: m.box });
      }
      return ws.close();
    }
    const r = rooms.get(room); if (!r) return;
    if (role === 'viewer' && m.type === 'signal') send(r.host, { type: 'signal', id, box: m.box });
    if (role === 'host') {
      const v = r.viewers.get(m.id); if (!v) return;
      if (m.type === 'signal') send(v, { type: 'signal', box: m.box });
      if (m.type === 'close') v.close();
      if (m.type === 'unknown' || m.type === 'full') bye(v, m.type);
    }
  });
});
setInterval(() => wss.clients.forEach(ws => { if (!ws.alive) return ws.terminate(); ws.alive = false; ws.ping(); }), 15000);
server.listen(PORT, () => console.log(`MirrorLink listening on port ${PORT}`));
