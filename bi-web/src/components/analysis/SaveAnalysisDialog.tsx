import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import type { AnalysisLayout, OpenedAnalysis } from '../../lib/analysis'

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
  const ref = useRef<HTMLDialogElement>(null)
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

  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])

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
      ref.current?.close()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <dialog
      ref={ref}
      className="publish-dialog"
      aria-label={copy ? '另存为分析' : '保存分析'}
      onClose={onClose}
    >
      <h3>{copy ? '另存为新的分析' : '保存分析'}</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          void submit()
        }}
      >
        <div className="field">
          <label htmlFor="sa-title">标题</label>
          <input
            id="sa-title"
            maxLength={60}
            value={title}
            onChange={(e) => setTitle(e.target.value)}
          />
        </div>
        <div className="field">
          <label htmlFor="sa-desc">说明</label>
          <textarea
            id="sa-desc"
            maxLength={500}
            rows={3}
            value={description}
            onChange={(e) => setDescription(e.target.value)}
          />
        </div>
        <label className="check">
          <input type="checkbox" checked={shared} onChange={(e) => setShared(e.target.checked)} />
          共享给本租户（其他人按各自的数据权限看到结果，不能修改）
        </label>
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <div className="actions">
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
          <button type="submit" className="primary" disabled={busy}>
            保存
          </button>
        </div>
      </form>
    </dialog>
  )
}
