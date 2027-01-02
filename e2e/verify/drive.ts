/**
 * 验收驱动命令：启动独立演示环境、登录、提问、点选项、取证、清理。
 * 每条命令输出一个 JSON，失败时 next 说明下一步。服务和浏览器在命令之间保持运行。
 *
 *   node e2e/verify/drive.ts doctor
 *   node e2e/verify/drive.ts open choice --as sam [--root 已构建的副本] [--rev 提交号] [--port 端口]
 *   node e2e/verify/drive.ts ask "上周各品类验收压仓量"
 *   node e2e/verify/drive.ts choose "期末库存"
 *   node e2e/verify/drive.ts snapshot [区域名] | shot [区域名] | cleanup
 *
 * open、ask、choose、cleanup 可加 --dry-run，只说明将做什么。只连接自己启动的回环服务。
 */
import { chromium, type Page } from '@playwright/test'
import { execFileSync, spawn } from 'node:child_process'
import { once } from 'node:events'
import {
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
} from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { parseArgs } from 'node:util'
import {
  artifacts,
  availableAddress,
  healthy,
  javaExecutable,
  startServer,
  waitForHealth,
} from '../support/test-server.ts'
import { digest } from './evidence.mjs'
import { loadMap, lookup, type MapRow } from './map.mjs'
import * as pages from './pages.ts'

const repo = fileURLToPath(new URL('../..', import.meta.url))
const COMMANDS = ['doctor', 'open', 'ask', 'choose', 'snapshot', 'shot', 'cleanup']
const SHA = /^[0-9a-f]{40}$/

/** 带下一步说明的失败。 */
export class Blocked extends Error {
  next: string
  constructor(message: string, next: string) {
    super(message)
    this.next = next
  }
}

interface Actor {
  pid: number
  port: number
  profile: string
  signedIn?: boolean
}

export interface Version {
  sha: string | null
  source: 'git' | 'caller' | 'unknown'
  /** 产物比源码旧时为 true，此时提交号不能代表被测版本。 */
  stale: boolean
}

interface Run {
  /** 发起命令的仓库目录。同一台机器上的其他工作树不会误用或误停本轮。 */
  tool: string
  root: string
  started: string
  baseURL: string
  version: Version
  artifacts: { jar: string; index: string }
  server?: { pid: number; marker: string }
  actors: Record<string, Actor>
  current?: string
  cleaned?: string
  /** 已保存的截图和快照数，用于编号。 */
  shots: number
}

const home = () => process.env.BI_VERIFY_HOME ?? path.join(tmpdir(), 'bi-verify')
const load = (dir: string): Run =>
  JSON.parse(readFileSync(path.join(dir, 'run.json'), 'utf8')) as Run
const store = (dir: string, run: Run) => {
  writeFileSync(path.join(dir, 'run.json'), JSON.stringify(run, null, 2) + '\n')
}

function activeRuns(): string[] {
  if (!existsSync(home())) return []
  return readdirSync(home())
    .map((name) => path.join(home(), name))
    .filter((dir) => existsSync(path.join(dir, 'run.json')))
    .filter((dir) => {
      const run = load(dir)
      return run.tool === repo && !run.cleaned
    })
}

function pickRun(wanted?: string): string {
  if (wanted) {
    const dir = path.isAbsolute(wanted) ? wanted : path.join(home(), wanted)
    if (!existsSync(path.join(dir, 'run.json')))
      throw new Blocked('没有找到运行记录 ' + wanted, '用 doctor 查看未清理的运行')
    if (load(dir).cleaned) throw new Blocked('该运行已清理', '重新执行 open 功能编号 --as 身份')
    return dir
  }
  const [dir, ...others] = activeRuns()
  if (!dir) throw new Blocked('没有运行中的验收环境', '先执行 open 功能编号 --as 身份')
  if (others.length)
    throw new Blocked('有多个未清理的运行', '加 --run 指定：' + [dir, ...others].join('、'))
  return dir
}

