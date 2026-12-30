import { Button } from '@heroui/react'
import { ArrowRight, Search } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import type { Options } from '../../lib/dataset'
import {
  issue,
  limitTables,
  type ModelingPlan,
  type PlanCatalog,
  type PlanRequest,
} from '../../lib/modelingPlans'
import { Field } from '../Field'
import { BiSelect } from '../ui'

type SetupProps = {
  options: Options
  initialSource: string
  busy: boolean
  start: (job: () => Promise<ModelingPlan>) => void
}

export function PlanSetup({ options, initialSource, busy, start }: SetupProps) {
  const sources = options.dataSources
  const [source, setSource] = useState(
    sources.find((s) => s.key === initialSource)?.key ?? sources[0]?.key ?? '',
  )
  const [version, reload] = useState(0)
  if (!sources.length) return <p className="empty">请先接入数据源并同步表目录。</p>
  return (
    <div className="bi-plan-card">
      <div className="bi-plan-row">
        <h3>选择分析范围</h3>
        <Button size="sm" variant="ghost" isDisabled={busy} onPress={() => reload((v) => v + 1)}>
          重新读取目录
        </Button>
      </div>
      <Field label="数据源">
        {(id) => (
          <BiSelect
            id={id}
            value={source}
            disabled={busy}
            onChange={(e) => setSource(e.target.value)}
          >
            {sources.map((s) => (
              <option key={s.key} value={s.key}>
                {s.name} · {s.key}
              </option>
            ))}
          </BiSelect>
        )}
      </Field>
      <ReadCatalog key={source + ':' + version} source={source} busy={busy} start={start} />
    </div>
  )
}

type CatalogProps = Pick<SetupProps, 'busy' | 'start'> & { source: string }

function ReadCatalog(props: CatalogProps) {
  const [catalog, setCatalog] = useState<PlanCatalog>()
  const [error, setError] = useState('')
  useEffect(() => {
    const controller = new AbortController()
    api.modeling.catalog(props.source, controller.signal).then(
      (c) => {
        if (!controller.signal.aborted) setCatalog(c)
      },
      (e: Error) => {
        if (!controller.signal.aborted) setError(e.message)
      },
    )
    return () => controller.abort()
  }, [props.source])
  if (error)
    return (
      <p role="alert" className="bi-plan-error">
        {error}
      </p>
    )
  if (!catalog) return <p role="status">正在读取已同步目录…</p>
  if (!catalog.tables.length)
    return <p className="empty">没有可分析的表，请先在数据源中同步目录。</p>
  return <SetupForm catalog={catalog} {...props} />
}

