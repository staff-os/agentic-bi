import { AccessPanel } from './AccessPanel'
import { departmentTree } from '../../lib/permissions'
import { useState } from 'react'
import { api } from '../../lib/api'
import {
  attrSources,
  attrsLabel,
  clearanceLabel,
  type PermissionUser,
  type UserGroup,
} from '../../lib/permissions'
import { ExportPanel } from './ExportPanel'
import { GrantDialog } from './GrantDialog'
import { GroupDialog } from './GroupDialog'

/** User groups and users, with what each user ends up with and where it comes from. */
export function PeopleTab({
  users,
  groups,
  attributes,
  onChanged,
  onPreview,
}: {
  users: PermissionUser[]
  groups: UserGroup[]
  attributes: string[]
  /** Reload users and groups after a change. */
  onChanged: () => void
  onPreview: (user: string) => void
}) {
  const [dialog, setDialog] = useState<
    { kind: 'group'; group: UserGroup | null } | { kind: 'grant'; user: PermissionUser } | null
  >(null)
  const [confirm, setConfirm] = useState<UserGroup | null>(null)
  const [notice, setNotice] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const userName = (id: string) => users.find((u) => u.userId === id)?.name ?? id
  const groupName = (id: string) => groups.find((g) => g.id === id)?.name ?? id

  const remove = async (g: UserGroup) => {
    setBusy(true)
    setNotice(null)
    try {
      await api.permissions.removeGroup(g.id)
      setConfirm(null)
      setNotice({ ok: true, text: `已删除用户组「${g.name}」` })
      onChanged()
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
    } finally {
      setBusy(false)
    }
  }

  const revoke = async (u: PermissionUser, group: string) => {
    setBusy(true)
    setNotice(null)
    try {
      await api.permissions.revokeTemporary(group, u.userId)
      setNotice({ ok: true, text: `已收回 ${u.userId} 在「${groupName(group)}」的临时权限` })
      onChanged()
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="people-tab">
      {notice && (
        <p className={`notice ${notice.ok ? 'ok' : 'bad'}`} role={notice.ok ? 'status' : 'alert'}>
          {notice.text}
        </p>
      )}
      <AccessPanel groups={groups} onChanged={onChanged} />
      <ExportPanel users={users} groups={groups} />
      <section aria-labelledby="perm-groups">
        <div className="perm-subhead">
          <h3 id="perm-groups">用户组</h3>
          <button
            type="button"
            className="primary"
            onClick={() => setDialog({ kind: 'group', group: null })}
          >
            新建用户组
          </button>
        </div>
        {groups.length === 0 ? (
          <p className="empty">
            还没有用户组。用户组可以批量授予属性和密级，也可以作为行权限规则的适用对象。
          </p>
        ) : (
          <table className="grid" aria-label="用户组">
            <thead>
              <tr>
                <th scope="col">名称</th>
                <th scope="col">成员</th>
                <th scope="col">授予属性</th>
                <th scope="col">授予密级</th>
                <th scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              {departmentTree(groups).map(({ group: g, path, depth }) => (
                <tr key={g.id}>
                  <td>
                    <span title={path} style={{ paddingInlineStart: Math.min(depth, 6) * 12 }}>
                      {depth > 0 ? '↳ ' : ''}
                      {g.name}
                    </span>
                    {g.description && <div className="muted small">{g.description}</div>}
                  </td>
                  <td>
                    {g.members.length ? g.members.map(userName).join('、') : '—'}
                    {(g.externalGroups ?? []).length > 0 && (
                      <div className="muted small">
                        企业用户组：{(g.externalGroups ?? []).join('、')}
                      </div>
                    )}
                  </td>
                  <td>{attrsLabel(g.attrs)}</td>
                  <td>{g.clearance === null ? '—' : clearanceLabel(g.clearance)}</td>
                  <td className="nowrap">
                    <button
                      type="button"
                      className="link"
                      aria-label={`编辑用户组 ${g.name}`}
                      onClick={() => setDialog({ kind: 'group', group: g })}
                    >
                      编辑
                    </button>{' '}
                    <button
                      type="button"
                      className="link danger"
                      aria-label={`删除用户组 ${g.name}`}
                      onClick={() => setConfirm(g)}
                    >
                      删除
                    </button>
                    {confirm?.id === g.id && (
                      <div className="confirm" role="alertdialog" aria-label="确认删除">
                        <p>删除用户组「{g.name}」？成员会失去该组授予的属性和密级。</p>
                        <button type="button" onClick={() => setConfirm(null)}>
                          取消
                        </button>
                        <button
                          type="button"
                          className="danger"
                          disabled={busy}
                          onClick={() => void remove(g)}
                        >
                          删除
                        </button>
                      </div>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>

      <section aria-labelledby="perm-users">
        <h3 id="perm-users">用户</h3>
        <p className="muted small">
          列出近期登录过平台的用户。属性和密级为身份源、用户组与个人授权合并后的结果。
        </p>
        <table className="grid" aria-label="用户">
          <thead>
            <tr>
              <th scope="col">用户</th>
              <th scope="col">用户组</th>
              <th scope="col">生效属性</th>
              <th scope="col">密级</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            {users.map((u) => (
              <tr key={u.userId}>
                <td>
                  {u.name}
                  <div className="muted small">
                    {u.userId}
                    {u.roles.includes('admin') && ' · 平台管理员'}
                  </div>
                </td>
                <td>
                  {u.groups.length ? u.groups.map(groupName).join('、') : '—'}
                  {(u.synced ?? []).length > 0 && (
                    <div className="muted small">
                      企业同步：{(u.synced ?? []).map(groupName).join('、')}
                    </div>
                  )}
                  {u.temporary.map((t) => (
                    <div key={t.groupId} className="muted small">
                      {groupName(t.groupId)}：临时，到 {new Date(t.endsAt).toLocaleString()}{' '}
                      <button
                        type="button"
                        className="link danger"
                        aria-label={`收回 ${u.userId} 在 ${groupName(t.groupId)} 的临时权限`}
                        disabled={busy}
                        onClick={() => void revoke(u, t.groupId)}
                      >
                        收回
                      </button>
                    </div>
                  ))}
                </td>
                <td>
                  {attrSources(u).length === 0
                    ? '—'
                    : attrSources(u).map((a) => (
                        <span
                          key={`${a.name}=${a.value}`}
                          className={`chip attr-chip from-${a.from === '身份源' ? 'id' : a.from === '用户组' ? 'group' : 'grant'}`}
                          title={`来自${a.from}`}
                        >
                          {a.name}：{a.value}
                          <span className="sr-only">（来自{a.from}）</span>
                        </span>
                      ))}
                </td>
                <td>{clearanceLabel(u.clearance)}</td>
                <td className="nowrap">
                  <button
                    type="button"
                    className="link"
                    aria-label={`个人授权 ${u.userId}`}
                    onClick={() => setDialog({ kind: 'grant', user: u })}
                  >
                    个人授权
                  </button>{' '}
                  <button
                    type="button"
                    className="link"
                    aria-label={`预览 ${u.userId} 的权限`}
                    onClick={() => onPreview(u.userId)}
                  >
                    预览
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        <p className="muted small legend">
          <span className="chip attr-chip from-id">身份源</span>
          <span className="chip attr-chip from-group">用户组</span>
          <span className="chip attr-chip from-grant">个人授权</span>
        </p>
      </section>

      {dialog?.kind === 'group' && (
        <GroupDialog
          groups={groups}
          editing={dialog.group}
          users={users}
          attributes={attributes}
          onSaved={(g) => {
            setNotice({ ok: true, text: `已保存用户组「${g.name}」` })
            onChanged()
          }}
          onClose={() => setDialog(null)}
        />
      )}
      {dialog?.kind === 'grant' && (
        <GrantDialog
          user={dialog.user}
          attributes={attributes}
          onSaved={(u) => {
            setNotice({ ok: true, text: `已保存 ${u.userId} 的个人授权` })
            onChanged()
          }}
          onClose={() => setDialog(null)}
        />
      )}
    </div>
  )
}
