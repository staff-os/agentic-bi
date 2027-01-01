#!/usr/bin/env node
import { execFileSync, spawnSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { chmodSync, closeSync, constants, accessSync, existsSync, mkdirSync, mkdtempSync, openSync, readFileSync, readdirSync, realpathSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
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

// 共享入口带有固定标记，可以重复安装，其他来源的钩子一律保留。
const isShared = file => existsSync(file) && readFileSync(file, 'utf8').includes('bi-shared-pre-push')
const foreignHooks = dir => existsSync(dir) && readdirSync(dir).some(name => !name.endsWith('.sample') &&
  !(name === 'pre-push' && isShared(join(dir, name))))
const commonDir = () => git('rev-parse', '--path-format=absolute', '--git-common-dir')

function readFrom(file, key) {
  if (!existsSync(file)) return ''
  const result = spawnSync('git', ['config', '--file', file, '--get', key], { encoding: 'utf8' })
  if (result.status > 1 || result.error) throw new Error('无法读取配置 ' + file)
  return result.stdout.trim()
}

/** 列出每个工作树的目录和它自己的配置文件，目录已删除的登记不影响推送。 */
function worktrees(common) {
  const linked = join(common, 'worktrees')
  const list = [{ root: git('worktree', 'list', '--porcelain').split('\n')[0].slice('worktree '.length), file: join(common, 'config.worktree') }]
  for (const id of existsSync(linked) ? readdirSync(linked) : []) {
    const pointer = join(linked, id, 'gitdir')
    if (existsSync(pointer)) list.push({ root: join(readFileSync(pointer, 'utf8').trim(), '..'), file: join(linked, id, 'config.worktree') })
  }
  return list.filter(tree => existsSync(tree.root)).map(tree => ({
    ...tree,
    hooksPath: readFrom(tree.file, 'core.hooksPath'),
    own: existsSync(join(tree.root, '.githooks')) &&
      readdirSync(join(tree.root, '.githooks')).some(name => !['pre-push', 'shared-pre-push'].includes(name)),
  }))
}

function installShared(host) {
  checkHost(host)
  const common = commonDir()
  const hooks = join(common, 'hooks')
  const shared = join(common, 'config')
  const scopes = spawnSync('git', ['config', '--show-scope', '--get-all', 'core.hooksPath'], { encoding: 'utf8' }).stdout
  const outside = scopes.split(/\r?\n/).filter(Boolean).some(line => !/^(?:local|worktree)\s/.test(line))
  const legacy = readFrom(shared, 'core.hooksPath')
  const trees = worktrees(common)
  // core.hooksPath 会让 Git 忽略共享入口。用户级设置和其他路径不归本工具管理，不能改。
  if (outside || legacy && legacy !== '.githooks' || foreignHooks(hooks) ||
    legacy && trees.some(tree => tree.own && !tree.hooksPath)) {
    throw new Error('已存在其他 Git 钩子，请在原 pre-push 中串联本入口，避免覆盖')
  }
  const target = join(hooks, 'pre-push')
  mkdirSync(hooks, { recursive: true })
  writeFileSync(target, readFileSync('.githooks/shared-pre-push'))
  chmodSync(target, 0o755)
  // 仓库级配置对现有和以后新建的工作树都有效，工作树自己的测试机设置仍优先。
  git('config', '--file', shared, 'bi.preprHost', host)
  // 旧的 --install 写入过 .githooks，切到旧分支后会静默放行，统一改由共享入口转交。
  if (legacy) git('config', '--file', shared, '--unset-all', 'core.hooksPath')
  const skipped = trees.filter(tree => tree.hooksPath && (tree.own || tree.hooksPath !== '.githooks'))
  for (const tree of trees) {
    if (tree.hooksPath && !skipped.includes(tree)) git('config', '--file', tree.file, '--unset-all', 'core.hooksPath')
  }
  if (!skipped.length) return console.log('已为所有工作树启用分支推送预检，测试机 ' + host)
  console.log('已启用分支推送预检，测试机 ' + host)
  for (const tree of skipped) console.error('[预检] 未覆盖，该工作树使用自己的钩子，请手动串联 pre-push：' + tree.root)
}

function install(host) {
  checkHost(host)
  accessSync('.githooks/pre-push', constants.X_OK)
  const existing = config('core.hooksPath')
  const hooks = git('rev-parse', '--git-path', 'hooks')
  if (existing ? existing !== '.githooks' : foreignHooks(hooks)) {
    throw new Error('已存在其他 Git 钩子，请在原 pre-push 中串联本入口，避免覆盖')
  }
  // 共享入口已生效时只需指定测试机，再写 core.hooksPath 反而会让它失效。
  const shared = !existing && isShared(join(commonDir(), 'hooks', 'pre-push'))
  const linked = git('rev-parse', '--git-dir') !== git('rev-parse', '--git-common-dir')
  const isolated = config('extensions.worktreeConfig') === 'true'
  if (linked && !isolated) throw new Error('请先为共享仓库启用 extensions.worktreeConfig')
  const scope = isolated ? '--worktree' : '--local'
  git('config', scope, 'bi.preprHost', host)
  if (!shared) git('config', scope, 'core.hooksPath', '.githooks')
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

export const GATE_DRIFT_PATHS = /^(?:\.github\/|\.githooks\/|\.gitleaks\.toml$|config\/|scripts\/(?:pre-pr|prepare-maven|no-new-violations|check-agents|check-text-hygiene|publish-gate|sync-skills|pr-size|deliver|deploy-test|ci-evidence)|backend\/(?:verify\.mjs$|mvnw(?:\.cmd)?$|\.mvn\/|(?:[^/]+\/)?pom\.xml$)|frontend\/(?:package(?:-lock)?\.json$|eslint\.config\.|tsconfig[^/]*\.json$|vite\.config\.|vitest\.config\.|\.prettierrc)|e2e\/(?:scripts\/|support\/|agent-eval\/|package(?:-lock)?\.json$|cucumber\.config\.|test-env\.|eslint\.config\.|tsconfig[^/]*\.json$|\.prettierrc))/

export function evaluateDrift(mainPaths, branchPaths, hasConflict) {
  if (hasConflict) return { ok: false, reason: '与最新 origin/main 存在合并冲突' }
  if (mainPaths.some(path => GATE_DRIFT_PATHS.test(path))) {
    return { ok: false, reason: 'origin/main 变更了预检或门禁配置' }
  }
  const touched = new Set(branchPaths)
  const overlap = mainPaths.find(path => touched.has(path))
  if (overlap) return { ok: false, reason: 'origin/main 同时修改了文件 ' + overlap }
  return { ok: true, reason: '' }
}

function sleep(ms) {
  Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms)
}

function isProcessAlive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false
  try {
    process.kill(pid, 0)
    return true
  } catch (error) {
    return error?.code === 'EPERM'
  }
}

function lockStale(lock) {
  let content = ''
  try {
    content = readFileSync(lock, 'utf8').trim()
  } catch {
    return false
  }
  const [rawPid] = content.split(':')
  const pid = Number(rawPid)
  if (Number.isInteger(pid) && pid > 0) return !isProcessAlive(pid)
  // 仅当锁文件内容不完整（持锁者在写入 PID 前崩溃）且超过 5 秒才视为残锁。
  try {
    return Date.now() - statSync(lock).mtimeMs > 5_000
  } catch {
    return false
  }
}

function reclaimStaleLock(lock) {
  if (!lockStale(lock)) return false
  const guard = lock + '.reclaim'
  let fd
  try {
    fd = openSync(guard, 'wx')
  } catch (error) {
    if (error?.code !== 'EEXIST') throw error
    try {
      if (Date.now() - statSync(guard).mtimeMs > 5_000) rmSync(guard, { force: true })
    } catch {
      // 已被其他等待者清理。
    }
    return false
  }
  try {
    closeSync(fd)
    if (!lockStale(lock)) return false
    rmSync(lock, { force: true })
    return true
  } finally {
    rmSync(guard, { force: true })
  }
}

export function withLocalLock(dir, name, fn, { timeoutMs = 30_000, pollMs = 100 } = {}) {
  const lock = join(dir, name)
  const token = `${process.pid}:${Date.now()}:${randomUUID()}`
  const deadline = Date.now() + timeoutMs
  while (true) {
    try {
      const fd = openSync(lock, 'wx')
      try {
        writeFileSync(fd, token + '\n')
      } finally {
        closeSync(fd)
      }
      break
    } catch (error) {
      if (error?.code !== 'EEXIST') throw error
      if (reclaimStaleLock(lock)) continue
      if (Date.now() >= deadline) throw new Error('等待本地 Git 同步锁超时，请稍后重试')
      sleep(pollMs)
    }
  }
  try {
    return fn()
  } finally {
    try {
      if (readFileSync(lock, 'utf8').trim() === token) rmSync(lock, { force: true })
    } catch {
      // 锁已被清理时无需再删。
    }
  }
}

function fetchMain() {
  const common = resolve(git('rev-parse', '--git-common-dir'))
  withLocalLock(common, 'bi-pre-pr-fetch.lock', () => {
    git('fetch', '--no-tags', 'origin', '+refs/heads/main:refs/remotes/origin/main')
  })
  return git('rev-parse', 'refs/remotes/origin/main')
}

function isAncestor(ancestor, descendant) {
  return spawnSync('git', ['merge-base', '--is-ancestor', ancestor, descendant], { stdio: 'ignore' }).status === 0
}

function diffPaths(from, to) {
  return git('diff', '--no-renames', '--name-only', '-z', from, to).split('\0').filter(Boolean)
}

function hasMergeConflict(base, currentBase, head) {
  const merged = spawnSync('git', ['merge-tree', '--write-tree', currentBase, head], { stdio: 'ignore' })
  if (merged.error) throw merged.error
  if (merged.status === 0) return false
  if (merged.status === 1) return true
  if (merged.status !== 128 && merged.status !== 129) return null
  // Git < 2.38 不支持 merge-tree --write-tree，改用隔离临时索引做无工作树三方合并校验。
  const temp = mkdtempSync(join(tmpdir(), 'bi-pre-pr-idx-'))
  try {
    const env = { ...process.env, GIT_INDEX_FILE: join(temp, 'index') }
    const read = spawnSync('git', ['read-tree', '-m', '-i', base, currentBase, head], { env, stdio: 'ignore' })
    if (read.error) throw read.error
    if (read.status !== 0) return true
    const unmerged = spawnSync('git', ['ls-files', '-u'], { env, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] })
    if (unmerged.error) throw unmerged.error
    if (unmerged.status !== 0) return null
    return Boolean(unmerged.stdout.trim())
  } finally {
    rmSync(temp, { recursive: true, force: true })
  }
}

