<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  NDataTable, NInput, NButton, NSpace, NTag, NTabs, NTabPane, NSelect,
  NInputNumber, NCheckbox, NDropdown, NForm, NFormItem, useMessage, NEmpty
} from 'naive-ui'
import type { DataTableColumns } from 'naive-ui'
import { api, basicSearch, debounce } from '../api/client'
import { useNodeStore } from '../stores/node'
import TermViewer from './TermViewer.vue'
import { useColResize } from '../composables/colResize'

const store = useNodeStore()
const message = useMessage()

// ============ 左 1/3：进程列表 ============
const filterText = ref('')
const appliedFilter = ref('')
const applyFilter = debounce((v: string) => (appliedFilter.value = v), 300)
watch(filterText, v => applyFilter(v))
const polling = ref(false)
const refreshOne = ref(false)

const filtered = computed(() => {
  if (!appliedFilter.value) return store.processes
  return store.processes.filter(
    p => basicSearch(appliedFilter.value, p.pid) || basicSearch(appliedFilter.value, p.name)
  )
})

function fmtBytes(n: number) {
  if (n > 1048576) return (n / 1048576).toFixed(1) + 'M'
  if (n > 1024) return (n / 1024).toFixed(1) + 'K'
  return String(n)
}

const procResize = useColResize('eb-proc-cols-w')
const procScrollX = computed(() => procResize.sumWidths(columns.value as any[]))
const columns = computed<DataTableColumns<any>>(() => [
  procResize.withResize({ title: '进程ID', key: 'pid', ellipsis: true, sorter: (a: any, b: any) => a.pid.localeCompare(b.pid) }, 130),
  procResize.withResize({ title: '名称', key: 'name', ellipsis: { tooltip: true }, sorter: (a: any, b: any) => String(a.name).localeCompare(String(b.name)) }, 170),
  procResize.withResize({ title: '归约数', key: 'reductions', sorter: (a: any, b: any) => a.reductions - b.reductions }, 110),
  procResize.withResize({ title: '消息队列', key: 'msgQueueLen', sorter: (a: any, b: any) => a.msgQueueLen - b.msgQueueLen }, 95),
  procResize.withResize({ title: '堆大小', key: 'heapSize', sorter: (a: any, b: any) => a.heapSize - b.heapSize, render: (r: any) => fmtBytes(r.heapSize) }, 90),
  procResize.withResize({ title: '栈大小', key: 'stackSize', sorter: (a: any, b: any) => a.stackSize - b.stackSize, render: (r: any) => fmtBytes(r.stackSize) }, 90),
  procResize.withResize({ title: '总堆', key: 'totalHeapSize', sorter: (a: any, b: any) => a.totalHeapSize - b.totalHeapSize, render: (r: any) => fmtBytes(r.totalHeapSize) }, 90)
])

async function togglePolling() {
  polling.value = !polling.value
  await api.setProcPolling(polling.value)
  if (polling.value) message.success('开始轮询进程列表（1s）')
  else message.success('已停止轮询')
}

async function manualRefresh() {
  refreshOne.value = true
  try {
    const r = await api.processes()
    store.processes = r.processes
    store.procUpdateTime = new Date().toLocaleTimeString()
    if (!r.processes.length && !store.isConnected) {
      message.warning('当前未连接 Erlang 节点，请先连接')
    }
  } catch (e: any) {
    message.error('获取进程失败：' + (e?.response?.data?.error ?? String(e)))
  } finally {
    refreshOne.value = false
  }
}

onMounted(async () => {
  try {
    const r = await api.processes()
    store.processes = r.processes
    store.procUpdateTime = new Date().toLocaleTimeString()
  } catch (e: any) {
    message.error('获取进程失败：' + (e?.response?.data?.error ?? String(e)))
  }
})

