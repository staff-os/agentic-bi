import { Button } from '@heroui/react'
import { Info } from 'lucide-react'
import { useCallback, useEffect, useState } from 'react'
import { api } from '../lib/api'
import type { Catalog } from '../lib/types'
import {
  draftProblem,
  USAGE_LEVELS,
  usageLevel,
  usagePeriod,
  type UsageLevel,
  type UsageRule,
  type UsageRuleDraft,
} from '../lib/usage'
import { Field } from './Field'
import { PickList } from './PickList'
import { BiDialog, BiSelect, StatusChip } from './ui'

const LINK =
  'link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline disabled:cursor-default disabled:text-muted'

const TONE = { BLOCK: 'danger', WARN: 'warning', NOTE: 'default' } as const

const EMPTY: UsageRuleDraft = {
  text: '',
  metrics: [],
  dimensions: [],
  from: null,
  to: null,
  level: 'NOTE',
}

function RuleDialog({
  rule,
  catalog,
  onClose,
  onSaved,
}: {
  rule: UsageRule | null
  catalog: Catalog
  onClose: () => void
  onSaved: () => void
}) {
  const [draft, setDraft] = useState<UsageRuleDraft>(() =>
    rule
      ? {
          text: rule.text,
          metrics: rule.metrics,
          dimensions: rule.dimensions,
          from: rule.from,
          to: rule.to,
          level: rule.level,
        }
      : EMPTY,
  )
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const set = (part: Partial<UsageRuleDraft>) => setDraft((d) => ({ ...d, ...part }))
  const save = async () => {
    const problem = draftProblem(draft)
    setError(problem)
    if (problem) return
    setBusy(true)
    try {
      await api.usageRules.save(rule?.id ?? null, draft)
      onSaved()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }
  return (
    <BiDialog
      title={rule ? '修改使用说明' : '新增使用说明'}
      subtitle="查询用到任意一个所选指标时显示。同时选了维度时，还要用到其中任意一个。填写日期后，只在取数涉及这段日期时显示。"
      onClose={onClose}
      footer={
        <>
          <Button type="button" variant="ghost" size="sm" onPress={onClose}>
            取消
          </Button>
          <Button
            type="button"
            variant="primary"
            size="sm"
            isDisabled={busy}
            onPress={() => void save()}
          >
            保存
          </Button>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        <Field label="说明内容">
          {(id) => (
            <textarea
              id={id}
              className="bi-input w-full"
              rows={3}
              maxLength={200}
              value={draft.text}
              disabled={busy}
              onChange={(e) => set({ text: e.target.value })}
            />
          )}
        </Field>
        <Field label="级别" hint={USAGE_LEVELS.find((l) => l.value === draft.level)?.effect}>
          {(id, describedBy) => (
            <BiSelect
              id={id}
              aria-describedby={describedBy}
              value={draft.level}
              disabled={busy}
              onChange={(e) => set({ level: e.target.value as UsageLevel })}
            >
              {USAGE_LEVELS.map((l) => (
                <option key={l.value} value={l.value}>
                  {l.label}
                </option>
              ))}
            </BiSelect>
          )}
        </Field>
        <PickList
          label="指标"
          values={draft.metrics}
          options={catalog.metrics}
          onChange={(metrics) => set({ metrics })}
        />
        <PickList
          label="维度"
          values={draft.dimensions}
          options={catalog.dimensions}
          onChange={(dimensions) => set({ dimensions })}
        />
        <div className="bi-form-grid-2">
          <Field label="数据开始日期（可不填）">
            {(id) => (
              <input
                id={id}
                type="date"
                className="bi-input w-full"
                value={draft.from ?? ''}
                disabled={busy}
                onChange={(e) => set({ from: e.target.value || null })}
              />
            )}
          </Field>
          <Field label="数据结束日期（可不填）">
            {(id) => (
              <input
                id={id}
                type="date"
                className="bi-input w-full"
                value={draft.to ?? ''}
                disabled={busy}
                onChange={(e) => set({ to: e.target.value || null })}
              />
            )}
          </Field>
        </div>
        {error && (
          <p role="alert" className="m-0 text-xs text-danger">
            {error}
          </p>
        )}
      </div>
    </BiDialog>
  )
}

/** What the tenant tells the readers of its figures. */
export function UsageRules() {
  const [rules, setRules] = useState<UsageRule[] | null>(null)
  const [catalog, setCatalog] = useState<Catalog | null>(null)
  const [editing, setEditing] = useState<UsageRule | 'new' | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const load = useCallback(
    () => api.usageRules.list().then(setRules, (e: Error) => setError(e.message)),
    [],
  )
  useEffect(() => {
    void load()
    api.catalog().then(setCatalog, (e: Error) => setError(e.message))
  }, [load])

  const remove = async (id: string) => {
    setBusy(true)
    setError(null)
    try {
      await api.usageRules.remove(id)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
      void load()
    }
  }
  const names = (r: UsageRule) =>
    [
      ...r.metrics.map((k) => catalog?.metrics.find((m) => m.key === k)?.name ?? k),
      ...r.dimensions.map((k) => catalog?.dimensions.find((d) => d.key === k)?.name ?? k),
    ].join('、')

  return (
    <section aria-labelledby="usage-rules" className="mt-8 flex flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3
          id="usage-rules"
          className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground"
        >
          <Info className="h-4 w-4 text-accent" aria-hidden="true" />
          <span>使用说明</span>
        </h3>
        <Button
          type="button"
          variant="secondary"
          size="sm"
          isDisabled={!catalog}
          onPress={() => setEditing('new')}
        >
          新增说明
        </Button>
      </div>
      {error && (
        <p role="alert" className="m-0 text-xs text-danger">
          {error}
        </p>
      )}
      {rules?.length === 0 && (
        <p className="m-0 rounded-xl border border-separator bg-surface px-4 py-3 text-xs text-muted">
          还没有使用说明。可以登记数据不完整的时段，或某个指标不支持的看法。
        </p>
      )}
      {rules && rules.length > 0 && (
        <div className="bi-table-wrap">
          <table className="bi-table" aria-label="使用说明">
            <thead>
              <tr>
                <th scope="col">说明</th>
                <th scope="col">级别</th>
                <th scope="col">适用对象</th>
                <th scope="col">数据日期</th>
                <th scope="col">更新人</th>
                <th scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              {rules.map((r) => (
                <tr key={r.id}>
                  <td className="text-xs font-medium text-foreground">{r.text}</td>
                  <td>
                    <StatusChip color={TONE[r.level]}>{usageLevel(r.level)}</StatusChip>
                  </td>
                  <td className="text-xs text-muted">{names(r)}</td>
                  <td className="bi-num text-xs text-muted">{usagePeriod(r)}</td>
                  <td className="text-xs">{r.updatedBy}</td>
                  <td>
                    <span className="flex gap-3 whitespace-nowrap">
                      <button
                        type="button"
                        className={LINK}
                        disabled={busy || !catalog}
                        aria-label={`修改说明「${r.text}」`}
                        onClick={() => setEditing(r)}
                      >
                        修改
                      </button>
                      <button
                        type="button"
                        className={LINK}
                        disabled={busy}
                        aria-label={`删除说明「${r.text}」`}
                        onClick={() => void remove(r.id)}
                      >
                        删除
                      </button>
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {editing && catalog && (
        <RuleDialog
          key={editing === 'new' ? 'new' : editing.id}
          rule={editing === 'new' ? null : editing}
          catalog={catalog}
          onClose={() => setEditing(null)}
          onSaved={() => {
            setEditing(null)
            void load()
          }}
        />
      )}
    </section>
  )
}