function SetupForm({ source, catalog, busy, start }: CatalogProps & { catalog: PlanCatalog }) {
  const [domain, setDomain] = useState(catalog.domains[0]?.key ?? '')
  const [probe, setProbe] = useState(false)
  const [all, setAll] = useState(!catalog.truncated && catalog.tables.length <= catalog.maxTables)
  const [tables, setTables] = useState<string[]>([])
  const [references, setReferences] = useState<string[]>([])
  const [seconds, setSeconds] = useState('60')
  const [goals, setGoals] = useState('')
  const last = useRef<{ body: string; id: string } | null>(null)
  const limit = limitTables(catalog, probe)
  const refs = catalog.references?.filter((r) => r.domain === domain) ?? []
  const payload: PlanRequest = {
    dataSource: source,
    domain,
    revision: catalog.revision,
    probe,
    budgetSeconds: Number(seconds),
    goals: goals
      .split(/\r?\n/)
      .map((g) => g.trim())
      .filter(Boolean),
    references,
    tables: all ? [] : tables,
  }
  const warning = issue(catalog, payload, all)
  const count = all ? catalog.tables.length : tables.length
  function submit() {
    if (busy || warning) return
    // 请求超时后相同输入复用请求号，改变范围或配置才重新生成。
    const body = JSON.stringify(payload)
    if (last.current?.body !== body)
      last.current = { body, id: crypto.getRandomValues(new Uint32Array(4)).join('_') }
    const id = last.current.id
    start(() => api.modeling.start(payload, id))
  }
  return (
    <form
      className="bi-plan-form"
      aria-label="分析已同步的表"
      onSubmit={(e) => {
        e.preventDefault()
        submit()
      }}
    >
      <fieldset disabled={busy}>
        <legend>分析方式</legend>
        <div className="bi-form-grid-2">
          <Field label="业务域">
            {(id) => (
              <BiSelect
                id={id}
                value={domain}
                onChange={(e) => {
                  setDomain(e.target.value)
                  setReferences([])
                }}
              >
                {catalog.domains.map((d) => (
                  <option value={d.key} key={d.key}>
                    {d.name}
                  </option>
                ))}
              </BiSelect>
            )}
          </Field>
          <Field label="时间预算（秒）" hint="每次运行 5–120 秒">
            {(id, hint) => (
              <input
                id={id}
                aria-describedby={hint}
                type="number"
                min={5}
                max={120}
                required
                value={seconds}
                className="bi-input bi-num"
                onChange={(e) => setSeconds(e.target.value)}
              />
            )}
          </Field>
        </div>
        <div className="bi-choice-group" role="radiogroup" aria-label="扫描模式">
          <label className="bi-choice">
            <input
              type="radio"
              name="plan-mode"
              checked={!probe}
              onChange={() => setProbe(false)}
            />
            只读目录
          </label>
          <label className="bi-choice">
            <input type="radio" name="plan-mode" checked={probe} onChange={() => setProbe(true)} />
            有限验键
          </label>
        </div>
        <p className="bi-plan-note">
          {probe
            ? '允许对所选表进行有限的键检查。未检查的关系仍需核实。'
            : '仅分析已同步的结构与说明，不读取业务行。'}
          本次最多 <span className="bi-num">{limit}</span> 张表。
        </p>
      </fieldset>
      <fieldset disabled={busy}>
        <legend>选择表</legend>
        <div className="bi-choice-group" role="radiogroup" aria-label="表范围">
          <label className="bi-choice">
            <input
              type="radio"
              name="plan-range"
              disabled={catalog.truncated}
              checked={all}
              onChange={() => setAll(true)}
            />
            全部已同步表（{catalog.tables.length}）
          </label>
          <label className="bi-choice">
            <input type="radio" name="plan-range" checked={!all} onChange={() => setAll(false)} />
            指定表
          </label>
        </div>
        {catalog.truncated && (
          <p className="bi-plan-note">目录同步时已截断。只能在已同步的部分中明确选择表。</p>
        )}
        {!all && <TableRange catalog={catalog} selected={tables} change={setTables} />}
      </fieldset>
      <details>
        <summary>业务目标{refs.length ? '与已发布口径' : ''}（可选）</summary>
        <fieldset disabled={busy}>
          <legend className="sr-only">业务目标</legend>
          <Field
            label="希望回答的问题"
            hint="每行一个目标，最多 8 行，每行 80 字。请勿输入敏感内容。"
          >
            {(id, hint) => (
              <textarea
                id={id}
                aria-describedby={hint}
                className="bi-input"
                rows={3}
                placeholder="如按区域查看每月的支付金额"
                value={goals}
                onChange={(e) => setGoals(e.target.value)}
              />
            )}
          </Field>
          {refs.length > 0 && (
            <>
              <h4>
                引用已发布口径 · <span className="bi-num">{references.length}/8</span>
              </h4>
              <p className="bi-plan-note">用于排列候选和核对差异，不会修改已发布指标。</p>
              <div className="bi-choice-group bi-plan-tables" role="group" aria-label="引用口径">
                {refs.map((r) => (
                  <label className="bi-choice" key={r.key}>
                    <input
                      type="checkbox"
                      checked={references.includes(r.key)}
                      disabled={references.length >= 8 && !references.includes(r.key)}
                      onChange={(e) =>
                        setReferences(
                          e.target.checked
                            ? [...references, r.key]
                            : references.filter((k) => k !== r.key),
                        )
                      }
                    />
                    {r.name} · {r.key}
                  </label>
                ))}
              </div>
            </>
          )}
        </fieldset>
      </details>
      <div className="bi-plan-row bi-plan-actions">
        <span role="status" className="bi-plan-note bi-num">
          {warning || '已选择 ' + count + ' 张表，仅生成候选建议'}
        </span>
        <Button size="sm" type="submit" variant="primary" isDisabled={busy || !!warning}>
          开始分析 <ArrowRight size={15} aria-hidden="true" />
        </Button>
      </div>
    </form>
  )
}

function TableRange({
  catalog,
  selected,
  change,
}: {
  catalog: PlanCatalog
  selected: string[]
  change: (values: string[]) => void
}) {
  const [q, setQ] = useState('')
  const [shown, setShown] = useState(60)
  const filtered = catalog.tables.filter((t) => t.toLowerCase().includes(q.trim().toLowerCase()))
  const selection = new Set(selected)
  return (
    <>
      <div className="bi-plan-row">
        <div className="relative min-w-0 flex-1">
          <Search
            size={14}
            aria-hidden="true"
            className="absolute top-1/2 left-3 -translate-y-1/2 text-muted"
          />
          <input
            type="search"
            aria-label="搜索已同步表"
            className="bi-input bi-input-sm w-full pl-9"
            placeholder="搜索表或模式名"
            value={q}
            onChange={(e) => {
              setQ(e.target.value)
              setShown(60)
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter') e.preventDefault()
            }}
          />
        </div>
        <div className="bi-choice-group">
          <button
            type="button"
            className="link bi-num"
            disabled={!filtered.length}
            onClick={() => change([...new Set([...selected, ...filtered])])}
          >
            选中匹配的 {filtered.length} 张表
          </button>
          <button
            type="button"
            className="link"
            disabled={!selected.length}
            onClick={() => change([])}
          >
            清空选择
          </button>
        </div>
      </div>
      <div className="bi-choice-group bi-plan-tables" role="group" aria-label="指定分析表">
        {filtered.slice(0, shown).map((table) => (
          <label className="bi-choice" key={table}>
            <input
              type="checkbox"
              checked={selection.has(table)}
              onChange={(e) =>
                change(
                  e.target.checked ? [...selected, table] : selected.filter((k) => k !== table),
                )
              }
            />
            <span className="mono">{table}</span>
          </label>
        ))}
        {filtered.length === 0 && <span>没有匹配的表</span>}
        {shown < filtered.length && (
          <button className="link" type="button" onClick={() => setShown(shown + 60)}>
            查看更多表
          </button>
        )}
      </div>
      <p className="bi-plan-note bi-num">已选 {selected.length} 张表，切换搜索条件会保留选择。</p>
    </>
  )
}