const newest = (dir: string): number =>
  existsSync(dir)
    ? readdirSync(dir, { recursive: true, withFileTypes: true })
        .filter((e) => e.isFile())
        .reduce((t, e) => Math.max(t, statSync(path.join(e.parentPath, e.name)).mtimeMs), 0)
    : 0

/** 产物比源码旧，说明打包后又改过代码。 */
export function staleArtifacts(root: string): string[] {
  const { jar, index } = artifacts(root)
  const backend = path.join(root, 'backend')
  const modules = existsSync(backend)
    ? readdirSync(backend).filter((name) => name.startsWith('bi-'))
    : []
  const java = Math.max(0, ...modules.map((m) => newest(path.join(backend, m, 'src', 'main'))))
  const web = newest(path.join(root, 'frontend', 'src'))
  const out: string[] = []
  if (existsSync(jar) && statSync(jar).mtimeMs < java) out.push('bi-app.jar')
  if (existsSync(index) && statSync(index).mtimeMs < web) out.push('frontend/dist')
  return out
}

/** 提交号只取自调用方或 root 自身的 Git。独立副本没有 Git 时须由调用方提供。 */
export function versionOf(root: string, rev?: string): Version {
  const stale = staleArtifacts(root).length > 0
  if (rev) {
    if (!SHA.test(rev))
      throw new Blocked('--rev 须为 40 位提交号', '用 git rev-parse 取得完整提交号')
    return { sha: rev, source: 'caller', stale }
  }
  if (!existsSync(path.join(root, '.git'))) return { sha: null, source: 'unknown', stale }
  const sha = execFileSync('git', ['-C', root, 'rev-parse', 'HEAD'], { encoding: 'utf8' }).trim()
  return { sha, source: 'git', stale }
}

/** 按功能地图的导航说明找到页面。地图没有写明页面时返回 null，由调用方停在新建任务。 */
export function pageOf(row: MapRow, user: string): string | null {
  const part = row.entry.split(/[，。]/).find((s) => s.split('→')[0]?.includes(user))
  if (!part) return null
  if (part.includes('新建任务')) return '问数'
  const [, space, name] = /(我的|企业)→([^→或]+)/.exec(part) ?? []
  if (!name) return null
  if (space === '企业') return name
  return Object.keys(pages.MINE).find((k) => k === name || pages.MINE[k] === name) ?? null
}

/** 地图和场景登记过的身份。 */
export function identities(row: MapRow): string[] {
  const named = row.entry.match(/\b(?:sam|ada|alice|guest|bob)\b/g) ?? []
  return [...new Set([...named, ...row.files.flatMap((f) => f.actors)])]
}

function commandLine(pid: number): string {
  try {
    if (process.platform === 'win32') {
      const query = `(Get-CimInstance Win32_Process -Filter 'ProcessId=${pid}').CommandLine`
      return execFileSync('powershell', ['-NoProfile', '-Command', query], { encoding: 'utf8' })
    }
    return execFileSync('ps', ['-ww', '-p', String(pid), '-o', 'args='], { encoding: 'utf8' })
  } catch {
    return ''
  }
}

function killIfAlive(pid: number, signal?: NodeJS.Signals): boolean {
  try {
    process.kill(pid, signal)
    return true
  } catch (e) {
    if ((e as NodeJS.ErrnoException).code === 'ESRCH') return false
    throw e
  }
}

/** 进程号可能已被系统分给别的程序，命令行里有本轮标记才停止。 */
export async function stopOwned(pid: number, mark: string): Promise<'stopped' | 'not-ours'> {
  if (!commandLine(pid).includes(mark)) return 'not-ours'
  if (!killIfAlive(pid)) return 'stopped'
  for (let i = 0; i < 50; i++) {
    await new Promise((r) => setTimeout(r, 200))
    try {
      process.kill(pid, 0)
    } catch {
      return 'stopped'
    }
  }
  killIfAlive(pid, 'SIGKILL')
  return 'stopped'
}

