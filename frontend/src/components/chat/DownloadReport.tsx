import { Download } from 'lucide-react'
import { useState } from 'react'
import { api } from '../../lib/api'
import { saveFile } from '../dashboard/viewerHooks'

/** Saves a report as a Markdown file. The server writes it for what the reader may see now. */
export function DownloadReport({
  sessionId,
  seq,
  iconOnly = false,
}: {
  sessionId: string
  seq: number
  /** For tool bars: the name is only read out and shown as a tooltip. */
  iconOnly?: boolean
}) {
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
        title={iconOnly ? '下载报告（Markdown 文件）' : '保存为 Markdown 文件'}
        aria-label={iconOnly ? '下载报告' : undefined}
        className={`inline-flex cursor-pointer items-center text-muted transition-colors hover:bg-surface-secondary hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-accent disabled:cursor-default disabled:opacity-60 ${
          iconOnly
            ? 'h-8 w-8 justify-center rounded-md border-0 bg-transparent'
            : 'gap-1 rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium'
        }`}
      >
        <Download className={iconOnly ? 'h-4 w-4' : 'h-3.5 w-3.5'} aria-hidden="true" />
        {!iconOnly && <span>下载报告</span>}
      </button>
      {error && (
        <span role="alert" className="text-xs text-danger">
          {error}
        </span>
      )}
    </span>
  )
}
