#!/usr/bin/env node
/**
 * 镜像发布门禁。只有在 main 上通过完整 ci 的提交才能发布镜像。
 *
 *   node scripts/publish-gate.mjs check <提交或标签>   核对该提交，向 GITHUB_OUTPUT 写入 sha
 *   node scripts/publish-gate.mjs promote <镜像...>    把 main 标签指向最新的、镜像齐全的已通过提交
 */
import { execFileSync, spawnSync } from 'node:child_process'
import { appendFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const REPO = 'staff-os/agentic-bi'
const trusted = run => run.event === 'push' && run.head_branch === 'main' && run.path === '.github/workflows/ci.yml'
const newestFirst = runs => runs.filter(trusted).sort((a, b) => b.run_number - a.run_number)

/** 返回空字符串表示可以发布，否则为拒绝原因。重跑沿用同一条记录，以最新结论为准。 */
export function refusal(runs, sha) {
  const [run] = newestFirst(runs).filter(r => r.head_sha === sha)
  if (!run) return `提交 ${sha} 没有 main 上的 ci 记录`
  if (run.status !== 'completed') return `提交 ${sha} 的 ci 尚未结束，请在通过后重跑本任务`
  if (run.conclusion !== 'success') return `提交 ${sha} 的 ci 结论为 ${run.conclusion}，不发布镜像`
  return ''
}

/** 较早的提交可能更晚完成。始终选最新的已通过提交，且两份镜像都已发布。 */
export function promotable(runs, complete) {
  return newestFirst(runs).find(r => r.conclusion === 'success' && complete(r.head_sha))?.head_sha
}

const api = path => JSON.parse(execFileSync('gh', ['api', `repos/${REPO}/${path}`], {
  encoding: 'utf8', maxBuffer: 32 * 1024 * 1024,
}))
const ciRuns = query => api(`actions/workflows/ci.yml/runs?branch=main&event=push&per_page=30&${query}`).workflow_runs

function main([command, ...args]) {
  if (command === 'check' && args.length === 1) {
    // 附注标签先还原为提交。
    const { sha } = api('commits/' + encodeURIComponent(args[0]))
    const reason = refusal(ciRuns('head_sha=' + sha), sha)
    if (reason) throw new Error(reason)
    if (process.env.GITHUB_OUTPUT) appendFileSync(process.env.GITHUB_OUTPUT, `sha=${sha}\n`)
    return console.log(`提交 ${sha} 的 ci 已通过，可以发布`)
  }
  if (command === 'promote' && args.length) {
    const exists = sha => args.every(image => {
      const result = spawnSync('docker', ['buildx', 'imagetools', 'inspect', `${image}:sha-${sha}`], { encoding: 'utf8' })
      if (result.status === 0) return true
      // 只有明确不存在才看更早的提交，网络或权限错误时不能让 main 标签倒退。
      if (/not found/i.test(result.stderr ?? '')) return false
      throw new Error(`无法查询 ${image}:sha-${sha}：${result.error?.message ?? result.stderr}`)
    })
    const sha = promotable(ciRuns('status=success'), exists)
    if (!sha) throw new Error('没有镜像齐全且 ci 通过的提交，main 标签保持不变')
    for (const image of args) {
      execFileSync('docker', ['buildx', 'imagetools', 'create', '-t', `${image}:main`, `${image}:sha-${sha}`], { stdio: 'inherit' })
    }
    return console.log(`main 标签已指向 ${sha}`)
  }
  throw new Error('用法：publish-gate.mjs check <提交或标签> | promote <镜像...>')
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  try { main(process.argv.slice(2)) }
  catch (error) { console.error('[发布中止] ' + error.message); process.exitCode = 1 }
}
