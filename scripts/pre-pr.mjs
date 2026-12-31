#!/usr/bin/env node
import { execFileSync, spawnSync } from 'node:child_process'
import { closeSync, constants, accessSync, existsSync, mkdirSync, mkdtempSync, openSync, readFileSync, readdirSync, realpathSync, renameSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { isDeepStrictEqual } from 'node:util'
import { plan, requireTests } from './pre-pr-run.mjs'

const repo = 'staff-os/agentic-bi'
const git = (...args) => execFileSync('git', args, { encoding: 'utf8' }).trimEnd()
const config = key => {
  const result = spawnSync('git', ['config', '--get', key], { encoding: 'utf8' })
  if (result.status === 1) return ''
  if (result.status !== 0) throw new Error('无法读取配置 ' + key)
  return result.stdout.trim()
}

function checkHost(host) {
  if (!/^(?:[a-zA-Z0-9_][\w.-]*@)?[a-zA-Z0-9][\w.-]*$/.test(host)) {
    throw new Error('请先执行 node scripts/pre-pr.mjs --install 测试机SSH别名')
  }
  return host
}

function install(host) {
  checkHost(host)
  accessSync('.githooks/pre-push', constants.X_OK)
  const existing = config('core.hooksPath')
  const hooks = git('rev-parse', '--git-path', 'hooks')
  if (existing ? existing !== '.githooks' : existsSync(hooks) && readdirSync(hooks).some(name => !name.endsWith('.sample'))) {
    throw new Error('已存在其他 Git 钩子，请在原 pre-push 中串联本入口，避免覆盖')
  }
  const linked = git('rev-parse', '--git-dir') !== git('rev-parse', '--git-common-dir')
  const isolated = config('extensions.worktreeConfig') === 'true'
  if (linked && !isolated) throw new Error('请先为共享仓库启用 extensions.worktreeConfig')
  const scope = isolated ? '--worktree' : '--local'
  git('config', scope, 'bi.preprHost', host)
  git('config', scope, 'core.hooksPath', '.githooks')
  console.log('已启用分支推送预检，测试机 ' + host)
}

export function shouldCheck(input, head) {
  let branch = false
  for (const line of input.split(/\r?\n/).filter(Boolean)) {
    const [, sha, ref, old] = line.split(' ')
    if (!old || !ref || !/^[0-9a-f]{40}$/.test(sha)) throw new Error('无法解析 Git 推送目标')
    if (!ref.startsWith('refs/heads/') || /^0+$/.test(sha)) continue
    if (sha !== head) throw new Error('只允许推送已检出的候选提交，请切换分支后预检')
    branch = true
  }
  return branch
}

function snapshot(expectedHead) {
  if (git('status', '--porcelain', '--untracked-files=normal')) throw new Error('工作树有未提交修改，请先整理候选提交')
  git('fetch', '--no-tags', 'origin', '+refs/heads/main:refs/remotes/origin/main')
  const base = git('rev-parse', 'refs/remotes/origin/main')
  const head = git('rev-parse', 'HEAD')
  if (expectedHead && head !== expectedHead) throw new Error('推送期间 HEAD 已变化，请重新推送')
  if (git('merge-base', base, head) !== base) throw new Error('请先同步最新 origin/main 并重新验证')
  const paths = git('diff', '--no-renames', '--name-only', '-z', base, head).split('\0').filter(Boolean)
  return { head, base, paths, host: checkHost(config('bi.preprHost')) }
}

export const guards = ['文本', '协作指南', '增量违规', '交付脚本', '下载重试测试', 'YAML', '拼写', '密钥扫描', 'Actions']

export function matches(report, snapshot) {
  if (report?.passed !== true || !['auto', 'full'].includes(report.mode) ||
    !['base', 'head', 'host', 'paths'].every(key => isDeepStrictEqual(report[key], snapshot[key])) ||
    !Array.isArray(report.steps) || !report.steps.every(step => step?.status === 'passed')) return false
  const required = [...guards]
  const jobs = plan(snapshot.paths, report.mode)
  if (!isDeepStrictEqual(report.plan, jobs)) return false
  if (jobs.backend) {
    required.push('Docker 可用性', '后端完整验证', 'SQL 和 API 快照')
    try { requireTests(report.classes) } catch { return false }
  }
  if (jobs.web) required.push('frontend check')
  if (jobs.agent) required.push('评分规则', '本地执行器', '基线回放', '历史回放', '逐题比较', '当前回放')
  if (jobs.browser) {
    if (!jobs.backend) required.push('浏览器后端构建')
    required.push('Maven 预取', 'frontend ci', 'frontend build', 'e2e ci', 'e2e lint', 'e2e type-check',
      'e2e check:scenarios', '启动测试', 'Chromium', '默认场景清单')
    for (let n = 1; n <= 8; n++) required.push('浏览器 ' + n + '/8')
    if (!Array.isArray(report.scenarios) || !report.expected || report.scenarios.length !== report.expected ||
      new Set(report.scenarios).size !== report.expected) return false
  }
  return required.every(name => report.steps.some(step => step.label === name))
}

function remote({ host, head, base }, mode) {
  // 只打包当前提交可达的源码历史。测试机不需要开发者的 GitHub 令牌。
  const temp = mkdtempSync(join(tmpdir(), 'bi-pre-pr-'))
  const bundle = join(temp, 'source.bundle')
  try {
    git('bundle', 'create', bundle, 'HEAD')
    const fd = openSync(bundle, 'r')
    try {
      const command = [
        'set -eu', 'umask 077',
        'if [ -f "$HOME/.config/bi-pre-pr/env" ]; then . "$HOME/.config/bi-pre-pr/env" >&2; fi',
        'd=$(mktemp -d)', 'trap \'rm -rf -- "$d"\' EXIT',
        'cd "$d"', 'cat > source.bundle', 'git clone -q source.bundle repo', 'cd repo',
        'node scripts/pre-pr-run.mjs ' + [base, head, mode].join(' '),
      ].join('; ')
      const result = spawnSync('ssh', ['-T', '-o', 'BatchMode=yes', host, command], {
        encoding: 'utf8', stdio: [fd, 'pipe', 'inherit'], maxBuffer: 8 * 1024 * 1024,
      })
      if (result.error) throw result.error
      if (!result.stdout.trim()) throw new Error('测试机未返回报告，退出码 ' + result.status)
      const report = JSON.parse(result.stdout)
      if (result.status !== 0 || report.mode !== mode || report.base !== base || report.head !== head) report.passed = false
      return { ...report, host }
    } finally { closeSync(fd) }
  } finally { rmSync(temp, { recursive: true, force: true }) }
}

function gate(mode, reuse, expectedHead) {
  const candidate = snapshot(expectedHead)
  const dir = join(git('rev-parse', '--absolute-git-dir'), 'pre-pr')
  mkdirSync(dir, { recursive: true })
  const latest = join(dir, 'latest.json')
  if (reuse && existsSync(latest) && matches(JSON.parse(readFileSync(latest, 'utf8')), candidate)) {
    console.log('已核对本次预检 ' + latest)
    return candidate
  }
  const filename = join(dir, candidate.head + '-' + Date.now() + '.json')
  const save = data => {
    writeFileSync(filename, JSON.stringify(data, null, 2) + '\n')
    writeFileSync(filename + '.tmp', readFileSync(filename))
    renameSync(filename + '.tmp', latest)
  }
  console.log('预检报告 ' + filename)
  save({ ...candidate, mode, passed: false })
  let report
  try {
    report = remote(candidate, mode)
    if (!matches(report, candidate)) throw new Error(report.error || '缺少有效通过证据')
    if (!matches(report, snapshot())) throw new Error('候选、主线或测试机发生变化，请重跑')
  } catch (error) {
    save({ ...candidate, ...report, mode, passed: false, error: error.message })
    throw error
  }
  save(report)
  console.log('预检通过 ' + candidate.head + '，基线 ' + candidate.base)
  return candidate
}

function create(title, file) {
  const branch = git('branch', '--show-current')
  if (!branch || branch === 'main' || !title || !file) throw new Error('请在已推送的功能分支运行 --create "标题" 正文文件')
  const gh = (...args) => execFileSync('gh', args, { encoding: 'utf8' }).trim()
  if (gh('api', 'user', '--jq', '.login') !== 'staff-os') throw new Error('GitHub 身份不符')
  const body = readFileSync(file, 'utf8')
  const { head, base } = gate('auto', true)
  const sha = name => gh('api', 'repos/' + repo + '/git/ref/heads/' + name.split('/').map(encodeURIComponent).join('/'), '--jq', '.object.sha')
  if (git('branch', '--show-current') !== branch || sha(branch) !== head || sha('main') !== base) throw new Error('远端分支或主线版本不符')
  const existing = gh('pr', 'list', '-R', repo, '--head', branch, '--base', 'main', '--json', 'url,isCrossRepository',
    '--jq', 'map(select(.isCrossRepository == false))[0].url // empty')
  if (existing) return console.log('复用现有 PR ' + existing)
  const evidence = '\n\n预检通过。候选 `' + head + '`，基线 `' + base + '`。\n'
  execFileSync('gh', ['pr', 'create', '-R', repo, '--head', branch, '--base', 'main', '--title', title, '--body-file', '-'],
    { input: body + evidence, stdio: ['pipe', 'inherit', 'inherit'] })
}

export function main([command = '--auto', ...args]) {
  if (command === '--help') return console.log('用法：node scripts/pre-pr.mjs [--install SSH别名 | --quick | --auto | --full | --create "标题" 正文文件]')
  if (command === '--install' && args.length <= 1) return install(args[0] || config('bi.preprHost'))
  if (command === '--pre-push' && args.length === 1) {
    const head = git('rev-parse', 'HEAD')
    if (!shouldCheck(readFileSync(0, 'utf8'), head)) return
    if (args[0] !== 'origin') throw new Error('请使用 origin 推送已核验分支')
    return gate('auto', true, head)
  }
  if (command === '--create' && args.length === 2) return create(...args)
  if (command === '--quick' && !args.length) {
    for (const task of [['scripts/check-text-hygiene.mjs'], ['scripts/check-agents.mjs'], ['scripts/no-new-violations.mjs', 'origin/main'],
      ['--test', 'scripts/check-agents.test.mjs', 'scripts/codex-review.test.mjs', 'scripts/pre-pr.test.mjs']]) {
      execFileSync(process.execPath, task, { stdio: 'inherit' })
    }
    return console.log('快速检查完成，不能作为 PR 放行凭证')
  }
  if (['--auto', '--full'].includes(command) && !args.length) return gate(command.slice(2), false)
  throw new Error('参数错误，请使用 --help')
}

if (import.meta.main ?? (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href)) {
  try { main(process.argv.slice(2)) }
  catch (error) { console.error('[预检中止] ' + error.message); process.exitCode = 1 }
}
