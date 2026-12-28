import { describe, expect, it } from 'vitest'
import { assessment, parseReleaseCheck, sameBuild } from './releaseComparison'
const before = { build: 'a'.repeat(64), passed: 4, wrong: 0, access: 0, review: 0, gaps: 0 }
const after = { ...before, build: 'b'.repeat(64) }
const diff = { regressions: 0, improvements: 0, newWrong: 0, drift: 0 }
const base = {
  schema: 'ReleaseCheck/v1',
  exercise: true,
  pack: '1'.repeat(64),
  snapshot: '2'.repeat(64),
  mode: 'OFF',
  total: 4,
  baseline: before,
  candidate: after,
  change: diff,
}
const parse = (args: object) => parseReleaseCheck(JSON.stringify({ ...base, ...args }))
describe('发布对照', () => {
  it('拒绝混用同一制品、伪造回滚与矛盾计数', () => {
    expect(() => parse({ candidate: before })).toThrow()
    expect(() => parse({ rollback: after, restore: diff })).toThrow()
    expect(() => parse({ change: { ...diff, regressions: 1 } })).toThrow()
    expect(() => parse({ exercise: false })).toThrow()
  })
  it('同一版本再次上线按批次分列，离线演练不产生准入结论', () => {
    const build = { digest: before.build, version: 'V1', rollout: 'r1' }
    expect(sameBuild(build, { ...build, rollout: 'r3' })).toBe(false)
    expect(assessment(parse({}))).toBe('尚未核对回滚')
    expect(assessment(parse({ rollback: before, restore: diff }))).toBe('本次演练未发现回退')
    expect(
      assessment(
        parse({
          candidate: { ...after, passed: 3, wrong: 1 },
          change: { ...diff, regressions: 1, newWrong: 1, drift: 1 },
        }),
      ),
    ).toContain('暂停')
  })
})
