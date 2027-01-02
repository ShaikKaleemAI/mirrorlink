// Static files + blind relay. Pairing messages are encrypted in the browsers; nothing is stored.
const http = require('http'), fs = require('fs'), path = require('path'), crypto = require('crypto');
const { WebSocketServer } = require('ws');
const PORT = process.env.PORT || 3000, MAX_VIEWERS = +process.env.MAX_VIEWERS || 6, MAX_PER_IP = +process.env.MAX_PER_IP || 40;
const env = process.env;

const files = {
  '/': ['public/home.html', 'text/html'], '/share': ['public/index.html', 'text/html'],
  '/phone': ['public/phone.html', 'text/html'], '/files': ['public/files.html', 'text/html'],
  '/jsqr.js': [require.resolve('jsqr'), 'text/javascript'], '/view': ['public/view.html', 'text/html'],
  // what the installed apps look at to update themselves
  '/version.json': ['public/version.json', 'application/json'],
  '/MirrorLink-Setup.exe': ['public/MirrorLink-Setup.exe', 'application/octet-stream'],
  // the address that already installed apps update from
  '/MirrorLink-Offline-Setup.exe': ['public/MirrorLink-Setup.exe', 'application/octet-stream'],
  '/style.css': ['public/style.css', 'text/css'], '/secure.js': ['public/secure.js', 'text/javascript'],
  '/agent.py': ['helper/agent.py', 'text/plain'], '/requirements.txt': ['helper/requirements.txt', 'text/plain'],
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

// Adds one entry to the APK's signing block. The signature does not cover this block's extra entries,
// so the app stays validly signed; only the block's sizes and the zip's pointer past it change.
function stampApk(apk, text) {
  let end = apk.length - 22;
  while (end >= 0 && apk.readUInt32LE(end) !== 0x06054b50) end--;
  if (end < 0) return apk;
  const list = apk.readUInt32LE(end + 16);
  if (apk.toString('latin1', list - 16, list) !== 'APK Sig Block 42') return apk;
  const size = Number(apk.readBigUInt64LE(list - 24)), start = list - size - 8;
  const pair = (id, value) => {
    const b = Buffer.alloc(12 + value.length);
    b.writeBigUInt64LE(BigInt(4 + value.length), 0); b.writeUInt32LE(id, 8); value.copy(b, 12);
    return b;
  };
  const pairs = [];
  for (let at = start + 8; at < list - 24;) {
    const length = Number(apk.readBigUInt64LE(at)), id = apk.readUInt32LE(at + 8);
    if (id !== 0x42726577 && id !== 0x4d4c6e6b) pairs.push(apk.subarray(at, at + 8 + length)); // drop old padding and stamp
    at += 8 + length;
  }
  pairs.push(pair(0x4d4c6e6b, Buffer.from(text)));
  const used = pairs.reduce((n, p) => n + p.length, 0) + 32; // two sizes and the magic
  pairs.push(pair(0x42726577, Buffer.alloc((4096 - ((used + 12) % 4096)) % 4096))); // keep a whole number of pages
  const length = Buffer.alloc(8);
  length.writeBigUInt64LE(BigInt(pairs.reduce((n, p) => n + p.length, 0) + 24));
  const block = Buffer.concat([length, ...pairs, length, Buffer.from('APK Sig Block 42')]);
  const out = Buffer.concat([apk.subarray(0, start), block, apk.subarray(list)]);
  out.writeUInt32LE(start + block.length, end + block.length - size - 8 + 16);
  return out;
}

const server = http.createServer(async (req, res) => {
  const url = req.url.split('?')[0];
  // proves to Google Search Console that this site is yours: set GOOGLE_VERIFY to the file name it gives you
  if (/^google[0-9a-z]+\.html$/.test(env.GOOGLE_VERIFY || '') && url === '/' + env.GOOGLE_VERIFY) {
    res.writeHead(200, { 'Content-Type': 'text/html' });
    return res.end('google-site-verification: ' + env.GOOGLE_VERIFY);
  }
  if (url === '/config') {
    const body = JSON.stringify({ ice: await iceServers(), turn, max: MAX_VIEWERS });
    res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
    return res.end(body);
  }
  // one-click control setup: a script that already knows this site's address
  if (url === '/control.bat') {
    const host = String(req.headers.host || '');
    if (!/^[a-z0-9.-]+(:\d{1,5})?$/i.test(host)) { res.writeHead(400); return res.end(); }
    const site = `${String(req.headers['x-forwarded-proto'] || 'http').split(',')[0] === 'https' ? 'https' : 'http'}://${host}`;
    res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Disposition': 'attachment; filename="MirrorLink-Control.bat"', 'Cache-Control': 'no-store' });
    return res.end([
      '@echo off', 'title MirrorLink control - close this window to stop control',
      `set "SITE=${site}"`, 'set "DIR=%LOCALAPPDATA%\\MirrorLink"', 'set PY=py -3',
      '%PY% --version >nul 2>&1 || set PY=python',
      '%PY% --version >nul 2>&1 && goto :havepy', 'echo Python is needed once. Installing it, this can take a few minutes...',
      // without the accept flags winget stops and waits for a Y that is easy to miss
      'winget install -e --id Python.Python.3.12 --scope user --accept-source-agreements --accept-package-agreements',
      'set PY="%LOCALAPPDATA%\\Programs\\Python\\Python312\\python.exe"',
      '%PY% --version >nul 2>&1 || (echo Install Python from python.org, then open this file again. & pause & exit /b)',
      ':havepy', 'if not exist "%DIR%" mkdir "%DIR%"',
      // keep a copy and let the website start it next time (mirrorlink:// passes nothing to the script)
      'copy /y "%~f0" "%DIR%\\start.bat" >nul 2>&1',
      'reg add "HKCU\\Software\\Classes\\mirrorlink" /ve /d "URL:MirrorLink" /f >nul',
      'reg add "HKCU\\Software\\Classes\\mirrorlink" /v "URL Protocol" /d "" /f >nul',
      'reg add "HKCU\\Software\\Classes\\mirrorlink\\shell\\open\\command" /ve /d "\\"%DIR%\\start.bat\\"" /f >nul',
      'cd /d "%DIR%"', 'echo Step 1 of 3: Python is ready.', 'echo Step 2 of 3: getting the control app. The first time can take a few minutes...',
      'curl -fsSL "%SITE%/agent.py" -o agent.py || goto :fail', 'curl -fsSL "%SITE%/requirements.txt" -o requirements.txt || goto :fail',
      '%PY% -m pip install --disable-pip-version-check --prefer-binary -r requirements.txt || goto :fail',
      'echo Step 3 of 3: starting. Keep this window open.',
      '%PY% agent.py --origin %SITE% --open %SITE%', 'pause', 'exit /b', ':fail', 'echo Setup failed. Check your internet connection and try again.', 'pause', '',
    ].join('\r\n'));
  }
  if (url === '/MirrorLink.apk' || url === '/MirrorLink-control.apk') { // the Android app, standard and control editions
    return fs.readFile(path.resolve(__dirname, 'public', url.slice(1)), (err, data) => {
      if (err) { res.writeHead(404); return res.end('Not found'); }
      // tell the app which website it came from, so nobody has to type the address
      const host = String(req.headers.host || '');
      const proto = String(req.headers['x-forwarded-proto'] || (req.socket.encrypted ? 'https' : 'http')).split(',')[0].trim();
      if (/^[a-z0-9.-]{1,200}(:\d{1,5})?$/i.test(host) && /^https?$/.test(proto)) data = stampApk(data, `${proto}://${host}`);
      res.writeHead(200, { 'Content-Type': 'application/vnd.android.package-archive', 'Content-Length': data.length,
        'Content-Disposition': `attachment; filename="${url.slice(1)}"`, 'X-Content-Type-Options': 'nosniff', 'Cache-Control': 'no-store' });
      res.end(data);
    });
  }
  const f = Object.hasOwn(files, url) && files[url];
  if (!f) { res.writeHead(404); return res.end('Not found'); }
  res.writeHead(200, { 'Content-Type': f[1] + '; charset=utf-8', 'Referrer-Policy': 'no-referrer', 'X-Content-Type-Options': 'nosniff',
    'Content-Security-Policy': "frame-ancestors 'none'", 'Cache-Control': 'no-cache' });
  fs.createReadStream(path.resolve(__dirname, f[0])).pipe(res);
});

const rooms = new Map(); // room -> { host, owner, viewers: Map, codes: [] }
const codes = new Map(); // typed-code id -> locked box, only while the sender is online
const forget = r => r.codes.forEach(c => codes.delete(c));
const lookups = new Map(); // ip -> typed codes tried this minute
setInterval(() => lookups.clear(), 60000);
const ips = new Map();
const send = (ws, m) => ws && ws.readyState === 1 && ws.send(JSON.stringify(m));
const bye = (ws, type) => { send(ws, { type }); ws.close(); };
const hex = s => typeof s === 'string' && /^[a-f0-9]{32}$/.test(s);
const wss = new WebSocketServer({ server, path: '/ws', maxPayload: 128 * 1024 });

wss.on('connection', (ws, req) => {
  const ip = String(req.headers['x-forwarded-for'] || req.socket.remoteAddress).split(',').pop().trim();
  ips.set(ip, (ips.get(ip) || 0) + 1);
  let room, role, id, count = 0;
  ws.missed = 0; // phones on weak networks answer late, so allow a few missed pings
  ws.on('pong', () => (ws.missed = 0));
  const limiter = setInterval(() => (count = 0), 1000);
  ws.on('error', () => {});
  ws.on('close', () => {
    clearInterval(limiter);
    ips.set(ip, ips.get(ip) - 1); if (!ips.get(ip)) ips.delete(ip);
    const r = rooms.get(room); if (!r) return;
    if (role === 'host' && r.host === ws) { r.viewers.forEach(v => bye(v, 'away')); forget(r); rooms.delete(room); }
    if (role === 'viewer' && r.viewers.delete(id)) send(r.host, { type: 'left', id });
  });
  if (ips.get(ip) > MAX_PER_IP) return ws.close();
  ws.on('message', raw => {
    if (++count > 200) return ws.close();
    let m; try { m = JSON.parse(raw); } catch { return; }
    if (!m || typeof m !== 'object') return;
    if (!role) {
      if (m.type === 'lookup') {
        lookups.set(ip, (lookups.get(ip) || 0) + 1);
        if (lookups.get(ip) > 30) return bye(ws, 'slow');
        const box = hex(m.id) && codes.get(m.id);
        send(ws, box ? { type: 'found', box } : { type: 'unknown' });
        return ws.close();
      }
      if (!hex(m.room)) return ws.close();
      let r = rooms.get(m.room);
      if (m.type === 'host' && hex(m.owner)) {
        if (r && r.owner !== m.owner) return ws.close();
        if (r) { r.viewers.forEach(v => bye(v, 'away')); forget(r); r.host.terminate(); }
        role = 'host'; room = m.room; rooms.set(room, { host: ws, owner: m.owner, viewers: new Map(), codes: [] });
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
    if (role === 'host' && m.type === 'code') {
      if (!hex(m.id) || codes.has(m.id) || !m.box || JSON.stringify(m.box).length > 1000) return;
      codes.set(m.id, m.box); r.codes.push(m.id);
      while (r.codes.length > 2) codes.delete(r.codes.shift()); // the previous code lasts one more round
      return;
    }
    if (role === 'host') {
      const v = r.viewers.get(m.id); if (!v) return;
      if (m.type === 'signal') send(v, { type: 'signal', box: m.box });
      if (m.type === 'close') v.close();
      if (m.type === 'unknown' || m.type === 'full') bye(v, m.type);
    }
  });
});
setInterval(() => wss.clients.forEach(ws => { if (ws.missed > 2) return ws.terminate(); ws.missed++; ws.ping(); }), 15000);
server.listen(PORT, () => console.log(`MirrorLink listening on port ${PORT}`));
