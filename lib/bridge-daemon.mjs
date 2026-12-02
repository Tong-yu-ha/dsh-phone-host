/**
 * dsh-phone-bridge-daemon —— 让手机端在「开机 / DSH 重启」后自动恢复连接。
 *
 * 干的活：
 *   1. 每 8 秒探一次本机 DSH Web 端口（401 + "dsh web authentication required" 特征）。
 *   2. 端口变了（DSH 重启换端口）→ 杀掉旧桥接、用新端口重起。
 *   3. 配对码可用环境变量 DSH_PHONE_PIN 固定，默认每次启动随机生成。
 *
 * 用法：node bridge-daemon.mjs [--probe-only] [--once]
 */
import { spawn, execFile } from 'node:child_process';
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const BRIDGE = path.join(HERE, 'dsh-phone-bridge.mjs');
const LOG = path.join(HERE, 'bridge.log');
const NODE = process.execPath;
const PIN = process.env.DSH_PHONE_PIN || String(Math.floor(100000 + Math.random() * 900000));
const LISTEN_PORT = Number(process.env.DSH_PHONE_PORT || 8788);
const POLL_MS = Number(process.env.DSH_PHONE_POLL_MS || 8000);
const probeOnly = process.argv.includes('--probe-only');
const once = process.argv.includes('--once');

function log(message) {
  const line = `${new Date().toISOString()} ${message}`;
  try {
    if (fs.existsSync(LOG) && fs.statSync(LOG).size > 2 * 1024 * 1024) fs.renameSync(LOG, `${LOG}.1`);
    fs.appendFileSync(LOG, line + '\n');
  } catch {}
  console.log(line);
}

function probe(port) {
  return new Promise((resolve) => {
    const req = http.request({ host: '127.0.0.1', port, path: '/', method: 'GET', timeout: 1500 }, (res) => {
      let body = '';
      res.setEncoding('utf8');
      res.on('data', (c) => { if (body.length < 400) body += c; });
      res.on('end', () => resolve(res.statusCode === 401 && /dsh web authentication required/i.test(body)));
    });
    req.on('timeout', () => { req.destroy(); resolve(false); });
    req.on('error', () => resolve(false));
    req.end();
  });
}

function run(command, args) {
  return new Promise((resolve) => {
    execFile(command, args, { windowsHide: true, timeout: 10000 }, (err, stdout) => {
      resolve(err ? '' : String(stdout));
    });
  });
}

async function listeningPorts() {
  const ps = path.join(process.env.SystemRoot || 'C:\\Windows', 'System32', 'WindowsPowerShell', 'v1.0', 'powershell.exe');
  const out = await run(ps, ['-NoProfile', '-NonInteractive', '-Command',
    "Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue | Where-Object { $_.LocalAddress -in @('127.0.0.1','::1') } | Select-Object -ExpandProperty LocalPort | Sort-Object -Unique"]);
  return out.split(/\s+/u).map(Number).filter((n) => n > 0 && n < 65536);
}

let lastPort = 0;
async function findDshPort() {
  if (lastPort && await probe(lastPort)) return lastPort;
  const ports = await listeningPorts();
  if (!ports.length) return 0;
  for (const port of ports) {
    if (await probe(port)) { lastPort = port; return port; }
  }
  return 0;
}

/** 启动时如果 8788 被「上一轮的桥接」占着，先收掉，避免新桥接 bind 失败。 */
async function takeOverListenPort() {
  const ps = path.join(process.env.SystemRoot || 'C:\\Windows', 'System32', 'WindowsPowerShell', 'v1.0', 'powershell.exe');
  const script = [
    `$c = Get-NetTCPConnection -State Listen -LocalPort ${LISTEN_PORT} -ErrorAction SilentlyContinue | Select-Object -First 1`,
    'if (-not $c) { "free"; exit }',
    '$pid_ = $c.OwningProcess',
    '$p = Get-CimInstance Win32_Process -Filter "ProcessId=$pid_"',
    'if ($p -and $p.CommandLine -match "dsh-phone-bridge") { Stop-Process -Id $pid_ -Force; "killed $pid_" } else { "busy-by:$($p.Name)" }',
  ].join('; ');
  const out = (await run(ps, ['-NoProfile', '-NonInteractive', '-Command', script])).trim();
  if (out) log(`listen port ${LISTEN_PORT}: ${out}`);
  return !out.startsWith('busy-by');
}

let child = null;
let childPort = 0;

function stopBridge(reason) {
  if (!child) return;
  log(`stop bridge pid=${child.pid} (${reason})`);
  try { child.kill(); } catch {}
  child = null;
  childPort = 0;
}

function startBridge(port) {
  log(`start bridge for dsh port ${port} (pin ${PIN})`);
  const sub = spawn(NODE, [BRIDGE, '--dsh-port', String(port), '--pin', PIN, '--port', String(LISTEN_PORT)], {
    cwd: HERE, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'],
  });
  child = sub;
  childPort = port;
  sub.stdout.on('data', (d) => log('bridge: ' + String(d).trim()));
  sub.stderr.on('data', (d) => log('bridge!: ' + String(d).trim()));
  sub.on('exit', (code, signal) => {
    log(`bridge exited code=${code} signal=${signal}`);
    if (child === sub) { child = null; childPort = 0; }
  });
}

log(`daemon start (probeOnly=${probeOnly} once=${once}) bridge=${BRIDGE}`);

if (probeOnly) {
  const port = await findDshPort();
  log(port ? `found dsh port ${port}` : 'dsh port not found');
  process.exit(port ? 0 : 2);
}
const okPort = await takeOverListenPort();
if (!okPort) { log('listen port busy by another program; daemon stops'); process.exit(3); }

async function tick() {
  const port = await findDshPort();
  if (!port) {
    if (child) stopBridge('dsh port gone');
    return;
  }
  if (child && childPort === port) return;
  if (child) stopBridge('dsh port changed');
  startBridge(port);
}

await tick();
if (once) process.exit(0);

setInterval(() => { tick().catch((e) => log('tick error: ' + e.message)); }, POLL_MS);

const bye = () => { stopBridge('daemon exit'); process.exit(0); };
process.on('SIGINT', bye);
process.on('SIGTERM', bye);