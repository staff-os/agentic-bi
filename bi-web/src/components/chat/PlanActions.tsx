import { Button } from '@heroui/react'
import { RotateCcw, SlidersHorizontal, Square } from 'lucide-react'
import { useState } from 'react'
import { api } from '../../lib/api'
import type { TurnStatus } from '../../lib/workspace'
import { BiDialog } from '../ui'

export interface PlanActionContext {
  busy: boolean
  onRestart: () => void
}

export function PlanActions({
  id,
  status,
  actions,
}: {
  id: string
  status: TurnStatus
  actions: PlanActionContext
}) {
  const [pending, setPending] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [options, setOptions] = useState<Awaited<ReturnType<typeof api.planOptions>> | null>(null)
  const [selected, setSelected] = useState<string[]>([])
  const run = async (action: 'stop' | 'edit' | 'repeat' | 'apply') => {
    if (pending) return
    setPending(true)
    setError(null)
    try {
      if (action === 'stop') {
        await api.stopPlan(id)
        return
      }
      if (action === 'edit') {
        const result = await api.planOptions(id)
        setOptions(result)
        setSelected(result.selected.filter((key) => result.choices.some((d) => d.key === key)))
      } else {
        await api.reanalyze(id, action === 'apply' ? selected : undefined)
        setOptions(null)
        actions.onRestart()
      }
    } catch (e) {
      setError((e as Error).message)
    }
    setPending(false)
  }
  const close = () => {
    setError(null)
    setOptions(null)
  }
  const disabled = pending || actions.busy
  return (
    <div className="flex flex-col gap-2 border-t border-separator pt-3">
      {status === 'stopped' && (
        <p className="m-0 text-xs text-muted">分析已停止，已完成的步骤保留在这里。</p>
      )}
      <div className="flex flex-wrap gap-2">
        {status === 'running' ? (
          <Button
            type="button"
            variant="outline"
            size="sm"
            isDisabled={pending}
            onPress={() => void run('stop')}
          >
            <Square className="size-3.5" aria-hidden="true" />
            {pending ? '正在停止…' : '停止分析'}
          </Button>
        ) : (
          <>
            <Button
              type="button"
              variant="outline"
              size="sm"
              isDisabled={disabled}
              onPress={() => void run('edit')}
            >
              <SlidersHorizontal className="size-3.5" aria-hidden="true" />
              调整计划
            </Button>
            <Button
              type="button"
              variant="outline"
              size="sm"
              isDisabled={disabled}
              onPress={() => void run('repeat')}
            >
              <RotateCcw className="size-3.5" aria-hidden="true" />
              重新分析
            </Button>
          </>
        )}
      </div>
      {!options && error && (
        <p role="alert" className="m-0 text-xs text-danger">
          {error}
        </p>
      )}
      {options && (
        <BiDialog
          title="调整分析计划"
          subtitle="保留原问题的指标、时间和筛选条件，在新一轮中分析。"
          onClose={close}
          footer={
            <>
              <Button type="button" size="sm" variant="ghost" onPress={close}>
                取消
              </Button>
              <Button
                type="button"
                size="sm"
                isDisabled={disabled || selected.length > 5}
                onPress={() => void run('apply')}
              >
                应用并重新分析
              </Button>
            </>
          }
        >
          <fieldset className="m-0 min-w-0 border-0 p-0">
            <legend className="mb-2 text-sm font-semibold text-foreground">
              拆解维度{' '}
              <span className="bi-num text-xs font-normal text-muted">
                已选 {selected.length} / 5
              </span>
            </legend>
            <div className="bi-choice-group">
              {options.choices.map((d) => (
                <label key={d.key} className="bi-choice">
                  <input
                    type="checkbox"
                    checked={selected.includes(d.key)}
                    disabled={pending || (selected.length >= 5 && !selected.includes(d.key))}
                    onChange={(e) =>
                      setSelected(
                        e.target.checked
                          ? [...selected, d.key]
                          : selected.filter((key) => key !== d.key),
                      )
                    }
                  />
                  {d.name}
                  {options.choices.some(
                    (other) => other.key !== d.key && other.name === d.name,
                  ) && <span className="mono text-xs text-muted">（{d.key}）</span>}
                </label>
              ))}
            </div>
            <p className="mt-3 mb-0 text-xs leading-relaxed text-muted">
              {options.choices.length === 0 ? '当前没有可用的拆解维度。' : ''}
              不选维度时，只核对指标变化、查找相关事件并汇总结论。
            </p>
          </fieldset>
          {error && (
            <p role="alert" className="mb-0 text-xs text-danger">
              {error}
            </p>
          )}
        </BiDialog>
      )}
    </div>
  )
}
