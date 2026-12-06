/**
 * dsh-phone-host — host half.
 *
 * 把电脑端的手机桥接交给 DSH 插件系统管理：
 *   - DSH 启动 → 自动拉起桥接进程
 *   - 桥接挂了 → 自动重启（区分「没装 Tailscale」和「DSH 端口暂时没了」）
 *   - DSH 退出 → 桥接一起收掉
 *   - 对话里通过 phone_host_status / phone_host_config 工具查看和修改状态
 *
 * 手机端（Android WebView 壳）不变，只是不用再手动双击 start-bridge.cmd。
 */

import { spawn } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { homedir } from 'node:os'
import { renderQr, connectPayload } from './qr.mjs'

export const name = 'phone-host'
export const Config = undefined
// 三个对话工具都注册在 ctx.tools 上；声明依赖让 Cordis 等 tools 服务就绪再 apply，
// 避免插件抢先加载时 ctx.tools 为空、工具静默注册失败。
export const inject = ['tools']

const here = dirname(fileURLToPath(import.meta.url))
const BRIDGE = join(here, 'dsh-phone-bridge.mjs')
const BASE = process.env.DSH_HOME
  ? join(process.env.DSH_HOME, 'dsh-phone-host')
  : join(homedir(), '.dsh', 'dsh-phone-host')
const LOG_FILE = join(BASE, 'plugin.log')
const CONFIG_FILE = join(BASE, 'config.json')

const DEFAULTS = {
  port: 8788,
  lan: false,
  requirePin: false,
  autoStart: true,
  pin: '',
}

function loadConfig() {
  try {
    if (!existsSync(CONFIG_FILE)) return {}
    const parsed = JSON.parse(readFileSync(CONFIG_FILE, 'utf8'))
    return parsed && typeof parsed === 'object' ? parsed : {}
  } catch {
    return {}
  }
}

function saveConfig(patch) {
  try {
    if (!existsSync(BASE)) mkdirSync(BASE, { recursive: true })
    const next = { ...loadConfig(), ...patch }
    writeFileSync(CONFIG_FILE, `${JSON.stringify(next, null, 2)}\n`, 'utf8')
    return true
  } catch (error) {
    log(`config save failed: ${error && error.message}`)
    return false
  }
}

function log(msg) {
  try {
    const line = `${new Date().toISOString()}  ${msg}\n`
    if (!existsSync(BASE)) mkdirSync(BASE, { recursive: true })
    writeFileSync(LOG_FILE, line, { flag: 'a' })
  } catch {}
}

let child = null
let childMode = ''
let childPort = 0
let bridgeFailures = 0
let disposed = false
let lastOutput = []
let retryTimer = null

function remember(line) {
  lastOutput.push(String(line).trim())
  if (lastOutput.length > 40) lastOutput = lastOutput.slice(-40)
}

