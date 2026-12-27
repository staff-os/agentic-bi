import { useEffect, useState } from 'react'
import { ArrowRight, Search } from 'lucide-react'
import { api } from '../../lib/api'
import type { ColumnSearch } from '../../lib/datasource'
import { HighlightText } from '../dataset/TableTreePicker'
import { BiSelect } from '../ui'

export interface TableFocus {
  schema: string
  name: string
  column?: string
}

interface SearchParams {
  q: string
  type: string
  offset: number
}
export function ColumnFinder({
  search,
  setSearch,
  sourceKey,
  onOpen,
}: {
  search: SearchParams
  setSearch: (params: SearchParams) => void
  sourceKey: string
  onOpen: (table: TableFocus) => void
}) {
  const { q, type, offset } = search
  const [result, setResult] = useState<ColumnSearch | null>(null)
  const [error, setError] = useState('')

  useEffect(() => {
    const { q, type, offset } = search
    const controller = new AbortController()
    const timer = window.setTimeout(
      () => {
        api.dataSources.columns(sourceKey, q.trim(), type, offset, controller.signal).then(
          (data) => {
            if (!controller.signal.aborted) setResult(data)
          },
          (e: Error) => {
            if (!controller.signal.aborted) setError(e.message)
          },
        )
      },
      q ? 250 : 0,
    )
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [sourceKey, search])

  const change = (text: string, dataType: string, start = 0) => {
    setSearch({ q: text, type: dataType, offset: start })
    setError('')
    setResult(null)
  }

  return (
    <section className="bi-ds-card bi-ds-finder" aria-label="跨表搜索">
      <div className="bi-inline-row">
        <div className="bi-ds-search">
          <Search size={16} aria-hidden="true" />
          <input
            type="search"
            aria-label="搜索所有表的字段"
            placeholder="字段名、表名、Schema 或注释"
            value={q}
            onChange={(e) => change(e.target.value, '')}
          />
        </div>
        <BiSelect aria-label="字段类型" value={type} onChange={(e) => change(q, e.target.value)}>
          <option value="">全部类型</option>
          {type && !result?.dataTypes.includes(type) && <option>{type}</option>}
          {result?.dataTypes.map((t) => (
            <option key={t}>{t}</option>
          ))}
        </BiSelect>
        {(q || type) && (
          <button className="bi-ds-link" type="button" onClick={() => change('', '')}>
            清除筛选
          </button>
        )}
      </div>
      {error ? (
        <p role="alert">
          {error}{' '}
          <button type="button" onClick={() => change(q, type, offset)}>
            重试
          </button>
        </p>
      ) : !result ? (
        <p role="status">正在搜索已同步的字段…</p>
      ) : offset > 0 && !result.hits.length ? (
        <p role="status">
          表结构已更新，请
          <button type="button" className="bi-ds-link" onClick={() => change(q, type)}>
            返回第一页
          </button>
        </p>
      ) : !result.total ? (
        <p role="status">没有匹配的字段，请更换关键词或清除筛选。</p>
      ) : (
        <>
          <div className="bi-ds-between">
            <span role="status" className="muted bi-num">
              共 {result.total} 个字段 · 当前 {offset + 1}–{offset + result.hits.length}
            </span>
            {(offset > 0 || result.total > result.hits.length) && (
              <div className="actions">
                <button
                  type="button"
                  disabled={!offset}
                  onClick={() => change(q, type, Math.max(0, offset - 50))}
                >
                  上一页
                </button>
                <button
                  type="button"
                  disabled={offset + result.hits.length >= result.total}
                  onClick={() => change(q, type, offset + result.hits.length)}
                >
                  下一页
                </button>
              </div>
            )}
          </div>
          <div className="scroll">
            <table className="grid" aria-label="跨表搜索结果">
              <thead>
                <tr>
                  {['所属表', '字段', '类型', '可空', '注释', '操作'].map((h) => (
                    <th scope="col" key={h}>
                      {h}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {result.hits.map(({ schema, table, column: c }) => (
                  <tr key={JSON.stringify([schema, table, c.name])}>
                    <td className="mono">
                      <HighlightText text={schema ? schema + '.' + table : table} query={q} />
                    </td>
                    <td className="mono">
                      <HighlightText text={c.name} query={q} />
                    </td>
                    <td className="mono muted">{c.dataType}</td>
                    <td>{c.nullable ? '是' : '否'}</td>
                    <td>
                      <HighlightText text={c.remarks ?? ''} query={q} />
                    </td>
                    <td>
                      <button
                        type="button"
                        className="bi-ds-link"
                        onClick={() => onOpen({ schema, name: table, column: c.name })}
                      >
                        定位字段 <ArrowRight size={14} />
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
    </section>
  )
}
