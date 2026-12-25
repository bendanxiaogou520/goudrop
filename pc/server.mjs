import http from 'node:http';
import dgram from 'node:dgram';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const UI_HOST = '127.0.0.1';
const UI_PORT = 19876;
const DROP_PORT = 53318;
const LITEDROP_TOKEN = (process.env.LITEDROP_TOKEN || 'litedrop-lan-v1').trim() || 'litedrop-lan-v1';
const ENV_BEACON_GIST_ID = (process.env.LITEDROP_BEACON_GIST_ID || '').trim();

const PICTURES_DIR = path.join(os.homedir(), 'Pictures', 'phone');
const DOWNLOADS_DIR = path.join(os.homedir(), 'Downloads');
const LAST_PHONE_FILE = path.join(__dirname, 'last-litedrop-phone.json');
const ADB_STATE_FILE = path.join(__dirname, 'last-phone.json');
const BEACON_CFG_FILE = path.join(__dirname, 'beacon-config.json');
const HISTORY_FILE = path.join(__dirname, 'history.json');

function getGhPath() {
  const candidates = [
    'C:\\Program Files\\GitHub CLI\\gh.exe',
    'C:\\Program Files (x86)\\GitHub CLI\\gh.exe',
  ];
  for (const c of candidates) {
    if (fs.existsSync(c)) return c;
  }
  const pathEnv = process.env.PATH || '';
  for (const entry of pathEnv.split(path.delimiter)) {
    const trimmed = entry.trim().replace(/^"|"$/g, '');
    if (!trimmed) continue;
    const candidate = path.join(trimmed, process.platform === 'win32' ? 'gh.exe' : 'gh');
    try {
      if (fs.existsSync(candidate)) return candidate;
    } catch {}
  }
  return '';
}

const ALLOWED_LOCAL_HOSTS = new Set([`${UI_HOST}:${UI_PORT}`, `localhost:${UI_PORT}`]);
const ALLOWED_LOCAL_ORIGINS = new Set([`http://${UI_HOST}:${UI_PORT}`, `http://localhost:${UI_PORT}`]);
const BROWSER_IMAGE_EXTS = new Set(['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp']);
const MAX_THUMB_BYTES = 10 * 1024 * 1024;
const MAX_FULL_IMAGE_BYTES = 30 * 1024 * 1024;

const IMAGE_EXTS = new Set(['.jpg', '.jpeg', '.png', '.webp', '.gif', '.heic', '.heif', '.bmp', '.dng', '.raw']);
const VIDEO_EXTS = new Set(['.mp4', '.mov', '.mkv', '.avi', '.webm', '.3gp']);

const MIME_MAP = {
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.png': 'image/png',
  '.webp': 'image/webp',
  '.gif': 'image/gif',
  '.bmp': 'image/bmp',
  '.heic': 'image/heic',
  '.heif': 'image/heif',
  '.mp4': 'video/mp4',
  '.mov': 'video/quicktime',
};

const sseClients = new Set();
let activePhone = null; // { ip, name, port, lastSeen }
let history = loadHistory();

function loadHistory() {
  try {
    if (fs.existsSync(HISTORY_FILE)) {
      const list = JSON.parse(fs.readFileSync(HISTORY_FILE, 'utf8'));
      if (Array.isArray(list)) return list.slice(0, 50);
    }
  } catch {}
  return [];
}

function saveHistory() {
  try {
    fs.writeFileSync(HISTORY_FILE, JSON.stringify(history.slice(0, 50), null, 2), 'utf8');
  } catch {}
}

function addHistory(entry) {
  const item = { id: crypto.randomUUID(), ts: Date.now(), ...entry };
  history.unshift(item);
  if (history.length > 50) history = history.slice(0, 50);
  saveHistory();
  broadcastSse('state', buildStatePayload());
  return item;
}

function loadLastPhone() {
  try {
    if (fs.existsSync(LAST_PHONE_FILE)) {
      const data = JSON.parse(fs.readFileSync(LAST_PHONE_FILE, 'utf8'));
      if (data && !Array.isArray(data.history)) {
        data.history = data.ip ? [data.ip] : [];
      }
      return data;
    }
  } catch {}
  return null;
}

function saveLastPhone(info) {
  try {
    const prev = loadLastPhone();
    const list = Array.isArray(prev?.history) ? prev.history.slice() : (prev?.ip ? [prev.ip] : []);
    const merged = [info.ip, ...list.filter((x) => x && x !== info.ip)].slice(0, 10);
    if (
      prev &&
      prev.ip === info.ip &&
      prev.name === (info.name || '我的手机') &&
      JSON.stringify(prev.history || []) === JSON.stringify(merged)
    ) {
      return;
    }
    fs.writeFileSync(
      LAST_PHONE_FILE,
      JSON.stringify({
        ip: info.ip,
        name: info.name || '我的手机',
        port: info.port || DROP_PORT,
        history: merged,
        updatedAt: new Date().toISOString(),
      }),
      'utf8',
    );
  } catch {}
}

