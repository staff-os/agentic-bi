import assert from 'node:assert/strict'
import test from 'node:test'
import { Attention, allNodes, decide, deliver, deploymentFor, fileEvidence, latestChecks } from './deliver.mjs'

const A = 'a'.repeat(40), B = 'b'.repeat(40)
const check = (name, state = 'passed') => ({ name, state, url: 'https://example.test/' + name })
const ok = { state: 'OPEN', head: A, merge: 'CLEAN', checks: [check('result'), check('bi-codex-review')], threads: [], review: 'success', reviewNote: '', reviewStarted: true }

test('只有必需检查、审查和合并状态都通过才算可合并', () => {
  assert.equal(decide(ok, A).next, 'ready')
  for (const change of [{ checks: [check('result')] }, { checks: [check('result', 'pending'), check('bi-codex-review')] },
    { checks: [] }, { review: 'pending' }, { merge: 'BLOCKED' }, { merge: 'UNKNOWN' }]) {
    assert.equal(decide({ ...ok, ...change }, A).next, 'wait', JSON.stringify(change))
  }
})

test('失败、意见、冲突和他人提交都停下，落后才同步', () => {
  for (const change of [{ checks: [...ok.checks, check('e2e (1/8)', 'failed')] }, { threads: ['a.java:3 url'] }, { review: 'failure', reviewNote: '未通过' },
    { merge: 'DIRTY' }, { state: 'CLOSED' }]) {
    const result = decide({ ...ok, ...change }, A)
    assert.equal(result.next, 'stop', JSON.stringify(change))
    assert.ok(result.why)
  }
  assert.equal(decide({ ...ok, head: B }, A).next, 'moved')
  assert.equal(decide({ ...ok, merge: 'BEHIND' }, A).next, 'sync')
  assert.equal(decide({ ...ok, merge: 'BEHIND', threads: ['a'] }, A).next, 'stop')
})

test('重跑后以最近一次检查为准，取消算失败', () => {
  const node = (conclusion, startedAt) => ({ name: 'result', conclusion, startedAt })
  assert.equal(latestChecks([node('FAILURE', '1'), node('SUCCESS', '2')])[0].state, 'passed')
  assert.equal(latestChecks([node('SUCCESS', '2'), node('FAILURE', '1')])[0].state, 'passed')
  assert.equal(latestChecks([node('CANCELLED', '1')])[0].state, 'failed')
  assert.equal(latestChecks([node('SKIPPED', '1')])[0].state, 'failed')
  assert.equal(latestChecks([node(null, '1')])[0].state, 'pending')
  assert.equal(latestChecks([{ context: 'x', state: 'PENDING', createdAt: '1' }])[0].state, 'pending')
})

test('讨论或检查没有读全时停下，不能只看第一页', () => {
  assert.deepEqual(allNodes({ pageInfo: { hasNextPage: false }, nodes: [1] }, '讨论'), [1])
  assert.deepEqual(allNodes(undefined, '检查'), [])
  assert.throws(() => allNodes({ pageInfo: { hasNextPage: true }, nodes: [1] }, '讨论'), error => error instanceof Attention && /讨论/.test(error.message))
})

test('交付文件逐个核对候选与合并树，覆盖改名、删除、文件模式变化和证据不全', () => {
  const files = [{ filename: 'new', previous_filename: 'old', status: 'renamed' },
    { filename: 'gone', status: 'removed' }, { filename: 'changed', status: 'modified' }]
  const blob = (path, sha, mode = '100644') => ({ path, sha, mode, type: 'blob' })
  const head = { tree: [blob('new', A), blob('changed', B)] }
  assert.deepEqual(fileEvidence(files, 3, head, head).map(f => f.verified), [true, true, true])
  const merge = { tree: [...head.tree, blob('old', A), blob('gone', B), blob('changed', B, '100755')] }
  assert.deepEqual(fileEvidence(files, 3, head, merge).map(f => f.verified), [false, false, false])
  assert.throws(() => fileEvidence(files, 4, head), Attention)
  assert.throws(() => fileEvidence(files, 3, head, { truncated: true }), Attention)
})

/** 依次返回给定快照，最后一个重复使用，并记录所有写操作。 */
function fake(snapshots, after = {}) {
  const calls = []
  let now = 0, reads = 0, head = A, reviewed = ''
  return {
    calls,
    now: () => now,
    sleep: async ms => { now += ms },
    log: () => {},
    finished: async () => 0,
    behind: async () => false,
    submit: async () => { calls.push('submit'); return head },
    open: async () => 7,
    read: async () => snapshots[Math.min(reads++, snapshots.length - 1)],
    sync: async () => { calls.push('sync'); head = B },
    merge: async (_, sha) => { calls.push('merge ' + sha[0]) },
    reviewAsked: async sha => reviewed === sha,
    askReview: async (_, sha) => { calls.push('ask'); reviewed = sha },
    mergeCommit: async () => 'c'.repeat(40),
    mainCheck: async () => ({ status: 'completed', conclusion: 'success', url: '' }),
    published: async () => true,
    ...after,
  }
}
const merged = { ...ok, state: 'MERGED' }

