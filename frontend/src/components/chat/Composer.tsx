import { Button } from '@heroui/react'
import { BiSelect } from '../ui'
import { defaultLabel, type ModelOptions } from '../../lib/models'
import { AtSign, Database, Search, SendHorizontal, X } from 'lucide-react'
import { useId, useRef, useState, type KeyboardEvent, type RefObject } from 'react'
import {
  dropMention,
  filterChoices,
  mentionAt,
  pin,
  type DataChoice,
  type PinnedDataset,
} from '../../lib/workspace'

/** Most rows the box grows to before it scrolls. */
const MAX_ROWS = 8

/**
 * The question box: several lines (Enter sends, Shift+Enter breaks the line, never while an input
 * method is composing), {@code @} or the button to pick data, and the datasets the conversation is
 * limited to.
 */
export function Composer({
  models,
  modelId,
  onModelChange,
  onRefreshModels,
  onBusiness,
  value,
  onChange,
  onSend,
  sending,
  busy,
  pinned,
  onPinnedChange,
  choices,
  unavailable,
  placeholder,
  large = false,
  inputRef,
}: {
  models: ModelOptions | null
  modelId: string
  onModelChange: (id: string) => void
  onRefreshModels: () => void
  onBusiness?: () => void
  value: string
  onChange: (text: string) => void
  onSend: () => void
  /** 点击发送后，在服务端回传提问前显示发送中。 */
  sending: boolean
  busy: boolean
  pinned: PinnedDataset[]
  onPinnedChange: (list: PinnedDataset[]) => void
  choices: DataChoice[]
  unavailable?: PinnedDataset | undefined
  placeholder: string
  /** The big box of a new task. */
  large?: boolean
  inputRef?: RefObject<HTMLTextAreaElement | null>
}) {
  const id = useId()
  const missing = !!modelId && models !== null && !models.models.some((m) => m.id === modelId)
  const own = useRef<HTMLTextAreaElement | null>(null)
  const box = inputRef ?? own
  // The picker: opened by typing @ (start = where the @ is) or by the button (start = null).
  const [picker, setPicker] = useState<{ start: number | null; query: string } | null>(null)
  const [active, setActive] = useState(0)
  const [notice, setNotice] = useState<string | null>(null)
  const search = useRef<HTMLInputElement | null>(null)
  const listed = picker ? filterChoices(choices, picker.query) : []
  const rows = Math.min(MAX_ROWS, Math.max(large ? 3 : 2, value.split('\n').length))

  const follow = (text: string, caret: number) => {
    const m = mentionAt(text, caret)
    setPicker((p) => (m ? { start: m.start, query: m.query } : p && p.start === null ? p : null))
    setActive(0)
  }

  const choose = (c: DataChoice) => {
    if (!c.metrics.length) return
    const r = pin(
      pinned.filter((d) => d.key !== unavailable?.key),
      { key: c.key, name: c.name },
    )
    setNotice(r.refused)
    onPinnedChange(r.list)
    const el = box.current
    if (picker && picker.start !== null && el) {
      const { text, caret } = dropMention(value, el.selectionStart, picker.start)
      onChange(text)
      requestAnimationFrame(() => {
        el.focus()
        el.setSelectionRange(caret, caret)
      })
    } else {
      el?.focus()
    }
    setPicker(null)
  }

  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (picker) {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault()
        const step = e.key === 'ArrowDown' ? 1 : -1
        setActive((a) => (listed.length ? (a + step + listed.length) % listed.length : 0))
        return
      }
      if (e.key === 'Escape') {
        e.preventDefault()
        setPicker(null)
        return
      }
      if (e.key === 'Enter' && !e.nativeEvent.isComposing) {
        e.preventDefault()
        if (listed[active]) choose(listed[active])
        return
      }
    }
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault()
      if (!busy && !missing && !unavailable && value.trim()) onSend()
    }
  }

  const listId = `${id}-data`
  return (
    <form
      className={`composer relative flex flex-col rounded-xl border border-border bg-surface transition-[border-color,box-shadow] duration-150 focus-within:border-accent focus-within:ring-2 focus-within:ring-accent/15 ${
        large ? 'large p-4 shadow-sm' : 'px-3.5 py-2.5 shadow-2xs'
      }`}
      onSubmit={(e) => {
        e.preventDefault()
        if (!busy && !missing && !unavailable && value.trim()) onSend()
      }}
    >
      {pinned.length > 0 && (
        <ul
          className="pinned m-0 mb-2 flex list-none flex-wrap gap-1.5 p-0"
          aria-label="限定的数据"
        >
          {pinned.map((d) => (
            <li key={d.key} className="chip bi-teal-chip">
              <Database className="h-3 w-3 shrink-0" aria-hidden="true" />
              <span>{d.name}</span>
              <button
                type="button"
                className="inline-flex h-4 w-4 cursor-pointer items-center justify-center rounded-full border-0 bg-transparent p-0 text-current opacity-70 hover:opacity-100"
                aria-label={`取消限定「${d.name}」`}
                onClick={() => onPinnedChange(pinned.filter((x) => x.key !== d.key))}
              >
                <X className="h-3 w-3" aria-hidden="true" />
              </button>
            </li>
          ))}
        </ul>
      )}

      {missing && (
        <p role="status" className="mb-2 text-xs text-muted">
          之前选择的模型已不可用，请切换模型后发送。
        </p>
      )}
      {unavailable && (
        <p role="status" className="mb-2 text-xs text-muted">
          「{unavailable.name}」暂无可用指标。请用「@
          选择数据」切换数据集，或联系数据管理员配置指标和权限。
        </p>
      )}
      <label htmlFor={`${id}-q`} className="visually-hidden">
        问题
      </label>
      <textarea
        id={`${id}-q`}
        ref={box}
        rows={rows}
        value={value}
        placeholder={placeholder}
        maxLength={2000}
        aria-autocomplete="list"
        aria-controls={picker ? listId : undefined}
        aria-activedescendant={picker && listed[active] ? `${listId}-${active}` : undefined}
        className={`bi-composer-input w-full resize-none border-0 bg-transparent text-foreground placeholder:text-muted focus:outline-none ${
          large ? 'text-[15px] leading-relaxed' : 'text-sm leading-relaxed'
        }`}
        onChange={(e) => {
          onChange(e.target.value)
          follow(e.target.value, e.target.selectionStart)
        }}
        onKeyDown={onKeyDown}
        onBlur={() =>
          window.setTimeout(() => setPicker((p) => (p?.start === null ? p : null)), 150)
        }
      />

      {picker && (
        <div
          className={`data-picker absolute right-3 left-3 z-30 rounded-xl border border-border bg-overlay p-2 shadow-xl ${
            large ? 'top-full mt-2' : 'bottom-full mb-2'
          }`}
        >
          {picker.start === null && (
            <div className="relative mb-2">
              <Search
                className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-muted"
                aria-hidden="true"
              />
              <input
                aria-label="搜索数据"
                placeholder="按数据集或指标名称搜索"
                ref={search}
                value={picker.query}
                className="bi-input bi-input-sm w-full pr-3 pl-8"
                onChange={(e) => {
                  setPicker({ start: null, query: e.target.value })
                  setActive(0)
                }}
                onKeyDown={(e) => {
                  if (e.key === 'Escape') setPicker(null)
                  if (e.key === 'Enter' && !e.nativeEvent.isComposing) {
                    e.preventDefault()
                    if (listed[active]) choose(listed[active])
                  }
                  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
                    e.preventDefault()
                    const step = e.key === 'ArrowDown' ? 1 : -1
                    setActive((a) =>
                      listed.length ? (a + step + listed.length) % listed.length : 0,
                    )
                  }
                }}
              />
            </div>
          )}
          <ul
            id={listId}
            role="listbox"
            aria-label="选择数据"
            className="m-0 flex max-h-60 list-none flex-col gap-0.5 overflow-y-auto p-0"
          >
            {listed.length === 0 && (
              <li
                role="option"
                aria-disabled="true"
                aria-selected="false"
                className="empty px-3 py-4 text-center text-xs text-muted"
              >
                {choices.some((c) => !c.metrics.length)
                  ? '没有匹配的可用数据集。暂无可用指标的数据集无法选择，请联系数据管理员配置指标和权限。'
                  : '没有匹配的数据'}
              </li>
            )}
            {listed.map((c, i) => (
              <li
                key={c.key}
                id={`${listId}-${i}`}
                role="option"
                aria-selected={i === active}
                tabIndex={-1}
                className={`flex cursor-pointer flex-col gap-0.5 rounded-lg px-3 py-2 text-xs transition-colors ${
                  i === active
                    ? 'active bg-accent-soft text-accent-soft-foreground'
                    : 'text-foreground hover:bg-surface-secondary'
                }`}
                onMouseDown={(e) => {
                  e.preventDefault()
                  choose(c)
                }}
              >
                <strong className="font-semibold">{c.name}</strong>
                <span className="muted truncate text-[11px] text-muted">
                  {c.metrics.slice(0, 4).join('、')}
                </span>
              </li>
            ))}
          </ul>
        </div>
      )}

      <div className="composer-bar @container mt-2 flex flex-wrap items-center justify-between gap-2 border-t border-separator pt-2">
        <div className="flex min-w-0 flex-wrap items-center gap-2">
          <button
            type="button"
            aria-label="@ 选择数据"
            className="ghost inline-flex cursor-pointer items-center gap-1 rounded-md border border-border bg-surface-secondary/70 px-2.5 py-1 text-xs font-medium text-muted transition-[color,border-color] hover:border-foreground/30 hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent"
            aria-expanded={picker !== null}
            onClick={() => {
              setPicker((p) => (p ? null : { start: null, query: '' }))
              setActive(0)
              requestAnimationFrame(() => search.current?.focus())
            }}
          >
            <AtSign className="h-3.5 w-3.5" aria-hidden="true" />
            <span>选择数据</span>
          </button>
          {onBusiness && (
            <button
              type="button"
              className="bi-link-btn text-xs"
              onClick={onBusiness}
              disabled={busy}
            >
              对象问数
            </button>
          )}
          <BiSelect
            size="sm"
            aria-label="问数模型"
            title={
              modelId ? models?.models.find((m) => m.id === modelId)?.name : defaultLabel(models)
            }
            wrapperClassName="min-w-0 max-w-[min(46vw,220px)]"
            className="truncate text-xs"
            value={modelId}
            onFocus={onRefreshModels}
            onChange={(e) => onModelChange(e.target.value)}
            disabled={busy}
          >
            <option value="">{defaultLabel(models)}</option>
            {modelId && (!models || missing) && (
              <option value={modelId} disabled>
                {missing ? '原模型已停用' : '加载中…'}
              </option>
            )}
            {models?.models.map((m) => (
              <option key={m.id} value={m.id}>
                {m.name}
              </option>
            ))}
          </BiSelect>
          {notice && (
            <span className="notice text-xs text-warning-soft-foreground" role="status">
              {notice}
            </span>
          )}
        </div>

        <div className="ml-auto flex items-center gap-3">
          <span className="hint hidden text-[11px] text-muted @min-[570px]:inline">
            Enter 发送，Shift+Enter 换行
          </span>
          <Button
            type="submit"
            variant="primary"
            size="sm"
            className="send gap-1.5 rounded-lg px-3.5"
            isDisabled={busy || missing || !!unavailable || !value.trim()}
          >
            <span>{sending ? '发送中…' : '发送'}</span>
            <SendHorizontal className="h-3.5 w-3.5" aria-hidden="true" />
          </Button>
        </div>
      </div>
    </form>
  )
}