function saveAdbHistoryIp(ip) {
  try {
    if (!/^(\d{1,3}\.){3}\d{1,3}$/.test(String(ip || ''))) return;
    const target = `${ip}:5555`;
    let prev = null;
    try {
      if (fs.existsSync(ADB_STATE_FILE)) {
        prev = JSON.parse(fs.readFileSync(ADB_STATE_FILE, 'utf8'));
      }
    } catch {}
    const list = Array.isArray(prev?.history) ? prev.history.slice() : (prev?.target ? [prev.target] : []);
    const merged = [target, ...list.filter((x) => x && x !== target)].slice(0, 10);
    if (prev && prev.target === target && JSON.stringify(prev.history || []) === JSON.stringify(merged)) {
      return;
    }
    fs.writeFileSync(
      ADB_STATE_FILE,
      JSON.stringify({
        ip,
        port: 5555,
        target,
        history: merged,
        updatedAt: new Date().toISOString(),
      }),
      'utf8',
    );
  } catch {}
}

let adbConnectingIp = '';
let lastAdbTryAt = 0;

async function ensureAdbConnected(phoneIp) {
  if (!/^(\d{1,3}\.){3}\d{1,3}$/.test(String(phoneIp || ''))) return;
  saveAdbHistoryIp(phoneIp);
  const now = Date.now();
  if (adbConnectingIp === phoneIp && now - lastAdbTryAt < 15_000) return;
  adbConnectingIp = phoneIp;
  lastAdbTryAt = now;

  try {
    const adb = getAdbPath();
    const target = `${phoneIp}:5555`;
    const devRes = await execCmd(adb, ['devices'], 3_000);
    if (devRes.stdout.includes(`${target}\tdevice`) || devRes.stdout.includes(`${target} device`)) {
      return;
    }
    await execCmd(adb, ['connect', target], 5_000);
  } catch {}
}

let lastBeaconKey = '';
let beaconSyncing = false;

async function syncBeaconIfNeeded() {
  if (beaconSyncing) return;
  let gistId = ENV_BEACON_GIST_ID;
  if (!gistId && fs.existsSync(BEACON_CFG_FILE)) {
    try {
      const cfg = JSON.parse(fs.readFileSync(BEACON_CFG_FILE, 'utf8'));
      gistId = String(cfg?.gistId || '').trim();
    } catch {
      return;
    }
  }
  if (!gistId) return;
  const ghExe = getGhPath();
  if (!ghExe) return;

  const ips = getLocalLanIps().map((x) => x.ip).sort();
  if (ips.length === 0) return;
  const key = ips.join(',');
  if (key === lastBeaconKey) return;

  beaconSyncing = true;
  const tmpFile = path.join(os.tmpdir(), `litedrop-beacon-${crypto.randomUUID()}.json`);
  try {
    const contentStr = JSON.stringify({
      app: 'litedrop',
      pcName: os.hostname(),
      ips,
      port: DROP_PORT,
      updatedAt: new Date().toISOString(),
    });
    const patchBody = JSON.stringify({
      files: {
        'litedrop-pc-beacon.json': { content: contentStr },
      },
    });
    fs.writeFileSync(tmpFile, patchBody, 'utf8');
    const res = await execCmd(ghExe, ['api', '-X', 'PATCH', `gists/${gistId}`, '--input', tmpFile], 15_000);
    if (res.code === 0) {
      lastBeaconKey = key;
    }
  } catch {} finally {
    beaconSyncing = false;
    try { if (fs.existsSync(tmpFile)) fs.unlinkSync(tmpFile); } catch {}
  }
}

function findWinGetScrcpyTool(exeName) {
  const localAppData = process.env.LOCALAPPDATA || '';
  if (localAppData) {
    const linkCandidate = path.join(localAppData, 'Microsoft', 'WinGet', 'Links', exeName);
    if (fs.existsSync(linkCandidate)) return linkCandidate;

    const pkgRoot = path.join(localAppData, 'Microsoft', 'WinGet', 'Packages');
    try {
      if (fs.existsSync(pkgRoot)) {
        const dirs = fs.readdirSync(pkgRoot, { withFileTypes: true })
          .filter((d) => d.isDirectory() && /^Genymobile\.scrcpy_/i.test(d.name))
          .map((d) => d.name)
          .sort()
          .reverse();
        for (const dirName of dirs) {
          const pkgDir = path.join(pkgRoot, dirName);
          const direct = path.join(pkgDir, exeName);
          if (fs.existsSync(direct)) return direct;
          const subs = fs.readdirSync(pkgDir, { withFileTypes: true })
            .filter((d) => d.isDirectory())
            .map((d) => d.name)
            .sort()
            .reverse();
          for (const sub of subs) {
            const nested = path.join(pkgDir, sub, exeName);
            if (fs.existsSync(nested)) return nested;
          }
        }
      }
    } catch {}
  }

  const pathEnv = process.env.PATH || '';
  for (const entry of pathEnv.split(path.delimiter)) {
    const trimmed = entry.trim().replace(/^"|"$/g, '');
    if (!trimmed) continue;
    const candidate = path.join(trimmed, exeName);
    try {
      if (fs.existsSync(candidate)) return candidate;
    } catch {}
  }
  return '';
}