function checkDrift(base, currentBase, head, branchPaths) {
  if (base === currentBase) return { ok: true, reason: '' }
  if (!isAncestor(base, currentBase)) return { ok: false, reason: 'origin/main 发生非快进变更' }
  if (git('merge-base', currentBase, head) !== base) {
    return { ok: false, reason: 'origin/main 与当前分支的分叉基线已变化' }
  }
  const mainPaths = diffPaths(base, currentBase)
  const conflict = hasMergeConflict(base, currentBase, head)
  if (conflict === null) {
    return { ok: false, reason: '无法校验与最新 origin/main 的合并结果' }
  }
  return evaluateDrift(mainPaths, branchPaths, conflict)
}

function localState(expectedHead) {
  if (git('status', '--porcelain', '--untracked-files=normal')) throw new Error('工作树有未提交修改，请先整理候选提交')
  const main = fetchMain()
  const head = git('rev-parse', 'HEAD')
  if (expectedHead && head !== expectedHead) throw new Error('推送期间 HEAD 已变化，请重新推送')
  return { head, main, host: checkHost(config('bi.preprHost')) }
}

export const guards = ['文本', '协作指南', '技能副本', '增量违规', '改动规模', '交付脚本', '下载重试测试', 'YAML', '拼写', '密钥扫描', 'Actions']