// ============ 每个进程一个会话（缓存中/右两栏内容） ============
interface DictEntry {
  idx: number
  key: string
  keyNode: any
  valueNode: any
}
interface RightTab {
  key: string
  type: 'term' | 'state' | 'msgs' | 'send'
  title: string
  pid?: string
  node?: any
  send?: {
    type: string
    msg: string
    timeout: number
    strip: boolean
    result: string
    error: string
    sending: boolean
  }
}
interface ProcSession {
  pid: string
  stateNode: any
  dictEntries: DictEntry[]
  openedTabs: RightTab[]
  activeTab: string
}

const sessions = ref<Record<string, ProcSession>>({})
const selectedPid = ref('')
const dictLoading = ref(false)

const session = computed(() => (selectedPid.value ? sessions.value[selectedPid.value] : null))

// 字典过滤状态用模块级 ref（写入响应性有保证；挂在 session 对象上的 expando + 裸 timer 之前出过反应性丢失问题）
const dictFilterInput = ref('')
const dictAppliedFilter = ref('')
let dictFilterTimer: number | undefined

watch(dictFilterInput, v => {
  window.clearTimeout(dictFilterTimer)
  dictFilterTimer = window.setTimeout(() => {
    dictAppliedFilter.value = v
  }, 300)
})

const dictFiltered = computed(() => {
  const s = session.value
  if (!s) return []
  const f = dictAppliedFilter.value
  if (!f) return s.dictEntries
  return s.dictEntries.filter(e =>
    basicSearch(f, e.key) || basicSearch(f, e.valueNode?.v ?? '')
  )
})

const dictResize = useColResize('eb-dict-cols-w')
const dictColumns = computed<DataTableColumns<DictEntry>>(() => [
  dictResize.withResize({ title: '#', key: 'idx' }, 60),
  dictResize.withResize({ title: '键', key: 'key', ellipsis: { tooltip: true } }, 200),
  dictResize.withResize({ title: '值', key: 'value', ellipsis: { tooltip: true }, render: (r: DictEntry) => r.valueNode?.v ?? '' }, 300)
])
const dictScrollX = computed(() => dictResize.sumWidths(dictColumns.value as any[]))

/** 切换进程时保留/重置过滤：照桌面版语义，换进程清空过滤输入 */
watch(selectedPid, () => {
  dictFilterInput.value = ''
  dictAppliedFilter.value = ''
})

async function fetchDict(pid: string): Promise<DictEntry[]> {
  const node = await api.processDict(pid)
  const out: DictEntry[] = []
  const children = node?.c ?? []
  children.forEach((child: any, i: number) => {
    if (child.k) {
      // proplist 序列化为 {k, v2} 对（防御性兼容）
      out.push({ idx: i + 1, key: String(child.k.v ?? ''), keyNode: child.k, valueNode: child.v2 })
    } else if (child.c && child.c.length >= 2) {
      out.push({ idx: i + 1, key: String(child.c[0]?.v ?? ''), keyNode: child.c[0], valueNode: child.c[1] })
    } else {
      out.push({ idx: i + 1, key: String(child.v ?? ''), keyNode: child, valueNode: null })
    }
  })
  return out
}

async function selectProcess(pid: string) {
  selectedPid.value = pid
  if (!sessions.value[pid]) {
    sessions.value[pid] = {
      pid,
      stateNode: null,
      dictEntries: [],
      openedTabs: [],
      activeTab: ''
    }
    await refreshDict()
  }
}

async function refreshDict() {
  const s = session.value
  if (!s) return
  dictLoading.value = true
  try {
    s.dictEntries = await fetchDict(s.pid)
  } catch (e: any) {
    message.error('获取进程字典失败：' + (e?.response?.data?.error ?? String(e)))
  } finally {
    dictLoading.value = false
  }
}

// 点击字典条目 → 右侧标签组增加/切换该键的详细值
function openDictTab(entry: DictEntry) {
  const s = session.value
  if (!s) return
  const existing = s.openedTabs.find(t => t.key === entry.key)
  if (existing) {
    s.activeTab = entry.key
    return
  }
  s.openedTabs.push({ key: entry.key, type: 'term', title: entry.key, node: entry.valueNode })
  s.activeTab = entry.key
}