async function freePort(): Promise<number> {
  const probe = createServer().listen(0, '127.0.0.1')
  await once(probe, 'listening')
  const address = probe.address()
  await new Promise((resolve) => probe.close(resolve))
  if (!address || typeof address === 'string') throw Error('没有可用端口')
  return address.port
}

export function rejectShared(env: NodeJS.ProcessEnv = process.env): void {
  if (env.E2E_REUSE_SERVER === '1' || env.E2E_BASE_URL)
    throw new Blocked(
      '验收命令只连接自己启动的回环服务',
      '去掉 E2E_REUSE_SERVER 和 E2E_BASE_URL。真实门户用 portal.mjs',
    )
}

function requireArtifacts(root: string) {
  const { jar, index } = artifacts(root)
  const missing: string[] = []
  const how: string[] = []
  if (!existsSync(jar)) {
    missing.push(jar)
    how.push(
      '在 backend 执行 ./mvnw -B -ntp package -pl bi-app -am -DskipTests -Dquality.skip=true',
    )
  }
  if (!existsSync(index)) {
    missing.push(index)
    how.push('在 frontend 执行 npm ci 和 npm run build')
  }
  if (missing.length) throw new Blocked('缺少运行产物 ' + missing.join('、'), how.join('；'))
  return { jar: digest(jar), index: digest(index) }
}

async function startBrowser(dir: string, user: string): Promise<Actor> {
  const profile = path.join(dir, 'profile-' + user)
  const asRoot = process.getuid?.() === 0 ? ['--no-sandbox'] : []
  const child = spawn(
    chromium.executablePath(),
    [
      '--headless=new',
      '--remote-debugging-port=0',
      '--user-data-dir=' + profile,
      '--no-first-run',
      '--no-default-browser-check',
      '--no-proxy-server',
      '--disable-background-networking',
      '--lang=zh-CN',
      '--window-size=1500,980',
      ...asRoot,
      'about:blank',
    ],
    { stdio: 'ignore', detached: true, windowsHide: true },
  )
  await once(child, 'spawn').catch(() => {
    throw new Blocked('浏览器无法启动', '在 e2e 执行 npm run e2e:install 后重试')
  })
  child.unref()
  const file = path.join(profile, 'DevToolsActivePort')
  for (let i = 0; i < 100; i++) {
    const port = existsSync(file) ? Number(readFileSync(file, 'utf8').split('\n')[0]) : 0
    if (port && child.pid) return { pid: child.pid, port, profile }
    await new Promise((r) => setTimeout(r, 200))
  }
  child.kill()
  throw new Blocked('浏览器没有就绪', '执行 cleanup 后重试')
}

async function withPage<T>(actor: Actor, use: (page: Page) => Promise<T>): Promise<T> {
  const browser = await chromium.connectOverCDP('http://127.0.0.1:' + actor.port).catch(() => {
    throw new Blocked('浏览器已退出', '执行 cleanup 后重新 open')
  })
  try {
    const page = browser.contexts()[0]?.pages()[0]
    if (!page) throw new Blocked('浏览器没有打开的页面', '执行 cleanup 后重新 open')
    page.setDefaultTimeout(20_000)
    return await use(page)
  } finally {
    // 只断开连接，页面和登录状态留给下一条命令。
    await browser.close()
  }
}