function startBridge(cfg, mode) {
  if (!existsSync(BRIDGE)) {
    log(`bridge script missing: ${BRIDGE}`)
    return false
  }
  const args = [BRIDGE, '--port', String(cfg.port)]
  if (mode === 'lan') args.push('--lan')
  if (cfg.requirePin) args.push('--require-pin')
  // 固定配对码：config.json 里写 pin 就不用每次重启重新抄随机码。
  if (cfg.pin) args.push('--pin', String(cfg.pin))

  log(`starting bridge mode=${mode} port=${cfg.port}`)
  lastOutput = [] // 清掉上一次运行的输出，避免 phone_host_qr 读到旧地址
  const sub = spawn(process.execPath, args, {
    cwd: here,
    windowsHide: true,
    stdio: ['ignore', 'pipe', 'pipe'],
  })
  child = sub
  childMode = mode
  childPort = cfg.port
  const startedAt = Date.now()

  sub.stdout.on('data', (d) => remember(d))
  sub.stderr.on('data', (d) => remember(`[stderr] ${d}`))
  sub.on('error', (error) => log(`bridge spawn error: ${error && error.message}`))
  sub.on('exit', (code, signal) => {
    const lived = Date.now() - startedAt
    log(`bridge exited code=${code} signal=${signal} after ${lived}ms`)
    if (child === sub) {
      child = null
      childMode = ''
    }
    if (disposed) return
    if (code === 3 && mode === 'tailscale') {
      // 没找到 Tailscale 100.x：自动回退局域网模式（PIN 必填）。
      log('no Tailscale address, falling back to LAN mode')
      bridgeFailures = 0
      scheduleRetry(cfg, 'lan', 500)
      return
    }
    if (code === 2) {
      // 暂时没找到 DSH Web 端口（DSH 还没完全起来）：稍后重试。
      bridgeFailures += 1
      if (bridgeFailures <= 20) scheduleRetry(cfg, mode, 5000)
      return
    }
    if (lived < 5000 && bridgeFailures < 3) {
      bridgeFailures += 1
      scheduleRetry(cfg, mode, 5000)
    } else if (lived >= 5000) {
      bridgeFailures = 0
      scheduleRetry(cfg, mode, 5000)
    } else {
      log(`bridge keeps dying quickly (${bridgeFailures} times), giving up until restart`)
    }
  })
  return true
}

function scheduleRetry(cfg, mode, delay) {
  if (retryTimer !== null) return
  retryTimer = setTimeout(() => {
    retryTimer = null
    if (disposed) return
    if (child && child.exitCode === null) return
    startBridge(cfg, mode)
  }, delay)
}

function stopBridge(reason) {
  if (!child) return Promise.resolve()
  const sub = child
  log(`stopping bridge pid=${sub.pid} (${reason})`)
  child = null
  childMode = ''
  return new Promise((resolve) => {
    let settled = false
    const finish = () => {
      if (settled) return
      settled = true
      resolve()
    }
    sub.once('exit', finish)
    setTimeout(finish, 2000) // 兜底：极端情况下不阻塞配置写入
    try { sub.kill() } catch { finish() }
  })
}

function status() {
  return {
    running: Boolean(child && child.exitCode === null),
    pid: child ? child.pid : null,
    mode: childMode || null,
    port: childPort || null,
    recentOutput: lastOutput.slice(-12).join('\n'),
  }
}