/** 右侧标签组插入/激活一个动作页（state/msgs 已存在则刷新 node，send 只激活不重置表单） */
function upsertTab(s: ProcSession, tab: RightTab) {
  const existing = s.openedTabs.find(t => t.key === tab.key)
  if (existing) {
    if (tab.type !== 'send' && tab.node !== undefined) {
      existing.node = tab.node
    }
    s.activeTab = tab.key
    return
  }
  s.openedTabs.push(tab)
  s.activeTab = tab.key
}

async function closeDictTab(key: string) {
  const s = session.value
  if (!s) return
  s.openedTabs = s.openedTabs.filter(t => t.key !== key)
  if (s.activeTab === key && s.openedTabs.length) {
    s.activeTab = s.openedTabs[s.openedTabs.length - 1].key
  }
}

async function refreshDictTab(tab: RightTab) {
  const s = session.value
  if (!s) return
  try {
    const entries = await fetchDict(s.pid)
    s.dictEntries = entries
    const fresh = entries.find(e => e.key === tab.key)
    if (fresh) {
      tab.node = fresh.valueNode
      message.success('已刷新为最新值')
    } else {
      message.warning('该键已不存在于进程字典中')
    }
  } catch (e: any) {
    message.error('刷新失败：' + (e?.response?.data?.error ?? String(e)))
  }
}

// ============ 进程操作：全部在最右侧标签组打开 ============
/** 动作页签 state/msgs 的 node 刷新 */
async function refreshNodeTab(tab: RightTab) {
  if (!tab.pid) return
  try {
    const r = tab.type === 'state' ? await api.processState(tab.pid) : await api.processMsgs(tab.pid)
    tab.node = r
    message.success('已刷新为最新数据')
  } catch (e: any) {
    message.error('刷新失败：' + (e?.response?.data?.error ?? String(e)))
  }
}

async function doSendTab(tab: RightTab) {
  const sd = tab.send!
  sd.sending = true
  sd.result = ''
  sd.error = ''
  try {
    let body = sd.msg
    if (sd.strip) body = body.replace(/\n/g, '')
    const r = await api.sendMessage(tab.pid!, sd.type, body)
    if (r.ok) {
      sd.result = r.text
      message.success('发送成功')
    } else if (r.error) {
      sd.error = r.error
    } else {
      sd.result = r.text
    }
  } catch (e: any) {
    sd.error = e?.response?.data?.error ?? String(e)
  } finally {
    sd.sending = false
  }
}

const menuShow = ref(false)
const menuX = ref(0)
const menuY = ref(0)
const menuPid = ref('')

function openMenu(e: MouseEvent, pid: string) {
  e.preventDefault()
  menuPid.value = pid
  menuX.value = e.clientX
  menuY.value = e.clientY
  menuShow.value = true
}

function menuOptions() {
  return [
    { label: '获取进程状态', key: 'state' },
    { label: '发送消息', key: 'send' },
    { label: '查看进程信箱', key: 'msgs' }
  ]
}

async function copyText(t: string) {
  try {
    await navigator.clipboard.writeText(t)
    message.success('已复制')
  } catch {
    message.error('复制失败')
  }
}

async function onMenuSelect(key: string) {
  const pid = menuPid.value
  menuShow.value = false
  if (!pid) return
  try {
    // 动作页签挂在目标进程自己的会话上：先确保选中该进程
    await selectProcess(pid)
    const s = session.value
    if (!s) return
    if (key === 'state') {
      const r = await api.processState(pid)
      upsertTab(s, { key: `state:${pid}`, type: 'state', title: `状态 ${pid}`, pid, node: r })
    } else if (key === 'msgs') {
      const r = await api.processMsgs(pid)
      upsertTab(s, { key: `msgs:${pid}`, type: 'msgs', title: `信箱 ${pid}`, pid, node: r })
    } else if (key === 'send') {
      upsertTab(s, {
        key: `send:${pid}`, type: 'send', title: `发送 ${pid}`, pid,
        send: { type: 'info', msg: '', timeout: 5000, strip: false, result: '', error: '', sending: false }
      })
    }
  } catch (e: any) {
    message.error(e?.response?.data?.error ?? String(e))
  }
}