async function doctor(root: string, port?: number) {
  const problems: { problem: string; next: string }[] = []
  const check = (run: () => unknown) => {
    try {
      run()
    } catch (e) {
      if (!(e instanceof Blocked)) throw e
      problems.push({ problem: e.message, next: e.next })
    }
  }
  check(() => rejectShared())
  check(() => requireArtifacts(root))
  check(() => {
    let text = ''
    try {
      text = execFileSync(javaExecutable(process.env.JAVA_HOME), ['--version'], {
        encoding: 'utf8',
        stdio: ['ignore', 'pipe', 'ignore'],
      })
    } catch {
      // 找不到 java 时按版本不足处理。
    }
    if (!(Number(/\b(\d+)\b/.exec(text)?.[1]) >= 21))
      throw new Blocked('没有可用的 JDK 21', '设置 JAVA_HOME 指向 JDK 21 或更高版本')
  })
  check(() => {
    if (!existsSync(chromium.executablePath()))
      throw new Blocked('没有安装浏览器', '在 e2e 执行 npm run e2e:install')
  })
  const stale = staleArtifacts(root)
  if (stale.length)
    problems.push({ problem: '产物比源码旧 ' + stale.join('、'), next: '重新构建后再验收' })
  const runs = []
  for (const dir of activeRuns()) {
    const run = load(dir)
    const ours = await healthy(run.baseURL, run.server?.marker).catch(() => false)
    const signedIn: Record<string, boolean> = {}
    for (const [user, actor] of Object.entries(run.actors))
      signedIn[user] = await withPage(actor, (p) => pages.mainNav(p).isVisible()).catch(() => false)
    runs.push({ dir, url: run.baseURL, version: run.version, serverIsOurs: ours, signedIn })
    if (!ours)
      problems.push({ problem: '服务没有响应 ' + run.baseURL, next: '执行 cleanup --run ' + dir })
  }
  let portState: string | undefined
  if (port) {
    if (runs.some((r) => r.serverIsOurs && Number(new URL(r.url).port) === port))
      portState = '本轮服务'
    else
      portState = await availableAddress('http://127.0.0.1:' + port, port).then(
        () => '空闲',
        () => '被其他程序占用',
      )
    if (portState === '被其他程序占用')
      problems.push({ problem: `端口 ${port} ${portState}`, next: '换端口，或不传 --port' })
  }
  const { jar, index } = artifacts(root)
  return {
    ok: problems.length === 0,
    root,
    version: versionOf(root),
    artifacts: {
      jar: existsSync(jar) ? digest(jar) : null,
      index: existsSync(index) ? digest(index) : null,
    },
    port: portState,
    runs,
    problems,
  }
}

interface Options {
  root?: string
  rev?: string
  port?: number
  run?: string
  as?: string
  dryRun?: boolean
}

/** 启动 root 中已构建的平台，返回证据目录。 */
async function startRun(root: string, o: Options): Promise<string> {
  const sums = requireArtifacts(root)
  const version = versionOf(root, o.rev)
  const port = o.port ?? (await freePort())
  const baseURL = 'http://127.0.0.1:' + port
  const address = await availableAddress(baseURL, port).catch((e: Error) => {
    throw new Blocked(e.message, '换端口，或不传 --port 自动选择')
  })
  const started = new Date().toISOString()
  const dir = path.join(home(), started.replaceAll(/[-:]|\..*/g, '') + '-' + port)
  mkdirSync(dir, { recursive: true, mode: 0o700 })
  const log = path.join(dir, 'server.log')
  const { server, marker } = await startServer({ root, address, port, log, detached: true })
  try {
    // 先落盘再等待就绪，启动失败时 cleanup 仍能找到进程。
    store(dir, {
      tool: repo,
      root,
      started,
      baseURL,
      version,
      artifacts: sums,
      server: { pid: server.pid ?? 0, marker },
      actors: {},
      shots: 0,
    })
    await waitForHealth(baseURL, log, server, marker)
  } catch (e) {
    const loopback =
      existsSync(log) &&
      readFileSync(log, 'utf8').includes('Unable to establish loopback connection')
    throw new Blocked(
      (e as Error).message,
      (loopback ? '设置 E2E_JAVA_OPTS=-Djdk.net.unixdomain.tmpdir=C:\\Windows\\Temp。' : '') +
        '执行 cleanup 后重试',
    )
  } finally {
    server.unref()
  }
  return dir
}

