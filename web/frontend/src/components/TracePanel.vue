<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  NDataTable, NInput, NButton, NSpace, NModal, NTag, NDropdown, useMessage
} from 'naive-ui'
import type { DataTableColumns } from 'naive-ui'
import { api, basicSearch, debounce } from '../api/client'
import { useNodeStore, type TraceRow } from '../stores/node'
import TermViewer from './TermViewer.vue'
import TermModal from './TermModal.vue'

const store = useNodeStore()
const message = useMessage()

const filterText = ref('')
const appliedFilter = ref('')
const applyFilter = debounce((v: string) => (appliedFilter.value = v), 300)
import { watch } from 'vue'
watch(filterText, v => applyFilter(v))

const filtered = computed(() => {
  if (!appliedFilter.value) return store.traces
  return store.traces.filter(t => {
    const haystacks = [t.summary, t.pid, t.regName, t.function, t.args, t.result]
    return haystacks.some(hs => basicSearch(appliedFilter.value, hs))
  })
})

const detailShow = ref(false)
const detailRow = ref<TraceRow | null>(null)
const termShow = ref(false)
const termTitle = ref('')
const termNode = ref<any>(null)

// ============ 详情弹窗四列布局：最大化/最小化 + 可拖动分隔条（与 EtsPanel/ProcessesPanel 同款） ============
type DetailCol = 'info' | 'args' | 'result' | 'stack'
const DETAIL_COLS: DetailCol[] = ['info', 'args', 'result', 'stack']
const PCT_MIN = 8
const PCT_MAX = 88

const detailLayoutEl = ref<HTMLElement | null>(null)
const defaultPcts: Record<DetailCol, number> = { info: 18, args: 28, result: 28, stack: 26 }
const detailPcts = ref<Record<DetailCol, number>>((() => {
  try {
    const saved = JSON.parse(localStorage.getItem('eb-trace-detail-pcts') ?? 'null')
    if (saved && DETAIL_COLS.every(c => typeof saved[c] === 'number' && saved[c] > 0)) return saved
  } catch { /* 忽略损坏的存储 */ }
  return { ...defaultPcts }
})())
const detailMaxCol = ref<'' | DetailCol>('')
const detailMinCols = ref<Record<DetailCol, boolean>>({ info: false, args: false, result: false, stack: false })

function saveDetailPcts() {
  localStorage.setItem('eb-trace-detail-pcts', JSON.stringify(detailPcts.value))
}

function clampPct(v: number) {
  return Math.max(PCT_MIN, Math.min(PCT_MAX, v))
}

function detailToggleMax(col: DetailCol) {
  detailMaxCol.value = detailMaxCol.value === col ? '' : col
  if (detailMaxCol.value === col) detailMinCols.value[col] = false
}

function detailToggleMin(col: DetailCol) {
  if (detailMaxCol.value === col) detailMaxCol.value = ''
  detailMinCols.value[col] = !detailMinCols.value[col]
}

function detailColStyle(col: DetailCol): Record<string, string> {
  const base: Record<string, string> = { padding: '10px', display: 'flex', flexDirection: 'column', overflow: 'hidden' }
  if (detailMaxCol.value === col) {
    base.flex = '1 1 auto'
    base.width = '100%'
  } else if (detailMinCols.value[col]) {
    base.flex = '0 0 40px'
    base.width = '40px'
    base.padding = '8px 4px'
  } else {
    // 比例增长：flex-basis 0 + grow=占比 → 列宽精确填满（一列最小化时其余按比例接管空间）
    base.flex = `${detailPcts.value[col]} 1 0%`
    base.minWidth = col === 'info' ? '160px' : '220px'
  }
  return base
}

