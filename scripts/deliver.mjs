#!/usr/bin/env node
/**
 * 把已提交的候选送到可合并或已合并：预检、推送、建 PR、等检查和审查、落后时同步主线、合并后核对发布。
 * 只处理确定的步骤。检查失败、审查意见、合并冲突都停下来说明，不自动改代码、不关闭讨论、不绕过规则。
 *
 *   node scripts/deliver.mjs "标题" 仓库外正文文件 [--merge]
 *
 * 退出码：0 完成，1 命令或环境出错，2 需要处理后重新执行。
 */
import { execFileSync } from 'node:child_process'
import { existsSync, realpathSync } from 'node:fs'
import { setTimeout as sleep } from 'node:timers/promises'
import { pathToFileURL } from 'node:url'
import { reconcile } from './codex-review.mjs'
import { gate } from './pre-pr.mjs'

const repo = 'staff-os/agentic-bi'
const REQUIRED = ['result', 'bi-codex-review']
const MINUTE = 60_000

export class Attention extends Error {}

/** 根据同一时刻的快照决定下一步，不产生任何写操作。 */
export function decide(pr, sha) {
  if (pr.state === 'MERGED') return { next: 'merged' }
  if (pr.state !== 'OPEN') return { next: 'stop', why: 'PR 已关闭' }
  if (pr.head !== sha) return { next: 'moved', why: '远端分支出现了别人的提交 ' + pr.head.slice(0, 8) }
  const failed = pr.checks.filter(check => check.state === 'failed')
  if (failed.length) return { next: 'stop', why: '检查未通过', details: failed.map(check => check.name + ' ' + check.url) }
  if (pr.threads.length) return { next: 'stop', why: '有未解决的审查意见', details: pr.threads }
  if (pr.review === 'failure' || pr.review === 'error') return { next: 'stop', why: pr.reviewNote }
  if (pr.merge === 'DIRTY') return { next: 'stop', why: '与主线冲突' }
  if (pr.merge === 'BEHIND') return { next: 'sync' }
  const passed = name => pr.checks.some(check => check.name === name && check.state === 'passed')
  // 必需检查没有上报时名单里查不到，不能当作通过。
  if (REQUIRED.every(passed) && pr.review === 'success' && pr.merge === 'CLEAN') return { next: 'ready' }
  return { next: 'wait' }
}

export function checkState(node) {
  const value = node.conclusion || node.state || ''
  if (['SUCCESS', 'SKIPPED', 'NEUTRAL'].includes(value)) return 'passed'
  return !value || ['PENDING', 'EXPECTED'].includes(value) ? 'pending' : 'failed'
}

/** 同名检查重跑后会留下旧记录，只看最近一次。 */
export function latestChecks(nodes) {
  const checks = new Map()
  for (const node of nodes) {
    const name = node.name ?? node.context
    const at = node.startedAt ?? node.createdAt ?? ''
    if (checks.has(name) && checks.get(name).at > at) continue
    checks.set(name, { name, at, state: checkState(node), url: node.detailsUrl ?? node.targetUrl ?? '' })
  }
  return [...checks.values()]
}

/** 分页没有读全时不能下结论，否则后面几页的失败检查或未解决意见会被漏掉。 */
export function allNodes(connection, what) {
  if (connection?.pageInfo.hasNextPage) throw new Attention(what + '超过 100 项，无法完整核对，请人工确认')
  return connection?.nodes ?? []
}

/** 等待可能超过一小时，偶发的网络错误不中断，连续五次失败才报错。 */
function tolerant(io, what, read) {
  let failures = 0
  return async () => {
    try {
      const value = await read()
      failures = 0
      return { value }
    } catch (error) {
      failures += 1
      if (error instanceof Attention || failures >= 5) throw error
      io.log(what + '失败，稍后重试（' + failures + '/5）')
      return {}
    }
  }
}

