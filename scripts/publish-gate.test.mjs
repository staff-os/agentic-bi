import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { promotable, refusal } from './publish-gate.mjs'

const run = (head_sha, run_number, conclusion = 'success', rest = {}) => ({
  head_sha, run_number, conclusion, status: conclusion ? 'completed' : 'in_progress',
  event: 'push', head_branch: 'main', path: '.github/workflows/ci.yml', ...rest,
})

test('只有 main 上通过 ci 的提交可以发布', () => {
  assert.equal(refusal([run('a', 1)], 'a'), '')
  for (const conclusion of ['failure', 'cancelled', 'skipped', 'timed_out']) {
    assert.match(refusal([run('a', 1, conclusion)], 'a'), /不发布镜像/)
  }
  assert.match(refusal([run('a', 1, null)], 'a'), /尚未结束/)
  assert.match(refusal([], 'a'), /没有 main 上的 ci 记录/)
  assert.match(refusal([run('b', 1)], 'a'), /没有 main 上的 ci 记录/)
})

test('拉取请求、其他分支和其他工作流的成功记录不能放行', () => {
  for (const rest of [{ event: 'pull_request' }, { head_branch: 'topic' }, { path: '.github/workflows/nightly.yml' }]) {
    assert.match(refusal([run('a', 1, 'success', rest)], 'a'), /没有 main 上的 ci 记录/)
    assert.equal(promotable([run('a', 1, 'success', rest)], () => true), undefined)
  }
})

test('较早提交晚完成时，main 标签仍指向较新的已通过提交', () => {
  const runs = [run('old', 1), run('new', 2), run('broken', 3, 'failure')]
  assert.equal(promotable(runs, () => true), 'new')
  assert.equal(promotable(runs.toReversed(), () => true), 'new')
})

test('只发布了一份镜像的提交不会移动 main 标签', () => {
  assert.equal(promotable([run('old', 1), run('half', 2)], sha => sha !== 'half'), 'old')
  assert.equal(promotable([run('half', 2)], () => false), undefined)
})

test('发布工作流不能在推送 main 时直接构建，构建前必须经过门禁', () => {
  const text = readFileSync(new URL('../.github/workflows/publish-images.yml', import.meta.url), 'utf8')
  const on = text.slice(text.indexOf('\non:'), text.indexOf('\npermissions:'))
  assert.match(on, /workflow_run:\n\s+workflows: \[ci\]/)
  assert.doesNotMatch(on.slice(on.indexOf('push:')), /branches: \[main\]/)
  assert.match(text, /\n {2}publish:[\s\S]*?needs: gate\n/)
  assert.match(text, /ref: \$\{\{ needs\.gate\.outputs\.sha \}\}/)
})
