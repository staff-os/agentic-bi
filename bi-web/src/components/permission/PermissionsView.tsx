import { Alert, Spinner } from '@heroui/react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { DatasetPermissionSummary, PermissionUser, UserGroup } from '../../lib/permissions'
import { PageHeader, PageShell, StatusChip } from '../ui'
import { DatasetPermissionPage } from './DatasetPermissionPage'
import { PeopleTab } from './PeopleTab'
import { PreviewTab } from './PreviewTab'

type Sub = 'datasets' | 'people' | 'preview'

/** 数据权限, for platform administrators. */
export function PermissionsView() {
  const [sub, setSub] = useState<Sub>('datasets')
  const [open, setOpen] = useState<string | null>(null)
  const [datasets, setDatasets] = useState<DatasetPermissionSummary[] | null>(null)
  const [users, setUsers] = useState<PermissionUser[]>([])
  const [groups, setGroups] = useState<UserGroup[]>([])
  const [error, setError] = useState<string | null>(null)
  const [reload, setReload] = useState(0)
  const [pick, setPick] = useState({ user: '', dataset: '' })

  useEffect(() => {
    Promise.all([
      api.permissions.datasets(),
      api.permissions.users(),
      api.permissions.groups(),
    ]).then(
      ([d, u, g]) => {
        setDatasets(d)
        setUsers(u)
        setGroups(g)
      },
      (e: Error) => setError(e.message),
    )
  }, [reload])

  const attributes = [
    ...new Set([
      ...users.flatMap((u) => Object.keys(u.attrs)),
      ...groups.flatMap((g) => Object.keys(g.attrs)),
    ]),
  ].sort()
  const go = (next: Sub) => {
    setSub(next)
    setOpen(null)
    setReload((r) => r + 1)
  }
  const preview = (user: string, dataset: string) => {
    setPick({ user, dataset })
    setSub('preview')
    setOpen(null)
  }

  return (
    <PageShell as="section" className="permissions-view" ariaLabel="数据权限">
      {!open && (
        <PageHeader
          title="数据权限"
          subtitle="行权限决定用户能看到哪些行，列权限决定超出密级的字段是禁止查看还是脱敏展示。规则对问数、看板、订阅告警和数据预览同样生效。"
        />
      )}
      {!open && (
        <div
          className="tabs mb-5 inline-flex items-center gap-1 rounded-xl bg-surface-secondary p-1"
          role="tablist"
          aria-label="数据权限"
        >
          {(
            [
              ['datasets', '数据集权限'],
              ['people', '用户与用户组'],
              ['preview', '权限预览'],
            ] as [Sub, string][]
          ).map(([k, label]) => (
            <button
              type="button"
              role="tab"
              key={k}
              aria-selected={sub === k}
              onClick={() => go(k)}
              className={`cursor-pointer rounded-lg border-0 px-3.5 py-1.5 text-xs transition-all ${
                sub === k
                  ? 'bg-surface font-semibold text-foreground shadow-2xs'
                  : 'bg-transparent font-medium text-muted hover:text-foreground'
              }`}
            >
              {label}
            </button>
          ))}
        </div>
      )}

      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {datasets === null && !error && (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}

      {datasets && sub === 'datasets' && open && (
        <DatasetPermissionPage
          datasetKey={open}
          users={users}
          groups={groups}
          onBack={() => go('datasets')}
          onPreview={(d) => preview(pick.user, d)}
        />
      )}

      {datasets && sub === 'datasets' && !open && (
        <div className="bi-table-wrap">
          <table className="grid" aria-label="数据集权限">
            <thead>
              <tr>
                <th scope="col">数据集</th>
                <th scope="col">行权限</th>
                <th scope="col">规则</th>
                <th scope="col">脱敏字段</th>
                <th scope="col">最后修改</th>
              </tr>
            </thead>
            <tbody>
              {datasets.map((d) => (
                <tr key={d.key}>
                  <td>
                    <button
                      type="button"
                      className="link cursor-pointer border-0 bg-transparent p-0 text-left text-sm font-semibold text-foreground transition-colors hover:text-accent"
                      onClick={() => setOpen(d.key)}
                    >
                      {d.name}
                    </button>
                    <div className="muted small mono mt-0.5 text-xs text-muted">
                      {d.key} · {d.domain}
                    </div>
                  </td>
                  <td>
                    <StatusChip
                      color={d.rowsEnabled ? 'success' : 'default'}
                      className={d.rowsEnabled ? 'status-ok' : ''}
                    >
                      {d.rowsEnabled ? '已开启' : '未开启'}
                    </StatusChip>
                  </td>
                  <td className="bi-num text-sm">{d.rules}</td>
                  <td className="bi-num text-sm">{d.masked}</td>
                  <td className="text-xs text-muted">
                    {d.updatedBy ?? <span className="muted">—</span>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {datasets && sub === 'people' && (
        <PeopleTab
          users={users}
          groups={groups}
          attributes={attributes}
          onChanged={() => setReload((r) => r + 1)}
          onPreview={(u) => preview(u, pick.dataset || (datasets[0]?.key ?? ''))}
        />
      )}

      {datasets && sub === 'preview' && (
        <PreviewTab
          users={users}
          datasets={datasets}
          user={pick.user}
          dataset={pick.dataset}
          onPick={(user, dataset) => setPick({ user, dataset })}
        />
      )}
    </PageShell>
  )
}