let cachedScrcpyExe = '';
function getScrcpyPath() {
  if (cachedScrcpyExe && fs.existsSync(cachedScrcpyExe)) return cachedScrcpyExe;
  cachedScrcpyExe = findWinGetScrcpyTool('scrcpy.exe');
  return cachedScrcpyExe;
}

function getAdbPath() {
  for (const envName of ['ANDROID_HOME', 'ANDROID_SDK_ROOT']) {
    const sdk = (process.env[envName] || '').trim();
    if (sdk) {
      const cand = path.join(sdk, 'platform-tools', process.platform === 'win32' ? 'adb.exe' : 'adb');
      if (fs.existsSync(cand)) return cand;
    }
  }
  const fromWinGet = findWinGetScrcpyTool('adb.exe');
  return fromWinGet || 'adb.exe';
}

function getFileKind(filename) {
  const ext = path.extname(filename).toLowerCase();
  if (IMAGE_EXTS.has(ext)) return 'image';
  if (VIDEO_EXTS.has(ext)) return 'video';
  return 'file';
}

function isMediaFile(filename) {
  const kind = getFileKind(filename);
  return kind === 'image' || kind === 'video';
}

function sanitizeFilename(rawName) {
  const base = path.basename(String(rawName || 'file')).replace(/[<>:"/\\|?*\x00-\x1f]/g, '_').trim();
  return base || `file_${Date.now()}`;
}

function getUniqueLocalPath(dir, filename) {
  fs.mkdirSync(dir, { recursive: true });
  const ext = path.extname(filename);
  const stem = path.basename(filename, ext);
  let candidate = path.join(dir, filename);
  let idx = 1;
  while (fs.existsSync(candidate)) {
    candidate = path.join(dir, `${stem} (${idx})${ext}`);
    idx += 1;
  }
  return candidate;
}

function getLocalLanIps() {
  const ips = [];
  const ifaces = os.networkInterfaces();
  for (const [name, addrs] of Object.entries(ifaces)) {
    if (!addrs || /Loopback|vEthernet|WSL|VMware|VirtualBox|Clash|Mihomo|Meta|SingBox|WireGuard|Tailscale|ZeroTier/i.test(name)) continue;
    for (const addr of addrs) {
      if (addr.family !== 'IPv4' || addr.internal) continue;
      if (/^(127\.|169\.254\.|198\.18\.)/.test(addr.address)) continue;
      ips.push({ iface: name, ip: addr.address, netmask: addr.netmask });
    }
  }
  return ips;
}

function getBroadcastTargets() {
  const targets = new Set(['255.255.255.255']);
  for (const item of getLocalLanIps()) {
    try {
      const ipParts = item.ip.split('.').map(Number);
      const maskParts = (item.netmask || '255.255.255.0').split('.').map(Number);
      const bcast = ipParts.map((v, i) => (v | (~maskParts[i] & 255))).join('.');
      targets.add(bcast);
    } catch {}
  }
  return Array.from(targets);
}

function execCmd(exe, args, timeoutMs = 15_000) {
  return new Promise((resolve) => {
    const child = spawn(exe, args, { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
    const out = [];
    const err = [];
    let timedOut = false;
    const timer = setTimeout(() => {
      timedOut = true;
      try { child.kill('SIGTERM'); } catch {}
    }, timeoutMs);
    child.stdout.on('data', (c) => out.push(c));
    child.stderr.on('data', (c) => err.push(c));
    child.on('error', (e) => {
      clearTimeout(timer);
      resolve({ code: -1, stdout: Buffer.concat(out).toString('utf8'), stderr: e.message, timedOut });
    });
    child.on('close', (code) => {
      clearTimeout(timer);
      resolve({ code: code ?? -1, stdout: Buffer.concat(out).toString('utf8'), stderr: Buffer.concat(err).toString('utf8'), timedOut });
    });
  });
}

async function setWindowsClipboard(text) {
  const b64Utf8 = Buffer.from(String(text), 'utf8').toString('base64');
  const psScript = `$t = [System.Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('${b64Utf8}')); Set-Clipboard -Value $t`;
  const encodedCmd = Buffer.from(psScript, 'utf16le').toString('base64');
  await execCmd('powershell.exe', ['-NoProfile', '-STA', '-EncodedCommand', encodedCmd], 5_000);
}

async function getDefaultGateways() {
  const gws = [];
  const res = await execCmd('route.exe', ['print', '0.0.0.0'], 2_500);
  for (const line of res.stdout.split(/\r?\n/)) {
    const m = line.match(/^\s*0\.0\.0\.0\s+0\.0\.0\.0\s+(\d{1,3}(?:\.\d{1,3}){3})\s+/);
    if (m && m[1] !== '0.0.0.0' && !gws.includes(m[1])) {
      gws.push(m[1]);
    }
  }
  return gws;
}

function pingPhone(ip, port = DROP_PORT, timeoutMs = 1200) {
  return new Promise((resolve) => {
    const req = http.get(
      { host: ip, port, path: '/litedrop/ping', timeout: timeoutMs },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          try {
            const data = JSON.parse(Buffer.concat(chunks).toString('utf8'));
            if (data && data.ok && data.app === 'litedrop' && data.role === 'phone') {
              resolve({ ip, name: data.name || '我的手机', port: data.port || port });
              return;
            }
          } catch {}
          resolve(null);
        });
      },
    );
    req.on('timeout', () => {
      req.destroy();
      resolve(null);
    });
    req.on('error', () => resolve(null));
  });
}

let isProbing = false;
let activeProbePromise = null;
let lastDeepProbeAt = 0;
let lastLanIpsKey = getLocalLanIps().map((x) => x.ip).sort().join(',');
let lastKnownOnline = false;

function isPhoneOnline() {
  return Boolean(activePhone && Date.now() - activePhone.lastSeen < 15_000);
}

function setPhoneSeen(info) {
  const wasOnline = isPhoneOnline();
  const prevIp = activePhone?.ip;
  const prevName = activePhone?.name;
  activePhone = {
    ip: info.ip,
    name: info.name || '我的手机',
    port: info.port || DROP_PORT,
    lastSeen: Date.now(),
  };
  lastKnownOnline = true;
  if (!prevIp || prevIp !== activePhone.ip || prevName !== activePhone.name) {
    saveLastPhone(activePhone);
  }
  if (!wasOnline || prevIp !== activePhone.ip || prevName !== activePhone.name) {
    broadcastSse('state', buildStatePayload());
  }
}

function checkLanIpChanges() {
  const key = getLocalLanIps().map((x) => x.ip).sort().join(',');
  if (key !== lastLanIpsKey) {
    lastLanIpsKey = key;
    lastDeepProbeAt = 0;
    broadcastSse('state', buildStatePayload());
    syncBeaconIfNeeded().catch(() => {});
    return true;
  }
  return false;
}

async function probeKnownPhones({ includeDeep = true } = {}) {
  if (isProbing) {
    return activeProbePromise || null;
  }
  isProbing = true;
  activeProbePromise = (async () => {
    try {
      const candidates = new Set();
      if (activePhone?.ip) candidates.add(activePhone.ip);
      const last = loadLastPhone();
      if (last?.ip) candidates.add(last.ip);
      if (Array.isArray(last?.history)) {
        for (const hip of last.history) {
          if (hip) candidates.add(hip);
        }
      }

      if (includeDeep) {
        lastDeepProbeAt = Date.now();
        const gws = await getDefaultGateways();
        for (const gw of gws) candidates.add(gw);

        // Also check if ADB has a WiFi device IP
        const adb = getAdbPath();
        const devRes = await execCmd(adb, ['devices'], 3_000);
        for (const line of devRes.stdout.split(/\r?\n/)) {
          const m = line.match(/^(\d{1,3}(?:\.\d{1,3}){3}):\d+\s+device/);
          if (m) candidates.add(m[1]);
        }
      }

      if (candidates.size > 0) {
        const results = await Promise.all(Array.from(candidates).map((ip) => pingPhone(ip, DROP_PORT, 1100)));
        const hit = results.find(Boolean);
        if (hit) {
          setPhoneSeen(hit);
          return hit;
        }
      }

      if (lastKnownOnline && !isPhoneOnline()) {
        lastKnownOnline = false;
        broadcastSse('state', buildStatePayload());
      }
      return null;
    } finally {
      isProbing = false;
      activeProbePromise = null;
    }
  })();
  return activeProbePromise;
}

async function heartbeatTick() {
  checkLanIpChanges();
  if (isProbing) return;

  if (isPhoneOnline() && activePhone?.ip) {
    isProbing = true;
    try {
      const hit = await pingPhone(activePhone.ip, activePhone.port || DROP_PORT, 1200);
      if (hit) {
        setPhoneSeen(hit);
      } else if (lastKnownOnline && !isPhoneOnline()) {
        lastKnownOnline = false;
        broadcastSse('state', buildStatePayload());
      }
    } finally {
      isProbing = false;
    }
    return;
  }

  if (lastKnownOnline && !isPhoneOnline()) {
    lastKnownOnline = false;
    broadcastSse('state', buildStatePayload());
  }

  if (Date.now() - lastDeepProbeAt >= 30_000) {
    await probeKnownPhones({ includeDeep: true });
  }
}

function buildStatePayload() {
  const online = isPhoneOnline();
  const scrcpyPath = getScrcpyPath();
  return {
    ok: true,
    phoneOnline: online,
    phone: online ? activePhone : null,
    lastPhone: loadLastPhone(),
    pcName: os.hostname(),
    pcIps: getLocalLanIps().map((x) => x.ip),
    dropPort: DROP_PORT,
    picturesDir: PICTURES_DIR,
    downloadsDir: DOWNLOADS_DIR,
    scrcpyAvailable: Boolean(scrcpyPath && fs.existsSync(scrcpyPath)),
    history,
  };
}

function broadcastSse(event, data) {
  const payload = `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
  for (const res of sseClients) {
    try {
      res.write(payload);
    } catch {
      sseClients.delete(res);
    }
  }
}

function sendJson(res, status, data) {
  const buf = Buffer.from(JSON.stringify(data), 'utf8');
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': buf.length,
  });
  res.end(buf);
}

async function readJsonBody(req, maxBytes = 2 * 1024 * 1024) {
  const chunks = [];
  let total = 0;
  for await (const chunk of req) {
    total += chunk.length;
    if (total > maxBytes) throw new Error('请求体过大');
    chunks.push(chunk);
  }
  const raw = Buffer.concat(chunks).toString('utf8').trim();
  return raw ? JSON.parse(raw) : {};
}

async function launchScrcpy() {
  const psRes = await execCmd('tasklist', ['/FI', 'IMAGENAME eq scrcpy.exe', '/NH'], 4_000);
  if (/scrcpy\.exe/i.test(psRes.stdout)) {
    return { ok: true, alreadyRunning: true, message: '手机投屏窗口已经在运行了' };
  }
  const scrcpyExe = getScrcpyPath();
  if (!scrcpyExe || !fs.existsSync(scrcpyExe)) {
    return { ok: false, error: '未找到投屏程序 scrcpy.exe（请确认已通过 WinGet 安装或已加入 PATH）' };
  }
  const adb = getAdbPath();
  const devRes = await execCmd(adb, ['devices'], 4_000);
  let targetSerial = '';
  for (const line of devRes.stdout.split(/\r?\n/)) {
    const m = line.trim().match(/^(\S+)\s+device$/);
    if (m) {
      targetSerial = m[1];
      if (targetSerial.includes(':')) break;
    }
  }
  if (!targetSerial) {
    return { ok: false, error: '当前没有连上无线调试（投屏依赖无线调试），可以先点右上角小胶囊重连。' };
  }
  const child = spawn(scrcpyExe, ['--no-audio', '-s', targetSerial], {
    cwd: path.dirname(scrcpyExe),
    env: { ...process.env, ADB: adb },
    detached: true,
    stdio: 'ignore',
    windowsHide: true,
  });
  child.unref();
  return { ok: true, alreadyRunning: false, message: '正在打开手机投屏窗口...' };
}

// ============================================================
// 1. LAN / Hotspot Drop Server (0.0.0.0:53318)
// ============================================================
const dropServer = http.createServer(async (req, res) => {
  try {
    const reqUrl = new URL(req.url || '/', `http://127.0.0.1:${DROP_PORT}`);
    const pathname = reqUrl.pathname;

    if (req.method === 'GET' && pathname === '/litedrop/ping') {
      sendJson(res, 200, {
        ok: true,
        app: 'litedrop',
        role: 'pc',
        name: os.hostname(),
        port: DROP_PORT,
      });
      return;
    }

    if (req.headers['x-litedrop-token'] !== LITEDROP_TOKEN) {
      sendJson(res, 403, { ok: false, error: 'Forbidden' });
      return;
    }

    if (req.method === 'POST' && pathname === '/litedrop/announce') {
      const body = await readJsonBody(req).catch(() => ({}));
      const remoteIp = req.socket?.remoteAddress?.replace(/^::ffff:/, '') || '';
      const validIps = Array.isArray(body.ips)
        ? body.ips.filter((x) => typeof x === 'string' && /^(\d{1,3}\.){3}\d{1,3}$/.test(x))
        : [];
      const phoneIp = (remoteIp && remoteIp !== '127.0.0.1') ? remoteIp : (validIps[0] || '');
      if (phoneIp) {
        setPhoneSeen({
          ip: phoneIp,
          name: typeof body.name === 'string' && body.name.trim() ? body.name.trim() : '我的手机',
          port: Number(body.port) || DROP_PORT,
        });
        ensureAdbConnected(phoneIp).catch(() => {});
      }
      sendJson(res, 200, { ok: true, phoneIp, pcName: os.hostname() });
      return;
    }

    if (req.method === 'POST' && pathname === '/litedrop/upload') {
      const rawHeader = req.headers['x-file-name'];
      let decoded = 'file.bin';
      if (typeof rawHeader === 'string' && rawHeader.trim()) {
        try { decoded = decodeURIComponent(rawHeader.trim()); } catch { decoded = rawHeader.trim(); }
      }
      const safeName = sanitizeFilename(decoded);
      const media = isMediaFile(safeName);
      const targetDir = media ? PICTURES_DIR : DOWNLOADS_DIR;
      const localPath = getUniqueLocalPath(targetDir, safeName);

      let written = 0;
      let aborted = false;
      await new Promise((resolve, reject) => {
        const ws = fs.createWriteStream(localPath);
        req.on('data', (chunk) => { written += chunk.length; });
        req.on('aborted', () => {
          aborted = true;
          ws.destroy();
          reject(new Error('传输中断'));
        });
        req.on('error', reject);
        ws.on('error', reject);
        ws.on('finish', resolve);
        req.pipe(ws);
      }).catch((err) => {
        try { if (fs.existsSync(localPath)) fs.unlinkSync(localPath); } catch {}
        throw err;
      });

      if (aborted) return;

      const remoteIp = req.socket?.remoteAddress?.replace(/^::ffff:/, '') || '';
      if (remoteIp && remoteIp !== '127.0.0.1') {
        setPhoneSeen({ ip: remoteIp, name: activePhone?.name || '我的手机', port: DROP_PORT });
      }

      const finalName = path.basename(localPath);
      const kind = getFileKind(finalName);
      addHistory({
        dir: 'in',
        kind,
        name: finalName,
        size: written,
        localPath,
        locationLabel: media ? '图片 / phone' : '电脑下载目录',
      });

      sendJson(res, 200, {
        ok: true,
        name: finalName,
        size: written,
        localPath,
        locationLabel: media ? '图片/phone' : '下载',
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/litedrop/text') {
      const body = await readJsonBody(req);
      const text = typeof body.text === 'string' ? body.text : '';
      if (!text.trim()) {
        sendJson(res, 400, { ok: false, error: '内容不能为空' });
        return;
      }

      const remoteIp = req.socket?.remoteAddress?.replace(/^::ffff:/, '') || '';
      if (remoteIp && remoteIp !== '127.0.0.1') {
        setPhoneSeen({ ip: remoteIp, name: activePhone?.name || '我的手机', port: DROP_PORT });
      }

      await setWindowsClipboard(text);
      addHistory({
        dir: 'in',
        kind: 'text',
        name: '文字 / 剪贴板',
        text,
        size: Buffer.byteLength(text, 'utf8'),
        locationLabel: '已自动复制到电脑剪贴板',
      });

      sendJson(res, 200, { ok: true });
      return;
    }

    sendJson(res, 404, { ok: false, error: 'Not Found' });
  } catch (err) {
    sendJson(res, 500, { ok: false, error: err?.message || String(err) });
  }
});

// ============================================================
// 2. Local Web UI Server (127.0.0.1:19876)
// ============================================================
function isLocalPostAllowed(req) {
  const host = String(req.headers.host || '').trim().toLowerCase();
  if (!ALLOWED_LOCAL_HOSTS.has(host)) return false;

  const origin = req.headers.origin;
  if (origin !== undefined && String(origin).trim() !== '') {
    if (!ALLOWED_LOCAL_ORIGINS.has(String(origin).trim().toLowerCase())) {
      return false;
    }
  }

  const referer = req.headers.referer;
  if (referer !== undefined && String(referer).trim() !== '') {
    try {
      const refUrl = new URL(String(referer).trim());
      if (refUrl.protocol !== 'http:' || !ALLOWED_LOCAL_HOSTS.has(refUrl.host.toLowerCase())) {
        return false;
      }
    } catch {
      return false;
    }
  }
  return true;
}

const uiServer = http.createServer(async (req, res) => {
  try {
    const reqUrl = new URL(req.url || '/', `http://${UI_HOST}:${UI_PORT}`);
    const pathname = reqUrl.pathname;

    if (req.method === 'POST' && pathname.startsWith('/api/')) {
      if (!isLocalPostAllowed(req)) {
        sendJson(res, 403, { ok: false, error: 'Forbidden' });
        return;
      }
    }

    if (req.method === 'GET' && pathname === '/') {
      const html = fs.readFileSync(path.join(__dirname, 'index.html'), 'utf8');
      const buf = Buffer.from(html, 'utf8');
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Content-Length': buf.length });
      res.end(buf);
      return;
    }

    if (req.method === 'GET' && pathname === '/api/state') {
      sendJson(res, 200, buildStatePayload());
      return;
    }

    if (req.method === 'GET' && pathname === '/api/events') {
      res.writeHead(200, {
        'Content-Type': 'text/event-stream; charset=utf-8',
        'Cache-Control': 'no-cache',
        Connection: 'keep-alive',
      });
      res.write(`event: state\ndata: ${JSON.stringify(buildStatePayload())}\n\n`);
      sseClients.add(res);
      req.on('close', () => sseClients.delete(res));
      return;
    }

    if (req.method === 'POST' && pathname === '/api/scan') {
      const hit = await probeKnownPhones({ includeDeep: true });
      sendJson(res, 200, { ok: Boolean(hit), phone: hit, state: buildStatePayload() });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/connect-ip') {
      const body = await readJsonBody(req);
      const rawIp = String(body.ip || '').trim().replace(/^https?:\/\//, '').split(':')[0];
      if (!/^(\d{1,3}\.){3}\d{1,3}$/.test(rawIp)) {
        sendJson(res, 400, { ok: false, error: '请输入正确的手机 IP，例如 192.168.1.88' });
        return;
      }
      const hit = await pingPhone(rawIp, DROP_PORT, 2000);
      if (!hit) {
        sendJson(res, 200, { ok: false, error: `未能连上 ${rawIp}，请确认手机上已打开「轻传」且在同一 Wi-Fi / 热点下。` });
        return;
      }
      setPhoneSeen(hit);
      sendJson(res, 200, { ok: true, phone: hit, state: buildStatePayload() });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/send-file') {
      if (!isPhoneOnline()) await probeKnownPhones({ includeDeep: true });
      if (!isPhoneOnline()) {
        sendJson(res, 503, { ok: false, error: '手机上的「轻传」未在线，请先在手机打开「轻传」App。' });
        return;
      }

      const rawHeader = req.headers['x-file-name'];
      let decoded = 'file.bin';
      if (typeof rawHeader === 'string' && rawHeader.trim()) {
        try { decoded = decodeURIComponent(rawHeader.trim()); } catch { decoded = rawHeader.trim(); }
      }
      const safeName = sanitizeFilename(decoded);
      const rawLength = req.headers['content-length'] || req.headers['x-file-size'];
      const contentLength = (typeof rawLength === 'string' && /^\d+$/.test(rawLength.trim()))
        ? rawLength.trim()
        : '';

      const fwdHeaders = {
        'X-LiteDrop-Token': LITEDROP_TOKEN,
        'X-File-Name': encodeURIComponent(safeName),
        'Content-Type': req.headers['content-type'] || 'application/octet-stream',
      };
      if (contentLength) fwdHeaders['Content-Length'] = contentLength;

      let clientAborted = false;
      const fwdResult = await new Promise((resolve) => {
        let settled = false;
        const finish = (result) => {
          if (settled) return;
          settled = true;
          req.off('aborted', onClientAbort);
          res.off('close', onResClose);
          resolve(result);
        };

        const outReq = http.request(
          {
            host: activePhone.ip,
            port: activePhone.port || DROP_PORT,
            path: '/litedrop/upload',
            method: 'POST',
            headers: fwdHeaders,
            timeout: 180_000,
          },
          (outRes) => {
            const chunks = [];
            outRes.on('data', (c) => chunks.push(c));
            outRes.on('end', () => {
              try {
                const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8'));
                finish({ status: outRes.statusCode || 500, body: parsed });
              } catch {
                finish({ status: 500, body: { ok: false, error: '手机返回异常' } });
              }
            });
            outRes.on('error', (err) => finish({ status: 502, body: { ok: false, error: `发送失败：${err.message}` } }));
          },
        );

        const onClientAbort = () => {
          clientAborted = true;
          try { req.unpipe(outReq); } catch {}
          try { outReq.destroy(); } catch {}
          finish({ status: 499, body: { ok: false, aborted: true, error: '已取消发送' } });
        };

        const onResClose = () => {
          if (!res.writableEnded && !settled) {
            onClientAbort();
          }
        };

        req.on('aborted', onClientAbort);
        res.on('close', onResClose);

        outReq.on('error', (err) => {
          if (clientAborted) return;
          finish({ status: 502, body: { ok: false, error: `发送失败：${err.message}` } });
        });
        outReq.on('timeout', () => {
          try { outReq.destroy(); } catch {}
          finish({ status: 504, body: { ok: false, error: '发送超时' } });
        });
        req.pipe(outReq);
      });

      if (clientAborted || res.destroyed || res.writableEnded) {
        return;
      }

      if (fwdResult.status === 200 && fwdResult.body?.ok) {
        const sizeNum = Number(contentLength || fwdResult.body.size || 0);
        const media = isMediaFile(safeName);
        addHistory({
          dir: 'out',
          kind: getFileKind(safeName),
          name: safeName,
          size: sizeNum,
          locationLabel: media ? '手机相册 / 轻传' : '手机下载 / 轻传',
        });
      }

      sendJson(res, fwdResult.status, fwdResult.body);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/send-text') {
      if (!isPhoneOnline()) await probeKnownPhones({ includeDeep: true });
      if (!isPhoneOnline()) {
        sendJson(res, 503, { ok: false, error: '手机上的「轻传」未在线，请先在手机打开「轻传」App。' });
        return;
      }
      const body = await readJsonBody(req);
      const text = typeof body.text === 'string' ? body.text : '';
      if (!text.trim()) {
        sendJson(res, 400, { ok: false, error: '请输入要发送的文字或链接' });
        return;
      }

      const payload = Buffer.from(JSON.stringify({ text }), 'utf8');
      const fwdResult = await new Promise((resolve) => {
        const outReq = http.request(
          {
            host: activePhone.ip,
            port: activePhone.port || DROP_PORT,
            path: '/litedrop/text',
            method: 'POST',
            headers: {
              'X-LiteDrop-Token': LITEDROP_TOKEN,
              'Content-Type': 'application/json; charset=utf-8',
              'Content-Length': payload.length,
            },
            timeout: 8_000,
          },
          (outRes) => {
            const chunks = [];
            outRes.on('data', (c) => chunks.push(c));
            outRes.on('end', () => {
              try {
                resolve({ status: outRes.statusCode || 500, body: JSON.parse(Buffer.concat(chunks).toString('utf8')) });
              } catch {
                resolve({ status: 500, body: { ok: false, error: '手机返回异常' } });
              }
            });
          },
        );
        outReq.on('error', (err) => resolve({ status: 502, body: { ok: false, error: err.message } }));
        outReq.write(payload);
        outReq.end();
      });

      if (fwdResult.status === 200 && fwdResult.body?.ok) {
        addHistory({
          dir: 'out',
          kind: 'text',
          name: '发往手机的文字',
          text,
          size: Buffer.byteLength(text, 'utf8'),
          locationLabel: '已自动复制到手机剪贴板',
        });
      }
      sendJson(res, fwdResult.status, fwdResult.body);
      return;
    }

    if (req.method === 'GET' && pathname === '/api/local-thumb') {
      const id = reqUrl.searchParams.get('id') || '';
      const isFull = reqUrl.searchParams.get('full') === '1';
      const hit = history.find((h) => h.id === id && h.kind === 'image' && h.localPath && fs.existsSync(h.localPath));
      if (!hit) {
        res.writeHead(404);
        res.end();
        return;
      }
      const ext = path.extname(hit.localPath).toLowerCase();
      if (!BROWSER_IMAGE_EXTS.has(ext)) {
        res.writeHead(415, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('Unsupported preview format');
        return;
      }
      let stat = null;
      try {
        stat = fs.statSync(hit.localPath);
      } catch {
        res.writeHead(404);
        res.end();
        return;
      }
      const limit = isFull ? MAX_FULL_IMAGE_BYTES : MAX_THUMB_BYTES;
      if (stat.size > limit) {
        res.writeHead(413, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('Image too large for preview');
        return;
      }
      res.writeHead(200, {
        'Content-Type': MIME_MAP[ext] || 'application/octet-stream',
        'Content-Length': stat.size,
        'Cache-Control': 'private, max-age=3600',
      });
      const rs = fs.createReadStream(hit.localPath);
      rs.on('error', () => {
        try { res.destroy(); } catch {}
      });
      rs.pipe(res);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/open-folder') {
      const body = await readJsonBody(req).catch(() => ({}));
      const targetDir = body.target === 'downloads' ? DOWNLOADS_DIR : PICTURES_DIR;
      fs.mkdirSync(targetDir, { recursive: true });
      spawn('explorer.exe', [targetDir], { detached: true, stdio: 'ignore' }).unref();
      sendJson(res, 200, { ok: true, dir: targetDir });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/clear-history') {
      history = [];
      saveHistory();
      broadcastSse('state', buildStatePayload());
      sendJson(res, 200, { ok: true });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/scrcpy') {
      const result = await launchScrcpy();
      sendJson(res, 200, result);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/shutdown') {
      sendJson(res, 200, { ok: true });
      setTimeout(() => process.exit(0), 100);
      return;
    }

    sendJson(res, 404, { ok: false, error: 'Not Found' });
  } catch (err) {
    sendJson(res, 500, { ok: false, error: err?.message || String(err) });
  }
});

// ============================================================
// 3. UDP Discovery (53318)
// ============================================================
const udp = dgram.createSocket({ type: 'udp4', reuseAddr: true });

udp.on('message', (buf, rinfo) => {
  try {
    const msg = JSON.parse(buf.toString('utf8'));
    if (msg && msg.app === 'litedrop' && msg.role === 'phone') {
      setPhoneSeen({
        ip: rinfo.address,
        name: msg.name || '我的手机',
        port: Number(msg.port) || DROP_PORT,
      });
    }
  } catch {}
});

udp.on('error', () => {});

udp.bind(DROP_PORT, '0.0.0.0', () => {
  try { udp.setBroadcast(true); } catch {}
  const sendBeacon = () => {
    const pkt = Buffer.from(
      JSON.stringify({ app: 'litedrop', role: 'pc', name: os.hostname(), port: DROP_PORT }),
      'utf8',
    );
    for (const target of getBroadcastTargets()) {
      try { udp.send(pkt, DROP_PORT, target); } catch {}
    }
  };
  sendBeacon();
  setInterval(sendBeacon, 3000);
});

setInterval(() => {
  heartbeatTick().catch(() => {});
}, 4000);

setInterval(() => {
  syncBeaconIfNeeded().catch(() => {});
}, 20000);

uiServer.on('error', (err) => {
  if (err && err.code === 'EADDRINUSE') process.exit(0);
  console.error(err);
  process.exit(1);
});

dropServer.on('error', (err) => {
  console.error('DropServer error:', err.message);
});

uiServer.listen(UI_PORT, UI_HOST, () => {
  console.log(`LiteDrop UI listening on http://${UI_HOST}:${UI_PORT}`);
});

dropServer.listen(DROP_PORT, '0.0.0.0', () => {
  console.log(`LiteDrop Receiver listening on 0.0.0.0:${DROP_PORT}`);
  probeKnownPhones({ includeDeep: true }).catch(() => {});
  syncBeaconIfNeeded().catch(() => {});
});
