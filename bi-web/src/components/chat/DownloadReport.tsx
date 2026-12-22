import { Download } from 'lucide-react'
import { useState } from 'react'
import { api } from '../../lib/api'
import { saveFile } from '../dashboard/viewerHooks'

/** Saves a report as a Markdown file. The server writes it for what the reader may see now. */
export function DownloadReport({ sessionId, seq }: { sessionId: string; seq: number }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const download = async () => {
    setBusy(true)
    setError(null)
    try {
      const { blob, fileName } = await api.downloadReport(sessionId, seq)
      saveFile(blob, fileName)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <span className="inline-flex flex-wrap items-center gap-2">
      <button
        type="button"
        disabled={busy}
        onClick={() => void download()}
        title="保存为 Markdown 文件"
        className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-muted transition-colors hover:bg-surface-secondary hover:text-foreground disabled:cursor-default disabled:opacity-60"
      >
        <Download className="h-3.5 w-3.5" aria-hidden="true" />
        <span>下载报告</span>
      </button>
      {error && (
        <span role="alert" className="text-xs text-danger">
          {error}
        </span>
      )}
    </span>
  )
}
