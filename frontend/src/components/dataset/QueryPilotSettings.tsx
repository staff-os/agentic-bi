import { Button } from '@heroui/react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { QueryPilots } from '../../lib/business'
import { BiSelect } from '../ui'
import { Field } from '../Field'

export function QueryPilotSettings() {
  const [saved, setSaved] = useState<QueryPilots>()
  const [draft, setDraft] = useState<QueryPilots>()
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const [error, setError] = useState('')
  const [revision, reload] = useState(0)
  useEffect(() => {
    let current = true
    api.business.settings().then(
      (data) => {
        if (current) {
          setSaved(data)
          setDraft(data)
          setError('')
        }
      },
      () => {
        if (current) setError('问数试点设置读取失败')
      },
    )
    return () => {
      current = false
    }
  }, [revision])
  function patch(value: Partial<QueryPilots>) {
    if (draft) setDraft({ ...draft, ...value })
    setMessage('')
  }
  async function save() {
    if (!draft || busy) return
    setBusy(true)
    try {
      const next = await api.business.configure(draft)
      setSaved(next)
      setDraft(next)
      setError('')
      setMessage('本租户设置已生效。之前的对象问数预览需要重新确认。')
    } catch (e) {
      setError(e instanceof Error ? e.message : '保存失败，请重新读取')
    } finally {
      setBusy(false)
    }
  }
  return (
    <details className="rounded-xl border border-divider p-4">
      <summary className="cursor-pointer text-sm font-semibold">问数试点设置</summary>
      {draft && (
        <fieldset disabled={busy} className="mt-4 flex flex-col gap-3">
          <legend className="sr-only">本租户问数能力</legend>
          <Field
            label="多语言召回"
            hint="同时控制组合条件解析。观察模式只核对本地目录。生效后按权限核实成员，区分单条记录和汇总后的筛选。"
          >
            {(id, h) => (
              <BiSelect
                id={id}
                aria-describedby={h}
                value={draft.language}
                onChange={(e) => patch({ language: e.target.value as QueryPilots['language'] })}
              >
                <option value="OFF">关闭</option>
                <option value="SHADOW">观察</option>
                <option value="ACTIVE">生效</option>
              </BiSelect>
            )}
          </Field>
          <Field
            label="对话中的对象问数"
            hint="观察时仅检查目录，不改动回复。生效后，在输入框直接提问，核对归属后再确认取数。手动选择移至「更多 → 高级查询」。"
          >
            {(id, h) => (
              <BiSelect
                id={id}
                aria-describedby={h}
                value={draft.businessChatMode ?? 'OFF'}
                onChange={(e) =>
                  patch({ businessChatMode: e.target.value as QueryPilots['businessChatMode'] })
                }
              >
                <option value="OFF">关闭</option>
                <option value="SHADOW">观察</option>
                <option value="ACTIVE">生效</option>
              </BiSelect>
            )}
          </Field>
          {draft.businessChatMode === 'ACTIVE' && !draft.temporal && (
            <p className="m-0 text-sm text-muted">
              尚未开启历史归属扩展，暂时无法按发生时或指定日期查询。
            </p>
          )}
          <div className="bi-choice-group">
            <label className="bi-choice">
              <input
                type="checkbox"
                checked={draft.multiFact}
                onChange={(e) => patch({ multiFact: e.target.checked })}
              />
              跨数据集多事实分析
            </label>
            <label className="bi-choice">
              <input
                type="checkbox"
                checked={draft.temporal}
                onChange={(e) => patch({ temporal: e.target.checked })}
              />
              历史归属扩展
            </label>
          </div>
          <p className="text-sm text-muted">
            多份事实按历史属性对齐时需同时启用两项。只使用已发布且核验仍有效的关系。关闭扩展保留原有单路径能力。
          </p>
          <div className="bi-inline-row">
            <Button
              size="sm"
              isDisabled={busy || !!error || JSON.stringify(draft) === JSON.stringify(saved)}
              onPress={() => void save()}
            >
              保存试点设置
            </Button>
            <span className="text-xs text-muted">当前修订 {saved?.revision}</span>
          </div>
        </fieldset>
      )}
      {error && (
        <div className="bi-inline-row">
          <p role="alert">{error}</p>
          <Button size="sm" variant="outline" onPress={() => reload((n) => n + 1)}>
            重新读取
          </Button>
        </div>
      )}
      {message && <p role="status">{message}</p>}
    </details>
  )
}
