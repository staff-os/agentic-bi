import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  canReuse,
  inspectChoices,
  selectionsOf,
  type FileChoices,
  type FileInspection,
  type QuestionFile,
} from '../../lib/questionFiles'

interface LocalSheet {
  source: File
  info: FileInspection
}

export type FileEditor =
  { kind: 'confirm'; local: LocalSheet } | { kind: 'panel'; file: QuestionFile; local?: LocalSheet }

export function useFileAttachment(
  file: QuestionFile | undefined,
  onReady: (next: QuestionFile, edit?: { group?: string }) => void,
  focus: () => void,
) {
  const [mode, setMode] = useState<FileEditor | 'recent' | 'delete'>()
  const [status, setStatus] = useState('')
  const [error, setError] = useState('')
  const [recent, setRecent] = useState<QuestionFile[]>([])
  // 本次选择的原文件仅挂在当前输入框，换文件、取消限定或离开对话时释放。
  const local = useRef<(LocalSheet & { key: string }) | undefined>(undefined)
  const ticket = useRef(0)
  const writing = useRef(false)
  useEffect(() => {
    if (local.current?.key !== file?.key) local.current = undefined
  }, [file?.key])
  useEffect(
    () => () => {
      ticket.current++
    },
    [],
  )

  const close = () => {
    if (writing.current) return
    ticket.current++
    setStatus('')
    setError('')
    setMode(undefined)
    setRecent([])
    focus()
  }

  function accept(next: QuestionFile, origin?: LocalSheet, edit?: { group?: string }) {
    local.current = origin ? { ...origin, key: next.key } : undefined
    setRecent([])
    setMode(undefined)
    onReady(next, edit)
    focus()
  }

  async function run(label: string, task: (current: () => boolean) => Promise<void>) {
    if (writing.current) return
    const turn = ++ticket.current
    const current = () => ticket.current === turn
    setStatus(label)
    setError('')
    try {
      await task(current)
    } catch (e) {
      if (current()) setError((e as Error).message)
    } finally {
      if (current()) {
        writing.current = false
        setStatus('')
      }
    }
  }

  const upload = (source: File) =>
    run('正在识别表格…', async (current) => {
      if (!/\.(xlsx?|csv|tsv|txt)$/i.test(source.name))
        throw new Error('请选择 Excel、CSV 或制表符分隔的 TSV、TXT 文件。')
      if (!source.size || source.size > 5 * 1024 * 1024)
        throw new Error('请选择非空且不超过 5 MB 的文件。')
      const info = await api.questionFiles.inspect(source, '')
      if (!current()) return
      const { confirm, choices } = inspectChoices(info)
      if (confirm) {
        setMode({ kind: 'confirm', local: { source, info } })
        return
      }
      writing.current = true
      setStatus('正在准备问数…')
      const next = await api.questionFiles.create(
        source,
        info.sheet,
        choices.timeField,
        selectionsOf(choices),
      )
      if (current()) accept(next, { source, info })
    })

  const showRecent = () => {
    setMode('recent')
    setRecent([])
    void run('正在加载最近上传…', async (current) => {
      const list = await api.questionFiles.list()
      if (current()) setRecent(list)
    })
  }
  const reuse = (key: string) =>
    run('正在检查文件…', async (current) => {
      const next = await api.questionFiles.get(key)
      if (current()) accept(next, local.current?.key === key ? local.current : undefined)
    })

  const adjust = () => {
    if (!file) return
    setError('')
    setMode({
      kind: 'panel',
      file,
      local: local.current?.key === file.key ? local.current : undefined,
    })
  }

  const save = (editor: FileEditor, info: FileInspection, choices: FileChoices, group?: string) =>
    run('正在保存设置…', async (current) => {
      const old = editor.kind === 'panel' ? editor.file : undefined
      const origin = editor.local ? { source: editor.local.source, info } : undefined
      const measures = selectionsOf(choices)
      writing.current = true
      let next: QuestionFile
      if (old && canReuse(old.settings, info.sheet, choices)) {
        const same =
          old.settings.timeField === choices.timeField &&
          old.settings.selections.length === measures.length &&
          measures.every((item) => old.settings.selections.includes(item))
        next = same ? old : await api.questionFiles.adjust(old.key, choices.timeField, measures)
      } else if (origin) {
        next = await api.questionFiles.create(
          origin.source,
          info.sheet,
          choices.timeField,
          measures,
        )
      } else {
        throw new Error('未保存的列需要重新选择原文件。')
      }
      if (current()) accept(next, origin, old ? { group } : undefined)
    })
  return {
    mode,
    status,
    error,
    recent,
    upload,
    adjust,
    save,
    showRecent,
    reuse,
    close,
    askDelete: () => setMode('delete'),
    clearError: () => setError(''),
  }
}
