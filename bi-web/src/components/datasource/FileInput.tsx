import { useRef, useState } from 'react'
import { api } from '../../lib/api'
import type { SheetOption } from '../../lib/datasource'
import { Field } from '../Field'
import { BiSelect } from '../ui'

/** Picks a file and, for a workbook with several sheets, which one to read. */
export function FileInput({
  label,
  hint,
  preferred,
}: {
  label: string
  hint: string
  /** The sheet the source reads now, chosen again when the new file has it. */
  preferred?: string | null
}) {
  const [sheets, setSheets] = useState<SheetOption[]>([])
  const [error, setError] = useState<string | undefined>()
  const latest = useRef(0)

  const inspect = async (file: File | undefined) => {
    const turn = ++latest.current
    setSheets([])
    setError(undefined)
    if (!file || !/\.xlsx?$/i.test(file.name)) return
    if (file.size > 5 * 1024 * 1024) {
      setError('请选择不超过 5 MB 的文件')
      return
    }
    try {
      const found = await api.dataSources.sheets(file)
      if (turn === latest.current) setSheets(found)
    } catch (e) {
      if (turn === latest.current) setError((e as Error).message)
    }
  }
  const known = sheets.some((s) => s.name === preferred)
  return (
    <>
      <Field label={label} hint={hint} error={error}>
        {(id, h) => (
          <input
            id={id}
            aria-describedby={h}
            type="file"
            name="file"
            required
            accept=".xlsx,.xls,.csv"
            onChange={(e) => void inspect(e.target.files?.[0])}
          />
        )}
      </Field>
      {sheets.length === 1 && <input type="hidden" name="sheet" value={sheets[0]?.name} />}
      {sheets.length > 1 && (
        <Field
          label="工作表"
          hint={
            preferred && !known
              ? `文件中没有原来的工作表「${preferred}」，请确认要读取的工作表。`
              : '只读取所选的工作表，之后更新文件时默认沿用。'
          }
        >
          {(id, h) => (
            <BiSelect
              id={id}
              aria-describedby={h}
              name="sheet"
              defaultValue={known ? (preferred ?? undefined) : sheets[0]?.name}
            >
              {sheets.map((s) => (
                <option key={s.name} value={s.name}>
                  {s.name}（{s.rows} 行）
                </option>
              ))}
            </BiSelect>
          )}
        </Field>
      )}
    </>
  )
}
