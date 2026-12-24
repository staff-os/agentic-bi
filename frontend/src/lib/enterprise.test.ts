import { describe, expect, it } from 'vitest'
import { accessTerm, addMembers, departmentTree, groupForm, groupInput } from './permissions'
import { commonRoutes } from './monitor'

describe('部门权限与投递', () => {
  it('按层级显示部门，保存上级关系', () => {
    const root = {
      id: 'a',
      name: '研发',
      attrs: { area: ['华南'] },
      members: [],
      clearance: 2,
      description: '',
      version: 1,
      updatedAt: '',
      updatedBy: 'ada',
    }
    const child = { ...root, id: 'b', name: '平台', parentId: 'a' }
    expect(departmentTree([child, root]).map((v) => v.path)).toEqual(['研发', '研发 / 平台'])
    expect(groupInput(groupForm(child)).parentId).toBe('a')
  })
  it('批量合并并拒绝不存在的用户', () => {
    expect(addMembers(['sam'], 'sam，bob alice、alice', ['sam', 'bob', 'alice'])).toEqual([
      'sam',
      'bob',
      'alice',
    ])
    expect(() => addMembers([], 'sam,bob', ['sam'])).toThrow('bob')
  })
  it('写明申请的期限和是否续期', () => {
    expect(accessTerm({ days: 30, renewal: false })).toBe('30 天')
    expect(accessTerm({ days: 7, renewal: true })).toBe('续期 7 天')
    expect(accessTerm({ days: null })).toBe('长期')
  })
  it('仅启用所有收件人的共同渠道', () => {
    const people = [
      { user: 'a', name: '甲', email: true, routes: ['wecom', 'webhook'] },
      { user: 'b', name: '乙', email: false, routes: ['wecom'] },
    ]
    expect(commonRoutes(['a', 'b'], people)).toEqual(['wecom'])
    expect(commonRoutes(['a', 'unknown'], people)).toEqual([])
    expect(commonRoutes([], people)).toEqual([])
  })
})
