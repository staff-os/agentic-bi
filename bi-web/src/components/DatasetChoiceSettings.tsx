import { Alert, Button } from '@heroui/react'
import { Database } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../lib/api'
import { choiceSummary, type ChoiceView } from '../lib/datasetChoice'
import { formatTime } from '../lib/datasource'
import { modes, type Mode } from '../lib/hints'
import { Field } from './Field'
import { BiSelect } from './ui'

const descriptions: Record<Mode, string> = {
  OFF: '不判断。问题说不清要用哪份数据时，由用户补充或用 @ 指定。',
  SHADOW: '只在后台统计会选哪份数据，问数结果不变。',
  ACTIVE: '只有一份数据能完整回答时直接使用并注明，有几份都能回答时请用户选择。',
}

/** Whether the assistant picks a dataset when the question names none. */
export function DatasetChoiceSettings() {
  const [view, setView] = useState<ChoiceView | null>(null)
  const [mode, setMode] = useState<Mode>('SHADOW')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const show = (v: ChoiceView) => {
    setView(v)
    setMode(v.mode)
  }
  useEffect(() => {
    api.datasetChoice.get().then(show, (e: Error) => setError(e.message))
  }, [])
  const apply = async (current: ChoiceView) => {
    setBusy(true)
    setError(null)
    try {
      show(await api.datasetChoice.change(current.revision, mode))
    } catch (e) {
      setError((e as Error).message)
      await api.datasetChoice.get().then(show, () => undefined)
    } finally {
      setBusy(false)
    }
  }
  return (
    <section aria-labelledby="dataset-choice" className="mt-8 flex flex-col gap-3">
      <h3
        id="dataset-choice"
        className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground"
      >
        <Database className="h-4 w-4 text-accent" aria-hidden="true" />
        <span>自动选数据集</span>
      </h3>
      {error && (
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {view && (
        <div className="flex flex-col gap-3 rounded-xl border border-separator bg-surface px-4 py-3 text-sm">
          <p className="m-0 text-xs text-muted">
            当前：{modes[view.mode]}。
            {view.actor && view.changedAt
              ? `${view.actor} 于 ${formatTime(view.changedAt)} 更新`
              : '沿用部署默认模式'}
          </p>
          {view.canManage ? (
            <div className="flex flex-wrap items-start gap-3">
              <div className="w-full sm:max-w-sm">
                <Field label="选数据集模式" hint={descriptions[mode]}>
                  {(id, desc) => (
                    <BiSelect
                      id={id}
                      aria-describedby={desc}
                      value={mode}
                      disabled={busy}
                      onChange={(e) => setMode(e.target.value as Mode)}
                    >
                      {(['OFF', 'SHADOW', 'ACTIVE'] as const).map((key) => (
                        <option key={key} value={key}>
                          {modes[key]}
                        </option>
                      ))}
                    </BiSelect>
                  )}
                </Field>
              </div>
              <Button
                className="mt-5"
                variant="primary"
                size="sm"
                isDisabled={busy || mode === view.mode}
                onPress={() => void apply(view)}
              >
                应用
              </Button>
            </div>
          ) : (
            <p className="m-0 text-muted">{descriptions[view.mode]} 模式由租户管理员调整。</p>
          )}
          <div className="border-t border-separator pt-3 text-xs text-muted">
            <p className="m-0 font-medium">近 30 天</p>
            {view.counts.length === 0 ? (
              <p className="mt-1 mb-0">还没有记录。</p>
            ) : (
              <ul className="bi-num mt-1 mb-0 list-none p-0">
                {view.counts.map((c) => (
                  <li key={c.mode}>
                    {modes[c.mode]}：{choiceSummary(c)}
                  </li>
                ))}
              </ul>
            )}
          </div>
        </div>
      )}
    </section>
  )
}
