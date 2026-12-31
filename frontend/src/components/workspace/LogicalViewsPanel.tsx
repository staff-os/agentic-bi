import { Button } from '@heroui/react'
import { Plus, Table2, Trash2 } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { DomainCard, LogicalView } from '../../lib/workbench'
import { BiSelect } from '../ui'
import { DeleteDialog } from '../ui/DeleteDialog'

export function LogicalViewsPanel({
  isSteward,
  domains,
  onChanged,
}: {
  isSteward: boolean
  domains: DomainCard[]
  onChanged: () => void
}) {
  // 为 null 时列表尚未取到，不能当成没有视图
  const [views, setViews] = useState<LogicalView[] | null>(null)
  const [loadError, setLoadError] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [creating, setCreating] = useState(false)
  const [key, setKey] = useState('')
  const [name, setName] = useState('')
  const [domain, setDomain] = useState(domains[0]?.key ?? '')
  const [dataSource, setDataSource] = useState('warehouse')
  const [sql, setSql] = useState('')
  const [colsText, setColsText] = useState('id:STRING, dt:TIME')
  const [busy, setBusy] = useState(false)
  const [deleting, setDeleting] = useState<LogicalView | null>(null)

  const reload = () => {
    setViews(null)
    setLoadError(null)
    api.logicalViews.list().then(setViews, (e: Error) => setLoadError(e.message))
  }

  useEffect(() => {
    let active = true
    api.logicalViews.list().then(
      (list) => {
        if (active) setViews(list)
      },
      (e: Error) => {
        if (active) setLoadError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [])

  const submitCreate = async () => {
    setBusy(true)
    setError(null)
    try {
      const columns = colsText
        .split(',')
        .map((item) => item.trim())
        .filter(Boolean)
        .map((item) => {
          const [colName, colType] = item.split(':').map((s) => s.trim())
          return {
            name: colName ?? '',
            dataType: colType || 'STRING',
            description: '',
            visible: true,
          }
        })
      await api.logicalViews.create({
        key: key.trim(),
        name: name.trim(),
        domain,
        dataSource: dataSource.trim(),
        sql: sql.trim(),
        columns,
      })
      setKey('')
      setName('')
      setSql('')
      setCreating(false)
      reload()
      onChanged()
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setBusy(false)
    }
  }

  const remove = async (viewKey: string) => {
    setError(null)
    await api.logicalViews.remove(viewKey)
    reload()
    onChanged()
  }

  return (
    <section
      aria-label="独立逻辑视图"
      className="flex flex-col gap-3 rounded-xl border border-border bg-surface p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Table2 className="h-4 w-4 text-[var(--bi-teal)]" aria-hidden="true" />
          <h3 className="m-0 text-sm font-medium text-foreground">
            独立逻辑视图{views && <span className="bi-num">（{views.length}）</span>}
          </h3>
        </div>
        {isSteward && (
          <Button
            type="button"
            size="sm"
            variant="secondary"
            onPress={() => setCreating((v) => !v)}
          >
            <Plus className="h-3.5 w-3.5" aria-hidden="true" />
            <span>{creating ? '取消新建' : '新建逻辑视图'}</span>
          </Button>
        )}
      </div>

      {error && (
        <p role="alert" className="error m-0 text-xs">
          {error}
        </p>
      )}

      {creating && isSteward && (
        <div className="flex flex-col gap-3 rounded-lg border border-border bg-surface-secondary/35 p-3">
          <div className="bi-form-grid-2">
            <div className="field m-0 flex flex-col gap-1">
              <label htmlFor="lv-key" className="text-xs font-medium text-foreground">
                视图标识
              </label>
              <input
                id="lv-key"
                className="bi-input-sm mono"
                placeholder="例如 active_orders_view"
                value={key}
                onChange={(e) => setKey(e.target.value)}
              />
            </div>
            <div className="field m-0 flex flex-col gap-1">
              <label htmlFor="lv-name" className="text-xs font-medium text-foreground">
                显示名称
              </label>
              <input
                id="lv-name"
                className="bi-input-sm"
                placeholder="例如 有效订单逻辑视图"
                value={name}
                onChange={(e) => setName(e.target.value)}
              />
            </div>
          </div>
          <div className="bi-form-grid-2">
            <div className="field m-0 flex flex-col gap-1">
              <label htmlFor="lv-domain" className="text-xs font-medium text-foreground">
                所属业务域
              </label>
              <BiSelect
                id="lv-domain"
                size="sm"
                wrapperClassName="w-full"
                value={domain}
                onChange={(e) => setDomain(e.target.value)}
              >
                {domains.map((d) => (
                  <option key={d.key} value={d.key}>
                    {d.name} ({d.key})
                  </option>
                ))}
              </BiSelect>
            </div>
            <div className="field m-0 flex flex-col gap-1">
              <label htmlFor="lv-ds" className="text-xs font-medium text-foreground">
                数据源标识
              </label>
              <input
                id="lv-ds"
                className="bi-input-sm mono"
                value={dataSource}
                onChange={(e) => setDataSource(e.target.value)}
              />
            </div>
          </div>
          <div className="field m-0 flex flex-col gap-1">
            <label htmlFor="lv-sql" className="text-xs font-medium text-foreground">
              只读 SELECT / WITH SQL
            </label>
            <textarea
              id="lv-sql"
              className="mono"
              rows={3}
              placeholder="SELECT dt, pay_amount FROM fct_trade_di WHERE is_test_account = 0"
              value={sql}
              onChange={(e) => setSql(e.target.value)}
            />
          </div>
          <div className="field m-0 flex flex-col gap-1">
            <label htmlFor="lv-cols" className="text-xs font-medium text-foreground">
              输出列定义（列名:类型，逗号分隔）
            </label>
            <input
              id="lv-cols"
              className="bi-input-sm mono"
              value={colsText}
              onChange={(e) => setColsText(e.target.value)}
            />
          </div>
          <div>
            <Button
              type="button"
              size="sm"
              variant="primary"
              isDisabled={busy}
              onPress={() => void submitCreate()}
            >
              {busy ? '保存中…' : '创建逻辑视图'}
            </Button>
          </div>
        </div>
      )}

      {loadError ? (
        <div className="flex flex-wrap items-center gap-2">
          <p role="alert" className="error m-0 text-xs">
            逻辑视图加载失败：{loadError}
          </p>
          <Button type="button" size="sm" variant="secondary" onPress={reload}>
            重新加载
          </Button>
        </div>
      ) : views === null ? (
        <p className="m-0 text-xs text-muted">加载逻辑视图…</p>
      ) : views.length === 0 ? (
        <p className="m-0 text-xs text-muted">
          当前空间暂无独立逻辑视图。创建后可被多个数据集、维度或 YAML 语义包以一段式名称复用。
        </p>
      ) : (
        <table className="bi-table w-full text-xs">
          <thead>
            <tr>
              <th scope="col">视图名称 / 标识</th>
              <th scope="col">业务域 / 数据源</th>
              <th scope="col">输出列</th>
              <th scope="col">版本</th>
              {isSteward && <th scope="col">操作</th>}
            </tr>
          </thead>
          <tbody>
            {views.map((v) => (
              <tr key={v.key}>
                <td>
                  <div className="font-medium text-foreground">{v.name}</div>
                  <div className="mono text-muted">{v.key}</div>
                </td>
                <td>
                  <div>{v.domain}</div>
                  <div className="mono text-muted">{v.dataSource}</div>
                </td>
                <td className="bi-num">{v.columns.length} 列</td>
                <td className="bi-num">v{v.revision}</td>
                {isSteward && (
                  <td>
                    <button
                      type="button"
                      className="danger"
                      aria-label={`删除逻辑视图 ${v.key}`}
                      onClick={() => setDeleting(v)}
                    >
                      <Trash2 size={13} aria-hidden="true" />
                    </button>
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {deleting && (
        <DeleteDialog
          title="删除逻辑视图"
          name={deleting.name}
          onClose={() => setDeleting(null)}
          onConfirm={() => remove(deleting.key)}
        >
          确认删除逻辑视图「{deleting.name}」（{deleting.key}
          ）？删除后引用该视图的数据集或语义包将无法解析。
        </DeleteDialog>
      )}
    </section>
  )
}
