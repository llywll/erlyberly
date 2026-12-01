<script setup lang="ts">
import { computed, ref } from 'vue'
import { NInput, NButton, NSpace, NDataTable, NTabs, NTabPane, useMessage, NEmpty, NTag } from 'naive-ui'
import type { DataTableColumns } from 'naive-ui'
import { api, basicSearch, debounce } from '../api/client'
import TermViewer from './TermViewer.vue'
import { useColResize } from '../composables/colResize'

const message = useMessage()

// ============ 左 1/3：表列表 ============
interface EtsTable {
  name: string
  type: string
  size: string
  memory: string
  owner: string
}

const tables = ref<EtsTable[]>([])
const loading = ref(false)
const filterText = ref('')
const appliedFilter = ref('')
const applyFilter = debounce((v: string) => (appliedFilter.value = v), 300)
import { watch } from 'vue'
watch(filterText, v => applyFilter(v))

const filtered = computed(() =>
  appliedFilter.value
    ? tables.value.filter((t: any) => basicSearch(appliedFilter.value, t.name))
    : tables.value
)

const tableResize = useColResize('eb-ets-table-cols-w')
const tableColumns = computed<DataTableColumns<EtsTable>>(() => [
  tableResize.withResize({ title: '表名', key: 'name', ellipsis: { tooltip: true }, sorter: (a: EtsTable, b: EtsTable) => a.name.localeCompare(b.name) }, 220),
  tableResize.withResize({ title: '类型', key: 'type' }, 90),
  tableResize.withResize({ title: '大小', key: 'size', sorter: (a: EtsTable, b: EtsTable) => Number(a.size) - Number(b.size) }, 70),
  tableResize.withResize({ title: '内存', key: 'memory', sorter: (a: EtsTable, b: EtsTable) => Number(a.memory) - Number(b.memory) }, 80)
])
const tableScrollX = computed(() => tableResize.sumWidths(tableColumns.value as any[]))

async function refresh() {
  loading.value = true
  try {
    const r = await api.etsTables()
    tables.value = r.tables
  } catch (e: any) {
    message.error(e?.response?.data?.error ?? String(e))
  } finally {
    loading.value = false
  }
}
refresh()

// ============ 每张表一个会话（缓存中/右两栏） ============
interface RowEntry {
  idx: number
  key: string
  keyNode: any
  valueNode: any
  raw: any
}
interface DetailTab {
  // 标签键：表名 + 行 key，跨表唯一
  tabKey: string
  key: string
  node: any
}
interface EtsSession {
  name: string
  rows: RowEntry[]
  filter: string
  appliedFilter: string
  openedTabs: DetailTab[]
  activeTab: string
}

const sessions = ref<Record<string, EtsSession>>({})
const selectedTable = ref('')
const rowsLoading = ref(false)

const session = computed(() => (selectedTable.value ? sessions.value[selectedTable.value] : null))

function parseContentRows(node: any): RowEntry[] {
  // get_ets_table_info 返回 [{{K},V}...] 或 [{K,V}...] 形式的术语树
  const out: RowEntry[] = []
  const children = node?.c ?? []
  children.forEach((child: any, idx: number) => {
    const c = child.c ?? []
    if (c.length >= 2) {
      out.push({ idx: idx + 1, key: String(c[0]?.v ?? ''), keyNode: c[0], valueNode: c[1], raw: child })
    } else {
      out.push({ idx: idx + 1, key: String(child.v ?? ''), keyNode: child, valueNode: null, raw: child })
    }
  })
  return out
}

async function fetchRows(name: string): Promise<RowEntry[]> {
  const r = await api.etsTableInfo(name)
  return parseContentRows(r.table)
}

function applyRowsFilterDebounced(s: EtsSession, v: string) {
  window.clearTimeout((s as any)._filterTimer)
  ;(s as any)._filterTimer = window.setTimeout(() => {
    s.appliedFilter = v
  }, 300)
}

function onRowsFilter(s: EtsSession, v: string) {
  s.filter = v
  applyRowsFilterDebounced(s, v)
}

const rowsFiltered = computed(() => {
  const s = session.value
  if (!s) return []
  if (!s.appliedFilter) return s.rows
  return s.rows.filter(r => basicSearch(s.appliedFilter, `${r.key} ${r.valueNode?.v ?? ''}`))
})

const rowsResize = useColResize('eb-ets-rows-cols-w')
const rowsColumns = computed<DataTableColumns<RowEntry>>(() => [
  rowsResize.withResize({ title: '#', key: 'idx' }, 55),
  rowsResize.withResize({ title: '键', key: 'key', ellipsis: { tooltip: true } }, 200),
  rowsResize.withResize({ title: '值', key: 'value', ellipsis: { tooltip: true }, render: (r: RowEntry) => r.valueNode?.v ?? '' }, 300)
])
const rowsScrollX = computed(() => rowsResize.sumWidths(rowsColumns.value as any[]))

