import {
  CalendarDays,
  FileSpreadsheet,
  LockKeyhole,
  SlidersHorizontal,
  Trash2,
  X,
} from 'lucide-react'
import { useState } from 'react'
import { formatTime } from '../../lib/datasource'
import { draftFields, filePrompt, metricLabel, type QuestionFile } from '../../lib/questionFiles'
import { BiSelect } from '../ui'

export function FileAttachment({
  file,
  busy,
  onAdjust,
  onRemove,
  onDelete,
}: {
  file: QuestionFile
  busy: boolean
  onAdjust: () => void
  onRemove: () => void
  onDelete: () => void
}) {
  const { settings } = file
  return (
    <ul className="pinned m-0 mb-2 list-none p-0" aria-label="限定的数据">
      <li className="bi-file-attachment flex min-w-0 items-center gap-2 rounded-lg bg-surface-secondary px-2.5 py-2">
        <span className="inline-flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-[var(--bi-teal-soft)] text-[var(--bi-teal)]">
          <FileSpreadsheet size={19} aria-hidden="true" />
        </span>
        <div className="min-w-0 flex-1">
          <div className="truncate text-[13px] font-semibold" title={file.name}>
            {file.name}
          </div>
          <div className="bi-num truncate text-[11px] text-muted">
            {file.rows.toLocaleString()} 行 · {settings.columns} 列
            {settings.excluded > 0 ? ' · 已排除 ' + settings.excluded + ' 列' : ''}
          </div>
        </div>
        <button
          type="button"
          aria-label="调整文件字段"
          className="inline-flex shrink-0 cursor-pointer items-center gap-1 rounded-md px-2 py-1 text-xs font-medium hover:bg-surface"
          disabled={busy}
          onClick={onAdjust}
        >
          <SlidersHorizontal size={14} aria-hidden="true" />
          调整
        </button>
        <button
          type="button"
          className="bi-icon-btn shrink-0"
          disabled={busy}
          title="删除文件"
          aria-label="删除文件"
          onClick={onDelete}
        >
          <Trash2 size={14} />
        </button>
        <button
          type="button"
          className="bi-icon-btn shrink-0"
          title="取消限定，文件仍可在最近上传中使用"
          disabled={busy}
          aria-label={`取消限定「${file.name}」`}
          onClick={onRemove}
        >
          <X size={15} />
        </button>
      </li>
    </ul>
  )
}

/** 快捷字段生成可见问句。手写草稿不替换，也不向后端追加不可见条件。 */
export function FilePrompt({
  file,
  value,
  busy,
  fill,
}: {
  file: QuestionFile
  value: string
  busy: boolean
  fill: (question: string) => void
}) {
  const drafted = draftFields(file, value)
  const [suggestion, setSuggestion] = useState<{ metric: string; group: string; draft: string }>()
  const current = drafted.custom && suggestion?.draft === value ? suggestion : drafted
  const metric = current.metric || file.metrics[0] || '记录数'
  const change = (m: string, g: string) => {
    if (drafted.custom) setSuggestion({ metric: m, group: g, draft: value })
    else {
      setSuggestion(undefined)
      fill(filePrompt(m, g))
    }
  }
  const date = file.settings.times.find((f) => f.key === file.settings.timeField)?.name
  return (
    <div className="bi-file-prompt mt-1.5 flex flex-col gap-2">
      <div className="flex min-w-0 flex-wrap items-center gap-1.5">
        <BiSelect
          size="sm"
          aria-label="文件问数指标"
          value={metric}
          disabled={busy}
          wrapperClassName="max-w-[49%]"
          onChange={(e) => change(e.target.value, current.group)}
        >
          {file.metrics.map((m) => (
            <option value={m} key={m}>
              {metricLabel(file, m)}
            </option>
          ))}
        </BiSelect>
        {!!file.dimensions.length && (
          <BiSelect
            size="sm"
            aria-label="文件问数分组"
            value={current.group}
            disabled={busy}
            wrapperClassName="max-w-[48%]"
            onChange={(e) => change(metric, e.target.value)}
          >
            <option value="">选择分组</option>
            {file.dimensions.map((g) => (
              <option value={g} key={g}>
                按{g}分组
              </option>
            ))}
          </BiSelect>
        )}
        <span className="inline-flex min-w-0 items-center gap-1 px-1 text-[11px] text-muted">
          <CalendarDays size={13} className="shrink-0" aria-hidden="true" />
          <span className="truncate">{date ? '按' + date + '筛选 · 默认整表' : '不限日期'}</span>
        </span>
      </div>
      {drafted.custom && suggestion?.draft === value && (
        <div className="flex items-center gap-2 text-xs" role="status">
          <span className="truncate">{filePrompt(metric, current.group)}</span>
          <button
            type="button"
            disabled={busy}
            className="bi-link-btn shrink-0"
            onClick={() => {
              fill(filePrompt(metric, current.group))
              setSuggestion(undefined)
            }}
          >
            替换草稿
          </button>
          <button
            type="button"
            className="bi-link-btn shrink-0"
            onClick={() => setSuggestion(undefined)}
          >
            取消
          </button>
        </div>
      )}
      <span className="bi-num flex min-w-0 items-center gap-1 text-[11px] text-muted">
        <LockKeyhole size={12} className="shrink-0" aria-hidden="true" />
        仅自己可见 · {formatTime(file.expiresAt)} 到期
      </span>
    </div>
  )
}
