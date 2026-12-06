#!/usr/bin/env node
/**
 * dsh-phone-bridge —— 把本机 DSH Web GUI 通过 Tailscale 暴露给手机 App。
 *
 * 设计（2.0）：
 *  1. 自动找到本机 DSH 桌面版正在监听的 127.0.0.1 端口（探测 401 + 认证提示）。
 *  2. 从 ~/.dsh/.credentials.yaml 读取 browser-session 签名密钥，为每次请求签发
 *     一个短期的 DSH 认证 cookie（只读，不修改 DSH 文件）。
 *  3. 默认只绑定 Tailscale 的 100.x 地址；局域网必须显式 --lan 才监听 0.0.0.0。
 *  4. HTML 在桥接层重写（不等 onPageFinished）：注入桌面 viewport + 横竖屏切换脚本，
 *     并保留 lite 插件白名单（?full=1 逃生口，白名单对不上时自动回退完整模式）。
 *  5. PIN 只用于非 Tailscale 来源（可用 --require-pin 强制），带失败限速；PIN cookie 12 小时。
 *
 * 用法：
 *   node dsh-phone-bridge.mjs [--port 8788] [--dsh-port 59709] [--secret <base64url>]
 *                            [--lan] [--host 0.0.0.0] [--require-pin] [--pin 123456]
 */

import http from "node:http";
import net from "node:net";
import dgram from "node:dgram";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import crypto from "node:crypto";
import zlib from "node:zlib";
import { execFile } from "node:child_process";
import { renderQr, qrSvg, connectPayload } from "./qr.mjs";

const argv = process.argv.slice(2);
const argOf = (name, fallback) => {
  const i = argv.indexOf(name);
  return i >= 0 && argv[i + 1] !== undefined ? argv[i + 1] : fallback;
};

const LISTEN_PORT = Number(argOf("--port", "8788"));
const APK_PATH = path.join(path.dirname(process.argv[1]), "..", "dist", "DSH-Phone.apk");
const DSH_HOME = process.env.DSH_HOME || path.join(os.homedir(), ".dsh");
const DSH_HINT_PORT = argOf("--dsh-port", "");
const LAN_MODE = argv.includes("--lan");
const REQUIRE_PIN = argv.includes("--require-pin");
const TAILSCALE_ONLY = argv.includes("--tailscale-only");
const BIND_HOST_ARG = argOf("--host", "");
const QR_PORT = Number(argOf("--qr-port", "8789"));

const PIN = String(argOf("--pin", "") || String(Math.floor(100000 + Math.random() * 900000)));
const PIN_COOKIE = "dshpin";
const VIEWPORT_COOKIE = "dshw";
const FULL_COOKIE = "dshfull";
const THEME_COOKIE = "dshtheme";
const PIN_MAX_AGE = 12 * 3600;                 // PIN cookie 12 小时
const AUTH_DAYS = 0.5;                          // 下游 DSH cookie 12 小时
const AUTH_REFRESH_MS = 5 * 60 * 1000;          // 每 5 分钟重签一次，桥接常驻不会过期
const PIN_WINDOW_MS = 10 * 60 * 1000;           // 10 分钟窗口
const PIN_MAX_FAILS = 5;                        // 5 次失败后锁 10 分钟
const TS_IPV4_RE = /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3}$/u;
const TS_IPV6_PREFIX = "fd7a:115c:a1e0:";
const pinDigest = crypto.createHash("sha256").update(`dsh-phone|${PIN}`).digest();
const pinDigestHex = pinDigest.toString("hex");

/* ---------------- cookie 签发（与 dsh-client-connection 同算法） ---------------- */

const b64u = (buf) => Buffer.from(buf).toString("base64").replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/u, "");
const unb64u = (s) => Buffer.from(s.replaceAll("-", "+").replaceAll("_", "/") + "=".repeat((4 - (s.length % 4)) % 4), "base64");
const cookieName = (authority) => "dsh-auth-" + b64u(crypto.createHash("sha256").update(String(authority).replace(/:[0-9]+$/u, "")).digest());

function readSecret() {
  const explicit = argOf("--secret", "");
  if (explicit) return explicit;
  const file = path.join(DSH_HOME, ".credentials.yaml");
  const text = fs.readFileSync(file, "utf8");
  const lines = text.split(/\r?\n/u);
  let inRecord = false;
  for (const line of lines) {
    if (/^\s{2}client-connection\/browser-session:\s*$/u.test(line)) { inRecord = true; continue; }
    if (inRecord) {
      if (/^\s{2}\S/u.test(line)) break;            // 下一个 record
      const m = /^\s+secret:\s*(\S+)\s*$/u.exec(line);
      if (m) return m[1];
    }
  }
  throw new Error(`没有在 ${file} 里找到 client-connection/browser-session 的 secret`);
}

