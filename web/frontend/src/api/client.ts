import axios from 'axios'

/**
 * 每个浏览器窗口/标签一个独立的连接会话（sessionStorage 按标签隔离，刷新保留）。
 * 支持多开：不同窗口可以连接不同节点互不干扰。
 *
 * 注意两种浏览器规范行为会导致“新窗口拿到旧 sid”：
 * 1. 从 erlyberly 页面打开的新窗口（window.open / target=_blank / 中键新开，即辅助
 *    浏览上下文）会复制 opener 的 sessionStorage —— Chrome/Safari/Edge 均如此；
 * 2. 浏览器的“复制标签页”同样复制 sessionStorage。
 * 因此：有 opener 时强制生成新 sid；继承来的 sid 额外用 BroadcastChannel 做占用
 * 校验（存活窗口应答 taken），被占用则换新，避免多窗口共用同一连接会话。
 */
const SID_KEY = 'erlyberly-session-id'
const SID_CHANNEL = 'erlyberly-session-claim'

function newSid(): string {
  return typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID().slice(0, 8)
    : Math.random().toString(36).slice(2, 10)
}

let sessionId = ''

/** 占用校验：存活窗口持有该 sid 时会在 150ms 内应答 taken */
function claimIsTaken(sid: string): Promise<boolean> {
  return new Promise(resolve => {
    let ch: BroadcastChannel
    try {
      ch = new BroadcastChannel(SID_CHANNEL)
    } catch {
      resolve(false)
      return
    }
    let done = false
    const finish = (taken: boolean) => {
      if (done) return
      done = true
      try { ch.close() } catch { /* ignore */ }
      resolve(taken)
    }
    ch.onmessage = ev => {
      const msg = ev.data as { type?: string; sid?: string } | null
      if (msg?.type === 'taken' && msg.sid === sid) finish(true)
    }
    try {
      ch.postMessage({ type: 'claim', sid })
    } catch {
      finish(false)
      return
    }
    window.setTimeout(() => finish(false), 150)
  })
}

/** 服务端兜底：该 sid 是否有活跃 WS 连接（旧版页面不响应 BroadcastChannel 认领时仍能识别占用）。
 * 两段式确认：首次报 live 时隔 350ms 复查——同页刷新时旧 WS 正在关闭，要等它真正断开，避免误判成占用 */
async function sessionLiveOnServer(sid: string): Promise<boolean> {
  const live = () =>
    fetch(`/api/session/live?session=${encodeURIComponent(sid)}`)
      .then(r => r.json())
      .then(d => !!d?.live)
      .catch(() => false)
  if (!(await live())) return false
  await new Promise(r => setTimeout(r, 350))
  return live()
}

/** 应用挂载前调用一次：确定本窗口的会话 id，之后所有请求与 WS 都使用它 */
export async function ensureSession(): Promise<string> {
  if (sessionId) return sessionId
  let sid = window.opener ? '' : (sessionStorage.getItem(SID_KEY) ?? '')
  if (sid) {
    const [bcTaken, live] = await Promise.all([claimIsTaken(sid), sessionLiveOnServer(sid)])
    if (bcTaken || live) {
      sid = ''
    }
  }
  sessionId = sid || newSid()
  sessionStorage.setItem(SID_KEY, sessionId)
  // 常驻应答：其他新窗口认领相同 sid 时告知已被占用
  try {
    const responder = new BroadcastChannel(SID_CHANNEL)
    responder.onmessage = ev => {
      const msg = ev.data as { type?: string; sid?: string } | null
      if (msg?.type === 'claim' && msg.sid === sessionId) {
        responder.postMessage({ type: 'taken', sid: sessionId })
      }
    }
  } catch { /* BroadcastChannel 不可用时跳过校验 */ }
  return sessionId
}

const http = axios.create({ baseURL: '/api', timeout: 45000 })

http.interceptors.request.use(cfg => {
  cfg.params = { ...(cfg.params ?? {}), session: sessionId }
  return cfg
})

export interface TraceReq {
  module: string
  function: string
  arity: number
  exported: boolean
}

