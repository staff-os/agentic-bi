/** Which days a query is limited to, as the protocol names them. */
export const DAY_LABEL: Record<string, string> = {
  workday: '工作日',
  offday: '休息日',
  holiday: '法定节假日',
}

/** One imported year; `days` holds one line per run of days. */
export interface HolidayYear {
  year: number
  days: string
  updatedBy: string
  updatedAt: string
}

export interface HolidayView {
  canManage: boolean
  years: HolidayYear[]
}

/** 「共放假 28 天，调休上班 6 天」 for a year as the server writes it. */
export function holidaySummary(days: string): string {
  let off = 0
  let work = 0
  for (const line of days.split('\n')) {
    const [dates = '', kind] = line.split(',')
    const [start = '', end = start] = dates.split('~')
    const count = Math.round((Date.parse(end) - Date.parse(start)) / 86_400_000) + 1
    if (!Number.isFinite(count)) continue
    if (kind === '放假') off += count
    else if (kind === '上班') work += count
  }
  return `放假 ${off} 天，调休上班 ${work} 天`
}

/** What keeps a draft from being saved; the server checks the lines themselves. */
export function holidayProblem(year: string, days: string): string | null {
  if (!/^20\d{2}$/.test(year)) return '请填写四位年份，例如 2026'
  if (!days.trim()) return '请填写节假日安排'
  return null
}