/** 进入页面。企业导航没有这一项时返回 false，由验收人对照预期判断，不算命令失败。 */
async function visit(page: Page, tab: string): Promise<boolean> {
  if (!(tab in pages.MINE)) {
    await pages.mainNav(page).getByRole('button', { name: '企业', exact: true }).click()
    await pages.orgNav(page).waitFor()
    if (!(await pages.orgNav(page).getByRole('button', { name: tab, exact: true }).isVisible()))
      return false
  }
  await pages.openTab(page, tab)
  return true
}

async function open(id: string, o: Options) {
  const rows = loadMap()
  const row = rows.find((r) => r.id === id)
  if (!row) {
    const near = id ? lookup(rows, id).map((r) => r.id) : []
    throw new Blocked(
      '功能地图没有编号 ' + (id || '（空）'),
      near.length ? '可能是 ' + near.slice(0, 3).join('、') : '用 map.mjs 加用户描述查编号',
    )
  }
  const users = identities(row)
  const user = o.as ?? users[0] ?? ''
  if (!users.includes(user))
    throw new Blocked(`${id} 没有登记身份 ${user}`, '可用身份：' + users.join('、'))
  rejectShared()
  const live = o.run || activeRuns().length ? pickRun(o.run) : undefined
  const root = path.resolve(o.root ?? (live ? load(live).root : repo))
  if (live && path.resolve(load(live).root) !== root)
    throw new Blocked('当前运行来自 ' + load(live).root, '先 cleanup，再用新的 --root 执行 open')
  const page = pageOf(row, user)
  const tab = page ?? '问数'
  if (o.dryRun) return { dryRun: true, startFrom: live ? null : root, signInAs: user, page: tab }

  const dir = live ?? (await startRun(root, o))
  const run = load(dir)
  const known = run.actors[user]
  const actor = known ?? (await startBrowser(dir, user))
  run.actors[user] = actor
  run.current = user
  store(dir, run)
  const entryVisible = await withPage(actor, async (p) => {
    if (!actor.signedIn) {
      await p.goto(run.baseURL)
      await pages.signIn(p, user)
      await pages.mainNav(p).waitFor()
      actor.signedIn = true
      store(dir, run)
    }
    return visit(p, tab)
  })
  return {
    dir,
    url: run.baseURL,
    version: run.version,
    signedInAs: user,
    page: tab,
    entryVisible,
    ...(page ? {} : { note: '地图没有写明页面，已停在新建任务' }),
    steps: row.entry,
    expected: row.expected,
  }
}

function actorOf(run: Run, as?: string): [string, Actor] {
  const user = as ?? run.current ?? ''
  const actor = run.actors[user]
  if (!actor)
    throw new Blocked(
      (user || '当前运行') + ' 还没有登录',
      '先执行 open 功能编号 --as 身份，已登录：' + (Object.keys(run.actors).join('、') || '无'),
    )
  return [user, actor]
}

async function turn(kind: 'ask' | 'choose', text: string, o: Options) {
  if (!text) throw new Blocked('缺少文字', `${kind} "${kind === 'ask' ? '问题' : '选项文字'}"`)
  const dir = pickRun(o.run)
  const [user, actor] = actorOf(load(dir), o.as)
  if (o.dryRun) return { dryRun: true, as: user, [kind]: text }
  return withPage(actor, async (page) => {
    if (!(await page.getByRole('textbox', { name: '问题', exact: true }).isVisible()))
      throw new Blocked('当前页面没有问题输入框', `执行 open answer --as ${user} 回到新建任务`)
    const before = await page.locator('.turn').count()
    if (kind === 'ask') await pages.ask(page, text)
    else
      await pages.choose(page, text).catch((e: Error) => {
        throw new Blocked(e.message, '用 choose 加其中一个选项的完整文字')
      })
    const view = await pages.readTurn(page, before)
    if (view.status === 'running')
      throw new Blocked(
        '一分钟内没有结束',
        '用 snapshot 查看进度，日志在 ' + path.join(dir, 'server.log'),
      )
    return { as: user, ...view }
  })
}

