import { ConfirmDialog } from '../ui'
import { useState } from 'react'
import { formatTime, type FileView } from '../../lib/datasource'

/** Earlier contents of an uploaded file source, each of which can be put back. */
export function FileHistory({
  file,
  busy,
  onRestore,
}: {
  file: FileView
  busy: boolean
  onRestore: (revision: number) => Promise<void>
}) {
  const [asking, setAsking] = useState<FileView['versions'][number] | null>(null)
  if (file.versions.length === 0) {
    return <p className="empty">还没有历史版本。更新文件后，可以在这里恢复之前的内容。</p>
  }
  return (
    <>
      <p className="mb-3 text-xs text-muted">
        保留最近 5
        个被替换的版本。恢复后当前内容也会进入历史。如果配置了定时刷新目录，下次刷新仍会使用目录中的文件。
      </p>
      <table aria-label="历史版本" className="grid">
        <thead>
          <tr>
            <th scope="col">导入时间</th>
            <th scope="col">文件</th>
            <th scope="col">行数</th>
            <th scope="col">导入人</th>
            <th scope="col">操作</th>
          </tr>
        </thead>
        <tbody>
          {file.versions.map((v) => (
            <tr key={v.revision}>
              <td className="bi-num">{formatTime(v.savedAt)}</td>
              <td>{v.fileName ?? '—'}</td>
              <td className="bi-num">{v.rows}</td>
              <td>{v.savedBy}</td>
              <td>
                <button
                  type="button"
                  aria-haspopup="dialog"
                  disabled={busy}
                  onClick={() => setAsking(v)}
                >
                  恢复
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {asking && (
        <ConfirmDialog
          title="恢复文件版本"
          name={`${asking.fileName || '文件快照'} · v${asking.revision}`}
          description={`将恢复 ${formatTime(asking.savedAt)} 导入的 ${asking.rows} 行数据。当前内容会保留在历史版本中，定时刷新设置不变。`}
          action="确认恢复"
          busy={busy}
          onClose={() => setAsking(null)}
          onConfirm={() => void onRestore(asking.revision).then(() => setAsking(null))}
        />
      )}
    </>
  )
}
