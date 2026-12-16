import type { PermissionUser, UserGroup } from '../../lib/permissions'
import { toggleId } from '../../lib/permissions'

/**
 * Users (and optionally user groups) as removable chips, with pickers to add more. Used for rule
 * targets, the whitelist and group members.
 */
export function TargetPicker({
  label,
  users,
  groups,
  allUsers,
  allGroups,
  onChange,
}: {
  /** What is being picked, e.g. "适用对象"; names the list and the pickers. */
  label: string
  users: string[]
  /** Null when only users can be picked. */
  groups: string[] | null
  allUsers: PermissionUser[]
  allGroups: UserGroup[]
  onChange: (users: string[], groups: string[]) => void
}) {
  const userName = (id: string) => {
    const u = allUsers.find((x) => x.userId === id)
    return u ? `${u.name}（${id}）` : id
  }
  const groupName = (id: string) => allGroups.find((g) => g.id === id)?.name ?? id
  const g = groups ?? []
  const freeUsers = allUsers.filter((u) => !users.includes(u.userId))
  const freeGroups = allGroups.filter((x) => !g.includes(x.id))
  return (
    <div className="targets">
      <div className="chips" role="list" aria-label={label}>
        {g.map((id) => (
          <span className="chip group-chip" role="listitem" key={`g:${id}`}>
            用户组 {groupName(id)}
            <button
              type="button"
              aria-label={`移除用户组 ${groupName(id)}`}
              onClick={() => onChange(users, toggleId(g, id))}
            >
              ✕
            </button>
          </span>
        ))}
        {users.map((id) => (
          <span className="chip" role="listitem" key={`u:${id}`}>
            {userName(id)}
            <button
              type="button"
              aria-label={`移除用户 ${id}`}
              onClick={() => onChange(toggleId(users, id), g)}
            >
              ✕
            </button>
          </span>
        ))}
      </div>
      {users.length === 0 && g.length === 0 && <p className="muted small">未选择</p>}
      <div className="target-row">
        <select
          aria-label={`${label}：添加用户`}
          value=""
          disabled={freeUsers.length === 0}
          onChange={(e) => {
            if (e.target.value) onChange([...users, e.target.value], g)
          }}
        >
          <option value="">+ 添加用户</option>
          {freeUsers.map((u) => (
            <option key={u.userId} value={u.userId}>
              {u.name}（{u.userId}）
            </option>
          ))}
        </select>
        {groups !== null && (
          <select
            aria-label={`${label}：添加用户组`}
            value=""
            disabled={freeGroups.length === 0}
            onChange={(e) => {
              if (e.target.value) onChange(users, [...g, e.target.value])
            }}
          >
            <option value="">+ 添加用户组</option>
            {freeGroups.map((x) => (
              <option key={x.id} value={x.id}>
                {x.name}
              </option>
            ))}
          </select>
        )}
      </div>
    </div>
  )
}