export function matches(report, snapshot) {
  if (report?.passed !== true || !['auto', 'full'].includes(report.mode) ||
    !['base', 'head', 'host', 'paths'].every(key => isDeepStrictEqual(report[key], snapshot[key])) ||
    !Array.isArray(report.steps) || !report.steps.every(step => step?.status === 'passed')) return false
  const required = [...guards]
  const jobs = plan(snapshot.paths, report.mode)
  if (!isDeepStrictEqual(report.plan, jobs)) return false
  if (jobs.agent) required.push('评分规则', '本地执行器', '基线回放', '历史回放', '逐题比较', '当前回放')
  if (jobs.backend) required.push('Maven 预取')
  if (jobs.web) required.push('frontend ci', 'frontend build')
  if (jobs.e2e) required.push('e2e ci', 'e2e lint', 'e2e type-check', 'e2e check:scenarios')
  if (!jobs.full) {
    if (jobs.backend) required.push('后端快速检查')
    if (jobs.web) required.push('frontend lint', 'frontend format:check')
  } else {
    required.push('Docker 可用性', '后端完整验证', 'SQL 和 API 快照', 'frontend check', '启动测试', 'Chromium', '默认场景清单')
    try { requireTests(report.classes) } catch { return false }
    for (let n = 1; n <= 8; n++) required.push('浏览器 ' + n + '/8')
    if (!Array.isArray(report.scenarios) || !report.expected || report.scenarios.length !== report.expected ||
      new Set(report.scenarios).size !== report.expected) return false
  }
  return required.every(name => report.steps.some(step => step.label === name))
}

