import { ConfirmDialog } from '../ui'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { SENSITIVITY_LABEL } from '../../lib/dataset'
import {
  MASK_EXAMPLE,
  MASK_LABEL,
  conditionLabel,
  newRule,
  ruleForm,
  targetsLabel,
  withMask,
  withRule,
  withoutRule,
  type DatasetPermissions,
  type DatasetPolicy,
  type MaskCode,
  type PermissionUser,
  type RowRule,
  type UserGroup,
} from '../../lib/permissions'
import { RuleDialog } from './RuleDialog'
import { TargetPicker } from './TargetPicker'

const MASKS: MaskCode[] = ['FULL', 'KEEP_ENDS', 'FIRST_CHAR']

/** One dataset's row rules, whitelist and masked columns, saved together. */
export function DatasetPermissionPage({
  datasetKey,
  users,
  groups,
  onBack,
  onPreview,
}: {
  datasetKey: string
  users: PermissionUser[]
  groups: UserGroup[]
  onBack: () => void
  onPreview: (dataset: string) => void
}) {
  const [data, setData] = useState<DatasetPermissions | null>(null)
  const [policy, setPolicy] = useState<DatasetPolicy | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const [editing, setEditing] = useState<{ index: number | null; copy?: RowRule } | null>(null)
  const [discard, setDiscard] = useState<'reset' | 'back' | 'preview' | 'reload' | null>(null)
  const [reload, setReload] = useState(0)

  useEffect(() => {
    api.permissions.dataset(datasetKey).then(
      (d) => {
        setData(d)
        setPolicy(d.policy)
      },
      (e: Error) => setError(e.message),
    )
  }, [datasetKey, reload])

  if (error) return <p role="alert">{error}</p>
  if (!data || !policy) return <p role="status">加载中…</p>

  const dirty = JSON.stringify(policy) !== JSON.stringify(data.policy)
  const fieldLabel = (k: string) => data.fields.find((f) => f.key === k)?.label ?? k
  const groupName = (id: string) => groups.find((g) => g.id === id)?.name ?? id
  const userName = (id: string) => users.find((u) => u.userId === id)?.name ?? id
  const firstFilterable = data.fields.find((f) => f.filterable)?.key ?? ''
  const editingRule = editing?.index != null ? policy.rules[editing.index] : undefined
  const edit = (p: DatasetPolicy) => {
    setPolicy(p)
    setNotice(null)
  }

  const save = async () => {
    setBusy(true)
    setNotice(null)
    try {
      const saved = await api.permissions.saveDataset(data.key, data.version, policy)
      setData({
        ...data,
        policy: saved.policy,
        version: saved.version,
        updatedBy: saved.updatedBy,
        updatedAt: saved.updatedAt,
      })
      setPolicy(saved.policy)
      setNotice({ ok: true, text: '已保存，新的权限在几秒内对所有查询、看板和订阅生效。' })
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="permission-page" aria-label={`数据集权限：${data.name}`}>
      {discard && (
        <ConfirmDialog
          title="放弃修改"
          name={data.name + ' · 数据集权限'}
          description={
            discard === 'preview'
              ? '进入预览后，未保存的权限修改将丢失。预览使用已保存的权限。'
              : '未保存的权限修改将丢失，已保存的行列权限保持不变。'
          }
          danger
          action="确认放弃"
          onClose={() => setDiscard(null)}
          onConfirm={() => {
            setDiscard(null)
            if (discard === 'reload') {
              setReload((r) => r + 1)
              return
            }
            setPolicy(data.policy)
            setNotice(null)
            if (discard === 'back') onBack()
            if (discard === 'preview') onPreview(data.key)
          }}
        />
      )}
      <div className="page-head">
        <div>
          <button
            type="button"
            className="link"
            disabled={busy}
            onClick={() => (dirty ? setDiscard('back') : onBack())}
          >
            ← 数据集权限
          </button>
          <h2>{data.name}</h2>
          <p className="muted small">
            {data.key} · {data.domain}
            {data.updatedBy && ` · ${data.updatedBy} 最后修改`}
          </p>
        </div>
        <div className="head-actions">
          <button
            type="button"
            disabled={busy}
            onClick={() => (dirty ? setDiscard('preview') : onPreview(data.key))}
          >
            权限预览
          </button>
          <button
            type="button"
            disabled={!dirty || busy}
            aria-haspopup="dialog"
            onClick={() => setDiscard('reset')}
          >
            放弃修改
          </button>
          <button
            type="button"
            className="primary"
            disabled={!dirty || busy}
            onClick={() => void save()}
          >
            {busy ? '保存中…' : '保存'}
          </button>
        </div>
      </div>
      {notice && (
        <p className={`notice ${notice.ok ? 'ok' : 'bad'}`} role={notice.ok ? 'status' : 'alert'}>
          {notice.text}
          {!notice.ok && (
            <>
              {' '}
              <button
                type="button"
                className="link"
                onClick={() => (dirty ? setDiscard('reload') : setReload((r) => r + 1))}
              >
                重新加载
              </button>
            </>
          )}
        </p>
      )}

      <section className="perm-block" aria-labelledby="perm-global">
        <h3 id="perm-global">全局策略</h3>
        {data.global.length === 0 ? (
          <p className="muted">语义层没有配置全局行权限。</p>
        ) : (
          <ul className="plain">
            {data.global.map((g) => (
              <li key={g.dimension}>
                {g.label} 等于用户属性 <code>{g.attribute}</code>
                {g.field ? (
                  <span className="muted small">
                    （本数据集字段 {fieldLabel(g.field)}，始终生效）
                  </span>
                ) : (
                  <span className="muted small">（本数据集没有该维度，不生效）</span>
                )}
              </li>
            ))}
          </ul>
        )}
        <p className="muted small">全局策略在语义层定义，对所有数据集生效，这里只读。</p>
      </section>

      <section className="perm-block" aria-labelledby="perm-rows">
        <h3 id="perm-rows">行权限</h3>
        <label className="check">
          <input
            type="checkbox"
            checked={policy.rowsEnabled}
            onChange={(e) => edit({ ...policy, rowsEnabled: e.target.checked })}
          />
          开启数据集行权限
        </label>
        {policy.rowsEnabled && (
          <>
            <fieldset className="inline">
              <legend>未命中放行规则的用户</legend>
              <label className="bi-choice">
                <input
                  type="radio"
                  name="unmatched"
                  checked={policy.unmatched === 'NONE'}
                  onChange={() => edit({ ...policy, unmatched: 'NONE' })}
                />
                看不到数据（推荐）
              </label>
              <label className="bi-choice">
                <input
                  type="radio"
                  name="unmatched"
                  checked={policy.unmatched === 'ALL'}
                  onChange={() => edit({ ...policy, unmatched: 'ALL' })}
                />
                看到全部数据，仍受限制规则约束
              </label>
            </fieldset>
            <div className="perm-subhead">
              <h4>规则（放行规则取并集，限制规则逐条收窄）</h4>
              <button
                type="button"
                disabled={!firstFilterable}
                onClick={() => setEditing({ index: null })}
              >
                新建规则
              </button>
            </div>
            {policy.rules.length === 0 ? (
              <p className="empty">还没有规则。</p>
            ) : (
              <table className="grid" aria-label="行权限规则">
                <thead>
                  <tr>
                    <th scope="col">规则</th>
                    <th scope="col">类型</th>
                    <th scope="col">适用对象</th>
                    <th scope="col">条件</th>
                    <th scope="col">操作</th>
                  </tr>
                </thead>
                <tbody>
                  {policy.rules.map((r: RowRule, i) => (
                    <tr key={`${r.id}-${i}`}>
                      <td>{r.name}</td>
                      <td>{r.mode === 'RESTRICT' ? '限制' : '放行'}</td>
                      <td>{targetsLabel(r.targets, groupName, userName)}</td>
                      <td>
                        {r.conditions.map((c) => conditionLabel(c, fieldLabel)).join('，且 ')}
                      </td>
                      <td className="nowrap">
                        <button
                          type="button"
                          className="link"
                          aria-label={`编辑规则 ${r.name}`}
                          onClick={() => setEditing({ index: i })}
                        >
                          编辑
                        </button>{' '}
                        <button
                          type="button"
                          className="link"
                          aria-label={`复用规则 ${r.name}`}
                          onClick={() => setEditing({ index: null, copy: r })}
                        >
                          复用
                        </button>{' '}
                        <button
                          type="button"
                          className="link danger"
                          aria-label={`删除规则 ${r.name}`}
                          onClick={() => edit(withoutRule(policy, i))}
                        >
                          删除
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
            <h4>白名单（不受本数据集规则限制）</h4>
            <TargetPicker
              label="白名单"
              users={policy.exempt.users}
              groups={policy.exempt.groups}
              allUsers={users}
              allGroups={groups}
              onChange={(u, g) =>
                edit({ ...policy, exempt: { everyone: false, users: u, groups: g } })
              }
            />
            <p className="muted small">平台管理员始终不受行权限限制；全局策略对白名单仍然生效。</p>
          </>
        )}
      </section>

      <section className="perm-block" aria-labelledby="perm-cols">
        <h3 id="perm-cols">列权限</h3>
        <p className="muted small">
          敏感级别高于用户密级的字段默认禁止查看；为文本维度或标识字段选择脱敏方式后，改为脱敏展示。脱敏字段不能用于筛选和排序。
        </p>
        <table className="grid" aria-label="列权限">
          <thead>
            <tr>
              <th scope="col">字段</th>
              <th scope="col">类型</th>
              <th scope="col">敏感级别</th>
              <th scope="col">超出密级时</th>
            </tr>
          </thead>
          <tbody>
            {data.fields.map((f) => {
              const mask = policy.columns.find((c) => c.field === f.key)?.mask ?? null
              return (
                <tr key={f.key}>
                  <td>
                    {f.label}
                    <div className="muted small">{f.key}</div>
                  </td>
                  <td>{f.dataType}</td>
                  <td>
                    <span className={`badge sens-${f.sensitivity}`}>
                      {f.sensitivity} · {SENSITIVITY_LABEL[f.sensitivity]}
                    </span>
                  </td>
                  <td>
                    {f.maskable && f.sensitivity > 0 ? (
                      <select
                        aria-label={`${f.label} 超出密级时`}
                        value={mask ?? ''}
                        onChange={(e) =>
                          edit(withMask(policy, f.key, (e.target.value || null) as MaskCode | null))
                        }
                      >
                        <option value="">禁止查看</option>
                        {MASKS.map((m) => (
                          <option key={m} value={m}>
                            脱敏：{MASK_LABEL[m]}（{MASK_EXAMPLE[m]}）
                          </option>
                        ))}
                      </select>
                    ) : (
                      <span className="muted">
                        {f.sensitivity > 0 ? '禁止查看' : '公开，所有人可见'}
                      </span>
                    )}
                  </td>
                </tr>
              )
            })}
          </tbody>
        </table>
      </section>

      <section className="perm-block" aria-labelledby="perm-export-level">
        <h3 id="perm-export-level">导出</h3>
        <label>
          可以导出的最高密级{' '}
          <select
            aria-label="可以导出的最高密级"
            value={policy.exportLevel ?? ''}
            onChange={(e) =>
              edit({
                ...policy,
                exportLevel: e.target.value === '' ? null : Number(e.target.value),
              })
            }
          >
            <option value="">不限制</option>
            {[0, 1, 2].map((n) => (
              <option key={n} value={n}>
                {n} · {SENSITIVITY_LABEL[n]}
              </option>
            ))}
          </select>
        </label>
        <p className="muted small">
          结果中有超出这一密级的字段时不能下载，对所有人生效，包括平台管理员。脱敏后的字段不受影响。谁可以导出在「用户与用户组」中设置。
        </p>
      </section>

      {editing && (
        <RuleDialog
          initial={
            editingRule
              ? ruleForm(editingRule)
              : editing.copy
                ? {
                    ...newRule(firstFilterable),
                    mode: ruleForm(editing.copy).mode,
                    conditions: ruleForm(editing.copy).conditions,
                  }
                : newRule(firstFilterable)
          }
          editing={editingRule !== undefined}
          fields={data.fields}
          attributes={data.attributes}
          users={users}
          groups={groups}
          onDone={(rule) => edit(withRule(policy, rule, editing.index))}
          onClose={() => setEditing(null)}
        />
      )}
    </section>
  )
}