async function openTable(row: EtsTable) {
  selectedTable.value = row.name
  if (!sessions.value[row.name]) {
    sessions.value[row.name] = {
      name: row.name,
      rows: [],
      filter: '',
      appliedFilter: '',
      openedTabs: [],
      activeTab: ''
    }
    await refreshSession()
  }
}

async function refreshSession() {
  const s = session.value
  if (!s) return
  rowsLoading.value = true
  try {
    s.rows = await fetchRows(s.name)
  } catch (e: any) {
    message.error('获取表内容失败：' + (e?.response?.data?.error ?? String(e)))
  } finally {
    rowsLoading.value = false
  }
}

// ============ 中 1/3：表内容操作 ============
async function copySession() {
  const s = session.value
  if (!s) return
  try {
    await navigator.clipboard.writeText(rowsFiltered.value.map(r => `${r.key} = ${r.valueNode?.v ?? ''}`).join('\n'))
    message.success('已复制')
  } catch {
    message.error('复制失败')
  }
}

function exportRows(s: EtsSession, raw: boolean) {
  const rows = rowsFiltered.value
  const lines = rows.map(r => (raw ? r.raw?.v ?? '' : `${r.key}\t${r.valueNode?.v ?? ''}`))
  const blob = new Blob([lines.join('\n')], { type: 'text/plain;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = `${s.name}.${raw ? 'txt' : 'csv'}`
  a.click()
  URL.revokeObjectURL(a.href)
}

// ============ 右 1/3：行详细值标签组 ============
function openDetailTab(row: RowEntry) {
  const s = session.value
  if (!s) return
  const tabKey = `${s.name}::${row.key}`
  const existing = s.openedTabs.find(t => t.tabKey === tabKey)
  if (existing) {
    s.activeTab = tabKey
    return
  }
  s.openedTabs.push({ tabKey, key: row.key, node: row.valueNode ?? row.keyNode })
  s.activeTab = tabKey
}

function closeTab(tabKey: string) {
  const s = session.value
  if (!s) return
  s.openedTabs = s.openedTabs.filter(t => t.tabKey !== tabKey)
  if (s.activeTab === tabKey && s.openedTabs.length) {
    s.activeTab = s.openedTabs[s.openedTabs.length - 1].tabKey
  }
}

async function refreshTab(tab: DetailTab) {
  const s = session.value
  if (!s) return
  try {
    const rows = await fetchRows(s.name)
    s.rows = rows
    const fresh = rows.find(r => r.key === tab.key)
    if (fresh) {
      tab.node = fresh.valueNode ?? fresh.keyNode
      message.success('已刷新为最新值')
    } else {
      message.warning('该键已不存在于表中')
    }
  } catch (e: any) {
    message.error('刷新失败：' + (e?.response?.data?.error ?? String(e)))
  }
}

async function copyTab(tab: DetailTab) {
  try {
    await navigator.clipboard.writeText(tab.node?.v ?? '')
    message.success('已复制原始数据')
  } catch {
    message.error('复制失败')
  }
}

// ============ 三列布局：最大化/最小化 + 可拖动分隔条（与 ProcessesPanel 同款） ============
type ColKey = 'left' | 'mid' | 'right'
const layoutEl = ref<HTMLElement | null>(null)
const leftPct = ref(Number(localStorage.getItem('eb-ets-left-pct')) || 33)
const midPct = ref(Number(localStorage.getItem('eb-ets-mid-pct')) || 33)
const maxCol = ref<'' | ColKey>('')
const minCols = ref<Record<ColKey, boolean>>({ left: false, mid: false, right: false })

function savePcts() {
  localStorage.setItem('eb-ets-left-pct', String(leftPct.value))
  localStorage.setItem('eb-ets-mid-pct', String(midPct.value))
}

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
    <!-- 左列：表列表 -->
    <div v-show="maxCol === '' || maxCol === 'left'" class="eb-card" :style="cardStyle('left')">
      <template v-if="!minCols.left">
        <div class="eb-col-head">
          <span>ETS 表</span>
          <n-space :size="2" :wrap="false">
            <n-button size="tiny" quaternary :title="maxCol === 'left' ? '还原' : '最大化'" @click="toggleMax('left')">{{ maxCol === 'left' ? '⤡' : '⤢' }}</n-button>
            <n-button size="tiny" quaternary title="最小化" @click="toggleMin('left')">—</n-button>
          </n-space>
        </div>
        <n-space vertical :size="8" style="margin-bottom: 8px">
          <n-input v-model:value="filterText" placeholder="过滤表名（a|b、!x）" clearable size="small" class="eb-filter-input" />
          <n-space :size="6">
            <n-tag :bordered="false" size="small">{{ filtered.length }} 张表</n-tag>
            <n-button size="small" :loading="loading" @click="refresh">刷新</n-button>
          </n-space>
        </n-space>
        <div class="eb-scroll" style="flex: 1; min-height: 0">
          <n-data-table
      virtual-scroll
      flex-height
      style="height: 100%"
            :scroll-x="tableScrollX"
            :columns="tableColumns"
            :data="filtered"
            size="small"
            :row-props="(row: EtsTable) => ({
              style: 'cursor: pointer',
              onClick: () => openTable(row)
            })"
          />
          <n-empty v-if="!filtered.length && !loading" description="暂无 ETS 表数据（需已连接）" style="margin-top: 40px" />
        </div>
      </template>
      <div v-else class="eb-col-min">
        <n-button size="tiny" quaternary title="还原" @click="toggleMin('left')">⤢</n-button>
        <span class="eb-col-min-title">ETS 表</span>
      </div>
    </div>

    <div
      v-show="maxCol === '' && !minCols.left && !minCols.mid"
      class="eb-splitter"
      title="拖动调整宽度"
      @pointerdown="startDrag('left', $event)"
    />

    <!-- 中列：表内容行 -->
    <div v-show="maxCol === '' || maxCol === 'mid'" class="eb-card" :style="cardStyle('mid')">
      <template v-if="!minCols.mid">
        <div class="eb-col-head">
          <span>表内容</span>
          <n-space :size="2" :wrap="false">
            <n-button size="tiny" quaternary :title="maxCol === 'mid' ? '还原' : '最大化'" @click="toggleMax('mid')">{{ maxCol === 'mid' ? '⤡' : '⤢' }}</n-button>
            <n-button size="tiny" quaternary title="最小化" @click="toggleMin('mid')">—</n-button>
          </n-space>
        </div>
        <n-space vertical :size="8" style="margin-bottom: 8px">
          <n-input
            :value="session?.filter ?? ''"
            placeholder="过滤键/值（a|b、!x）"
            clearable
            size="small"
            @update:value="(v: string) => session && onRowsFilter(session, v)"
          />
          <n-space :size="6">
            <n-tag :bordered="false" size="small">{{ selectedTable || '未选择表' }}</n-tag>
            <n-button size="small" :loading="rowsLoading" :disabled="!selectedTable" @click="refreshSession">刷新</n-button>
            <n-button size="small" :disabled="!selectedTable" @click="copySession">复制全部</n-button>
            <n-button size="small" :disabled="!selectedTable" @click="session && exportRows(session, false)">导出 CSV</n-button>
            <n-button size="small" :disabled="!selectedTable" @click="session && exportRows(session, true)">导出原始数据</n-button>
          </n-space>
        </n-space>
        <div class="eb-scroll" style="flex: 1; min-height: 0">
          <n-data-table
      virtual-scroll
      flex-height
      style="height: 100%"
            v-if="selectedTable"
            :scroll-x="rowsScrollX"
            :columns="rowsColumns"
            :data="rowsFiltered"
            size="small"
            :row-props="(row: RowEntry) => ({
              style: 'cursor: pointer',
              onClick: () => openDetailTab(row)
            })"
          />
          <n-empty v-else description="点击左侧表名查看内容" style="margin-top: 40px" />
        </div>
      </template>
      <div v-else class="eb-col-min">
        <n-button size="tiny" quaternary title="还原" @click="toggleMin('mid')">⤢</n-button>
        <span class="eb-col-min-title">表内容</span>
      </div>
    </div>

    <div
      v-show="maxCol === '' && !minCols.mid && !minCols.right"
      class="eb-splitter"
      title="拖动调整宽度"
      @pointerdown="startDrag('mid', $event)"
    />

    <!-- 右列：行详细值标签组 -->
    <div v-show="maxCol === '' || maxCol === 'right'" class="eb-card" :style="cardStyle('right')">
      <template v-if="!minCols.right">
        <div class="eb-col-head">
          <span>行详情</span>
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
          @close="closeTab"
        >
          <n-tab-pane v-for="tab in session.openedTabs" :key="tab.tabKey" :name="tab.tabKey" :tab="tab.key" style="height: 100%">
            <div style="display: flex; flex-direction: column; height: 100%">
              <n-space :size="6" style="margin-bottom: 8px">
                <n-button size="small" @click="refreshTab(tab)">刷新</n-button>
                <n-button size="small" @click="copyTab(tab)">复制原始数据</n-button>
              </n-space>
              <TermViewer :node="tab.node" style="flex: 1; min-height: 0" />
            </div>
          </n-tab-pane>
        </n-tabs>
        <n-empty v-else description="点击中间表内容行，在此查看该行详细值" style="margin: auto" />
      </template>
      <div v-else class="eb-col-min">
        <n-button size="tiny" quaternary title="还原" @click="toggleMin('right')">⤢</n-button>
        <span class="eb-col-min-title">行详情</span>
      </div>
    </div>
      <div ref="dragLineEl" v-show="dragLineOn" class="eb-drag-line" />
  </div>
</template>