/** 流程本身，所有外部操作由 io 提供，便于用替身验证每个分支。 */
export async function deliver(io, { merge, limit = 90 * MINUTE, interval = MINUTE / 2 }) {
  // 合并后的核对中断过时直接续查，不能再提交一次已合并的候选。
  const finished = await io.finished()
  if (finished) return verify(io, finished, interval)
  if (await io.behind()) {
    io.log('分支落后于主线，先同步再预检')
    await io.sync()
  }
  let sha = await io.submit()
  const number = await io.open()
  let since = io.now()
  let requested = ''
  const deadline = since + limit
  const read = tolerant(io, '读取 PR', () => io.read(number))
  for (;;) {
    const { value: pr } = await read()
    if (!pr) {
      await io.sleep(interval)
      continue
    }
    const { next, why, details = [] } = decide(pr, sha)
    // 刚推送后 GitHub 可能短暂返回旧提交，两分钟后仍不一致才认为有他人提交。
    if (next === 'moved' && io.now() - since <= 2 * MINUTE) {
      await io.sleep(interval)
      continue
    }
    if (next === 'stop' || next === 'moved') throw new Attention([why, ...details].join('\n  '))
    if (next === 'merged') break
    if (next === 'ready') {
      if (!merge) return { number, sha, merged: false }
      // 合并后状态可能稍晚更新，同一提交只请求一次。
      if (requested !== sha) await io.merge(number, sha)
      requested = sha
      if (io.now() > deadline) throw new Attention('已请求合并，但 PR 仍未显示合并')
      await io.sleep(interval)
      continue
    }
    if (next === 'sync') {
      io.log('主线已更新，同步后重新预检')
      await io.sync()
      sha = await io.submit()
      since = io.now()
      continue
    }
    if (io.now() > deadline) throw new Attention('等待超时，仍未完成：' + pr.checks.filter(c => c.state === 'pending').map(c => c.name).join('、'))
    // 新提交通常自动复审。十分钟仍没有开始时申请，同一提交只申请一次，重新执行也不重复。
    if (pr.reviewStarted === false && io.now() - since > 10 * MINUTE && !await io.reviewAsked(sha)) await io.askReview(number, sha)
    await io.sleep(interval)
  }
  return verify(io, number, interval)
}

/** 合并后核对主线检查和镜像发布。 */
async function verify(io, number, interval) {
  const commit = await io.mergeCommit(number)
  const until = async (what, done) => {
    const end = io.now() + 40 * MINUTE
    const poll = tolerant(io, '核对' + what, done)
    while (!(await poll()).value) {
      if (io.now() > end) throw new Attention('已合并，但没有等到' + what)
      await io.sleep(interval)
    }
    io.log(what + '完成')
  }
  await until('主线检查', async () => {
    const run = await io.mainCheck(commit)
    if (run?.status !== 'completed') return false
    if (run.conclusion !== 'success') throw new Attention('已合并，但主线检查未通过\n  ' + run.url)
    return true
  })
  await until('镜像发布', () => io.published(commit))
  return { number, merged: true, commit }
}