export function apply(ctx, config) {
  const cfg = { ...DEFAULTS, ...loadConfig(), ...(config || {}) }
  disposed = false
  bridgeFailures = 0
  if (!existsSync(BASE)) {
    try { mkdirSync(BASE, { recursive: true }) } catch {}
  }

  if (cfg.autoStart) {
    // 先 Tailscale，失败自动回退 LAN。
    startBridge(cfg, cfg.lan ? 'lan' : 'tailscale')
  } else {
    log('autoStart disabled, bridge not started')
  }

  const tools = ctx.tools
  if (tools && typeof tools.register === 'function') {
    try {
      tools.register({
        name: 'phone_host_status',
        description:
          'dsh-phone-host 自检：显示手机桥接进程是否在跑、监听端口、运行模式（Tailscale / 局域网）和最近输出。手机连不上时先调这个。',
        parameters: { type: 'object', properties: {} },
        output: {
          schema: { type: 'object', additionalProperties: true },
          render(_args, value) {
            const v = value || {}
            const lines = [
              `桥接：${v.running ? `运行中 (pid ${v.pid})` : '未运行'}`,
              `模式：${v.mode || '?'}${v.mode === 'lan' ? '（局域网，PIN 必填）' : ''}`,
              `端口：${v.port || '?'}`,
            ]
            if (v.recentOutput) lines.push('', '最近输出：', v.recentOutput)
            return [{ type: 'text', text: lines.join('\n') }]
          },
        },
        execute: async () => status(),
      })

      tools.register({
        name: 'phone_host_qr',
        description:
          '显示手机连接的二维码：把当前桥接地址和配对码编码成二维码，手机 App 里点「扫一扫」扫一下即可连接。第一次连接或换了网络时用。',
        parameters: { type: 'object', properties: {} },
        output: {
          schema: { type: 'object', additionalProperties: true },
          render(_args, value) {
            const v = value || {}
            if (v.error) return [{ type: 'text', text: `失败：${v.error}` }]
            return [{
              type: 'text',
              text: `用手机 App「扫一扫」扫下面这个二维码：\n\n${v.qr}\n\n地址：${v.url}${v.pin ? `\n配对码：${v.pin}` : ''}`,
            }]
          },
        },
        execute: async () => {
          const out = lastOutput.join('\n')
          const addrLine = /手机访问地址\s*[:：]\s*(.+)/u.exec(out)
          const pin = /配对码\s*[:：]\s*(\d{6})/u.exec(out)
          if (!addrLine) return { error: '桥接还没启动或还没输出连接信息，稍等几秒再试' }
          const urls = addrLine[1].split('|').map((s) => s.trim()).filter((s) => /^https?:\/\//u.test(s))
          if (urls.length === 0) return { error: '桥接没找到可用地址' }
          const pinCode = pin ? pin[1] : ''
          return { url: urls.join(' | '), pin: pinCode, qr: renderQr(connectPayload(urls, pinCode)) }
        },
      })

      tools.register({
        name: 'phone_host_config',
        description:
          '读写 dsh-phone-host 配置。不带参数返回当前配置；带 key 返回该项；带 key+value 写入（改 port / lan / requirePin / pin 会自动重启桥接）。可用键：port / lan / requirePin / pin / autoStart。',
        parameters: {
          type: 'object',
          properties: {
            key: { type: 'string', description: '配置键，如 port、lan、requirePin、autoStart' },
            value: { type: 'string', description: '要写入的值；省略则只读取' },
          },
        },
        output: {
          schema: { type: 'object', additionalProperties: true },
          render(_args, value) {
            const v = value || {}
            if (v.config) {
              return [{
                type: 'text',
                text: `当前配置（文件 ${v.file}）：\n${Object.entries(v.config)
                  .map(([k, val]) => `  ${k} = ${JSON.stringify(val)}`)
                  .join('\n')}`,
              }]
            }
            if (v.ok) {
              return [{ type: 'text', text: `已写入 ${v.key} = ${JSON.stringify(v.value)}${v.restarted ? '，桥接已重启' : ''}` }]
            }
            if (v.error) return [{ type: 'text', text: `失败：${v.error}` }]
            return [{ type: 'text', text: JSON.stringify(v) }]
          },
        },
        execute: async (args) => {
          const key = args && args.key
          const value = args && args.value
          if (!key) return { config: { ...cfg }, file: CONFIG_FILE }
          if (value === undefined) return { [key]: cfg[key] }
          const patch = {}
          if (key === 'port') patch[key] = Number(value)
          else if (key === 'lan' || key === 'requirePin' || key === 'autoStart') patch[key] = value === 'true' || value === '1'
          else patch[key] = value
          if (!saveConfig(patch)) return { error: '写入配置文件失败' }
          cfg[key] = patch[key]
          let restarted = false
          if (key === 'port' || key === 'lan' || key === 'requirePin' || key === 'pin') {
            await stopBridge('config changed')
            restarted = startBridge(cfg, cfg.lan ? 'lan' : 'tailscale')
          }
          return { ok: true, key, value: patch[key], restarted }
        },
      })
    } catch (error) {
      log(`tools.register failed: ${error && error.message}`)
    }
  } else {
    log('tools service unavailable, phone_host_status not registered')
  }

  ctx.effect(() => {
    log('phone-host applied')
    return () => {
      disposed = true
      if (retryTimer !== null) {
        clearTimeout(retryTimer)
        retryTimer = null
      }
      stopBridge('plugin disposed')
      log('phone-host disposed')
    }
  }, 'phone-host: bridge lifecycle')
}
