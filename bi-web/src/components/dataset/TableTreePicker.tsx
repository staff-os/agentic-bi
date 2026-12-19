import {
  ChevronDown,
  ChevronRight,
  Database,
  Eye,
  KeyRound,
  Layers,
  RefreshCw,
  Table2,
} from 'lucide-react'
import { useEffect, useMemo, useState } from 'react'
import { api } from '../../lib/api'
import type { TableMeta, TableSummary } from '../../lib/datasource'
import {
  buildTableTree,
  initialExpandedGroups,
  splitHighlight,
  tableKey,
  type TableGroupMode,
  type TableTypeFilter,
} from '../../lib/tableTree'

export function HighlightText({ text, query }: { text: string; query: string }) {
  const segments = splitHighlight(text, query)
  if (segments.length === 1 && !segments[0]?.match) return <>{text}</>
  return (
    <>
      {segments.map((seg, i) =>
        seg.match ? (
          <mark key={i} className="bi-tree-mark">
            {seg.text}
          </mark>
        ) : (
          <span key={i}>{seg.text}</span>
        ),
      )}
    </>
  )
}

interface Props {
  dataSourceKey: string
  tables: TableSummary[]
  query: string
  onClearQuery: () => void
  selectedTable: string
  selectedSchema: string | null
  onSelect: (table: TableSummary) => void
}

/**
 * Two-pane base-table picker: collapsible schema/layer tree on the left,
 * instant column structure quick-preview on the right.
 */