export function live(title, body) {
  // 只读查询每半分钟一次，工具自带的提示不输出，出错时随异常信息给出。
  const run = (cmd, args, options) =>
    execFileSync(cmd, args, { encoding: 'utf8', maxBuffer: 32 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'], ...options })
  const git = (...args) => run('git', args).trim()
  const gh = (...args) => run('gh', args).trim()
  const branch = git('branch', '--show-current')
  if (!branch || branch === 'main') throw new Error('请在功能分支执行')
  const request = (path, ...args) => JSON.parse(gh('api', 'repos/' + repo + '/' + path, ...args))
  const query = `query($number:Int!){repository(owner:"staff-os",name:"agentic-bi"){pullRequest(number:$number){
    state headRefOid mergeStateStatus
    reviewThreads(first:100){pageInfo{hasNextPage} nodes{isResolved path line comments(first:1){nodes{url}}}}
    commits(last:1){nodes{commit{statusCheckRollup{contexts(first:100){pageInfo{hasNextPage} nodes{
      ... on CheckRun{name conclusion startedAt detailsUrl} ... on StatusContext{context state createdAt targetUrl}}}}}}}}}}`
  // 记在分支配置里，换工作树或重新执行仍有效，删除分支时一并清除。
  const asked = 'branch.' + branch + '.codexReviewAsked'
  return {
    now: Date.now,
    sleep,
    log: message => console.log('[交付] ' + message),
    finished() {
      const head = git('rev-parse', 'HEAD')
      const prs = JSON.parse(gh('pr', 'list', '-R', repo, '--head', branch, '--base', 'main', '--state', 'merged', '--limit', '100',
        '--json', 'number,headRefOid,isCrossRepository'))
      return prs.find(pr => pr.headRefOid === head && !pr.isCrossRepository)?.number ?? 0
    },
    behind() {
      git('fetch', '--no-tags', 'origin', 'main')
      return git('rev-list', '--count', 'HEAD..origin/main') !== '0'
    },
    submit() {
      const { head } = gate('auto', true)
      run('git', ['push', '-u', 'origin', branch], { stdio: 'inherit' })
      return head
    },
    open() {
      run(process.execPath, ['scripts/pre-pr.mjs', '--create', title, body], { stdio: 'inherit' })
      const number = Number(gh('pr', 'list', '-R', repo, '--head', branch, '--base', 'main', '--json', 'number', '--jq', '.[0].number'))
      if (!number) throw new Error('没有找到刚创建的 PR')
      return number
    },
    read(number) {
      const pr = JSON.parse(gh('api', 'graphql', '-f', 'query=' + query, '-F', 'number=' + number)).data.repository.pullRequest
      const checks = allNodes(pr.commits.nodes[0].commit.statusCheckRollup?.contexts, '检查')
      const threads = allNodes(pr.reviewThreads, '审查讨论')
      const review = pr.state === 'OPEN' ? reconcile(String(number), false, request) : null
      return {
        state: pr.state,
        head: pr.headRefOid,
        merge: pr.mergeStateStatus,
        checks: latestChecks(checks),
        threads: threads.filter(t => !t.isResolved).map(t => t.path + ':' + (t.line ?? '?') + ' ' + t.comments.nodes[0]?.url),
        // 审查摘要按提交核对，读取期间分支变化时为空，下一轮重读。
        review: review?.sha === pr.headRefOid ? review.state : 'pending',
        reviewNote: review?.description ?? '',
        reviewStarted: review ? !/^请在 PR 中留言|^等待唯一/.test(review.description) : undefined,
      }
    },
    sync() {
      // 有未提交修改时合并可能夹带或中途失败，与预检一样要求工作树干净。
      if (git('status', '--porcelain', '--untracked-files=normal')) throw new Error('工作树有未提交修改，请先整理候选提交')
      git('fetch', '--no-tags', 'origin', 'main')
      try { git('merge', '--no-edit', 'origin/main') } catch {
        git('merge', '--abort')
        throw new Attention('同步主线时有冲突，已撤销本次合并，请手动处理')
      }
    },
    merge: (number, sha) => run('gh', ['pr', 'merge', String(number), '-R', repo, '--squash', '--match-head-commit', sha], { stdio: 'inherit' }),
    reviewAsked(sha) {
      try { return git('config', '--get', asked) === sha } catch { return false }
    },
    askReview(number, sha) {
      gh('pr', 'comment', String(number), '-R', repo, '--body', '@codex review')
      git('config', asked, sha)
    },
    mergeCommit: number => gh('pr', 'view', String(number), '-R', repo, '--json', 'mergeCommit', '--jq', '.mergeCommit.oid'),
    mainCheck(commit) {
      const runs = JSON.parse(gh('run', 'list', '-R', repo, '--workflow', 'ci.yml', '--event', 'push', '--branch', 'main', '--commit', commit,
        '--limit', '20', '--json', 'status,conclusion,url,createdAt'))
      return runs.sort((a, b) => b.createdAt.localeCompare(a.createdAt))[0]
    },
    // 发布任务记录的是触发时的主线提交，主线继续推进后按提交查不到，所以直接核对镜像。
    async published(commit) {
      const found = await Promise.all(['api', 'web'].map(async part => {
        const name = repo + '-' + part
        const { token } = await (await fetch('https://ghcr.io/token?scope=repository:' + name + ':pull')).json()
        const response = await fetch('https://ghcr.io/v2/' + name + '/manifests/sha-' + commit, {
          method: 'HEAD',
          headers: { Authorization: 'Bearer ' + token, Accept: 'application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json' },
        })
        if (response.status !== 200 && response.status !== 404) throw new Error('无法查询镜像 ' + name + '，状态码 ' + response.status)
        return response.status === 200
      }))
      return found.every(Boolean)
    },
  }
}

async function main(args) {
  const merge = args.includes('--merge')
  const [title, body, ...rest] = args.filter(arg => arg !== '--merge')
  if (!title || !body || rest.length || title.startsWith('--')) throw new Error('用法：node scripts/deliver.mjs "标题" 仓库外正文文件 [--merge]')
  if (!existsSync(body)) throw new Error('找不到正文文件 ' + body)
  const result = await deliver(live(title, realpathSync(body)), { merge })
  const url = 'https://github.com/' + repo + '/pull/' + result.number
  console.log(result.merged ? '[交付] 已合并并完成镜像发布 ' + url + '，合并提交 ' + result.commit : '[交付] 检查和审查都已通过，等待合并 ' + url)
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) {
  main(process.argv.slice(2)).catch(error => {
    const attention = error instanceof Attention
    console.error((attention ? '[需要处理] ' : '[交付中止] ') + error.message)
    process.exitCode = attention ? 2 : 1
  })
}
