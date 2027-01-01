import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createHash } from 'node:crypto'
import { LIMIT, check, checkBlind } from './check-agents.mjs'

const files = ['AGENTS.md', 'docs/regression/nlq.md', 'docs/design/a.md', 'x/FooTest.java', 'y/bar.test.ts']
const tags = new Set(['@ok'])
const run = (root, nlq = '') => check({ 'AGENTS.md': root, 'docs/regression/nlq.md': nlq }, files, tags)
const route = '[问数](docs/regression/nlq.md)'

test('根文件每条红线都要对应唯一且可核对的检查', () => {
  const root = '[工程](docs/regression/engineering.md)\n## 3. 跨领域红线\n- **口径**：核对\n## 4. 路由'
  const table = '## 跨领域红线与检查\n| 红线 | 检查 |\n| --- | --- |\n'
  const validate = row => check({ 'AGENTS.md': root, 'docs/regression/engineering.md': table + row },
    [...files, 'docs/regression/engineering.md'], tags)
  assert.deepEqual(validate('| 口径 | FooTest |'), [])
  assert.deepEqual(validate('| 口径 | 仅靠审查 |'), [])
  for (const example of ['', '| 口径 | 无 |', '| 口径 | MissingTest |', '| 口径 | FooTest |\n| 口径 | FooTest |']) {
    assert.ok(validate(example).length)
  }
})

test('封存文件改名或把问句抄入源码均拦截，日志不含原文', () => {
  const phrase = 'independent synthetic fixture'
  const manifest = createHash('sha256').update(phrase).digest('hex')
  for (const content of [phrase, 'x = "' + phrase + '";', 'other\n' + phrase + '\n']) {
    const issues = checkBlind(['sample'], manifest, () => Buffer.from(content))
    assert.equal(issues.length, 1)
    assert.ok(!issues[0].includes(phrase))
  }
  assert.ok(checkBlind([], '').length)
  assert.ok(checkBlind([], 'abcd').length)
  assert.deepEqual(checkBlind(['sample'], manifest, () => Buffer.from('other text')), [])
})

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