/** 拖动分隔条：实时调整相邻两列占比（弹窗内容量级无需拖动指示线优化） */
function startDetailDrag(i: number, e: PointerEvent) {
  e.preventDefault()
  const L = DETAIL_COLS[i]
  const R = DETAIL_COLS[i + 1]
  const root = detailLayoutEl.value!.getBoundingClientRect()
  const startX = e.clientX
  const startPcts = { ...detailPcts.value }
  const nMin = DETAIL_COLS.filter(c => detailMinCols.value[c]).length
  const nVis = DETAIL_COLS.length - nMin
  // 可见分配池：容器宽 − 最小化列竖条 − 分隔条占位
  const pool = Math.max(100, root.width - nMin * 48 - (nVis - 1) * 7)
  const move = (ev: PointerEvent) => {
    const deltaPct = ((ev.clientX - startX) / pool) * 100
    detailPcts.value[L] = clampPct(startPcts[L] + deltaPct)
    detailPcts.value[R] = clampPct(startPcts[R] - deltaPct)
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    saveDetailPcts()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
}

function openDetail(row: TraceRow) {
  detailRow.value = row
  detailShow.value = true
}

function showTerm(title: string, node: any) {
  termTitle.value = title
  termNode.value = node
  termShow.value = true
}

async function copy(text: string | null | undefined) {
  try {
    await navigator.clipboard.writeText(text ?? '')
    message.success('已复制')
  } catch {
    message.error('复制失败')
  }
}

async function deleteRow(row: TraceRow) {
  const idx = store.traces.findIndex(t => t.instanceNum === row.instanceNum)
  if (idx >= 0) store.traces.splice(idx, 1)
}

async function clearAll() {
  await api.clearTraces()
  store.traces = []
}

// ---------- 右键菜单（照搬 TraceContextMenu） ----------
const menuShow = ref(false)
const menuX = ref(0)
const menuY = ref(0)
const menuRow = ref<TraceRow | null>(null)

function openMenu(e: MouseEvent, row: TraceRow) {
  e.preventDefault()
  menuRow.value = row
  menuX.value = e.clientX
  menuY.value = e.clientY
  menuShow.value = true
}

function menuOptions() {
  return [
    { label: '复制函数调用', key: 'copyCall' },
    { label: '复制全部', key: 'copyAll' },
    { label: '删除', key: 'delete' },
    { label: '删除全部', key: 'deleteAll' },
    { label: '添加分隔行', key: 'breaker' }
  ]
}

function onMenuSelect(key: string) {
  const row = menuRow.value
  menuShow.value = false
  if (!row) return
  if (key === 'copyCall') copy(row.summary)
  else if (key === 'copyAll') copy(filtered.value.map(t => t.summary).join('\n'))
  else if (key === 'delete') deleteRow(row)
  else if (key === 'deleteAll') clearAll()
  else if (key === 'breaker') {
    store.traces.push({
      instanceNum: -Date.now(),
      pid: '', regName: '', duration: 0, function: '', args: '', result: '',
      summary: 'BREAK', complete: true, cssClass: 'breaker-row', exception: false,
      stackTrace: null, modFunc: null, argsTerm: null, resultTerm: null
    })
  }
}

function rowClassName(row: TraceRow) {
  if (row.cssClass === 'breaker-row') return 'eb-row-breaker'
  if (row.exception) return 'eb-row-exception'
  return ''
}

const columns = computed<DataTableColumns<TraceRow>>(() => [
  { title: '#', key: 'instanceNum', width: 70, sorter: (a, b) => a.instanceNum - b.instanceNum },
  { title: '进程', key: 'pid', width: 130, ellipsis: true },
  { title: '注册名', key: 'regName', width: 110, ellipsis: true },
  { title: '耗时(us)', key: 'duration', width: 100, sorter: (a, b) => a.duration - b.duration, render: r => (r.complete ? String(r.duration) : '…') },
  { title: '函数', key: 'function', width: 230, ellipsis: { tooltip: true } },
  { title: '参数', key: 'args', ellipsis: { tooltip: true } },
  { title: '结果', key: 'result', width: 220, ellipsis: { tooltip: true }, render: r => (r.complete ? r.result : '…') }
])
</script>

<template>
  <div style="display: flex; flex-direction: column; height: 100%">
    <n-space align="center" style="margin-bottom: 10px" :size="8">
      <n-input
        v-model:value="filterText"
        placeholder="过滤跟踪日志（支持 a|b 多条件、!x 排除）"
        class="eb-filter-input"
        clearable
        style="width: 360px"
      />
      <n-tag :bordered="false" size="small">{{ filtered.length }} 条</n-tag>
      <n-tag v-if="store.status.suspended" type="warning" :bordered="false" size="small">跟踪已挂起（过载保护）</n-tag>
      <n-button size="small" @click="clearAll">清空</n-button>
    </n-space>

    <n-data-table
      virtual-scroll
      flex-height
      :columns="columns"
      :data="filtered"
      :row-class-name="rowClassName"
      size="small"
      style="flex: 1; min-height: 0"
      @update:sorter="() => {}"
      :row-props="(row: TraceRow) => ({
        style: 'cursor: pointer',
        onClick: () => openDetail(row),
        onContextmenu: (e: MouseEvent) => openMenu(e, row)
      })"
    />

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

    <!-- 详情：四列布局（调用信息 | 参数 | 结果 | 堆栈跟踪），列可最小化/最大化、分隔条可拖动 -->
    <n-modal v-model:show="detailShow">
      <div class="eb-card" style="width: 94vw; max-width: 1500px; height: 82vh; display: flex; flex-direction: column; overflow: hidden">
        <div style="display: flex; justify-content: flex-end; align-items: center; margin-bottom: 8px">
          <n-button size="small" @click="detailShow = false">关闭</n-button>
        </div>
        <div ref="detailLayoutEl" data-testid="detail-layout" style="flex: 1; min-height: 0; display: flex; position: relative">

          <!-- 第 1 列：调用信息 -->
          <div v-show="detailMaxCol === '' || detailMaxCol === 'info'" class="eb-card" :style="detailColStyle('info')">
            <template v-if="!detailMinCols.info">
              <div class="eb-col-head">
                <span>调用信息</span>
                <n-space :size="2" :wrap="false">
                  <n-button size="tiny" quaternary :title="detailMaxCol === 'info' ? '还原' : '最大化'" @click="detailToggleMax('info')">{{ detailMaxCol === 'info' ? '⤡' : '⤢' }}</n-button>
                  <n-button size="tiny" quaternary title="最小化" @click="detailToggleMin('info')">—</n-button>
                </n-space>
              </div>
              <div class="eb-scroll" style="flex: 1; min-height: 0; font-size: 13px; line-height: 1.7">
                <template v-if="detailRow">
                  <h3 class="eb-card-title" style="margin: 0 0 8px; font-size: 15px; word-break: break-all">{{ detailRow.function }}</h3>
                  <p class="eb-card-sub" style="margin: 0; word-break: break-all">{{ detailRow.summary }}</p>
                </template>
              </div>
            </template>
            <div v-else class="eb-col-min">
              <n-button size="tiny" quaternary title="还原" @click="detailToggleMin('info')">⤢</n-button>
              <span class="eb-col-min-title">调用信息</span>
            </div>
          </div>

          <div
            v-show="detailMaxCol === '' && !detailMinCols.info && !detailMinCols.args"
            class="eb-splitter"
            title="拖动调整宽度"
            @pointerdown="startDetailDrag(0, $event)"
          />

          <!-- 第 2 列：参数 -->
          <div v-show="detailMaxCol === '' || detailMaxCol === 'args'" class="eb-card" :style="detailColStyle('args')">
            <template v-if="!detailMinCols.args">
              <div class="eb-col-head">
                <span>参数</span>
                <n-space :size="2" :wrap="false">
                  <n-button size="tiny" quaternary :title="detailMaxCol === 'args' ? '还原' : '最大化'" @click="detailToggleMax('args')">{{ detailMaxCol === 'args' ? '⤡' : '⤢' }}</n-button>
                  <n-button size="tiny" quaternary title="最小化" @click="detailToggleMin('args')">—</n-button>
                </n-space>
              </div>
              <div style="flex: 1; min-height: 0; display: flex; flex-direction: column; font-size: 13px">
                <!-- 即使只有原始字符串也要走 TermViewer，保留 渲染值/原始数据 页签切换 -->
                <TermViewer v-if="detailRow?.argsTerm || detailRow?.args" :node="detailRow?.argsTerm ?? { v: detailRow?.args ?? '' }" />
                <div v-else class="eb-scroll" style="color: var(--eb-text-secondary)">（无参数）</div>
              </div>
            </template>
            <div v-else class="eb-col-min">
              <n-button size="tiny" quaternary title="还原" @click="detailToggleMin('args')">⤢</n-button>
              <span class="eb-col-min-title">参数</span>
            </div>
          </div>

          <div
            v-show="detailMaxCol === '' && !detailMinCols.args && !detailMinCols.result"
            class="eb-splitter"
            title="拖动调整宽度"
            @pointerdown="startDetailDrag(1, $event)"
          />

          <!-- 第 3 列：结果/异常 -->
          <div v-show="detailMaxCol === '' || detailMaxCol === 'result'" class="eb-card" :style="detailColStyle('result')">
            <template v-if="!detailMinCols.result">
              <div class="eb-col-head">
                <span>{{ detailRow?.exception ? '异常' : '结果' }}</span>
                <n-space :size="2" :wrap="false">
                  <n-button size="tiny" quaternary title="查看详细值" @click="showTerm('详细值', detailRow?.resultTerm)">🔍</n-button>
                  <n-button size="tiny" quaternary :title="detailMaxCol === 'result' ? '还原' : '最大化'" @click="detailToggleMax('result')">{{ detailMaxCol === 'result' ? '⤡' : '⤢' }}</n-button>
                  <n-button size="tiny" quaternary title="最小化" @click="detailToggleMin('result')">—</n-button>
                </n-space>
              </div>
              <div style="flex: 1; min-height: 0; display: flex; flex-direction: column; font-size: 13px">
                <!-- 即使只有原始字符串也要走 TermViewer，保留 渲染值/原始数据 页签切换 -->
                <TermViewer v-if="detailRow?.resultTerm || detailRow?.result" :node="detailRow?.resultTerm ?? { v: detailRow?.result ?? '' }" />
                <div v-else class="eb-scroll" style="color: var(--eb-text-secondary)">（等待返回）</div>
              </div>
            </template>
            <div v-else class="eb-col-min">
              <n-button size="tiny" quaternary title="还原" @click="detailToggleMin('result')">⤢</n-button>
              <span class="eb-col-min-title">{{ detailRow?.exception ? '异常' : '结果' }}</span>
            </div>
          </div>

          <div
            v-show="detailMaxCol === '' && !detailMinCols.result && !detailMinCols.stack"
            class="eb-splitter"
            title="拖动调整宽度"
            @pointerdown="startDetailDrag(2, $event)"
          />

          <!-- 第 4 列：堆栈跟踪 -->
          <div v-show="detailMaxCol === '' || detailMaxCol === 'stack'" class="eb-card" :style="detailColStyle('stack')">
            <template v-if="!detailMinCols.stack">
              <div class="eb-col-head">
                <span>堆栈跟踪</span>
                <n-space :size="2" :wrap="false">
                  <n-button size="tiny" quaternary :title="detailMaxCol === 'stack' ? '还原' : '最大化'" @click="detailToggleMax('stack')">{{ detailMaxCol === 'stack' ? '⤡' : '⤢' }}</n-button>
                  <n-button size="tiny" quaternary title="最小化" @click="detailToggleMin('stack')">—</n-button>
                </n-space>
              </div>
              <div style="flex: 1; min-height: 0; display: flex; flex-direction: column; font-size: 13px">
                <TermViewer v-if="detailRow?.stackTrace" :node="detailRow.stackTrace" />
                <div v-else class="eb-scroll" style="color: var(--eb-text-secondary)">（无堆栈跟踪）</div>
              </div>
            </template>
            <div v-else class="eb-col-min">
              <n-button size="tiny" quaternary title="还原" @click="detailToggleMin('stack')">⤢</n-button>
              <span class="eb-col-min-title">堆栈跟踪</span>
            </div>
          </div>
        </div>
      </div>
    </n-modal>

    <TermModal v-model:show="termShow" :title="termTitle" :node="termNode" />
  </div>
</template>