export function remoteCommand(base, head, mode, full = true) {
  if (!/^[0-9a-f]{40}$/.test(base) || !/^[0-9a-f]{40}$/.test(head) || !['auto', 'full'].includes(mode)) {
    throw new Error('无效的远端预检参数')
  }
  return [
    'set -eu', 'umask 077',
    'if [ -f "$HOME/.config/bi-pre-pr/env" ]; then . "$HOME/.config/bi-pre-pr/env" >&2; fi',
    'd=$(mktemp -d)', 'trap \'rm -rf -- "$d"\' EXIT',
    'cd "$d"', 'cat > source.bundle',
    'command -v flock >/dev/null || { echo "[预检] 测试机缺少 flock，无法串行排队" >&2; exit 1; }',
    // 快速检查只占用一两分钟，单独排队，不等正在运行的完整预检。
    'lock="${BI_PRE_PR_LOCK:-$HOME/.cache/bi-pre-pr.lock}' + (full ? '' : '.quick') + '"',
    'mkdir -p "$(dirname "$lock")"',
    'exec 9>>"$lock"',
    'if ! flock -n 9; then echo "[预检] 测试机已有其他预检运行，正在排队等待…" >&2; if [ -n "${BI_PRE_PR_LOCK_TIMEOUT:-}" ]; then flock -w "$BI_PRE_PR_LOCK_TIMEOUT" 9 || { echo "[预检] 等待测试机预检锁超时" >&2; exit 1; }; else flock 9; fi; fi',
    'git clone -q source.bundle repo', 'cd repo',
    'node scripts/pre-pr-run.mjs ' + [base, head, mode].join(' '),
  ].join('; ')
}