test('只关联同一合并提交和两份实际运行镜像的验收证据', async () => {
  const images = { api: { digest: 'index-api' }, web: { digest: 'index-web' } }
  const instances = { 'bi-api': { image: 'runtime-api' }, 'bi-web': { image: 'runtime-web' } }
  const proof = { state: 'verified', commit: A, instances }
  const read = () => proof
  const matches = (part, index, running) => index === 'index-' + part && running === 'runtime-' + part
  assert.deepEqual(await deploymentFor(A, images, read, matches), { deployment: 'verified', deploymentEvidence: proof })
  assert.deepEqual(await deploymentFor(B, images, read, matches), { deployment: 'different_version' })
  assert.deepEqual(await deploymentFor(null, null, () => assert.fail()), { deployment: 'not_checked' })
  for (const state of ['missing', 'invalid', 'in_progress', 'stale', 'unavailable']) {
    assert.deepEqual(await deploymentFor(A, images, () => ({ state })), { deployment: state })
  }
  instances['bi-web'].image = 'other-web'
  assert.deepEqual(await deploymentFor(A, images, read, matches), { deployment: 'image_mismatch' })
})

test('默认停在可合并，指定后才合并且只请求一次', async () => {
  const wait = { ...ok, review: 'pending' }
  const dry = fake([wait, ok])
  assert.equal((await deliver(dry, {})).merged, false)
  assert.deepEqual(dry.calls, ['submit'])
  const real = fake([wait, ok, ok, merged])
  assert.equal((await deliver(real, { merge: true })).merged, true)
  assert.deepEqual(real.calls, ['submit', 'merge a'])
})

test('刚推送时短暂读到旧提交要等待，持续不一致才停下', async () => {
  const other = { ...ok, head: B }
  assert.equal((await deliver(fake([other, other, ok]), {})).sha, A)
  await assert.rejects(deliver(fake([other]), {}), /别人的提交/)
})

test('偶发的读取失败不中断，连续失败才报错', async () => {
  const flaky = count => {
    const io = fake([ok])
    const read = io.read
    io.read = async number => { if (count-- > 0) throw new Error('网络中断'); return read(number) }
    return io
  }
  assert.equal((await deliver(flaky(4), {})).number, 7)
  await assert.rejects(deliver(flaky(5), {}), error => !(error instanceof Attention) && /网络中断/.test(error.message))
})

test('落后时同步、重新预检，再合并新提交', async () => {
  const next = { ...ok, head: B }
  const io = fake([{ ...ok, merge: 'BEHIND' }, next, { ...merged, head: B }])
  await deliver(io, { merge: true })
  assert.deepEqual(io.calls, ['submit', 'sync', 'submit', 'merge b'])
})

test('起步时已落后先同步再预检', async () => {
  const io = fake([{ ...ok, head: B }], { behind: async () => true })
  assert.equal((await deliver(io, {})).sha, B)
  assert.deepEqual(io.calls, ['sync', 'submit'])
})

test('已合并的候选再次执行时只续查合并后结果，不再提交或建 PR', async () => {
  const never = async () => assert.fail('不应执行')
  const resume = { finished: async () => 7, behind: never, submit: never, open: never, read: never }
  const io = fake([], resume)
  const result = await deliver(io, {})
  assert.equal(result.merged, true)
  assert.equal(result.number, 7)
  assert.deepEqual(io.calls, [])
  await assert.rejects(deliver(fake([], { ...resume, published: async () => false }), {}), /没有等到镜像发布/)
})

test('审查没有开始时只申请一次，已开始则不打扰', async () => {
  const idle = { ...ok, review: 'pending', reviewStarted: false }
  const io = fake([idle])
  await assert.rejects(deliver(io, { merge: true }), Attention)
  assert.deepEqual(io.calls, ['submit', 'ask'])
  // 中断后重新执行，同一提交不再申请。
  await assert.rejects(deliver(io, { merge: true }), Attention)
  assert.deepEqual(io.calls, ['submit', 'ask', 'submit'])
  const running = fake([{ ...idle, reviewStarted: true }])
  await assert.rejects(deliver(running, { merge: true }), /等待超时/)
  assert.deepEqual(running.calls, ['submit'])
})

test('合并后偶发的查询失败不中断，连续失败才报错', async () => {
  const flaky = count => async () => { if (count-- > 0) throw new Error('网络中断'); return true }
  assert.equal((await deliver(fake([merged], { published: flaky(4) }), { merge: true })).merged, true)
  await assert.rejects(deliver(fake([merged], { published: flaky(5) }), { merge: true }), error => !(error instanceof Attention) && /网络中断/.test(error.message))
})

test('合并后主线检查或发布失败要报告，没有触发也不能算完成', async () => {
  const failed = { status: 'completed', conclusion: 'failure', url: 'u' }
  await assert.rejects(deliver(fake([merged], { mainCheck: async () => failed }), { merge: true }), /主线检查未通过/)
  await assert.rejects(deliver(fake([merged], { published: async () => false }), { merge: true }), /没有等到镜像发布/)
})
