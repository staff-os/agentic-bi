import assert from 'node:assert/strict'
import { test } from 'node:test'
import { reconcile, verdict } from './codex-review.mjs'

const sha = '1'.repeat(40)
const older = '2'.repeat(40)
const pr = { state: 'open', base: { ref: 'main' }, head: { sha } }

function report(changes = {}) {
  const code_review = {
    commit_sha: sha,
    status: 'completed',
    has_any_findings: false,
    has_unresolved_findings: false,
    ...changes,
  }
  return {
    user: { id: 199175422, type: 'Bot' },
    performed_via_github_app: { id: 1144995 },
    body:
      '<!-- codex-pull-request-review-summary -->\n' +
      `<!-- codex-review-state:v1 ${JSON.stringify({ code_review })} -->\n\n审查完成`,
  }
}

test('只接受当前提交上连接器唯一、完整的审查摘要', () => {
  const good = report()
  assert.equal(verdict([good], sha)[0], 'success')
  for (const comments of [
    [],
    [good, good],
    [{ ...good, user: { id: 42, type: 'Bot' } }],
    [{ ...good, performed_via_github_app: null }],
    [{ ...good, body: '👍' }],
    [{ ...good, body: good.body.replace('v1', 'v2') }],
    [report({ commit_sha: older })],
    [report({ commit_sha: sha.slice(0, 7) })],
    [report({ status: 'in_progress' })],
    [report({ status: 'failed' })],
  ])
    assert.notEqual(verdict(comments, sha)[0], 'success')
})

test('有意见、仅解决讨论、标记不完整或不符合类型均不放行', () => {
  for (const changes of [
    { has_any_findings: true },
    { has_unresolved_findings: true },
    { has_any_findings: undefined },
    { has_unresolved_findings: 'false' },
  ])
    assert.equal(verdict([report(changes)], sha)[0], 'failure')
})

function example(latest = pr, comments = [report()]) {
  const writes = []
  const reads = [pr, latest]
  function request(path, ...args) {
    if (path === 'pulls/12') return reads.shift()
    if (path === 'issues/12/comments?per_page=100') {
      assert.deepEqual(args, ['--paginate', '--slurp'])
      return [[{ body: '@codex review' }], comments]
    }
    writes.push([path, ...args])
  }
  return { writes, request }
}

test('完整读取分页，在同一提交上写入等待、失败或通过状态', () => {
  for (const [comments, state] of [
    [[], 'pending'],
    [[report({ has_any_findings: true })], 'failure'],
    [[report()], 'success'],
  ]) {
    const { writes, request } = example(pr, comments)
    reconcile('12', true, request)
    assert.equal(writes.length, 1)
    assert.equal(writes[0][0], 'statuses/' + sha)
    assert.ok(writes[0].includes('context=bi-codex-review'))
    assert.ok(writes[0].includes('state=' + state))
  }
})

test('读取过程中变更版本、关闭或改目标分支不写回', () => {
  for (const latest of [
    { ...pr, head: { sha: older } },
    { ...pr, state: 'closed' },
    { ...pr, base: { ref: 'other' } },
  ]) {
    const { writes, request } = example(latest)
    assert.equal(reconcile('12', true, request), null)
    assert.equal(writes.length, 0)
  }
})

test('本地只读核验不发布状态，拒绝非数字 PR 和接口故障', () => {
  const { writes, request } = example()
  assert.equal(reconcile('12', false, request).state, 'success')
  assert.equal(writes.length, 0)
  assert.throws(() => reconcile('12/other', true, request), /编号/)
  assert.throws(
    () =>
      reconcile('12', true, () => {
        throw new Error('offline')
      }),
    /offline/,
  )
})
