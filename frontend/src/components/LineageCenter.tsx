import { useContext, useEffect, useState } from 'react'
import { api } from '../lib/api'
import {
  impactNames,
  type LineageEntry,
  type LineageTarget,
  type LineageResult,
} from '../lib/impact'
import { LineageAccess } from '../lib/lineageAccess'
import { ImpactGraph } from './ImpactGraph'
import { ImpactPanel } from './ImpactPanel'
import { BiDialog, BiSelect, PageShell, PageHeader } from './ui'

export function LineageButton({
  target,
  name,
  label = '查看血缘',
}: {
  target: LineageTarget
  name: string
  label?: string
}) {
  const allowed = useContext(LineageAccess)
  const [open, setOpen] = useState(false)
  if (!allowed) return null
  return (
    <>
      <button
        type="button"
        className="bi-link-btn"
        aria-label={label + ' · ' + name}
        onClick={() => setOpen(true)}
      >
        {label}
      </button>
      {open && <LineageDialog name={name} target={target} onClose={() => setOpen(false)} />}
    </>
  )
}

/** The lineage of one asset. Only offer it to users who have `LineageAccess`. */
export function LineageDialog({
  target,
  name,
  onClose,
}: {
  target: LineageTarget
  name: string
  onClose: () => void
}) {
  return (
    <BiDialog wide title={'数据血缘 · ' + name} onClose={onClose}>
      <LineageView key={JSON.stringify(target)} target={target} />
    </BiDialog>
  )
}

function LineageView({ target }: { target: LineageTarget }) {
  const [result, setResult] = useState<LineageResult>()
  const [error, setError] = useState('')
  const [revision, setRevision] = useState(0)
  const [draft, setDraft] = useState<number>()
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState('')
  const { kind, key, table, column, widget, version } = target
  useEffect(() => {
    let live = true
    api.impact.trace({ kind, key, table, column, widget, version }).then(
      (data) => {
        if (live) setResult(data)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    return () => {
      live = false
    }
  }, [kind, key, table, column, widget, version, revision])

  async function compare() {
    setBusy(true)
    setNotice('')
    try {
      const view = await api.datasets.get(key)
      if (view.readOnly) setNotice('代码管理的数据集没有平台草稿。')
      else setDraft(view.version)
    } catch (e) {
      setNotice((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <div className="bi-lineage-view">
      <div className="bi-impact-head">
        <span className="muted">
          {kind === 'source' || kind === 'all'
            ? '仅展示已绑定的表列。自定义 SQL 不展开物理来源。'
            : '按当前权限展示已保存的依赖关系，不读取业务数据。'}
        </span>
        <div className="flex flex-wrap gap-2">
          {kind === 'dataset' && (
            <button
              type="button"
              disabled={busy}
              onClick={() => (draft === undefined ? void compare() : setDraft(undefined))}
            >
              {draft === undefined ? '模拟发布草稿' : '返回当前血缘'}
            </button>
          )}
          <button
            type="button"
            disabled={busy || (!result && !error)}
            onClick={() => {
              setResult(undefined)
              setError('')
              setDraft(undefined)
              setNotice('')
              setRevision((n) => n + 1)
            }}
          >
            刷新血缘
          </button>
        </div>
      </div>
      {notice && <p role="status">{notice}</p>}
      {draft !== undefined ? (
        <>
          <p>仅对比已保存草稿和当前版本，试编译不会发布或取数。</p>
          <ImpactPanel key={draft} overview target={{ type: 'dataset', key, version: draft }} />
        </>
      ) : error ? (
        <p role="alert">{error}</p>
      ) : !result ? (
        <p role="status">正在核对引用…</p>
      ) : (
        <>
          {!result.complete && <p role="status">部分依赖未能确认，仅展示已核验的路径。</p>}
          {result.graph.nodes.length ? (
            <ImpactGraph current={result.graph} />
          ) : (
            <p className="muted">当前权限下没有可展示的依赖路径。</p>
          )}
        </>
      )}
    </div>
  )
}

const all: LineageEntry = { kind: 'all', key: 'all', name: '全局概览' }

export function LineageCenter() {
  const [entries, setEntries] = useState<LineageEntry[]>([])
  const [chosen, setChosen] = useState(all)
  const [q, setQ] = useState('')
  const [kind, setKind] = useState('')
  const [error, setError] = useState('')
  const [limit, setLimit] = useState(30)
  const [revision, setRevision] = useState(0)
  useEffect(() => {
    let live = true
    api.impact.catalog().then(
      (list) => {
        if (live) setEntries(list)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    return () => {
      live = false
    }
  }, [revision])
  const matches = entries.filter(
    (e) =>
      (!kind || kind === e.kind) &&
      (e.name + ' ' + e.key).toLowerCase().includes(q.trim().toLowerCase()),
  )
  function item(entry: LineageEntry) {
    return (
      <button
        type="button"
        key={entry.kind + ':' + entry.key}
        aria-pressed={chosen === entry}
        onClick={() => setChosen(entry)}
      >
        <strong>{entry.name}</strong>
        {entry.kind !== 'all' && (
          <span>
            {impactNames[entry.kind] ?? entry.kind} · {entry.key}
          </span>
        )}
      </button>
    )
  }
  return (
    <PageShell className="bi-lineage-page">
      <PageHeader
        title="数据血缘"
        subtitle="从数据源追踪到看板和订阅，或选择一项资产查看它的来源与影响。"
        actions={
          <button
            className="bi-link-btn"
            type="button"
            onClick={() => {
              setChosen(all)
              setError('')
              setEntries([])
              setRevision((n) => n + 1)
            }}
          >
            刷新目录
          </button>
        }
      />
      <div className="bi-lineage-center">
        <section aria-label="血缘资产目录">
          <input
            type="search"
            className="bi-input"
            aria-label="搜索血缘资产"
            placeholder="搜索名称或标识"
            value={q}
            onChange={(e) => {
              setQ(e.target.value)
              setLimit(30)
            }}
          />
          <BiSelect
            aria-label="资产类型"
            value={kind}
            onChange={(e) => {
              setKind(e.target.value)
              setLimit(30)
            }}
          >
            <option value="">全部类型</option>
            {[...new Set(entries.map((e) => e.kind))].map((k) => (
              <option key={k} value={k}>
                {impactNames[k] ?? k}
              </option>
            ))}
          </BiSelect>
          {error && <p role="alert">{error}</p>}
          <div className="bi-lineage-list">
            {item(all)}
            {matches.slice(0, limit).map(item)}
            {matches.length > limit && (
              <button type="button" onClick={() => setLimit((n) => n + 30)}>
                显示更多（剩余 {matches.length - limit} 项）
              </button>
            )}
            {entries.length > 0 && !matches.length && <p role="status">没有匹配的资产</p>}
          </div>
        </section>
        <section className="min-w-0" aria-label="资产血缘">
          <h3>{chosen.name}</h3>
          <LineageView target={chosen} key={revision + ':' + chosen.kind + ':' + chosen.key} />
        </section>
      </div>
    </PageShell>
  )
}