function remote({ host, head, base, paths }, mode) {
  // 只打包当前提交可达的源码历史。测试机不需要开发者的 GitHub 令牌。
  const temp = mkdtempSync(join(tmpdir(), 'bi-pre-pr-'))
  const bundle = join(temp, 'source.bundle')
  try {
    git('bundle', 'create', bundle, 'HEAD')
    const fd = openSync(bundle, 'r')
    try {
      const command = remoteCommand(base, head, mode, plan(paths, mode).full)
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

function reusableReport(saved, state) {
  if (!saved || saved.passed !== true || saved.head !== state.head || saved.host !== state.host ||
    !/^[0-9a-f]{40}$/.test(saved.base ?? '') || !isAncestor(saved.base, state.head)) {
    return { ok: false, reason: '' }
  }
  const paths = diffPaths(saved.base, state.head)
  if (!matches(saved, { head: state.head, base: saved.base, paths, host: state.host })) {
    return { ok: false, reason: '' }
  }
  const drift = checkDrift(saved.base, state.main, state.head, paths)
  if (!drift.ok) return { ok: false, reason: drift.reason }
  return { ok: true, drifted: saved.base !== state.main, base: saved.base, currentBase: state.main, paths, full: saved.plan.full }
}

const label = full => full ? '完整预检' : '快速预检'

export function gate(mode, reuse, expectedHead) {
  const state = localState(expectedHead)
  const dir = join(git('rev-parse', '--absolute-git-dir'), 'pre-pr')
  mkdirSync(dir, { recursive: true })
  const latest = join(dir, 'latest.json')
  let reuseReject = ''
  if (reuse && existsSync(latest)) {
    const check = reusableReport(JSON.parse(readFileSync(latest, 'utf8')), state)
    if (check.ok) {
      console.log('已核对本次' + label(check.full) + ' ' + latest)
      if (check.drifted) {
        console.log('[预检] origin/main 已从 ' + check.base.slice(0, 8) + ' 无冲突推进至 ' +
          check.currentBase.slice(0, 8) + '，沿用本次通过结果；合并前仍由 GitHub 同步主线与 CI 把关')
      }
      return { head: state.head, base: check.base, currentBase: check.currentBase, paths: check.paths, host: state.host, full: check.full }
    }
    reuseReject = check.reason
  }
  if (git('merge-base', state.main, state.head) !== state.main) {
    throw new Error(reuseReject ? reuseReject + '，请先同步最新 origin/main 并重新验证' : '请先同步最新 origin/main 并重新验证')
  }
  const candidate = { head: state.head, base: state.main, paths: diffPaths(state.main, state.head), host: state.host }
  const filename = join(dir, candidate.head + '-' + Date.now() + '-' + process.pid + '.json')
  const save = data => {
    writeFileSync(filename, JSON.stringify(data, null, 2) + '\n')
    writeFileSync(filename + '.tmp', readFileSync(filename))
    renameSync(filename + '.tmp', latest)
  }
  const { full } = plan(candidate.paths, mode)
  console.log(label(full) + '报告 ' + filename)
  save({ ...candidate, mode, passed: false })
  let report
  let currentBase = candidate.base
  try {
    report = remote(candidate, mode)
    if (!matches(report, candidate)) throw new Error(report.error || '缺少有效通过证据')
    const after = localState(expectedHead)
    if (after.head !== candidate.head || after.host !== candidate.host) {
      throw new Error('候选或测试机发生变化，请重跑')
    }
    currentBase = after.main
    if (after.main !== candidate.base) {
      const drift = checkDrift(candidate.base, after.main, candidate.head, candidate.paths)
      if (!drift.ok) throw new Error('预检期间 ' + drift.reason + '，请先同步最新 origin/main 并重新验证')
    }
  } catch (error) {
    save({ ...candidate, ...report, mode, passed: false, error: error.message })
    throw error
  }
  save(report)
  if (currentBase !== candidate.base) {
    console.log(label(full) + '通过 ' + candidate.head + '，基线 ' + candidate.base + '（主线已无冲突推进至 ' + currentBase + '）')
  } else {
    console.log(label(full) + '通过 ' + candidate.head + '，基线 ' + candidate.base)
  }
  if (!full) console.log('单元、数据库和浏览器测试由 CI 执行，result 通过后才能合并')
  return { ...candidate, currentBase, full }
}

function create(title, file) {
  const branch = git('branch', '--show-current')
  if (!branch || branch === 'main' || !title || !file) throw new Error('请在已推送的功能分支运行 --create "标题" 正文文件')
  const gh = (...args) => execFileSync('gh', args, { encoding: 'utf8' }).trim()
  if (gh('api', 'user', '--jq', '.login') !== 'staff-os') throw new Error('GitHub 身份不符')
  const body = readFileSync(file, 'utf8')
  const { head, base, currentBase, paths, full } = gate('auto', true)
  const sha = name => gh('api', 'repos/' + repo + '/git/ref/heads/' + name.split('/').map(encodeURIComponent).join('/'), '--jq', '.object.sha')
  if (git('branch', '--show-current') !== branch || sha(branch) !== head) throw new Error('远端分支或主线版本不符')
  let remoteMain = sha('main')
  if (remoteMain !== currentBase) {
    const fetchedMain = fetchMain()
    if (remoteMain !== fetchedMain) throw new Error('远端分支或主线版本不符')
    const drift = checkDrift(base, fetchedMain, head, paths)
    if (!drift.ok) throw new Error('远端主线已推进（' + drift.reason + '），请先同步最新 origin/main 并重新验证')
    remoteMain = fetchedMain
  }
  const existing = gh('pr', 'list', '-R', repo, '--head', branch, '--base', 'main', '--json', 'url,isCrossRepository',
    '--jq', 'map(select(.isCrossRepository == false))[0].url // empty')
  if (existing) return console.log('复用现有 PR ' + existing)
  const passed = '\n\n' + label(full) + '通过' + (full ? '' : '，单元、数据库和浏览器测试以 CI 为准') + '。候选 `'
  const evidence = remoteMain === base
    ? passed + head + '`，基线 `' + base + '`。\n'
    : passed + head + '`，基线 `' + base + '`（创建 PR 时主线已无冲突推进至 `' + remoteMain + '`）。\n'
  execFileSync('gh', ['pr', 'create', '-R', repo, '--head', branch, '--base', 'main', '--title', title, '--body-file', '-'],
    { input: body + evidence, stdio: ['pipe', 'inherit', 'inherit'] })
}

export function main([command = '--auto', ...args]) {
  if (command === '--help') return console.log('用法：node scripts/pre-pr.mjs [--install-shared SSH别名 | --install SSH别名 | --quick | --auto | --full | --create "标题" 正文文件]')
  if (command === '--install-shared' && args.length <= 1) return installShared(args[0] || config('bi.preprHost'))
  if (command === '--install' && args.length <= 1) return install(args[0] || config('bi.preprHost'))
  if (command === '--pre-push' && args.length === 1) {
    const head = git('rev-parse', 'HEAD')
    if (!shouldCheck(readFileSync(0, 'utf8'), head)) return
    if (args[0] !== 'origin') throw new Error('请使用 origin 推送已核验分支')
    return gate('auto', true, head)
  }
  if (command === '--create' && args.length === 2) return create(...args)
  if (command === '--quick' && !args.length) {
    for (const task of [['scripts/check-text-hygiene.mjs'], ['scripts/check-agents.mjs'], ['scripts/sync-skills.mjs', '--check'], ['scripts/no-new-violations.mjs', 'origin/main'],
      ['--test', 'scripts/check-agents.test.mjs', 'scripts/codex-review.test.mjs', 'scripts/pre-pr.test.mjs',
        'scripts/publish-gate.test.mjs', 'scripts/sync-skills.test.mjs', 'scripts/pr-size.test.mjs', 'scripts/java-check.test.mjs', 'scripts/deliver.test.mjs', 'scripts/deploy-test.test.mjs', 'scripts/ci-evidence.test.mjs'],
      ['scripts/java-check.mjs', 'origin/main'], ['scripts/pr-size.mjs', 'origin/main', '--pending']]) {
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
