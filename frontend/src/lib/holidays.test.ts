import { describe, expect, it } from 'vitest'
import { holidayProblem, holidaySummary } from './holidays'

describe('holidays', () => {
  it('counts days off and make-up workdays', () => {
    expect(
      holidaySummary(
        '2026-01-01~2026-01-03,放假,元旦\n2026-01-04,上班,元旦\n2026-10-10,上班,国庆节',
      ),
    ).toBe('放假 3 天，调休上班 2 天')
    expect(holidaySummary('')).toBe('放假 0 天，调休上班 0 天')
  })

  it('needs a year and at least one line', () => {
    expect(holidayProblem('26', 'x')).toContain('年份')
    expect(holidayProblem('2026', ' \n')).toContain('安排')
    expect(holidayProblem('2026', '2026-01-01,放假,元旦')).toBeNull()
  })
})
