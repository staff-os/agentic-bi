import { describe, expect, it } from 'vitest'
import { prettyQuery, publishable, type VerifiedTrial } from './verified'

describe('verified questions', () => {
  it('preselects the words that can be published', () => {
    const trial = {
      wordings: [
        { kind: 'corrected', text: '上周各渠道的GMV', problem: '已有相同的已验证问句' },
        { kind: 'original', text: '上周GMV分布', problem: null },
      ],
    } as VerifiedTrial
    expect(publishable(trial)).toEqual(['original'])
    expect(publishable({ ...trial, wordings: [] })).toEqual([])
  })

  it('indents the query and leaves other text alone', () => {
    expect(prettyQuery('{"metrics":["gmv"]}')).toBe('{\n  "metrics": [\n    "gmv"\n  ]\n}')
    expect(prettyQuery('not json')).toBe('not json')
  })
})