async function capture(kind: 'snapshot' | 'shot', region: string, o: Options) {
  const dir = pickRun(o.run)
  const run = load(dir)
  const [user, actor] = actorOf(run, o.as)
  return withPage(actor, async (page) => {
    const target = region ? page.getByRole('region', { name: region }).last() : page.locator('body')
    if (!(await target.count()))
      throw new Blocked('页面没有名为「' + region + '」的区域', '不带区域名执行 snapshot 查看全部')
    run.shots += 1
    store(dir, run)
    const name = String(run.shots).padStart(2, '0') + '-' + user
    if (kind === 'shot') {
      const file = path.join(dir, name + '.png')
      if (region) await target.screenshot({ path: file })
      else await page.screenshot({ path: file, fullPage: true })
      return { file, sha256: digest(file) }
    }
    const text = await target.ariaSnapshot()
    const file = path.join(dir, name + '.yml')
    writeFileSync(file, text + '\n')
    return text.length > 4000
      ? { file, lines: text.split('\n').length, next: '内容较长，读取文件或加区域名缩小范围' }
      : { file, text }
  })
}

async function cleanup(o: Options) {
  const dir = pickRun(o.run)
  const run = load(dir)
  const targets = Object.entries(run.actors).map(([name, a]) => ({
    name,
    pid: a.pid,
    mark: a.profile,
  }))
  if (run.server) targets.push({ name: 'server', pid: run.server.pid, mark: run.server.marker })
  if (o.dryRun) return { dryRun: true, stop: targets.map((t) => `${t.name} ${t.pid}`), keep: dir }
  const processes: Record<string, string> = {}
  const errors: string[] = []
  for (const t of targets) {
    try {
      processes[t.name] = await stopOwned(t.pid, t.mark)
    } catch (e) {
      processes[t.name] = 'error'
      errors.push(`${t.name}: ${(e as Error).message}`)
    }
  }
  // 演示数据在服务内存中，随进程消失。浏览器资料含登录令牌，不留作证据。
  for (const a of Object.values(run.actors))
    rmSync(a.profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 300 })
  if (errors.length)
    throw new Blocked('部分进程未能停止：' + errors.join('；'), '检查进程权限后重试 cleanup')
  store(dir, { ...run, cleaned: new Date().toISOString() })
  return { processes, evidence: dir, files: readdirSync(dir) }
}

async function main(argv: string[]): Promise<object> {
  const { values, positionals } = parseArgs({
    args: argv,
    allowPositionals: true,
    options: {
      as: { type: 'string' },
      root: { type: 'string' },
      rev: { type: 'string' },
      port: { type: 'string' },
      run: { type: 'string' },
      'dry-run': { type: 'boolean' },
    },
  })
  const [command = '', text = ''] = positionals
  if (!COMMANDS.includes(command))
    throw new Blocked('未知命令 ' + (command || '（空）'), '可用命令：' + COMMANDS.join('、'))
  const port = values.port === undefined ? undefined : Number(values.port)
  if (port !== undefined && !(Number.isInteger(port) && port > 0 && port < 65536))
    throw new Blocked('端口无效 ' + values.port, '传 1 到 65535，或不传自动选择')
  const o: Options = { ...values, port, dryRun: values['dry-run'] }
  if (command === 'doctor') return doctor(path.resolve(o.root ?? repo), port)
  if (command === 'open') return open(text, o)
  if (command === 'ask' || command === 'choose') return turn(command, text, o)
  if (command === 'snapshot' || command === 'shot') return capture(command, text, o)
  return cleanup(o)
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const result: { ok?: boolean } = { ok: true, ...(await main(process.argv.slice(2))) }
    console.log(JSON.stringify(result, null, 2))
    process.exitCode = result.ok ? 0 : 2
  } catch (e) {
    const next = e instanceof Blocked ? e.next : '用 doctor 检查环境，用 snapshot 查看当前页面'
    const error = (e instanceof Error ? e.message : String(e)).split('\n')[0]
    console.log(JSON.stringify({ ok: false, error, next }, null, 2))
    process.exitCode = 2
  }
}
