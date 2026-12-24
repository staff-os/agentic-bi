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
  const [asking, setAsking] = useState<number | null>(null)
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
                {asking === v.revision ? (
                  <span className="bi-inline-row">
                    <button
                      type="button"
                      className="primary"
                      disabled={busy}
                      onClick={() => void onRestore(v.revision).then(() => setAsking(null))}
                    >
                      确认恢复
                    </button>
                    <button type="button" disabled={busy} onClick={() => setAsking(null)}>
                      取消
                    </button>
                  </span>
                ) : (
                  <button type="button" disabled={busy} onClick={() => setAsking(v.revision)}>
                    恢复
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  )
}
