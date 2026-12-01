import { h, ref } from 'vue'

/**
 * n-data-table 列宽拖拽调整（naive-ui 无内建支持）：
 * - 列宽存 ref，宽变化 → columns computed 重算
 * - 表头渲染 标签 + 右缘拖拽手柄（pointerdown 捕获，rAF 节流更新）
 * - 宽度持久化到 localStorage（按 storageKey 分表）
 * - 横向滚动：外层给 :scroll-x 传 sumWidths(列数组)
 */
export function useColResize(storageKey: string) {
  const widths = ref<Record<string, number>>({
    ...(JSON.parse(localStorage.getItem(storageKey) ?? '{}') as Record<string, number>)
  })

  function w(key: string, def: number): number {
    return widths.value[key] ?? def
  }

  function sumWidths(cols: { width?: number }[]): number {
    return cols.reduce((s, c) => s + (c.width || 0), 0)
  }

  function withResize<T extends { key: string; title: any }>(col: T, defW: number): T & { width: number } {
    const key = col.key
    return {
      ...col,
      width: w(key, defW),
      title: () =>
        h('div', { class: 'eb-th-inner' }, [
          typeof col.title === 'string' ? col.title : (col.title as any)(),
          h('div', {
            class: 'eb-col-resizer',
            title: '拖动调整列宽',
            onPointerdown: (e: PointerEvent) => {
              e.preventDefault()
              e.stopPropagation()
              const startX = e.clientX
              const startW = w(key, defW)
              let pendingW = startW
              let raf = 0
              const move = (ev: PointerEvent) => {
                pendingW = Math.max(40, Math.min(1400, startW + ev.clientX - startX))
                if (raf) return
                raf = requestAnimationFrame(() => {
                  raf = 0
                  widths.value[key] = pendingW
                })
              }
              const up = () => {
                window.removeEventListener('pointermove', move)
                window.removeEventListener('pointerup', up)
                if (raf) {
                  cancelAnimationFrame(raf)
                  raf = 0
                }
                widths.value[key] = pendingW
                localStorage.setItem(storageKey, JSON.stringify(widths.value))
              }
              window.addEventListener('pointermove', move)
              window.addEventListener('pointerup', up)
            }
          })
        ])
    } as any
  }

  return { w, withResize, sumWidths }
}
