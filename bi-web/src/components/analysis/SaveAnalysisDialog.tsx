import { Button } from '@heroui/react'
import { useState } from 'react'
import { api } from '../../lib/api'
import type { AnalysisLayout, OpenedAnalysis } from '../../lib/analysis'
import { BiDialog } from '../ui'

/** Saves the analysis: over the opened one (保存) or as a new one (另存为 / first save). */
export function SaveAnalysisDialog({
  mode,
  current,
  layout,
  onSaved,
  onClose,
}: {
  mode: 'save' | 'saveAs'
  current: OpenedAnalysis | null
  layout: AnalysisLayout
  onSaved: (a: OpenedAnalysis) => void
  onClose: () => void
}) {
  const overwrite = mode === 'save' && current !== null && current.editable
  // 另存为 always makes a new analysis; 保存 of a new one is a first save.
  const copy = mode === 'saveAs'
  const [title, setTitle] = useState(
    current ? (overwrite ? current.title : `${current.title} 副本`) : '',
  )
  const [description, setDescription] = useState(current?.description ?? '')
  const [shared, setShared] = useState(overwrite ? current.shared : false)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  const submit = async () => {
    if (!title.trim()) {
      setError('请输入标题')
      return
    }
    setBusy(true)
    setError(null)
    const body = { title: title.trim(), description: description.trim(), layout, shared }
    try {
      const saved =
        overwrite && current
          ? await api.analysis.update(current.id, { ...body, updatedAt: current.updatedAt })
          : await api.analysis.create(body)
      onSaved(saved)
      onClose()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <BiDialog
      title={copy ? '另存为新的分析' : '保存分析'}
      ariaLabel={copy ? '另存为分析' : '保存分析'}
      onClose={onClose}
    >
      <form
        className="flex flex-col gap-4"
        onSubmit={(e) => {
          e.preventDefault()
          void submit()
        }}
      >
        <div className="field flex flex-col gap-1.5">
          <label htmlFor="sa-title" className="text-xs font-medium text-foreground">
            标题
          </label>
          <input
            id="sa-title"
            maxLength={60}
            value={title}
            onChange={(e) => setTitle(e.target.value)}
          />
        </div>
        <div className="field flex flex-col gap-1.5">
          <label htmlFor="sa-desc" className="text-xs font-medium text-foreground">
            说明
          </label>
          <textarea
            id="sa-desc"
            maxLength={500}
            rows={3}
            value={description}
            onChange={(e) => setDescription(e.target.value)}
          />
        </div>
        <label className="check flex cursor-pointer items-start gap-2 rounded-xl bg-surface-secondary/60 p-3 text-xs leading-relaxed text-foreground">
          <input
            type="checkbox"
            className="mt-0.5"
            checked={shared}
            onChange={(e) => setShared(e.target.checked)}
          />
          <span>共享给本租户（其他人按各自的数据权限看到结果，不能修改）</span>
        </label>
        {error && (
          <p className="error m-0" role="alert">
            {error}
          </p>
        )}
        <div className="actions flex justify-end gap-2 border-t border-separator pt-4">
          <Button type="button" variant="ghost" size="sm" onPress={onClose}>
            取消
          </Button>
          <Button type="submit" variant="primary" size="sm" className="primary" isDisabled={busy}>
            保存
          </Button>
        </div>
      </form>
    </BiDialog>
  )
}