export function TableTreePicker({
  dataSourceKey,
  tables,
  query,
  onClearQuery,
  selectedTable,
  selectedSchema,
  onSelect,
}: Props) {
  const [typeFilter, setTypeFilter] = useState<TableTypeFilter>('ALL')
  const [groupMode, setGroupMode] = useState<TableGroupMode>('auto')
  const [expandedOverrides, setExpandedOverrides] = useState<Record<string, boolean>>({})
  const [metaById, setMetaById] = useState<Record<string, TableMeta>>({})
  const [errorById, setErrorById] = useState<Record<string, string>>({})

  const tree = useMemo(
    () => buildTableTree(tables, { query, typeFilter, groupMode }),
    [tables, query, typeFilter, groupMode],
  )

  const defaultExpanded = useMemo(
    () => initialExpandedGroups(tree.groups, selectedTable),
    [tree.groups, selectedTable],
  )

  const searching = query.trim().length > 0

  const isGroupOpen = (groupId: string) =>
    searching ? true : (expandedOverrides[groupId] ?? defaultExpanded.has(groupId))

  const allExpanded = tree.groups.length > 0 && tree.groups.every((g) => isGroupOpen(g.id))

  const toggleGroup = (groupId: string) => {
    const next = !isGroupOpen(groupId)
    setExpandedOverrides((prev) => ({ ...prev, [groupId]: next }))
  }

  const toggleAllGroups = () => {
    const target = !allExpanded
    const next: Record<string, boolean> = {}
    for (const g of tree.groups) {
      next[g.id] = target
    }
    setExpandedOverrides(next)
  }

  const switchGroupMode = (nextMode: TableGroupMode) => {
    setGroupMode(nextMode)
    setExpandedOverrides({})
  }

  const selectedSummary = useMemo(() => {
    if (!selectedTable) return null
    if (selectedSchema !== null) {
      const exact = tables.find((t) => t.schema === selectedSchema && t.name === selectedTable)
      if (exact) return exact
    }
    return tables.find((t) => t.name === selectedTable) ?? null
  }, [tables, selectedTable, selectedSchema])

  const selectedVisible = useMemo(() => {
    if (!selectedSummary) return true
    const id = tableKey(selectedSummary)
    return tree.groups.some((g) => g.tables.some((t) => tableKey(t) === id))
  }, [selectedSummary, tree.groups])

  const selectedId = selectedSummary ? `${dataSourceKey}:${tableKey(selectedSummary)}` : null
  const previewMeta = selectedId ? (metaById[selectedId] ?? null) : null
  const previewError = selectedId ? (errorById[selectedId] ?? null) : null
  const previewLoading = Boolean(selectedSummary && !previewMeta && !previewError)

  useEffect(() => {
    if (!selectedSummary || !selectedId || metaById[selectedId] || errorById[selectedId]) return
    let live = true
    api.dataSources.table(dataSourceKey, selectedSummary.schema, selectedSummary.name).then(
      (meta) => {
        if (live) {
          setMetaById((prev) => ({ ...prev, [selectedId]: meta }))
        }
      },
      (err: unknown) => {
        if (live) {
          const message = err instanceof Error ? err.message : String(err)
          setErrorById((prev) => ({ ...prev, [selectedId]: message }))
        }
      },
    )
    return () => {
      live = false
    }
  }, [dataSourceKey, selectedId, selectedSummary, metaById, errorById])

  const retryPreview = () => {
    if (!selectedId) return
    setErrorById((prev) =>
      Object.fromEntries(Object.entries(prev).filter(([k]) => k !== selectedId)),
    )
  }

  const showTypeFilter = tree.hasViews && tree.hasTables
  const showSchemaInItem = tree.mode === 'layer' && tree.canSwitchMode
  const isFiltered = searching || typeFilter !== 'ALL'

  const clearFilters = () => {
    setTypeFilter('ALL')
    onClearQuery()
  }

  return (
    <div className="bi-table-workbench">
      <div className="bi-table-tree-pane">
        <div className="bi-table-tree-bar">
          <span className="bi-tree-count bi-num">
            {isFiltered
              ? `匹配 ${tree.matchedCount} / ${tree.totalCount} 张`
              : `共 ${tree.totalCount} 张表`}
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
                  onClick={() => switchGroupMode('schema')}
                >
                  Schema
                </button>
                <button
                  type="button"
                  className={`bi-tree-seg-btn${tree.mode === 'layer' ? ' active' : ''}`}
                  aria-pressed={tree.mode === 'layer'}
                  onClick={() => switchGroupMode('layer')}
                >
                  分层
                </button>
              </div>
            )}
            {tree.groups.length > 1 && !searching && (
              <button type="button" className="bi-tree-text-btn" onClick={toggleAllGroups}>
                {allExpanded ? '全部收起' : '全部展开'}
              </button>
            )}
          </div>
        </div>

        <div className="bi-table-tree-body" role="radiogroup" aria-label="主表">
          {tree.groups.length === 0 ? (
            <div className="bi-tree-empty">
              <p className="muted">
                {query.trim()
                  ? `未找到匹配「${query.trim()}」的数据表`
                  : '当前筛选条件下没有数据表'}
              </p>
              <button type="button" className="bi-tree-text-btn" onClick={clearFilters}>
                清除筛选
              </button>
            </div>
          ) : (
            tree.groups.map((group) => {
              const open = isGroupOpen(group.id)
              return (
                <div key={group.id} className="bi-tree-group">
                  <button
                    type="button"
                    className="bi-tree-group-btn"
                    aria-expanded={open}
                    onClick={() => toggleGroup(group.id)}
                  >
                    <span className="bi-tree-chevron" aria-hidden="true">
                      {open ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
                    </span>
                    <span className="bi-tree-group-icon" aria-hidden="true">
                      {group.kind === 'schema' ? <Database size={13} /> : <Layers size={13} />}
                    </span>
                    <span
                      className={`bi-tree-group-label${group.kind === 'schema' ? ' mono' : ''}`}
                    >
                      {group.label}
                    </span>
                    {group.hint && <span className="bi-tree-group-hint">{group.hint}</span>}
                    <span className="bi-tree-group-count bi-num">{group.tables.length}</span>
                  </button>
                  {open && (
                    <ul className="bi-tree-list">
                      {group.tables.map((t) => {
                        const checked = selectedSummary
                          ? tableKey(selectedSummary) === tableKey(t)
                          : selectedTable === t.name
                        return (
                          <li key={tableKey(t)}>
                            <label className={`bi-tree-item${checked ? ' picked' : ''}`}>
                              <input
                                type="radio"
                                name="table"
                                value={t.name}
                                checked={checked}
                                onChange={() => onSelect(t)}
                              />
                              <span className="bi-tree-item-icon" aria-hidden="true">
                                {t.type === 'VIEW' ? <Eye size={13} /> : <Table2 size={13} />}
                              </span>
                              <span className="bi-tree-item-main">
                                <span className="bi-tree-item-top">
                                  <span className="bi-tree-name mono">
                                    <HighlightText text={t.name} query={query} />
                                  </span>
                                  {t.type === 'VIEW' && <span className="bi-tree-badge">视图</span>}
                                  {showSchemaInItem && t.schema && (
                                    <span className="bi-tree-schema mono">
                                      <HighlightText text={t.schema} query={query} />
                                    </span>
                                  )}
                                </span>
                                <span className="bi-tree-remarks muted">
                                  {t.remarks ? (
                                    <HighlightText text={t.remarks} query={query} />
                                  ) : (
                                    '无注释'
                                  )}
                                </span>
                              </span>
                              <span className="bi-tree-cols bi-num">{t.columnCount} 列</span>
                            </label>
                          </li>
                        )
                      })}
                    </ul>
                  )}
                </div>
              )
            })
          )}
        </div>

        {selectedSummary && !selectedVisible && (
          <div className="bi-tree-selected-bar">
            <span className="muted">
              已选主表：
              <strong className="mono">
                {selectedSummary.schema
                  ? `${selectedSummary.schema}.${selectedSummary.name}`
                  : selectedSummary.name}
              </strong>
              （已隐藏于当前筛选）
            </span>
            <button type="button" className="bi-tree-text-btn" onClick={clearFilters}>
              显示全部
            </button>
          </div>
        )}
      </div>

      <div className="bi-table-preview-pane" aria-label="主表结构速览">
        {!selectedSummary ? (
          <div className="bi-preview-empty">
            <Table2 size={22} className="bi-preview-empty-icon" aria-hidden="true" />
            <p className="bi-preview-empty-title">在左侧选择一张主表</p>
            <p className="muted">
              选中后可在此速览字段名、数据类型与主键信息，确认数据粒度后再开始建模。
            </p>
          </div>
        ) : (
          <>
            <div className="bi-table-preview-head">
              <div className="bi-preview-meta-row">
                <span className="bi-preview-eyebrow mono">
                  {selectedSummary.schema || 'default'}
                </span>
                <span className="bi-tree-badge">
                  {selectedSummary.type === 'VIEW' ? '视图' : '物理表'}
                </span>
                <span className="bi-preview-stat bi-num">{selectedSummary.columnCount} 列</span>
              </div>
              <div className="bi-preview-title mono" title={selectedSummary.name}>
                {selectedSummary.name}
              </div>
              <p className="bi-preview-remarks muted">{selectedSummary.remarks || '暂无表注释'}</p>
            </div>
            <div className="bi-table-preview-body">
              {previewLoading && (
                <p role="status" className="bi-preview-status muted">
                  加载字段结构…
                </p>
              )}
              {previewError && (
                <div role="alert" className="bi-preview-error">
                  <p>{previewError}</p>
                  <button type="button" className="bi-tree-text-btn" onClick={retryPreview}>
                    <RefreshCw size={12} aria-hidden="true" />
                    重试
                  </button>
                </div>
              )}
              {previewMeta && previewMeta.columns.length === 0 && (
                <p className="bi-preview-status muted">该表暂无同步到的字段元数据。</p>
              )}
              {previewMeta && previewMeta.columns.length > 0 && (
                <table className="bi-preview-table" aria-label="表字段速览">
                  <thead>
                    <tr>
                      <th scope="col">字段</th>
                      <th scope="col">类型</th>
                      <th scope="col">注释</th>
                    </tr>
                  </thead>
                  <tbody>
                    {previewMeta.columns.map((col) => (
                      <tr key={col.name}>
                        <td className="mono bi-preview-col-name" title={col.name}>
                          <span className="bi-preview-col-wrap">
                            <span className="bi-preview-col-text">{col.name}</span>
                            {col.primaryKey && (
                              <span className="bi-preview-pk" title="主键">
                                <KeyRound size={10} aria-hidden="true" />
                                PK
                              </span>
                            )}
                          </span>
                        </td>
                        <td className="mono muted bi-preview-col-type" title={col.dataType}>
                          {col.dataType}
                        </td>
                        <td className="muted bi-preview-col-remarks" title={col.remarks ?? ''}>
                          {col.remarks || '—'}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </div>
          </>
        )}
      </div>
    </div>
  )
}

/**
 * Compact single-pane searchable tree selector (used inside JoinDialog for picking lookup tables).
 */
export function CompactTableTreePicker({
  tables,
  selectedTable,
  onSelect,
  ariaLabel = '维表',
}: {
  tables: TableSummary[]
  selectedTable: string
  onSelect: (tableName: string) => void
  ariaLabel?: string
}) {
  const [query, setQuery] = useState('')
  const [typeFilter, setTypeFilter] = useState<TableTypeFilter>('ALL')
  const [groupMode, setGroupMode] = useState<TableGroupMode>('auto')
  const [expandedOverrides, setExpandedOverrides] = useState<Record<string, boolean>>({})

  const tree = useMemo(
    () => buildTableTree(tables, { query, typeFilter, groupMode, preferLayer: 'dim' }),
    [tables, query, typeFilter, groupMode],
  )
  const defaultExpanded = useMemo(
    () => initialExpandedGroups(tree.groups, selectedTable),
    [tree.groups, selectedTable],
  )
  const searching = query.trim().length > 0
  const isGroupOpen = (groupId: string) =>
    searching ? true : (expandedOverrides[groupId] ?? defaultExpanded.has(groupId))
  const showTypeFilter = tree.hasViews && tree.hasTables
  const isFiltered = searching || typeFilter !== 'ALL'

  return (
    <div className="bi-join-tree-box">
      <div className="bi-join-tree-head">
        <input
          type="search"
          aria-label={`搜索${ariaLabel}`}
          placeholder="搜索表名、Schema 或注释"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
        />
        <div className="bi-join-tree-meta">
          <span className="bi-tree-count bi-num">
            {isFiltered
              ? `匹配 ${tree.matchedCount} / ${tree.totalCount} 张`
              : `共 ${tree.totalCount} 张表`}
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
          </div>
        </div>
      </div>

      <div className="bi-join-tree-body" role="radiogroup" aria-label={ariaLabel}>
        {tree.groups.length === 0 ? (
          <div className="bi-tree-empty">
            <p className="muted">
              {tables.length === 0 ? '没有可关联的其他表' : '未找到匹配的数据表'}
            </p>
            {isFiltered && (
              <button
                type="button"
                className="bi-tree-text-btn"
                onClick={() => {
                  setQuery('')
                  setTypeFilter('ALL')
                }}
              >
                清除筛选
              </button>
            )}
          </div>
        ) : (
          tree.groups.map((group) => {
            const open = isGroupOpen(group.id)
            return (
              <div key={group.id} className="bi-tree-group">
                <button
                  type="button"
                  className="bi-tree-group-btn"
                  aria-expanded={open}
                  onClick={() => setExpandedOverrides((prev) => ({ ...prev, [group.id]: !open }))}
                >
                  <span className="bi-tree-chevron" aria-hidden="true">
                    {open ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
                  </span>
                  <span className="bi-tree-group-icon" aria-hidden="true">
                    {group.kind === 'schema' ? <Database size={13} /> : <Layers size={13} />}
                  </span>
                  <span className={`bi-tree-group-label${group.kind === 'schema' ? ' mono' : ''}`}>
                    {group.label}
                  </span>
                  {group.hint && <span className="bi-tree-group-hint">{group.hint}</span>}
                  <span className="bi-tree-group-count bi-num">{group.tables.length}</span>
                </button>
                {open && (
                  <ul className="bi-tree-list">
                    {group.tables.map((t) => {
                      const checked = selectedTable === t.name
                      return (
                        <li key={tableKey(t)}>
                          <label className={`bi-tree-item${checked ? ' picked' : ''}`}>
                            <input
                              type="radio"
                              name="join-table"
                              value={t.name}
                              checked={checked}
                              onChange={() => onSelect(t.name)}
                            />
                            <span className="bi-tree-item-icon" aria-hidden="true">
                              {t.type === 'VIEW' ? <Eye size={13} /> : <Table2 size={13} />}
                            </span>
                            <span className="bi-tree-item-main">
                              <span className="bi-tree-item-top">
                                <span className="bi-tree-name mono">
                                  <HighlightText text={t.name} query={query} />
                                </span>
                                {t.type === 'VIEW' && <span className="bi-tree-badge">视图</span>}
                              </span>
                              <span className="bi-tree-remarks muted">
                                {t.remarks ? (
                                  <HighlightText text={t.remarks} query={query} />
                                ) : (
                                  '无注释'
                                )}
                              </span>
                            </span>
                            <span className="bi-tree-cols bi-num">{t.columnCount} 列</span>
                          </label>
                        </li>
                      )
                    })}
                  </ul>
                )}
              </div>
            )
          })
        )}
      </div>
    </div>
  )
}
