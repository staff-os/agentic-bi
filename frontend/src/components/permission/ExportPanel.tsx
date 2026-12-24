import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { ExportSetting, PermissionUser, UserGroup } from '../../lib/permissions'
import { TargetPicker } from './TargetPicker'

/** 谁可以把数据带出平台。问数、自助分析、看板和报告下载共用这一项设置。 */
export function ExportPanel({ users, groups }: { users: PermissionUser[]; groups: UserGroup[] }) {
  const [saved, setSaved] = useState<ExportSetting | null>(null)
  const [draft, setDraft] = useState<ExportSetting | null>(null)
  const [notice, setNotice] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    api.permissions.exportAccess().then(
      (s) => {
        setSaved(s)
        setDraft(s)
      },
      (e: Error) => setNotice({ ok: false, text: e.message }),
    )
  }, [])

  const edit = (next: ExportSetting) => {
    setDraft(next)
    setNotice(null)
  }
  const save = async (s: ExportSetting) => {
    setBusy(true)
    setNotice(null)
    try {
      const next = await api.permissions.saveExportAccess(s.version, s.restricted, s.allowed)
      setSaved(next)
      setDraft(next)
      setNotice({ ok: true, text: '导出权限已保存，立即生效。' })
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
    } finally {
      setBusy(false)
    }
  }
  const dirty = JSON.stringify(saved) !== JSON.stringify(draft)

  return (
    <section className="perm-block export-access" aria-labelledby="perm-export">
      <h3 id="perm-export">导出权限</h3>
      <p className="muted small">
        适用于问数结果、自助分析、看板和分析报告的下载，不影响在平台内查看。各数据集还可以单独限制可导出的字段密级。
      </p>
      {notice && (
        <p className={`notice ${notice.ok ? 'ok' : 'bad'}`} role={notice.ok ? 'status' : 'alert'}>
          {notice.text}
        </p>
      )}
      {draft && (
        <>
          <fieldset className="inline">
            <legend>谁可以导出</legend>
            <label className="bi-choice">
              <input
                type="radio"
                name="export-access"
                checked={!draft.restricted}
                onChange={() => edit({ ...draft, restricted: false })}
              />
              能看到数据的人
            </label>
            <label className="bi-choice">
              <input
                type="radio"
                name="export-access"
                checked={draft.restricted}
                onChange={() => edit({ ...draft, restricted: true })}
              />
              仅指定的人和平台管理员
            </label>
          </fieldset>
          {draft.restricted && (
            <TargetPicker
              label="可以导出"
              users={draft.allowed.users}
              groups={draft.allowed.groups}
              allUsers={users}
              allGroups={groups}
              onChange={(u, g) =>
                edit({ ...draft, allowed: { everyone: false, users: u, groups: g } })
              }
            />
          )}
          <button
            type="button"
            className="primary w-fit"
            disabled={!dirty || busy}
            onClick={() => void save(draft)}
          >
            {busy ? '保存中…' : '保存导出权限'}
          </button>
        </>
      )}
    </section>
  )
}
