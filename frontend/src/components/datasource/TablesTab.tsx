import {
  ChevronDown,
  ChevronRight,
  Database,
  Eye,
  Layers,
  Table2,
  Search,
  Plus,
  KeyRound,
} from 'lucide-react'
import { useEffect, useMemo, useState, useRef } from 'react'
import { api } from '../../lib/api'
import type { TableMeta, TablePreview, TableSummary } from '../../lib/datasource'
import { LineageButton } from '../LineageCenter'
import type { TableFocus } from './ColumnFinder'
import {
  buildTableTree,
  initialExpandedGroups,
  tableKey,
  type TableGroupMode,
  type TableTypeFilter,
} from '../../lib/tableTree'
import { HighlightText } from '../dataset/TableTreePicker'

export function TablesTab({
  sourceKey,
  tables,
  focus,
  onOpen,
  onModel,
}: {
  sourceKey: string
  tables: TableSummary[]
  focus: TableFocus | null
  onOpen: (target: TableFocus) => void
  onModel?: (table: string) => void
}) {
  const [directoryOpen, setDirectoryOpen] = useState(false)
  const [q, setQ] = useState('')
  const [typeFilter, setTypeFilter] = useState<TableTypeFilter>('ALL')
  const [groupMode, setGroupMode] = useState<TableGroupMode>('auto')
  const [expandedOverrides, setExpandedOverrides] = useState<Record<string, boolean>>({})
  const tree = useMemo(
    () => buildTableTree(tables, { query: q, typeFilter, groupMode }),
    [tables, q, typeFilter, groupMode],
  )
  const selected =
    tree.groups
      .flatMap((group) => group.tables)
      .find((t) => t.name === focus?.name && t.schema === focus.schema) ?? tree.groups[0]?.tables[0]
  const defaultExpanded = useMemo(() => {
    const open = initialExpandedGroups(tree.groups, '')
    const group = selected && tree.groups.find((g) => g.tables.includes(selected))
    if (group) open.add(group.id)
    return open
  }, [tree.groups, selected])
  const searching = q.trim().length > 0
  const isGroupOpen = (groupId: string) =>
    searching ? true : (expandedOverrides[groupId] ?? defaultExpanded.has(groupId))
  const allExpanded = tree.groups.length > 0 && tree.groups.every((g) => isGroupOpen(g.id))
  const showTypeFilter = tree.hasViews && tree.hasTables
  const isFiltered = searching || typeFilter !== 'ALL'

  if (!tables.length) {
    return (
      <p className="empty">
        尚未同步到任何表。请点击「同步元数据」，或检查账号是否有读取表结构的权限。
      </p>
    )
  }
  return (
    <div className="tables-layout">
      <button
        type="button"
        className="bi-ds-directory"
        aria-controls="ds-directory"
        aria-expanded={directoryOpen}
        onClick={() => setDirectoryOpen(!directoryOpen)}
      >
        <Database size={15} />
        表目录 · {tables.length} 张
        {directoryOpen ? <ChevronDown size={15} /> : <ChevronRight size={15} />}
      </button>
      <div id="ds-directory" className="table-list">
        <h3>表目录</h3>
        <div className="bi-ds-search">
          <Search size={16} aria-hidden="true" />
          <input
            type="search"
            aria-label="搜索表"
            placeholder="表名、Schema 或注释"
            value={q}
            onChange={(e) => setQ(e.target.value)}
          />
        </div>
        <div className="bi-ds-tree-bar">
          <span className="bi-tree-count bi-num">
            {isFiltered
              ? `匹配 ${tree.matchedCount} / ${tree.totalCount}`
              : `共 ${tree.totalCount} 张`}
          </span>
          <div className="bi-tree-bar-controls">
            {showTypeFilter && (
              <div className="bi-tree-segmented" role="group" aria-label="按对象类型筛选">
                {(
                  [
                    ['ALL', '全部'],
                    ['TABLE', '表'],
                    ['VIEW', '视图'],
                  ] as const
                ).map(([value, label]) => (
                  <button
                    key={value}
                    type="button"
                    className={`bi-tree-seg-btn${typeFilter === value ? ' active' : ''}`}
                    aria-pressed={typeFilter === value}
                    onClick={() => setTypeFilter(value)}
                  >
                    {label}
                  </button>
                ))}
              </div>
            )}
            {tree.canSwitchMode && (
              <div className="bi-tree-segmented" role="group" aria-label="分组方式">
                <button
                  type="button"
                  className={`bi-tree-seg-btn${tree.mode === 'schema' ? ' active' : ''}`}
                  aria-pressed={tree.mode === 'schema'}
                  onClick={() => {
                    setGroupMode('schema')
                    setExpandedOverrides({})
                  }}
                >
                  Schema
                </button>
                <button
                  type="button"
                  className={`bi-tree-seg-btn${tree.mode === 'layer' ? ' active' : ''}`}
                  aria-pressed={tree.mode === 'layer'}
                  onClick={() => {
                    setGroupMode('layer')
                    setExpandedOverrides({})
                  }}
                >
                  分层
                </button>
              </div>
            )}
            {tree.groups.length > 1 && !searching && (
              <button
                type="button"
                className="bi-tree-text-btn"
                onClick={() => {
                  const target = !allExpanded
                  const next: Record<string, boolean> = {}
                  for (const g of tree.groups) next[g.id] = target
                  setExpandedOverrides(next)
                }}
              >
                {allExpanded ? '收起' : '展开'}
              </button>
            )}
          </div>
        </div>

        <ul aria-label="表" className="bi-ds-tree">
          {tree.groups.map((group) => {
            const isOpen = isGroupOpen(group.id)
            return (
              <li key={group.id} className="bi-ds-tree-group">
                <button
                  type="button"
                  className="bi-tree-group-btn"
                  aria-expanded={isOpen}
                  onClick={() => setExpandedOverrides((prev) => ({ ...prev, [group.id]: !isOpen }))}
                >
                  <span className="bi-tree-chevron" aria-hidden="true">
                    {isOpen ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
                  </span>
                  <span className="bi-tree-group-icon" aria-hidden="true">
                    {group.kind === 'schema' ? <Database size={13} /> : <Layers size={13} />}
                  </span>
                  <span className={`bi-tree-group-label${group.kind === 'schema' ? ' mono' : ''}`}>
                    {group.label}
                  </span>
                  <span className="bi-tree-group-count bi-num">{group.tables.length}</span>
                </button>
                {isOpen && (
                  <ul className="bi-tree-list">
                    {group.tables.map((t) => (
                      <li key={tableKey(t)}>
                        <button
                          type="button"
                          className="bi-ds-tree-item"
                          aria-current={selected?.name === t.name && selected.schema === t.schema}
                          onClick={() => {
                            onOpen(t)
                            setDirectoryOpen(false)
                          }}
                        >
                          <span className="bi-tree-item-icon" aria-hidden="true">
                            {t.type === 'VIEW' ? <Eye size={13} /> : <Table2 size={13} />}
                          </span>
                          <span className="bi-tree-item-main">
                            <span className="bi-tree-item-top">
                              <span className="bi-tree-name mono">
                                <HighlightText text={t.name} query={q} />
                              </span>
                              {t.type === 'VIEW' && <span className="bi-tree-badge">视图</span>}
                            </span>
                            <span className="bi-tree-remarks muted">
                              {t.remarks ? (
                                <HighlightText text={t.remarks} query={q} />
                              ) : (
                                t.schema || 'default'
                              )}
                            </span>
                          </span>
                          <span className="bi-tree-cols bi-num">{t.columnCount}</span>
                        </button>
                      </li>
                    ))}
                  </ul>
                )}
              </li>
            )
          })}
        </ul>
      </div>
      {selected ? (
        <TableDetail
          key={JSON.stringify([selected.schema, selected.name])}
          sourceKey={sourceKey}
          table={selected}
          column={
            focus?.schema === selected.schema && focus.name === selected.name
              ? focus.column
              : undefined
          }
          onModel={onModel}
        />
      ) : (
        <p className="muted p-5">没有匹配的表。</p>
      )}
    </div>
  )
}

export function TableDetail({
  sourceKey,
  table,
  column,
  onModel,
}: {
  sourceKey: string
  table: TableSummary
  column?: string
  onModel?: (table: string) => void
}) {
  const [selected, setSelected] = useState<TableMeta | null>(null)
  const [preview, setPreview] = useState<TablePreview | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [loadingPreview, setLoadingPreview] = useState(false)
  const match = useRef<HTMLTableRowElement>(null)
  useEffect(() => {
    match.current?.scrollIntoView({ block: 'nearest' })
  }, [column, selected])
  const { schema, name } = table
  useEffect(() => {
    let active = true
    api.dataSources.table(sourceKey, schema, name).then(
      (data) => {
        if (active) setSelected(data)
      },
      (e: Error) => {
        if (active) setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [sourceKey, schema, name])
  const loadPreview = async () => {
    setLoadingPreview(true)
    setError(null)
    setPreview(null)
    try {
      setPreview(await api.dataSources.preview(sourceKey, schema, name))
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setLoadingPreview(false)
    }
  }
  return (
    <div className="table-detail">
      {error && <p role="alert">{error}</p>}
      {!selected && !error && <p role="status">正在读取字段…</p>}
      {selected && (
        <>
          <div className="bi-ds-between bi-ds-table-head">
            <div>
              <h3 className="mono">{selected.name}</h3>
              <p className="muted">
                {selected.schema && selected.schema + ' · '}
                {selected.remarks && selected.remarks + ' · '}
                {selected.columns.length} 个字段
              </p>
            </div>
            <div className="actions">
              <LineageButton
                name={selected.name}
                label="表血缘"
                target={{ kind: 'source', key: sourceKey, table: selected.name }}
              />
              <button type="button" disabled={loadingPreview} onClick={() => void loadPreview()}>
                <Eye size={14} />
                {loadingPreview ? '加载中…' : '预览数据'}
              </button>
              {onModel && (
                <button type="button" onClick={() => onModel(selected.name)}>
                  <Plus size={14} />
                  新建数据集
                </button>
              )}
            </div>
          </div>
          {preview && (
            <div className="preview">
              <p className="muted">
                前 {preview.rows.length} 行（最多 50 行，预览会记录在操作记录中）
              </p>
              {preview.masked.length > 0 && (
                <p className="note">
                  已脱敏：{preview.masked.join('、')}（敏感级别高于你的权限，与查询时的规则一致）
                </p>
              )}
              <div className="scroll">
                <table aria-label="数据预览" className="grid">
                  <thead>
                    <tr>
                      {preview.columns.map((c) => (
                        <th scope="col" key={c}>
                          {c}
                        </th>
                      ))}
                    </tr>
                  </thead>
                  <tbody>
                    {preview.rows.map((row, i) => (
                      <tr key={i}>
                        {row.map((v, j) => (
                          <td key={j}>
                            {v === null ? <span className="muted">NULL</span> : String(v)}
                          </td>
                        ))}
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}

          <div className="scroll">
            <table aria-label="字段" className="grid">
              <thead>
                <tr>
                  <th scope="col">字段</th>
                  <th scope="col">类型</th>
                  <th scope="col">可空</th>
                  <th scope="col">注释</th>
                  <th scope="col">影响分析</th>
                </tr>
              </thead>
              <tbody>
                {selected.columns.map((c) => (
                  <tr
                    key={c.name}
                    className={c.name === column ? 'bi-ds-match' : undefined}
                    ref={c.name === column ? match : undefined}
                  >
                    <td className="mono">
                      {c.name}
                      {c.primaryKey && (
                        <span className="bi-ds-key" title="主键">
                          <KeyRound size={14} aria-label="主键" />
                        </span>
                      )}
                    </td>
                    <td className="mono">{c.dataType}</td>
                    <td>{c.nullable ? '是' : '否'}</td>
                    <td>{c.remarks ?? ''}</td>
                    <td>
                      {' '}
                      <LineageButton
                        name={c.name}
                        label="列影响"
                        target={{
                          kind: 'source',
                          key: sourceKey,
                          table: selected.name,
                          column: c.name,
                        }}
                      />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
    </div>
  )
}
