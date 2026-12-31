import assert from 'node:assert/strict'
import { test } from 'node:test'
import { LIMIT, check } from './check-agents.mjs'

const files = ['AGENTS.md', 'docs/regression/nlq.md', 'docs/design/a.md', 'x/FooTest.java', 'y/bar.test.ts']
const tags = new Set(['@ok'])
const run = (root, nlq = '') => check({ 'AGENTS.md': root, 'docs/regression/nlq.md': nlq }, files, tags)
const route = '[问数](docs/regression/nlq.md)'

test('有效引用通过', () => {
  assert.deepEqual(run(route, 'FooTest、bar.test.ts、`@ok` [设计](../design/a.md#x) [目录](../design/) [外部](https://a.b/c)'), [])
})

test('拦截超限、未列入路由表和失效引用', () => {
  assert.match(run(route + '字'.repeat(LIMIT / 3))[0], /超过上限/)
  assert.match(run('')[0], /未列入/)
  for (const [text, reason] of [
    ['GoneTest', /测试类不存在 GoneTest/], ['gone.test.ts', /测试文件不存在/],
    ['@gone', /标签不存在 @gone/], ['[a](../design/gone.md)', /链接目标不存在 docs\/design\/gone\.md/],
  ]) {
    const issues = run(route, text)
    assert.equal(issues.length, 1)
    assert.match(issues[0], reason)
  }
})
