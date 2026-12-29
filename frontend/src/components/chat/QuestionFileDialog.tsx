import { Button } from '@heroui/react'
import {
  Check,
  FileSpreadsheet,
  Hash,
  PanelRightClose,
  ShieldCheck,
  TableProperties,
  Type,
} from 'lucide-react'
import { useEffect, useId, useRef, useState } from 'react'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import {
  aggregations,
  canReuse,
  inspectChoices,
  metricLabel,
  savedChoices,
  type FileChoices,
  type FileInspection,
  type QuestionFile,
} from '../../lib/questionFiles'
import { Field } from '../Field'
import { BiDialog, BiSelect } from '../ui'
import type { FileEditor, useFileAttachment } from './useFileAttachment'

type Attachment = ReturnType<typeof useFileAttachment>

export function RecentFiles({ recent, status, error, close, reuse }: Attachment) {
  return (
    <BiDialog
      title="最近上传"
      subtitle="仅自己可见，使用已有设置，不延长文件有效期。"
      onClose={close}
    >
      {error ? (
        <p role="alert" className="text-danger">
          {error}
        </p>
      ) : status ? (
        <p role="status">{status}</p>
      ) : !recent.length ? (
        <p className="text-muted">
          还没有可用文件。请用「上传文件」选择 Excel、CSV 或制表符分隔的文本表格。
        </p>
      ) : (
        <ul className="m-0 list-none divide-y divide-separator p-0">
          {recent.map((item) => (
            <li key={item.key} className="flex min-w-0 items-center gap-3 py-3">
              <FileSpreadsheet
                size={18}
                className="shrink-0 text-[var(--bi-teal)]"
                aria-hidden="true"
              />
              <div className="min-w-0 grow wrap-anywhere">
                <strong>{item.name}</strong>
                <p className="bi-num m-0 text-xs text-muted">
                  {item.rows} 行 · {item.metrics.map((m) => metricLabel(item, m)).join('、')} ·{' '}
                  {formatTime(item.expiresAt)} 到期
                </p>
              </div>
              <button
                type="button"
                className="bi-link-btn shrink-0"
                aria-label={`使用文件「${item.name}」`}
                onClick={() => void reuse(item.key)}
              >
                使用
              </button>
            </li>
          ))}
        </ul>
      )}
    </BiDialog>
  )
}

function storedInspection(file: QuestionFile): FileInspection {
  const { sheet, times, measures, excluded } = file.settings
  return {
    sheet,
    sheets: [],
    times,
    measures,
    excluded,
    dimensions: file.dimensions,
    rows: file.rows,
    suggestedSums: [],
  }
}

function Measures({
  info,
  choices,
  onChange,
  panel,
}: {
  info: FileInspection
  choices: FileChoices
  onChange: (next: FileChoices) => void
  panel: boolean
}) {
  const unknown = info.measures.filter((f) => !info.suggestedSums.includes(f.key))
  const [lastChoice, setLastChoice] = useState(choices.methods)
  return (
    <fieldset className="m-0 min-w-0 border-0 p-0">
      <legend className="mb-1 text-sm font-semibold">数值汇总</legend>
      <p className="mb-3 text-xs leading-relaxed text-muted">
        {!panel && unknown.length > 0
          ? '汇总方式不明确的列默认不使用，请按需选择。'
          : '选择每列的汇总方式。'}
        记录数始终可用。
      </p>
      <div className="divide-y divide-separator rounded-lg border border-border">
        {info.measures.map((f) => {
          const method = choices.methods[f.key] ?? ''
          const change = (fn: string) => {
            if (fn) setLastChoice((previous) => ({ ...previous, [f.key]: fn }))
            onChange({ ...choices, methods: { ...choices.methods, [f.key]: fn } })
          }
          return (
            <div key={f.key} className="flex min-w-0 items-center justify-between gap-3 px-3 py-2">
              <div className="flex min-w-0 items-center gap-2">
                {panel ? (
                  <label className="bi-choice">
                    <input
                      type="checkbox"
                      checked={!!method}
                      onChange={(e) => change(e.target.checked ? lastChoice[f.key] || 'SUM' : '')}
                      disabled={!info.suggestedSums.includes(f.key) && !lastChoice[f.key]}
                    />
                    <span className="wrap-anywhere">{f.name}</span>
                  </label>
                ) : (
                  <>
                    <Hash size={14} className="shrink-0 text-[var(--bi-teal)]" aria-hidden="true" />
                    <span className="wrap-anywhere">{f.name}</span>
                  </>
                )}
              </div>
              <BiSelect
                aria-label={f.name + '的汇总方式'}
                size="sm"
                wrapperClassName="w-28 shrink-0"
                value={method}
                onChange={(e) => change(e.target.value)}
              >
                <option value="">不使用</option>
                {Object.entries(aggregations).map(([key, label]) => (
                  <option key={key} value={key}>
                    {label}
                  </option>
                ))}
              </BiSelect>
            </div>
          )
        })}
      </div>
    </fieldset>
  )
}

