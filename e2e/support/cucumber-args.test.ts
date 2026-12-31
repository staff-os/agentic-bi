import assert from 'node:assert/strict'
import { test } from 'node:test'
import { cucumberArgs } from './cucumber-args.ts'

test('npm 转交的标签表达式和显式分隔符写法选择相同场景', () => {
  const tags = ['--tags', '@dialogue and not @external-model']
  assert.deepEqual(cucumberArgs(tags), { headed: false, forward: tags })
  assert.deepEqual(cucumberArgs(['--', ...tags]), cucumberArgs(tags))
})

test('默认全套、CI 分片和显式配置保持原参数', () => {
  assert.deepEqual(cucumberArgs([]), { headed: false, forward: [] })
  for (const forward of [
    ['--shard', '5/8'],
    ['--profile', 'triage', '--tags=@smoke'],
  ]) {
    assert.deepEqual(cucumberArgs(['--', ...forward]), { headed: false, forward })
  }
})

test('有头模式只消费分隔符前的 --headed，保留后面的原始参数', () => {
  const forward = ['--tags', '@dialogue']
  assert.deepEqual(cucumberArgs(['--headed', ...forward]), { headed: true, forward })
  assert.deepEqual(cucumberArgs(['--headed', '--', ...forward]), { headed: true, forward })
  assert.deepEqual(cucumberArgs(['--', '--name', '--headed']), {
    headed: false,
    forward: ['--name', '--headed'],
  })
})