export const api = {
  status: () => http.get('/status').then(r => r.data),
  connect: (localNodeName: string, remoteNodeName: string, cookie: string) =>
    http.post('/connect', { localNodeName, remoteNodeName, cookie }).then(r => r.data),
  disconnect: () => http.post('/disconnect').then(r => r.data),
  functions: (mode: 'loaded' | 'all') => http.get('/functions', { params: { mode }, timeout: 45000 }).then(r => r.data),
  startTrace: (req: TraceReq) => http.post('/trace/start', req).then(r => r.data),
  stopTrace: (req: TraceReq) => http.post('/trace/stop', req).then(r => r.data),
  stopAllTraces: () => http.post('/trace/stop-all').then(r => r.data),
  activeTraces: () => http.get('/trace/active').then(r => r.data),
  traceLogs: () => http.get('/trace/logs').then(r => r.data),
  clearTraces: () => http.delete('/trace/logs').then(r => r.data),
  toggleSuspend: () => http.post('/trace/suspend').then(r => r.data),
  processes: () => http.get('/processes').then(r => r.data),
  setProcPolling: (on: boolean) => http.post('/processes/polling', null, { params: { on } }).then(r => r.data),
  processState: (pid: string) => http.get(`/process/${encodeURIComponent(pid)}/state`).then(r => r.data),
  processDict: (pid: string) => http.get(`/process/${encodeURIComponent(pid)}/dictionary`).then(r => r.data),
  processMsgs: (pid: string) => http.get(`/process/${encodeURIComponent(pid)}/messages`).then(r => r.data),
  sendMessage: (pid: string, type: string, msg: string) =>
    http.post(`/process/${encodeURIComponent(pid)}/message`, { type, msg }).then(r => r.data),
  seqTrace: (req: TraceReq) => http.post('/seqtrace', req).then(r => r.data),
  seqTraceLogs: () => http.get('/seqtrace/logs').then(r => r.data),
  etsTables: () => http.get('/ets').then(r => r.data),
  etsTableInfo: (name: string) => http.get(`/ets/${encodeURIComponent(name)}`).then(r => r.data),
  memory: () => http.get('/memory').then(r => r.data),
  startXref: () => http.post('/xref/start').then(r => r.data),
  callGraph: (module: string, fn: string, arity: number) =>
    http.get('/callgraph', { params: { module, function: fn, arity }, timeout: 60000 }).then(r => r.data),
  source: (module: string, fn?: string, arity?: number) =>
    http.get('/source', { params: { module, function: fn, arity }, timeout: 60000 }).then(r => r.data),
  abstractCode: (module: string) => http.get('/abstract-code', { params: { module }, timeout: 60000 }).then(r => r.data),
  crashReports: () => http.get('/crash-reports').then(r => r.data),
  clearCrashReports: () => http.delete('/crash-reports').then(r => r.data),
  preferences: () => http.get('/preferences').then(r => r.data),
  shellStart: (cols?: number, rows?: number) =>
    http.post('/shell/start', { cols, rows }, { timeout: 60000 }).then(r => r.data),
  /** 终端尺寸变化 → 同步后端 pty 窗口尺寸（Erlang shell 按这个宽度算光标，不同步会错位） */
  shellResize: (cols: number, rows: number) => http.post('/shell/resize', { cols, rows }).then(r => r.data),
  shellEval: (input: string) => http.post('/shell/eval', { input }).then(r => r.data),
  shellStop: () => http.post('/shell/stop').then(r => r.data),
  setPreference: (key: string, value: unknown) => http.put('/preferences', { key, value }).then(r => r.data)
}

/** WebSocket 单例：接收 status/trace_logs/processes/crash_report/module_loaded 事件 */
export type WsHandler = (type: string, data: any) => void

class WsClient {
  private ws: WebSocket | null = null
  private handlers: WsHandler[] = []
  private retryTimer: number | null = null

  connect() {
    if (this.ws && (this.ws.readyState === WebSocket.OPEN || this.ws.readyState === WebSocket.CONNECTING)) return
    const proto = location.protocol === 'https:' ? 'wss' : 'ws'
    this.ws = new WebSocket(`${proto}://${location.host}/ws?session=${encodeURIComponent(sessionId)}`)
    this.ws.onmessage = ev => {
      try {
        const msg = JSON.parse(ev.data)
        this.handlers.forEach(h => h(msg.type, msg.data))
      } catch {
        /* ignore */
      }
    }
    this.ws.onclose = () => {
      if (this.retryTimer) window.clearTimeout(this.retryTimer)
      this.retryTimer = window.setTimeout(() => this.connect(), 2000)
    }
  }

  on(h: WsHandler) {
    this.handlers.push(h)
    return () => {
      this.handlers = this.handlers.filter(x => x !== h)
    }
  }

  /** 客户端 → 服务端消息（如控制台 shell_in 按键流） */
  send(type: string, data: unknown) {
    if (this.ws?.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify({ type, data }))
    }
  }
}

export const ws = new WsClient()

/** 会话级标记：自动连接只在应用加载后的首次进入连接页时执行一次 */
export const sessionFlags = {
  autoConnectRan: false
}

/** 照搬 BasicSearch 语义：`a|b` 多条件、`!x` 排除，全部子串匹配。
 * target 可能是数字/布尔（OtpJson 对整数浮点直接放 Long/Double），必须强转字符串，否则 .includes 抛异常导致页面白屏 */
export function basicSearch(text: string, target: string | number | boolean | null | undefined): boolean {
  if (!text) return true
  const t = target == null ? '' : String(target)
  let includes = false
  let found = false
  for (const term of text.split('|')) {
    const trimmed = term.trim()
    if (!trimmed) continue
    found = true
    if (trimmed.startsWith('!')) {
      const excl = trimmed.substring(1)
      if (excl && t.includes(excl)) return false
      includes = true
    } else if (t.includes(trimmed)) {
      includes = true
    }
  }
  return found ? includes : true
}

/** 防抖（照搬 300ms 行为） */
export function debounce<T extends (...args: any[]) => void>(fn: T, ms = 300) {
  let timer: number | null = null
  return (...args: Parameters<T>) => {
    if (timer) window.clearTimeout(timer)
    timer = window.setTimeout(() => fn(...args), ms)
  }
}