/** 歧义确认和字段调整共用工作表、时间及聚合设置，用户应用前只修改本地草稿。 */
export default function QuestionFileDialog({
  editor,
  compact,
  status,
  error,
  onSave,
  onClose,
  clearError,
  draftGroup,
  customDraft,
  available,
}: {
  editor: FileEditor
  compact: boolean
  status: string
  error: string
  onSave: Attachment['save']
  onClose: () => void
  clearError: () => void
  draftGroup: string
  customDraft: boolean
  available: boolean
}) {
  const id = useId()
  const panel = editor.kind === 'panel'
  const existing = panel ? editor.file : undefined
  const source = editor.local?.source
  const initial =
    editor.kind === 'panel'
      ? (editor.local?.info ?? storedInspection(editor.file))
      : editor.local.info
  const [info, setInfo] = useState(initial)
  const [sheet, setSheet] = useState(initial.sheet)
  const [choices, setChoices] = useState<FileChoices>(() =>
    existing ? savedChoices(existing.settings) : inspectChoices(initial).choices,
  )
  const [group, setGroup] = useState(draftGroup)
  const [reading, setReading] = useState(false)
  const [problem, setProblem] = useState('')
  const latest = useRef(0)
  const cancelButton = useRef<HTMLButtonElement>(null)
  const desktop = panel && !compact
  useEffect(() => {
    if (!desktop) return
    cancelButton.current?.focus()
  }, [desktop])
  useEffect(() => {
    if (!desktop) return
    const escape = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !event.defaultPrevented) onClose()
    }
    document.addEventListener('keydown', escape)
    return () => document.removeEventListener('keydown', escape)
  }, [desktop, onClose])

  async function changeSheet(next: string) {
    if (!source) return
    const turn = ++latest.current
    setSheet(next)
    setProblem('')
    clearError()
    setReading(true)
    setGroup('')
    try {
      const result =
        next === initial.sheet ? initial : await api.questionFiles.inspect(source, next)
      if (latest.current !== turn) return
      setInfo(result)
      setChoices(
        existing && result.sheet === existing.settings.sheet
          ? savedChoices(existing.settings)
          : inspectChoices(result).choices,
      )
    } catch (e) {
      if (latest.current === turn) setProblem((e as Error).message)
    } finally {
      if (latest.current === turn) setReading(false)
    }
  }

  const busy = !!status
  const ready = !reading && !problem && sheet === info.sheet && info.rows > 0
  const needsDate = info.times.length > 1 && !choices.timeField
  const disabled = !ready || needsDate || !available
  const update = (value: FileChoices) => {
    clearError()
    setChoices(value)
  }
  const saved = { ...choices, timeField: choices.timeField === 'none' ? '' : choices.timeField }
  const useOriginal = existing && !canReuse(existing.settings, info.sheet, saved)
  const notice = !available ? '当前文件已失效，请关闭后重新上传。' : problem || error
  const action = busy ? status : panel ? '应用并收起' : '使用此文件'
  const body = (
    <form
      id={id}
      onSubmit={(e) => {
        e.preventDefault()
        if (!disabled && !busy)
          void onSave(editor, info, saved, group === draftGroup ? undefined : group)
      }}
    >
      <fieldset disabled={busy} className="m-0 flex min-w-0 flex-col gap-5 border-0 p-0">
        <div className="flex min-w-0 items-center gap-3 rounded-xl bg-surface-secondary p-3">
          <span className="inline-flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-[var(--bi-teal-soft)] text-[var(--bi-teal)]">
            <FileSpreadsheet size={22} aria-hidden="true" />
          </span>
          <div className="min-w-0 wrap-anywhere">
            <strong>{source?.name ?? existing?.name}</strong>
            <p className="bi-num m-0 mt-0.5 text-xs text-muted">
              {ready
                ? `${info.rows.toLocaleString()} 行 · ${info.dimensions.length + info.times.length + info.measures.length} 个可用字段`
                : reading
                  ? '正在识别工作表…'
                  : `${info.sheets.length} 张工作表`}
            </p>
          </div>
        </div>
        {(initial.sheets.length > 1 || (ready && info.times.length > 0)) && (
          <div className="bi-form-grid-2">
            {initial.sheets.length > 1 && (
              <Field label="工作表">
                {(input) => (
                  <BiSelect
                    id={input}
                    required
                    value={sheet}
                    onChange={(e) => void changeSheet(e.target.value)}
                  >
                    <option value="" disabled>
                      请选择工作表
                    </option>
                    {initial.sheets.map((s) => (
                      <option value={s.name} key={s.name}>
                        {s.name}
                      </option>
                    ))}
                  </BiSelect>
                )}
              </Field>
            )}
            {ready && info.times.length > 0 && (
              <Field label="日期字段">
                {(input) => (
                  <BiSelect
                    id={input}
                    required
                    value={choices.timeField || (info.times.length === 1 ? 'none' : '')}
                    onChange={(e) => update({ ...choices, timeField: e.target.value })}
                  >
                    {info.times.length > 1 && (
                      <option value="" disabled>
                        请选择日期字段
                      </option>
                    )}
                    {info.times.map((f) => (
                      <option key={f.key} value={f.key}>
                        {f.name}
                      </option>
                    ))}
                    <option value="none">不使用日期</option>
                  </BiSelect>
                )}
              </Field>
            )}
          </div>
        )}
        {ready && (
          <>
            {info.dimensions.length > 0 && (
              <div>
                <div className="mb-2 flex items-center justify-between">
                  <h4 className="m-0 text-sm font-semibold">
                    {panel ? '按什么分组' : '可分组字段'}
                  </h4>
                  {panel && group && (
                    <button
                      type="button"
                      className="bi-link-btn text-xs"
                      onClick={() => setGroup('')}
                    >
                      取消分组
                    </button>
                  )}
                </div>
                <div className="flex flex-wrap gap-2">
                  {info.dimensions.map((dim) =>
                    panel ? (
                      <button
                        className={
                          group === dim
                            ? 'bi-teal-chip max-w-full cursor-pointer wrap-anywhere'
                            : 'inline-flex max-w-full cursor-pointer items-center gap-1 rounded-md bg-surface-secondary px-2 py-1 text-xs wrap-anywhere text-muted hover:text-foreground'
                        }
                        type="button"
                        disabled={customDraft}
                        aria-pressed={group === dim}
                        key={dim}
                        onClick={() => setGroup(group === dim ? '' : dim)}
                      >
                        {group === dim ? (
                          <Check size={13} aria-hidden="true" />
                        ) : (
                          <Type size={13} aria-hidden="true" />
                        )}
                        {dim}
                      </button>
                    ) : (
                      <span
                        key={dim}
                        className="inline-flex max-w-full items-center gap-1 rounded-md bg-surface-secondary px-2 py-1 text-xs wrap-anywhere"
                      >
                        <Type size={13} aria-hidden="true" />
                        {dim}
                      </span>
                    ),
                  )}
                </div>
                {customDraft && panel && (
                  <p className="mt-2 text-xs leading-relaxed text-muted">
                    已保留手写草稿。分组按问句执行，清空草稿后可用字段生成问题。
                  </p>
                )}
              </div>
            )}
            {info.measures.length > 0 ? (
              <Measures panel={panel} info={info} choices={choices} onChange={update} />
            ) : (
              <p className="m-0 text-sm text-muted">可按记录数统计，空白行不计入。</p>
            )}
            <div className="flex gap-2 text-xs leading-relaxed text-muted">
              <ShieldCheck
                size={15}
                className="mt-0.5 shrink-0 text-[var(--bi-teal)]"
                aria-hidden="true"
              />
              <div>
                {info.excluded > 0 && (
                  <p className="mb-1">已排除 {info.excluded} 个敏感或无权使用的字段。</p>
                )}
                {panel ? (
                  <p>
                    {useOriginal
                      ? '将从原文件导入新配置，原回答不变。'
                      : '调整汇总方式后会保留原配置和历史回答。'}
                    {!source && ' 其他工作表和未保存的列需重新选择原文件。'}
                  </p>
                ) : (
                  <p>仅自己可用，保留 24 小时。未指定日期时统计整张表，原草稿会保留。</p>
                )}
              </div>
            </div>
          </>
        )}
      </fieldset>
    </form>
  )
  if (!desktop)
    return (
      <BiDialog
        title={panel ? '文件字段' : '确认文件设置'}
        className={panel ? 'bi-file-drawer' : undefined}
        subtitle={
          panel
            ? '按需调整分组和汇总方式。'
            : !ready
              ? '请选择要用于提问的工作表。'
              : needsDate
                ? '发现多个日期字段，请确认按哪一列筛选。'
                : '请核对本次提问使用的字段和汇总方式。'
        }
        onClose={onClose}
        busy={busy}
        action={{ form: id, label: action, disabled, error: notice }}
      >
        {body}
      </BiDialog>
    )
  return (
    <section
      className="bi-file-panel flex min-h-0 min-w-0 flex-col border-l border-separator bg-surface"
      aria-label="文件字段"
    >
      <header className="flex h-[52px] shrink-0 items-center justify-between border-b border-separator px-5">
        <h3 className="m-0 inline-flex items-center gap-2 text-sm font-semibold">
          <TableProperties size={17} aria-hidden="true" />
          文件字段
        </h3>
        <button
          ref={cancelButton}
          type="button"
          className="bi-icon-btn"
          aria-label="收起字段面板"
          disabled={busy}
          onClick={onClose}
        >
          <PanelRightClose size={16} />
        </button>
      </header>
      <div className="min-h-0 flex-1 overflow-auto px-5 py-5">{body}</div>
      <footer className="shrink-0 border-t border-separator px-5 py-4">
        {notice && (
          <p role="alert" className="mb-2 text-xs text-danger">
            {notice}
          </p>
        )}
        <div className="flex items-center justify-end gap-2">
          <Button size="sm" type="button" variant="secondary" isDisabled={busy} onPress={onClose}>
            取消
          </Button>
          <Button size="sm" type="submit" form={id} variant="primary" isDisabled={busy || disabled}>
            {action}
          </Button>
        </div>
      </footer>
    </section>
  )
}
