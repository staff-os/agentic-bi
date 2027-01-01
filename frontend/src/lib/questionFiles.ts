import type { SheetOption } from './datasource'
import type { PinnedDataset } from './workspace'

export interface FileColumn {
  key: string
  name: string
}

export interface FileInspection {
  sheets: SheetOption[]
  sheet: string
  rows: number
  dimensions: string[]
  times: FileColumn[]
  measures: FileColumn[]
  excluded: number
  suggestedSums: string[]
}

export interface FileSettings {
  sheet: string
  columns: number
  excluded: number
  times: FileColumn[]
  measures: FileColumn[]
  timeField: string
  selections: string[]
}

export interface QuestionFile extends PinnedDataset {
  rows: number
  metrics: string[]
  dimensions: string[]
  expiresAt: string
  settings: FileSettings
}

export const aggregations = {
  SUM: '求和',
  AVG: '平均值',
  MAX: '最大值',
  MIN: '最小值',
}

export interface FileChoices {
  timeField: string
  methods: Record<string, string>
}

/** 只使用后端给出的可加字段。多表、多时间列及没有明确算法的数值列需要用户确认。 */
export function inspectChoices(info: FileInspection) {
  const sums = new Set(info.suggestedSums)
  const methods = Object.fromEntries(
    info.measures.map((f) => [f.key, sums.has(f.key) ? 'SUM' : '']),
  )
  const timeField = info.times.length === 1 ? (info.times[0]?.key ?? '') : ''
  return {
    confirm:
      info.sheets.length > 1 || info.times.length > 1 || info.measures.some((f) => !methods[f.key]),
    choices: { methods, timeField },
  }
}

export function selectionsOf(choices: FileChoices) {
  return Object.entries(choices.methods).flatMap(([key, fn]) => (fn ? [key + ':' + fn] : []))
}

export function savedChoices(settings: FileSettings): FileChoices {
  return {
    timeField: settings.timeField,
    methods: Object.fromEntries(
      settings.selections.map((item) => {
        const [key = '', fn = ''] = item.split(':')
        return [key, fn]
      }),
    ),
  }
}

export function canReuse(settings: FileSettings, sheet: string, choices: FileChoices) {
  const saved = savedChoices(settings)
  return (
    settings.sheet === sheet &&
    (!choices.timeField || choices.timeField === settings.timeField) &&
    Object.entries(choices.methods).every(([key, fn]) => !fn || saved.methods[key])
  )
}

/** 下拉框只改由快捷入口生成的整句，不能静默丢掉手写的日期、筛选和排序。 */
export function filePrompt(metric: string, group: string) {
  return group ? metric + '，按' + group + '拆开' : metric + '是多少？'
}

export function draftFields(file: QuestionFile, text: string) {
  const [metric, rest] = text.split('，按')
  const group = rest?.endsWith('拆开') ? rest.slice(0, -2) : ''
  const key = rest ? metric : text.replace(/是多少？$/, '')
  const matched =
    key &&
    file.metrics.includes(key) &&
    (!group || file.dimensions.includes(group)) &&
    text === filePrompt(key, group)
  return { metric: matched ? key : '', group: matched ? group : '', custom: !!text && !matched }
}

export function metricLabel(file: QuestionFile, metric: string) {
  const { settings } = file
  if (metric === '记录数') return metric
  const index = file.metrics.indexOf(metric)
  const selected = settings.selections[index]?.split(':')
  if (!selected) return metric
  const name = settings.measures.find((f) => f.key === selected[0])?.name
  const fn = aggregations[selected[1] as keyof typeof aggregations]
  return name && fn ? name + ' · ' + fn : metric
}

export function isQuestionFile(key: string) {
  return /^chatfile_[a-f0-9]{32}$/.test(key)
}

export function fileShortcuts(file: QuestionFile | undefined) {
  if (!file) return []
  const metric = file.metrics.find((name) => name !== '记录数') ?? '记录数'
  const dimension = file.dimensions[0]
  return [
    { label: '记录数', text: '记录数是多少？' },
    ...(metric === '记录数' ? [] : [{ label: metric, text: filePrompt(metric, '') }]),
    ...(dimension ? [{ label: `按${dimension}分组`, text: filePrompt(metric, dimension) }] : []),
  ]
}

export function questionFilesApi(call: <T>(path: string, init?: RequestInit) => Promise<T>) {
  const base = '/api/v1/question-files'
  const path = (key: string) => base + '/' + encodeURIComponent(key)
  const upload = (file: File, sheet: string) => {
    const body = new FormData()
    body.set('file', file)
    if (sheet) body.set('sheet', sheet)
    return body
  }
  return {
    list: () => call<QuestionFile[]>(base, { cache: 'no-store' }),
    inspect: (file: File, sheet: string) =>
      call<FileInspection>(base + '/inspect', { method: 'POST', body: upload(file, sheet) }),
    create: (file: File, sheet: string, timeField: string, measures: string[]) => {
      const body = upload(file, sheet)
      if (timeField) body.set('timeField', timeField)
      for (const measure of measures) body.append('measures', measure)
      return call<QuestionFile>(base, { method: 'POST', body })
    },
    get: (key: string) => call<QuestionFile>(path(key), { cache: 'no-store' }),
    adjust: (key: string, timeField: string, measures: string[]) =>
      call<QuestionFile>(path(key) + '/adjust', {
        method: 'POST',
        body: JSON.stringify({ timeField, measures }),
      }),
    remove: (key: string) => call<undefined>(path(key), { method: 'DELETE' }),
  }
}