// ============ 三列布局：最大化/最小化 + 可拖动分隔条 ============
type ColKey = 'left' | 'mid' | 'right'
const layoutEl = ref<HTMLElement | null>(null)
const leftPct = ref(Number(localStorage.getItem('eb-proc-left-pct')) || 33)
const midPct = ref(Number(localStorage.getItem('eb-proc-mid-pct')) || 33)
function savePcts() {
  localStorage.setItem('eb-proc-left-pct', String(leftPct.value))
  localStorage.setItem('eb-proc-mid-pct', String(midPct.value))
}
const maxCol = ref<'' | ColKey>('')
const minCols = ref<Record<ColKey, boolean>>({ left: false, mid: false, right: false })

function toggleMax(col: ColKey) {
  maxCol.value = maxCol.value === col ? '' : col
  if (maxCol.value === col) minCols.value[col] = false
}

function toggleMin(col: ColKey) {
  if (maxCol.value === col) maxCol.value = ''
  minCols.value[col] = !minCols.value[col]
}

function cardStyle(col: ColKey) {
  const base: Record<string, string> = { padding: '10px', display: 'flex', flexDirection: 'column', overflow: 'hidden' }
  if (maxCol.value === col) {
    base.flex = '1 1 auto'
    base.width = '100%'
  } else if (minCols.value[col]) {
    base.flex = '0 0 40px'
    base.width = '40px'
    base.padding = '8px 4px'
  } else {
    // 比例增长：flex-basis 0 + grow=占比 → 剩余列永远精确填满容器（一列最小化时其余按比例接管释放空间）
    const w = col === 'left' ? leftPct.value : col === 'mid' ? midPct.value : 100 - leftPct.value - midPct.value
    base.flex = `${w} 1 0%`
    base.minWidth = col === 'right' ? '240px' : '210px'
  }
  return base
}

function clampPct(v: number, lo: number, hi: number) {
  return Math.max(lo, Math.min(hi, v))
}

/** 拖动分隔条：左分隔条在左列/中列间转移宽度，右分隔条在中列/右列间转移 */
/**
 * 拖动优化：拖动期间只移动一条 fixed 指示线（纯 DOM transform，零 Vue 重渲染/零重排），
 * 松手才一次性写入宽度（单次重排）。大表格（虚拟滚动）下拖动全程不触发表格重算。
 */
const dragLineEl = ref<HTMLElement | null>(null)
const dragLineOn = ref(false)
let dragWhich: 'left' | 'mid' = 'left'
let dragBoundary = 0
let dragRootLeft = 0
let stripLeftPx = 0
let stripRightPx = 0
let b1Start = 0
let b2Start = 0

/**
 * 边界统一在 px 域建模（相对容器左缘）：
 * - pointerdown 时从 DOM 读中列卡片的物理左右边界（b1/b2），天然已包含竖条占位
 * - 拖动期间只移动指示线（px clamp 按相邻列 minWidth）
 * - 松手时按「可见分配池 = 容器宽 − 竖条 − 分隔条」把 px 边界换算回 flex 比例，
 *   渲染层 left/mid/right 以比例分池 → 落点与最终边界精确一致（任意最小化组合）
 */
