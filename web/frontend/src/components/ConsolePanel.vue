<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { NButton, NSpace, NTag, useMessage } from 'naive-ui'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'
import { api, ws } from '../api/client'
import { useNodeStore } from '../stores/node'

const store = useNodeStore()
const message = useMessage()

const termEl = ref<HTMLElement | null>(null)
let term: Terminal | null = null
let fit: FitAddon | null = null
let unsub: (() => void) | null = null
let resizeObs: ResizeObserver | null = null
let attached = false
let sizeTimer: number | null = null

/** 后端按行归一为 \n；xterm 需要 \r\n 才换行回车 */
function crlf(s: string) {
  return s.replace(/\r?\n/g, '\r\n')
}

/**
 * 把 xterm 的列宽/行数同步到后端 pty。Erlang shell 的行编辑（edlin）按 pty 尺寸算换行与光标位置，
 * 尺寸不一致时长行编辑、左右移动、^U 清行都会把光标算到别的行上（显示错位、光标乱跳）。
 * 拖动分栏/改窗口会连续触发 ResizeObserver，这里做 200ms 防抖。
 */
function syncSize(delay = 200) {
  if (sizeTimer !== null) window.clearTimeout(sizeTimer)
  sizeTimer = window.setTimeout(() => {
    sizeTimer = null
    if (!term || !attached) return
    const { cols, rows } = term
    if (cols < 20 || rows < 5) return
    api.shellResize(cols, rows).catch(() => { /* shell 未运行等场景忽略 */ })
  }, delay)
}

onMounted(async () => {
  term = new Terminal({
    fontFamily: "'SF Mono', Menlo, Consolas, monospace",
    fontSize: 13,
    lineHeight: 1.25,
    cursorBlink: true,
    scrollback: 5000,
    theme: {
      background: '#1d1d1f',
      foreground: '#e6edf3',
      cursor: '#7ee787',
      selectionBackground: '#3b4261'
    }
  })
  fit = new FitAddon()
  term.loadAddon(fit)
  term.open(termEl.value!)
  fit.fit()

  // 按键原样进 pty：回显、提示符、Tab 补全、^G 任务控制全由目标节点真 shell 处理
  term.onData(d => {
    ws.send('shell_in', d)
  })

  resizeObs = new ResizeObserver(() => {
    try { fit?.fit() } catch { /* ignore */ }
    syncSize()
  })
  resizeObs.observe(termEl.value!)

  term.writeln('\x1b[90mErlang 控制台 — remsh 真终端。Tab 补全 / 上下历史 / ^G 任务控制可用，提示符出现前请稍候。\x1b[0m')

  unsub = ws.on((type, data) => {
    if (type === 'shell_out') {
      term?.write(crlf(String(data)))
    } else if (type === 'shell_exit') {
      term?.write('\r\n\x1b[33m— shell 已退出: ' + (data?.reason ?? '') + ' —\x1b[0m\r\n')
      attached = false
    }
  })

  if (store.isConnected) {
    await attachShell()
  }
  watch(() => store.isConnected, v => {
    if (v && !attached) attachShell()
  })
})

onUnmounted(() => {
  // 页签切走不停 shell（会话级维持），仅解除订阅并释放终端视图
  if (sizeTimer !== null) window.clearTimeout(sizeTimer)
  unsub?.()
  resizeObs?.disconnect()
  term?.dispose()
  term = null
})

async function attachShell() {
  if (!term) return
  try {
    // 先 fit 再取 cols/rows：后端按这个尺寸建 pty，后面才能正确换行/定位光标
    try { fit?.fit() } catch { /* ignore */ }
    const r = await api.shellStart(term.cols, term.rows)
    if (r.replay) {
      // 回放末尾通常就是目标 shell 当前的光标位置（提示符行），提示语必须写在回放**之前**：
      // 写在后面会多占一行，让浏览器终端里的光标落后 shell 认知一行 —— 之后打字/左右移动全会错位。
      term.write('\x1b[90m— 已附着到运行中的 shell —\x1b[0m\r\n')
      term.write(crlf(r.replay))
    } else if (r.running) {
      term.write('\x1b[90m— remsh 客户端已启动，等待目标节点 shell 附着 —\x1b[0m\r\n')
    }
    attached = true
    syncSize(0)
  } catch (e: any) {
    term.writeln('\x1b[31m启动失败: ' + (e?.response?.data?.error ?? String(e)) + '\x1b[0m')
  }
}

async function restartShell() {
  try {
    await api.shellStop()
    await new Promise(r => setTimeout(r, 300))
    await attachShell()
  } catch (e: any) {
    message.error(e?.response?.data?.error ?? String(e))
  }
}
</script>

<template>
  <div style="display: flex; flex-direction: column; height: calc(100vh - 180px)">
    <n-space :size="8" style="margin-bottom: 8px" align="center">
      <n-button size="small" @click="restartShell">重启 shell</n-button>
      <n-button size="small" @click="term?.clear()">清屏</n-button>
      <n-tag :bordered="false" size="small">{{ store.status.remoteNode ?? '未连接' }}</n-tag>
      <n-tag type="success" :bordered="false" size="small">remsh 真终端 · pty 直通</n-tag>
    </n-space>

    <div
      ref="termEl"
      class="eb-scroll"
      style="flex: 1; min-height: 0; background: #1d1d1f; border-radius: 12px; padding: 8px 10px"
    />
  </div>
</template>
