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
  value,
  onChange,
  onSend,
  busy,
  pinned,
  onPinnedChange,
  choices,
  placeholder,
  large = false,
  inputRef,
}: {
  value: string
  onChange: (text: string) => void
  onSend: () => void
  /** The assistant is still on the previous message. */
  busy: boolean
  pinned: PinnedDataset[]
  onPinnedChange: (list: PinnedDataset[]) => void
  choices: DataChoice[]
  placeholder: string
  /** The big box of a new task. */
  large?: boolean
  inputRef?: RefObject<HTMLTextAreaElement | null>
}) {
  const id = useId()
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
    const r = pin(pinned, { key: c.key, name: c.name })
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
      if (e.key === 'Enter' && !e.nativeEvent.isComposing && listed[active]) {
        e.preventDefault()
        choose(listed[active])
        return
      }
    }
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault()
      if (!busy && value.trim()) onSend()
    }
  }

  const listId = `${id}-data`
  return (
    <form
      className={large ? 'composer large' : 'composer'}
      onSubmit={(e) => {
        e.preventDefault()
        if (!busy && value.trim()) onSend()
      }}
    >
      {pinned.length > 0 && (
        <ul className="pinned" aria-label="限定的数据">
          {pinned.map((d) => (
            <li key={d.key} className="chip">
              {d.name}
              <button
                type="button"
                aria-label={`取消限定「${d.name}」`}
                onClick={() => onPinnedChange(pinned.filter((x) => x.key !== d.key))}
              >
                ✕
              </button>
            </li>
          ))}
        </ul>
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
        <div className="data-picker">
          {picker.start === null && (
            <input
              aria-label="搜索数据"
              placeholder="按数据集或指标名称搜索"
              ref={search}
              value={picker.query}
              onChange={(e) => {
                setPicker({ start: null, query: e.target.value })
                setActive(0)
              }}
              onKeyDown={(e) => {
                if (e.key === 'Escape') setPicker(null)
                if (e.key === 'Enter' && listed[active]) {
                  e.preventDefault()
                  choose(listed[active])
                }
                if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
                  e.preventDefault()
                  const step = e.key === 'ArrowDown' ? 1 : -1
                  setActive((a) => (listed.length ? (a + step + listed.length) % listed.length : 0))
                }
              }}
            />
          )}
          <ul id={listId} role="listbox" aria-label="选择数据">
            {listed.length === 0 && <li className="empty">没有匹配的数据</li>}
            {listed.map((c, i) => (
              <li
                key={c.key}
                id={`${listId}-${i}`}
                role="option"
                aria-selected={i === active}
                tabIndex={-1}
                className={i === active ? 'active' : undefined}
                onMouseDown={(e) => {
                  e.preventDefault()
                  choose(c)
                }}
              >
                <strong>{c.name}</strong>
                <span className="muted">{c.metrics.slice(0, 4).join('、') || '暂无指标'}</span>
              </li>
            ))}
          </ul>
        </div>
      )}
      <div className="composer-bar">
        <button
          type="button"
          className="ghost"
          aria-expanded={picker !== null}
          onClick={() => {
            setPicker((p) => (p ? null : { start: null, query: '' }))
            setActive(0)
            requestAnimationFrame(() => search.current?.focus())
          }}
        >
          @ 选择数据
        </button>
        {notice && (
          <span className="notice" role="status">
            {notice}
          </span>
        )}
        <span className="hint">Enter 发送，Shift+Enter 换行</span>
        <button type="submit" className="send" disabled={busy || !value.trim()}>
          发送
        </button>
      </div>
    </form>
  )
}