function mintCookie(secretB64u, authority, days = AUTH_DAYS) {
  const issuedAt = Date.now() - 5000;
  const expiresAt = issuedAt + Math.min(days, 30) * 86400000;
  const payload = { version: 1, authority, issuedAt, expiresAt };
  const body = b64u(Buffer.from(JSON.stringify(payload), "utf8"));
  const sig = crypto.createHmac("sha256", unb64u(secretB64u)).update(body).digest();
  return { name: cookieName(authority), value: `v1.${body}.${b64u(sig)}`, expiresAt };
}

const authCache = new Map();
function authNow(secret, authority) {
  const cached = authCache.get(authority);
  if (cached !== undefined && Date.now() - cached.at < AUTH_REFRESH_MS) return cached.auth;
  const auth = mintCookie(secret, authority, AUTH_DAYS);
  authCache.set(authority, { at: Date.now(), auth });
  return auth;
}

/* ------------------------------- 找 DSH 端口 ------------------------------- */

function probe(port) {
  return new Promise((resolve) => {
    const req = http.request({ host: "127.0.0.1", port, path: "/", method: "GET", timeout: 700 }, (res) => {
      let body = "";
      res.setEncoding("utf8");
      res.on("data", (c) => { if (body.length < 400) body += c; });
      res.on("end", () => resolve(res.statusCode === 401 && /dsh web authentication required/i.test(body)));
    });
    req.on("timeout", () => { req.destroy(); resolve(false); });
    req.on("error", () => resolve(false));
    req.end();
  });
}