function startDrag(which: 'left' | 'mid', e: PointerEvent) {
  e.preventDefault()
  dragWhich = which
  const root = layoutEl.value!.getBoundingClientRect()
  dragRootLeft = root.left
  stripLeftPx = minCols.value.left ? 48 : 0
  stripRightPx = minCols.value.right ? 48 : 0
  const midEl = which === 'left' ? (e.currentTarget as HTMLElement).nextElementSibling! : (e.currentTarget as HTMLElement).previousElementSibling!
  const mrect = midEl.getBoundingClientRect()
  b1Start = mrect.left - root.left
  b2Start = mrect.right - root.left
  dragBoundary = which === 'left' ? b1Start : b2Start
  const line = dragLineEl.value!
  line.style.top = root.top + 'px'
  line.style.height = root.height + 'px'
  line.style.transform = `translateX(${root.left + dragBoundary}px)`
  dragLineOn.value = true

  const move = (ev: PointerEvent) => {
    let x = ev.clientX - dragRootLeft
    if (dragWhich === 'left') {
      x = Math.max(stripLeftPx + 210, Math.min(b2Start - 150, x))
    } else {
      x = Math.max(b1Start + 210, Math.min(root.width - stripRightPx - 150, x))
    }
    dragBoundary = x
    line.style.transform = `translateX(${root.left + x}px)`
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    dragLineOn.value = false
    let leftPx = b1Start - stripLeftPx
    let midPx = b2Start - b1Start
    if (dragWhich === 'left') {
      leftPx = dragBoundary - stripLeftPx
      midPx = b2Start - dragBoundary
    } else {
      midPx = dragBoundary - b1Start
    }
    const nVis = (minCols.value.left ? 0 : 1) + (minCols.value.right ? 0 : 1)
    const pool = Math.max(100, root.width - stripLeftPx - stripRightPx - 7 * nVis)
    if (minCols.value.left) {
      leftPct.value = 0
      midPct.value = clampPct((midPx / pool) * 100, 3, 92)
    } else {
      leftPct.value = clampPct((leftPx / pool) * 100, 3, 92)
      midPct.value = clampPct((midPx / pool) * 100, 3, 92)
    }
    savePcts()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
}
</script>

<template>
  <div ref="layoutEl" style="display: flex; height: calc(100vh - 180px)">
    <!-- 左列：进程列表 -->
    <div v-show="maxCol === '' || maxCol === 'left'" class="eb-card" :style="cardStyle('left')">
      <template v-if="!minCols.left">
        <div class="eb-col-head">
          <span>进程列表</span>
          <n-space :size="2" :wrap="false">
            <n-button size="tiny" quaternary :title="maxCol === 'left' ? '还原' : '最大化'" @click="toggleMax('left')">{{ maxCol === 'left' ? '⤡' : '⤢' }}</n-button>
            <n-button size="tiny" quaternary title="最小化" @click="toggleMin('left')">—</n-button>
          </n-space>
        </div>
        <n-space vertical :size="8" style="margin-bottom: 8px">
          <n-input v-model:value="filterText" placeholder="按 PID / 注册名过滤（a|b、!x）" clearable size="small" class="eb-filter-input" />
          <n-space :size="6">
            <n-tag :bordered="false" size="small">{{ filtered.length }} 个进程</n-tag>
            <n-button size="small" :loading="refreshOne" @click="manualRefresh">刷新</n-button>
            <n-button size="small" :type="polling ? 'warning' : 'primary'" @click="togglePolling">
              {{ polling ? '停止轮询' : '开始轮询' }}
            </n-button>
          </n-space>
        </n-space>
        <div class="eb-scroll" style="flex: 1; min-height: 0">
          <n-data-table
      virtual-scroll
      flex-height
      style="height: 100%"
            :scroll-x="procScrollX"
            :columns="columns"
            :data="filtered"
            size="small"
            :row-props="(row: any) => ({
              style: 'cursor: pointer',
              onClick: () => selectProcess(row.pid),
              onContextmenu: (e: MouseEvent) => openMenu(e, row.pid)
            })"
          />
        </div>
      </template>
      <div v-else class="eb-col-min">
        <n-button size="tiny" quaternary title="还原" @click="toggleMin('left')">⤢</n-button>
        <span class="eb-col-min-title">进程列表</span>
      </div>
    </div>

    <!-- 左|中 分隔条 -->
    <div
      v-show="maxCol === '' && !minCols.left && !minCols.mid"
      class="eb-splitter"
      title="拖动调整宽度"
      @pointerdown="startDrag('left', $event)"
    />

    <!-- 中列：进程字典列表 -->
    <div v-show="maxCol === '' || maxCol === 'mid'" class="eb-card" :style="cardStyle('mid')">
      <template v-if="!minCols.mid">
        <div class="eb-col-head">
          <span>进程字典</span>
          <n-space :size="2" :wrap="false">
            <n-button size="tiny" quaternary :title="maxCol === 'mid' ? '还原' : '最大化'" @click="toggleMax('mid')">{{ maxCol === 'mid' ? '⤡' : '⤢' }}</n-button>
            <n-button size="tiny" quaternary title="最小化" @click="toggleMin('mid')">—</n-button>
          </n-space>
        </div>
        <n-space vertical :size="8" style="margin-bottom: 8px">
          <n-input
            v-model:value="dictFilterInput"
            placeholder="过滤字典键/值（a|b、!x）"
            clearable
            size="small"
          />
          <n-space :size="6">
            <n-tag :bordered="false" size="small">{{ selectedPid || '未选择进程' }}</n-tag>
            <n-button size="small" :loading="dictLoading" :disabled="!selectedPid" @click="refreshDict">刷新</n-button>
          </n-space>
        </n-space>
        <div class="eb-scroll" style="flex: 1; min-height: 0">
          <n-data-table
      virtual-scroll
      flex-height
      style="height: 100%"
            v-if="selectedPid"
            :scroll-x="dictScrollX"
            :columns="dictColumns"
            :data="dictFiltered"
            class="eb-dict-table"
            size="small"
            :row-props="(row: DictEntry) => ({
              style: 'cursor: pointer',
              onClick: () => openDictTab(row)
            })"
          />
          <n-empty v-else description="点击左侧进程查看其字典" style="margin-top: 40px" />
        </div>
      </template>
      <div v-else class="eb-col-min">
        <n-button size="tiny" quaternary title="还原" @click="toggleMin('mid')">⤢</n-button>
        <span class="eb-col-min-title">进程字典</span>
      </div>
    </div>

    <!-- 中|右 分隔条 -->
    <div
      v-show="maxCol === '' && !minCols.mid && !minCols.right"
      class="eb-splitter"
      title="拖动调整宽度"
      @pointerdown="startDrag('mid', $event)"
    />

    <!-- 右列：标签组（字典值 / 进程状态 / 信箱 / 发送消息） -->
    <div v-show="maxCol === '' || maxCol === 'right'" class="eb-card" :style="cardStyle('right')">
      <template v-if="!minCols.right">
        <div class="eb-col-head">
          <span>标签组</span>
          <n-space :size="2" :wrap="false">
            <n-button size="tiny" quaternary :title="maxCol === 'right' ? '还原' : '最大化'" @click="toggleMax('right')">{{ maxCol === 'right' ? '⤡' : '⤢' }}</n-button>
            <n-button size="tiny" quaternary title="最小化" @click="toggleMin('right')">—</n-button>
          </n-space>
        </div>
        <n-tabs
          v-if="session && session.openedTabs.length"
          v-model:value="session.activeTab"
          type="card"
          closable
          class="eb-term-tabs"
          style="flex: 1; min-height: 0"
          @close="closeDictTab"
        >
          <n-tab-pane v-for="tab in session.openedTabs" :key="tab.key" :name="tab.key" :tab="tab.title" style="height: 100%">
            <!-- 字典条目详细值 -->
            <div v-if="tab.type === 'term'" style="display: flex; flex-direction: column; height: 100%">
              <n-space :size="6" style="margin-bottom: 8px">
                <n-button size="small" @click="refreshDictTab(tab)">刷新</n-button>
                <n-button size="small" @click="copyText(tab.node?.v ?? '')">复制原始数据</n-button>
              </n-space>
              <TermViewer :node="tab.node" style="flex: 1; min-height: 0" />
            </div>
            <!-- 进程状态 / 进程信箱 -->
            <div v-else-if="tab.type === 'state' || tab.type === 'msgs'" style="display: flex; flex-direction: column; height: 100%">
              <n-space :size="6" style="margin-bottom: 8px">
                <n-tag :bordered="false" size="small">{{ tab.pid }}</n-tag>
                <n-button size="small" @click="refreshNodeTab(tab)">刷新</n-button>
                <n-button size="small" @click="copyText(tab.node?.v ?? '')">复制原始数据</n-button>
              </n-space>
              <TermViewer :node="tab.node" style="flex: 1; min-height: 0" />
            </div>
            <!-- 发送消息 -->
            <div v-else-if="tab.type === 'send' && tab.send" style="height: 100%; overflow: auto">
              <p class="eb-card-sub" style="margin-top: 0">目标 {{ tab.pid }}</p>
              <n-form label-placement="left" label-width="90">
                <n-form-item label="消息类型">
                  <n-select
                    v-model:value="tab.send.type"
                    :options="[
                      { label: 'info', value: 'info' },
                      { label: 'cast', value: 'cast' },
                      { label: 'call', value: 'call' }
                    ]"
                    style="width: 160px"
                  />
                </n-form-item>
                <n-form-item v-if="tab.send.type === 'call'" label="超时(ms)">
                  <n-input-number v-model:value="tab.send.timeout" :min="100" style="width: 160px" />
                </n-form-item>
                <n-form-item label="消息内容">
                  <n-input
                    v-model:value="tab.send.msg"
                    type="textarea"
                    :rows="5"
                    placeholder="输入 Erlang 术语，如 {hello, world} 或 ok"
                    style="font-family: 'SF Mono', Menlo, monospace"
                  />
                </n-form-item>
                <n-form-item label=" ">
                  <n-space>
                    <n-checkbox v-model:checked="tab.send.strip">发送时去除换行符</n-checkbox>
                    <n-button type="primary" :loading="tab.send.sending" :disabled="!tab.send.msg" @click="doSendTab(tab)">发送</n-button>
                  </n-space>
                </n-form-item>
              </n-form>
              <div v-if="tab.send.result" style="margin-top: 10px; padding: 10px; background: rgba(52,199,89,0.1); border-radius: 10px; font-size: 13px">
                <b>结果：</b><span style="font-family: 'SF Mono', Menlo, monospace">{{ tab.send.result }}</span>
              </div>
              <div v-if="tab.send.error" style="margin-top: 10px; padding: 10px; background: rgba(227,0,0,0.08); border-radius: 10px; font-size: 13px; color: var(--eb-danger)">
                {{ tab.send.error }}
              </div>
            </div>
          </n-tab-pane>
        </n-tabs>
        <n-empty v-else description="点击字典条目查看详细值；右键进程可打开状态 / 信箱 / 发送消息" style="margin: auto" />
      </template>
      <div v-else class="eb-col-min">
        <n-button size="tiny" quaternary title="还原" @click="toggleMin('right')">⤢</n-button>
        <span class="eb-col-min-title">标签组</span>
      </div>
    </div>

    <n-dropdown
      placement="bottom-start"
      trigger="manual"
      :x="menuX"
      :y="menuY"
      :options="menuOptions()"
      :show="menuShow"
      :on-clickoutside="() => (menuShow = false)"
      @select="onMenuSelect"
    />
      <div ref="dragLineEl" v-show="dragLineOn" class="eb-drag-line" />
  </div>
</template>