function listeningPorts() {
  return new Promise((resolve) => {
    const ps = process.env.SystemRoot ? path.join(process.env.SystemRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe") : "powershell.exe";
    execFile(ps, ["-NoProfile", "-NonInteractive", "-Command",
      "Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue | Where-Object { $_.LocalAddress -in @('127.0.0.1','0.0.0.0','::','::1') } | Select-Object -ExpandProperty LocalPort | Sort-Object -Unique"],
      { windowsHide: true, timeout: 8000 },
      (err, stdout) => {
        if (err) return resolve([]);
        resolve(String(stdout).split(/\s+/u).map(Number).filter((n) => n > 0 && n < 65536));
      });
  });
}

async function findDshPort() {
  if (DSH_HINT_PORT) return Number(DSH_HINT_PORT);
  const envUrl = process.env.DSH_WEB_URL || "";
  const m = /:(\d{2,5})\/?$/u.exec(envUrl);
  if (m && await probe(Number(m[1]))) return Number(m[1]);
  const ports = await listeningPorts();
  const preferred = [59709, 3080, 3000, 5173, 8080, 8787].filter((p) => ports.includes(p));
  for (const port of [...new Set([...preferred, ...ports])]) {
    if (await probe(port)) return port;
  }
  return 0;
}

/* -------------------------------- 小工具 -------------------------------- */

const HOP_BY_HOP = new Set(["connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade"]);

function clientIp(req) {
  let ip = String(req.socket.remoteAddress || "");
  if (ip.startsWith("::ffff:")) ip = ip.slice(7);
  return ip;
}

function cookieValue(headerValue, name) {
  if (!headerValue) return "";
  for (const seg of String(headerValue).split(";")) {
    const at = seg.indexOf("=");
    if (at === -1) continue;
    if (seg.slice(0, at).trim() === name) return seg.slice(at + 1).trim();
  }
  return "";
}

function hasPinCookie(headerValue) {
  return cookieValue(headerValue, PIN_COOKIE) === pinDigestHex;
}

/* ------------------------------ PIN 限速 ------------------------------ */

const pinFails = new Map(); // ip -> { count, firstAt, blockedUntil }

function pinBlockedSeconds(ip) {
  const rec = pinFails.get(ip);
  if (rec === undefined) return 0;
  const now = Date.now();
  if (rec.blockedUntil && rec.blockedUntil > now) return Math.ceil((rec.blockedUntil - now) / 1000);
  if (rec.blockedUntil && rec.blockedUntil <= now) { pinFails.delete(ip); return 0; }
  if (now - rec.firstAt > PIN_WINDOW_MS) { pinFails.delete(ip); return 0; }
  return 0;
}

function recordPinFail(ip) {
  const now = Date.now();
  let rec = pinFails.get(ip);
  if (rec === undefined || now - rec.firstAt > PIN_WINDOW_MS) rec = { count: 0, firstAt: now, blockedUntil: 0 };
  rec.count += 1;
  if (rec.count >= PIN_MAX_FAILS) rec.blockedUntil = now + PIN_WINDOW_MS;
  pinFails.set(ip, rec);
}

function clearPinFails(ip) {
  pinFails.delete(ip);
}

/* ------------------------------ 来源判定 ------------------------------ */

function isTailscaleAddress(addr) {
  if (!addr) return false;
  let ip = String(addr);
  if (ip.startsWith("::ffff:")) ip = ip.slice(7);
  if (TS_IPV4_RE.test(ip)) return true;
  if (ip.toLowerCase().startsWith(TS_IPV6_PREFIX)) return true;
  return false;
}

function pinAuthorized(req) {
  if (hasPinCookie(req.headers.cookie)) return true;
  if (!REQUIRE_PIN && isTailscaleAddress(req.socket.remoteAddress)) return true;
  return false;
}

function pinPage(res, { wrong = false, retryAfter = 0 } = {}) {
  const status = retryAfter > 0 ? 429 : 401;
  const tip = retryAfter > 0
    ? `尝试次数过多，请 ${Math.ceil(retryAfter / 60)} 分钟后再试。`
    : `请输入电脑窗口里显示的 6 位配对码${wrong ? "（刚才不对）" : ""}：`;
  const html = `<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
<style>body{background:#151517;color:#e9ebef;font-family:system-ui,sans-serif;padding:32px;line-height:1.8}
input{font-size:22px;padding:12px;width:70%;border-radius:10px;border:1px solid #3a3f48;background:#1e2127;color:#fff;letter-spacing:.4em;text-align:center}
button{font-size:18px;padding:12px 20px;border-radius:10px;border:0;background:#3cc8e6;color:#111;font-weight:600}
.t{color:#8a9099;font-size:13px}</style>
<h3>DSH Phone 桥接</h3><p>${tip}</p>
<form method="get"><input name="pin" inputmode="numeric" maxlength="6" autofocus><button>进入</button></form>
<p class="t">Tailscale 设备默认免配对码；局域网模式或 --require-pin 时需要。</p>`;
  res.writeHead(status, {
    "content-type": "text/html; charset=utf-8",
    "cache-control": "no-store",
    ...(retryAfter > 0 ? { "retry-after": String(retryAfter) } : {}),
  });
  res.end(html);
}

function tailscaleIPv4() {
  for (const list of Object.values(os.networkInterfaces())) {
    for (const it of list || []) {
      if (it.family === "IPv4" && !it.internal && TS_IPV4_RE.test(it.address)) return it.address;
    }
  }
  return "";
}

function lanAddress() {
  for (const list of Object.values(os.networkInterfaces())) {
    for (const it of list || []) {
      if (
        it.family === "IPv4" &&
        !it.internal &&
        !TS_IPV4_RE.test(it.address) &&
        !it.address.startsWith("169.254.")
      ) {
        return it.address;
      }
    }
  }
  return "127.0.0.1";
}

/* ------------------------- lite 插件白名单 ------------------------- */

const PHONE_UA_RE = /DSHPhone\//iu;
const LITE_PLUGINS = [
  "@deepseek-ai/dsh-client-modules",
  "@deepseek-ai/dsh-api-session-controller",
  "@deepseek-ai/dsh-client-ui-renderer",
  "@deepseek-ai/dsh-client-ui-layout",
  "@deepseek-ai/dsh-client-ui-session",
  "@deepseek-ai/dsh-client-ui-chat",
  "@deepseek-ai/dsh-client-ui-sidebar",
  "@deepseek-ai/dsh-client-ui-settings",
  "@deepseek-ai/dsh-client-ui-settings-general",
  "@deepseek-ai/dsh-client-ui-theme",
  "@deepseek-ai/dsh-client-ui-tool",
  "@deepseek-ai/dsh-client-ui-cordis",
];

const liteState = { mode: "unknown", missing: [], checkedAt: 0 };

function setLiteState(mode, missing) {
  const changed = liteState.mode !== mode || liteState.missing.join(",") !== missing.join(",");
  liteState.mode = mode;
  liteState.missing = missing;
  liteState.checkedAt = Date.now();
  if (changed && mode === "full" && missing.length > 0) {
    console.error(`[bridge] lite 白名单对不上，已回退完整模式：${missing.join(", ")}`);
  }
}

/* The phone only needs the chat shell. Keep the required UI graph and drop
   desktop-only plugin bundles before they are ever requested by the WebView. */
function liteHtmlForPhone(html) {
  const marker = 'globalThis["__DSH_BOOT__"] = ';
  const start = html.indexOf(marker);
  if (start === -1) return html;
  const end = html.indexOf("</script>", start);
  if (end === -1) return html;
  let boot;
  try {
    boot = JSON.parse(html.slice(start + marker.length, end).trim().replace(/;$/u, ""));
  } catch {
    setLiteState("full", []); // 解析失败：宁可完整，不要白屏
    return html;
  }
  if (!Array.isArray(boot.entries)) return html;
  const byId = new Map(boot.entries.map((entry) => [entry.id, entry]));
  const missing = LITE_PLUGINS.filter((id) => !byId.has(id));
  if (missing.length > 0) {
    setLiteState("full", missing); // DSH 升级后白名单漂移：自动回退完整模式
    return html;
  }
  const keep = new Set();
  const queue = [...LITE_PLUGINS];
  while (queue.length > 0) {
    const id = queue.shift();
    if (keep.has(id)) continue;
    keep.add(id);
    const entry = byId.get(id);
    if (entry === undefined) continue;
    for (const dependency of [...(entry.inject || []), ...(entry.external || []).map((x) => x.replace(/\/client$/u, ""))]) {
      if (!keep.has(dependency)) queue.push(dependency);
    }
  }
  if (keep.size === 0) return html;
  boot.entries = boot.entries.filter((entry) => keep.has(entry.id));
  const oldBootstrap = Array.isArray(boot.batches) ? boot.batches.find((batch) => batch.phase === "bootstrap") : undefined;
  const bootstrapIds = new Set((oldBootstrap?.entries || []).filter((id) => keep.has(id)));
  const batches = [];
  if (oldBootstrap !== undefined && bootstrapIds.size > 0) {
    batches.push({ ...oldBootstrap, entries: [...bootstrapIds] });
  }
  for (const entry of boot.entries) {
    if (bootstrapIds.has(entry.id)) continue;
    // One batch per plugin keeps the phone from downloading another plugin's bundle.
    batches.push({ phase: "application", url: entry.url, rev: entry.rev, entries: [entry.id] });
  }
  boot.batches = batches;
  let out = html.slice(0, start + marker.length) + JSON.stringify(boot) + html.slice(end);
  out = out.replace(/<link\b[^>]*>/gu, (tag) => (/rel=["']preload["']/iu.test(tag) && /href=["']plugins\//iu.test(tag) ? "" : tag));
  setLiteState("lite", []);
  return out;
}

/* ----------------------- 桥接层 viewport 注入 ----------------------- */

const VIEWPORT_MIN = 360;
const VIEWPORT_MAX = 1600;

function normalizeViewportWidth(value) {
  if (value === "auto") return "auto";
  const s = String(value ?? "").trim();
  if (!/^\d{1,4}$/u.test(s)) return "auto";
  const n = Number(s);
  return Number.isInteger(n) && n >= VIEWPORT_MIN && n <= VIEWPORT_MAX ? String(n) : "auto";
}

function viewportWidth(req) {
  return normalizeViewportWidth(cookieValue(req.headers.cookie, VIEWPORT_COOKIE));
}

const THEME_VALUES = new Set(["light", "dark", "system"]);
function themePreference(req) {
  const raw = cookieValue(req.headers.cookie, THEME_COOKIE);
  return THEME_VALUES.has(raw) ? raw : "system";
}

function viewportBlock(width) {
  const fixed = normalizeViewportWidth(width);
  const js = `(function(){var fixed=${JSON.stringify(fixed)};var m=document.getElementById('dsh-phone-viewport');function apply(){var c=fixed==='auto'?(matchMedia('(orientation: landscape)').matches?'width=1024, user-scalable=no':'width=device-width, initial-scale=1'):'width='+fixed+', user-scalable=no';if(m&&m.getAttribute('content')!==c)m.setAttribute('content',c);}apply();addEventListener('orientationchange',function(){setTimeout(apply,60)});try{matchMedia('(orientation: landscape)').addEventListener('change',apply);}catch(e){}window.__dshPhoneSetWidth=function(w){var n=parseInt(w,10);fixed=(n>=${VIEWPORT_MIN}&&n<=${VIEWPORT_MAX})?String(n):'auto';apply();};})();`;
  return `<meta id="dsh-phone-viewport" name="viewport" content="width=device-width, initial-scale=1"><script>${js}<\/script>`;
}

/**
 * 主题覆盖补丁：在 body 后注入，压过 ui-theme 的 boot 脚本。
 * 桥接不直接改 Host 的 ui-theme 命名空间（怕脏数据），只在手机这一侧的渲染层盖掉。
 * App 控制面板通过 dsh-theme cookie 切换，刷新后生效。
 */
function themeBlock(preference) {
  const lightCss = `:root{color-scheme:light}body{background-color:#fff;--dsh-boot-bg:#fff}`;
  const darkCss = `:root{color-scheme:dark}body{background-color:#151517;--dsh-boot-bg:#151517}`;
  const systemCss = `${lightCss}@media(prefers-color-scheme:dark){${darkCss}}`;
  const initialCss = preference === "light" ? lightCss : (preference === "dark" ? darkCss : systemCss);
  // ThemeRuntime 会在 Host 设置到达后再次写 body；MutationObserver 把手机偏好重新应用，
  // 防止「首帧变浅、插件加载完又变黑」。所有写入先比较，避免观察器自触发循环。
  const js = `(function(){try{var pref=${JSON.stringify(preference)};var lightCss=${JSON.stringify(lightCss)};var darkCss=${JSON.stringify(darkCss)};var systemCss=${JSON.stringify(systemCss)};function isDark(){return pref==='dark'||(pref==='system'&&matchMedia('(prefers-color-scheme: dark)').matches)}function apply(){try{var dark=isDark();var root=document.documentElement;var body=document.body;var scheme=dark?'dark':'light';if(root.dataset.dsThemeSource!==pref)root.dataset.dsThemeSource=pref;if(root.style.colorScheme!==scheme)root.style.colorScheme=scheme;if(body.hasAttribute('data-ds-dark-theme')!==dark)body.toggleAttribute('data-ds-dark-theme',dark);var style=document.getElementById('dsh-phone-theme');var css=pref==='light'?lightCss:(pref==='dark'?darkCss:systemCss);if(style&&style.textContent!==css)style.textContent=css;var meta=document.querySelector('meta[name="theme-color"]');if(meta)meta.content=getComputedStyle(body).backgroundColor;}catch(e){}}apply();window.__dshPhoneSetTheme=function(v){pref=v;apply();};var observer=new MutationObserver(apply);observer.observe(document.body,{attributes:true,attributeFilter:['data-ds-dark-theme','style']});observer.observe(document.documentElement,{attributes:true,attributeFilter:['data-ds-theme-source','style']});if(pref==='system'){try{matchMedia('(prefers-color-scheme: dark)').addEventListener('change',apply);}catch(e){}}}catch(e){}})();`;
  return `<style id="dsh-phone-theme">${initialCss}</style><script>${js}<\/script>`;
}

function injectViewport(html, width, theme) {
  let out = html.replace(/<meta\s+name=["']viewport["'][^>]*>/iu, "");
  const block = viewportBlock(width);
  if (/<\/head>/iu.test(out)) out = out.replace(/<\/head>/iu, block + "</head>");
  else out = block + out;
  // 主题补丁要在 body 之后，覆盖 boot 设置的 data-ds-dark-theme。
  const t = themeBlock(theme);
  if (/<\/body>/iu.test(out)) out = out.replace(/<\/body>/iu, t + "</body>");
  else out = out + t;
  return out;
}

function rewritePhoneHtml(html, width, full, theme) {
  const out = full ? html : liteHtmlForPhone(html);
  if (full) setLiteState("full", []);
  return injectViewport(out, width, theme);
}

/* --------------------------------- 代理 --------------------------------- */

function startProxy(dshPort, bindHost, secret) {
  const upstreamAuthority = `127.0.0.1:${dshPort}`;
  const upstreamOrigin = `http://${upstreamAuthority}`;

  const server = http.createServer((req, res) => {
    const auth = authNow(secret, upstreamAuthority);
    const target = new URL(req.url ?? "/", "http://x");
    const isPhone = PHONE_UA_RE.test(String(req.headers["user-agent"] || ""));

    const fullParam = target.searchParams.get("full");
    const fullCookie = cookieValue(req.headers.cookie, FULL_COOKIE) === "1";
    // 手机端默认完整模式：lite 只按白名单闭包裁剪，DSH 升级后运行时可能缺模块，
    // 表现就是整页只剩深色底（黑屏）。?full=0 可手动切回精简模式。
    const full = isPhone ? fullParam !== "0" : (fullParam === "1" ? true : fullParam === "0" ? false : fullCookie);
    const setFullCookie = !isPhone && fullParam !== null;
    if (fullParam !== null) target.searchParams.delete("full");

    const widthParam = target.searchParams.get("width");
    if (widthParam !== null) target.searchParams.delete("width");
    const widthParamNorm = widthParam !== null ? normalizeViewportWidth(widthParam) : null;
    const width = widthParamNorm !== null ? widthParamNorm : viewportWidth(req);

    const themeParam = target.searchParams.get("theme");
    if (themeParam !== null) target.searchParams.delete("theme");
    const themeParamNorm = themeParam !== null && THEME_VALUES.has(themeParam) ? themeParam : null;

    const pin = target.searchParams.get("pin");
    if (pin !== null) target.searchParams.delete("pin");

    if (!pinAuthorized(req)) {
      if (pin !== null) {
        const ip = clientIp(req);
        const blocked = pinBlockedSeconds(ip);
        if (blocked > 0) { pinPage(res, { retryAfter: blocked }); return; }
        const given = crypto.createHash("sha256").update(`dsh-phone|${pin}`).digest();
        const ok = given.length === pinDigest.length && crypto.timingSafeEqual(given, pinDigest);
        if (ok) {
          clearPinFails(ip);
          const rest = `${target.pathname}${target.search}`;
          const cookies = [`${PIN_COOKIE}=${pinDigestHex}; Path=/; Max-Age=${PIN_MAX_AGE}; HttpOnly; SameSite=Lax`];
          if (setFullCookie) cookies.push(`${FULL_COOKIE}=${full ? "1" : "0"}; Path=/; Max-Age=${full ? 604800 : 0}; SameSite=Lax`);
          if (widthParamNorm !== null) {
            cookies.push(`${VIEWPORT_COOKIE}=${widthParamNorm}; Path=/; Max-Age=604800; SameSite=Lax`);
          }
          if (themeParamNorm !== null) {
            cookies.push(`${THEME_COOKIE}=${themeParamNorm}; Path=/; Max-Age=31536000; SameSite=Lax`);
          }
          res.writeHead(302, { location: rest === "" ? "/" : rest, "set-cookie": cookies, "cache-control": "no-store" });
          res.end();
          return;
        }
        recordPinFail(ip);
        pinPage(res, { wrong: true, retryAfter: pinBlockedSeconds(ip) });
        return;
      }
      pinPage(res, { wrong: false });
      return;
    }

    const extraCookies = [];
    if (setFullCookie) extraCookies.push(`${FULL_COOKIE}=${full ? "1" : "0"}; Path=/; Max-Age=${full ? 604800 : 0}; SameSite=Lax`);
    if (widthParamNorm !== null) {
      extraCookies.push(`${VIEWPORT_COOKIE}=${widthParamNorm}; Path=/; Max-Age=604800; SameSite=Lax`);
    }
    if (themeParamNorm !== null) {
      extraCookies.push(`${THEME_COOKIE}=${themeParamNorm}; Path=/; Max-Age=31536000; SameSite=Lax`);
    }

    if (target.pathname === "/__dsh-phone/status") {
      const body = JSON.stringify({
        app: "dsh-phone-bridge",
        version: 2,
        bindHost,
        listenPort: LISTEN_PORT,
        dshPort,
        mode: liteState.mode,
        missing: liteState.missing,
        checkedAt: liteState.checkedAt,
        pinRequired: !pinAuthorized(req) ? true : false,
        requirePin: REQUIRE_PIN,
        lanMode: LAN_MODE,
        width,
        full,
      }, null, 2);
      res.writeHead(200, {
        "content-type": "application/json; charset=utf-8",
        "cache-control": "no-store",
        ...(extraCookies.length ? { "set-cookie": extraCookies } : {}),
      });
      res.end(body);
      return;
    }

    if (target.pathname === "/dsh-phone.apk") {
      if (!fs.existsSync(APK_PATH)) {
        res.writeHead(404, { "content-type": "text/plain; charset=utf-8" });
        res.end("APK not found");
        return;
      }
      const stat = fs.statSync(APK_PATH);
      res.writeHead(200, {
        "content-type": "application/vnd.android.package-archive",
        "content-disposition": 'attachment; filename="DSH-Phone.apk"',
        "content-length": stat.size,
        "cache-control": "no-store",
      });
      fs.createReadStream(APK_PATH).pipe(res);
      return;
    }

    const headers = {};
    for (const [k, v] of Object.entries(req.headers)) {
      if (HOP_BY_HOP.has(k) || k === "host" || k === "cookie" || k === "origin" || k === "referer") continue;
      headers[k] = v;
    }
    headers.host = upstreamAuthority;
    headers.cookie = `${auth.name}=${auth.value}`;
    // Keep the phone path uncompressed end-to-end. Android WebView rejects some
    // re-encoded bodies with ERR_CONTENT_DECODING_FAILED.
    headers["accept-encoding"] = "identity";
    if (req.headers.origin) headers.origin = upstreamOrigin;
    if (req.headers.referer) headers.referer = req.headers.referer.replace(/^https?:\/\/[^/]+/u, upstreamOrigin);

    const upstreamPath = `${target.pathname}${target.search}`;
    const up = http.request({ host: "127.0.0.1", port: dshPort, method: req.method, path: upstreamPath, headers }, (upRes) => {
      const out = { ...upRes.headers };
      delete out["transfer-encoding"];
      delete out["connection"];
      // 不把上游按 127.0.0.1 签发的 cookie 名透给手机，避免混淆
      if (out["set-cookie"]) out["set-cookie"] = out["set-cookie"].filter((c) => !c.startsWith("dsh-auth-"));
      if (extraCookies.length) out["set-cookie"] = [...(out["set-cookie"] || []), ...extraCookies];
      const acceptEncoding = String(req.headers["accept-encoding"] || "");
      const contentType = String(upRes.headers["content-type"] || "");
      // The index embeds the current plugin revision; never let a phone WebView reuse a stale copy.
      if (/^text\/html/iu.test(contentType)) out["cache-control"] = "no-store";
      // 带 hash/rev 的静态资源直接长缓存，避免每次启动都回源往返（尤其 Tailscale DERP 高延迟时）。
      const hashedAsset = /^\/assets\/[^/]+-[A-Za-z0-9_-]{8,}\./u.test(target.pathname)
        || target.searchParams.has("rev");
      if (hashedAsset && /^(text\/|application\/(javascript|json|xml)|image\/|font\/)/u.test(contentType)) {
        out["cache-control"] = "public, max-age=31536000, immutable";
      }
      if (isPhone && /^text\/html/iu.test(contentType)) {
        const chunks = [];
        upRes.on("data", (chunk) => chunks.push(chunk));
        upRes.on("end", () => {
          const raw = Buffer.concat(chunks).toString("utf8");
          const body = rewritePhoneHtml(raw, width, full, themeParamNorm ?? themePreference(req));
          const buf = Buffer.from(body, "utf8");
          delete out["content-length"];
          out["content-length"] = buf.length;
          out["x-dsh-phone-mode"] = full ? "full" : (liteState.mode === "lite" ? "lite" : "full");
          res.writeHead(upRes.statusCode || 502, out);
          res.end(buf);
        });
        return;
      }
      const compressible = /^(text\/|application\/(javascript|json|xml)|image\/svg)/u.test(contentType);
      const useGzip = compressible && !upRes.headers["content-encoding"] && /\bgzip\b/u.test(acceptEncoding);
      if (useGzip) {
        delete out["content-length"];
        out["content-encoding"] = "gzip";
        res.writeHead(upRes.statusCode || 502, out);
        upRes.pipe(zlib.createGzip()).pipe(res);
      } else {
        res.writeHead(upRes.statusCode || 502, out);
        upRes.pipe(res);
      }
    });
    up.on("error", (e) => {
      if (!res.headersSent) res.writeHead(502, { "content-type": "text/plain; charset=utf-8" });
      res.end(`bridge: 上游 DSH 不可达：${e.message}`);
    });
    req.pipe(up);
  });

  server.on("upgrade", (req, socket, head) => {
    if (!pinAuthorized(req)) { socket.destroy(); return; }
    const auth = authNow(secret, upstreamAuthority);
    const headers = [];
    for (let i = 0; i < req.rawHeaders.length; i += 2) {
      const k = req.rawHeaders[i];
      const v = req.rawHeaders[i + 1];
      const lk = k.toLowerCase();
      if (lk === "host") continue;
      if (lk === "cookie") continue;
      if (lk === "origin") continue;
      headers.push(k, v);
    }
    headers.push("Host", upstreamAuthority);
    headers.push("Cookie", `${auth.name}=${auth.value}`);
    if (req.headers.origin) headers.push("Origin", upstreamOrigin);

    const up = net.connect(dshPort, "127.0.0.1", () => {
      let raw = `${req.method} ${req.url} HTTP/1.1\r\n`;
      for (let i = 0; i < headers.length; i += 2) raw += `${headers[i]}: ${headers[i + 1]}\r\n`;
      raw += "\r\n";
      up.write(raw);
      if (head && head.length) up.write(head);
      up.pipe(socket);
      socket.pipe(up);
    });
    up.on("error", () => socket.destroy());
    socket.on("error", () => up.destroy());
  });

  return new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(LISTEN_PORT, bindHost, () => resolve(server));
  });
}

/* ------------------------------ UDP 自动发现 ------------------------------ */

function startDiscovery(port) {
  const sock = dgram.createSocket({ type: "udp4", reuseAddr: true });
  sock.on("message", (msg, rinfo) => {
    if (!/^DSH-PHONE-DISCOVER/u.test(String(msg))) return;
    const payload = Buffer.from(JSON.stringify({ app: "dsh-phone", port, host: lanAddress() }), "utf8");
    sock.send(payload, rinfo.port, rinfo.address, () => {});
  });
  sock.on("error", () => {});
  sock.bind(port, "0.0.0.0", () => { try { sock.setBroadcast(true); } catch {} });
}

/* --------------------------------- main --------------------------------- */

/* 可用访问地址：局域网优先，Tailscale（如果有）作为备用；扫码后 App 会挨个尝试。 */
function candidateUrls(bindHost) {
  const out = [];
  if (bindHost && bindHost !== "0.0.0.0") out.push(`http://${bindHost}:${LISTEN_PORT}/`);
  const lan = lanAddress();
  if (lan && lan !== "127.0.0.1") {
    const u = `http://${lan}:${LISTEN_PORT}/`;
    if (!out.includes(u)) out.push(u);
  }
  const ts = tailscaleIPv4();
  if (ts) {
    const u = `http://${ts}:${LISTEN_PORT}/`;
    if (!out.includes(u)) out.push(u);
  }
  if (out.length === 0) out.push(`http://127.0.0.1:${LISTEN_PORT}/`);
  return out;
}

/* 本机回环二维码服务：给 DSH 设置页显示二维码用（只读，仅 127.0.0.1）。 */
function startLoopbackQrServer(getPayload) {
  const server = http.createServer((req, res) => {
    const target = new URL(req.url ?? "/", "http://x");
    const cors = { "access-control-allow-origin": "*", "cache-control": "no-store" };
    if (target.pathname === "/__dsh-phone/qr.svg") {
      const svg = qrSvg(getPayload());
      res.writeHead(200, { ...cors, "content-type": "image/svg+xml; charset=utf-8" });
      res.end(svg);
      return;
    }
    if (target.pathname === "/__dsh-phone/status") {
      res.writeHead(200, { ...cors, "content-type": "application/json; charset=utf-8" });
      res.end(JSON.stringify({ app: "dsh-phone-bridge", listenPort: LISTEN_PORT }));
      return;
    }
    res.writeHead(404, { "content-type": "text/plain; charset=utf-8" });
    res.end("not found");
  });
  server.on("error", () => {});
  server.listen(QR_PORT, "127.0.0.1", () => {
    console.log(`  设置页二维码接口: http://127.0.0.1:${QR_PORT}/__dsh-phone/qr.svg`);
  });
}

const secret = readSecret();
const dshPort = await findDshPort();
if (!dshPort) {
  console.error("[bridge] 没找到本机 DSH Web 端口。请先打开 DeepSeek Harness 桌面版，或加 --dsh-port <端口>。");
  process.exit(2);
}

const bindHost = BIND_HOST_ARG || "0.0.0.0";
if (TAILSCALE_ONLY && !tailscaleIPv4()) {
  console.error("[bridge] 指定了 --tailscale-only，但没找到 Tailscale 100.x 地址。");
  process.exit(3);
}

const urls = candidateUrls(bindHost);
const qrPayload = () => connectPayload(urls, PIN);

await startProxy(dshPort, bindHost, secret);
startDiscovery(LISTEN_PORT);
startLoopbackQrServer(qrPayload);

console.log("");
console.log("  DSH 手机桥接已启动");
console.log(`  上游 DSH      : http://127.0.0.1:${dshPort}`);
console.log(`  监听地址      : ${bindHost}:${LISTEN_PORT}`);
console.log(`  手机访问地址  : ${urls.join("  |  ")}`);
console.log(`  配对码        : ${PIN}`);
console.log("");
console.log("  手机 App 里点「扫一扫」，扫下面的二维码即可连接：");
console.log("");
console.log(renderQr(qrPayload()));
console.log("");
console.log("  按 Ctrl+C 停止。");