/**
 * The only E2E orchestrator: builds what is missing, starts the platform (Spring Boot jar in the
 * e2e profile, serving the built web app), waits for health, runs Cucumber, enforces that at
 * least one scenario ran, and always stops the server.
 *
 *   node scripts/run-cucumber.ts [--headed] [-- <cucumber args>]
 */
import { spawn, type ChildProcess } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { once } from 'node:events'
import { closeSync, existsSync, openSync } from 'node:fs'
import { readFile, rm } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { assertScenariosStarted } from '../support/cucumber-messages.ts'
import { availableAddress, healthy, javaExecutable } from '../support/test-server.ts'
import { baseURL, port, reuseExistingServer } from '../test-env.ts'

const e2eDir = fileURLToPath(new URL('..', import.meta.url))
const root = path.resolve(e2eDir, '..')
const isWindows = process.platform === 'win32'
const separator = process.argv.indexOf('--')
const own = separator < 0 ? process.argv.slice(2) : process.argv.slice(2, separator)
const forward = separator < 0 ? [] : process.argv.slice(separator + 1)
if (own.includes('--headed')) process.env.E2E_HEADED = '1'

const run = (cmd: string, args: string[], cwd: string): Promise<void> =>
  new Promise((resolve, reject) => {
    // npm, npx and mvnw are scripts on Windows and need a shell; quote every argument ourselves.
    const child = isWindows
      ? spawn([cmd, ...args.map((a) => `"${a}"`)].join(' '), { cwd, stdio: 'inherit', shell: true })
      : spawn(cmd, args, { cwd, stdio: 'inherit' })
    child.on('exit', (code) =>
      code === 0 ? resolve() : reject(new Error(`${cmd} ${args.join(' ')} exited with ${code}`)),
    )
  })

async function waitForHealth(server: ChildProcess | null, marker?: string): Promise<void> {
  const timeoutMs = 120_000
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const exit = server?.exitCode ?? server?.signalCode
    if (exit != null) throw new Error(`Server exited with ${exit}; see e2e/.server.log`)
    if (await healthy(baseURL, marker)) return
    await new Promise((r) => setTimeout(r, 1000))
  }
  throw new Error(`Server not healthy at ${baseURL} after ${timeoutMs / 1000}s`)
}

async function main(): Promise<void> {
  const backend = path.join(root, 'backend')
  const web = path.join(root, 'frontend')
  const jar = path.join(backend, 'bi-app', 'target', 'bi-app.jar')
  let server: ChildProcess | null = null
  const marker = reuseExistingServer ? undefined : `bi-e2e-${randomUUID()}`
  if (marker) {
    const address = await availableAddress(baseURL, port)
    if (process.env.E2E_FORCE_BUILD === '1' || !existsSync(path.join(web, 'dist', 'index.html'))) {
      await run('npm', ['run', 'build'], web)
    }
    if (process.env.E2E_FORCE_BUILD === '1' || !existsSync(jar)) {
      await run(
        isWindows ? 'mvnw.cmd' : './mvnw',
        ['-q', 'package', '-pl', 'bi-app', '-am', '-DskipTests', '-Dquality.skip=true'],
        backend,
      )
    }
    const log = openSync(path.join(e2eDir, '.server.log'), 'w')
    try {
      server = spawn(
        javaExecutable(process.env.JAVA_HOME),
        [
          // Windows 临时目录无法创建 NIO 套接字时可传 -Djdk.net.unixdomain.tmpdir=C:\Windows\Temp。
          ...(process.env.E2E_JAVA_OPTS ?? '').split(' ').filter(Boolean),
          '-jar',
          jar,
          '--spring.profiles.active=e2e',
          `--server.address=${address}`,
          `--server.port=${port}`,
          `--server.server-header=${marker}`,
          `--spring.web.resources.static-locations=file:${path.join(web, 'dist')}${path.sep}`,
        ],
        { cwd: root, stdio: ['ignore', log, log] },
      )
      await once(server, 'spawn')
    } finally {
      closeSync(log)
    }
  }
  try {
    await waitForHealth(server, marker)
    await rm(path.join(e2eDir, 'cucumber-report'), { recursive: true, force: true })
    let failure: unknown = null
    try {
      await run('npx', ['cucumber-js', '--config', 'cucumber.config.ts', ...forward], e2eDir)
    } catch (e) {
      failure = e
    }
    const messages = await readFile(path.join(e2eDir, 'cucumber-report', 'report.ndjson'), 'utf8')
    assertScenariosStarted(messages)
    if (failure) throw failure
  } finally {
    if (server && server.exitCode === null && server.signalCode === null) {
      const stopped = once(server, 'exit')
      server.kill()
      const force = setTimeout(() => server.kill('SIGKILL'), 10_000)
      try {
        await stopped
      } finally {
        clearTimeout(force)
      }
    }
  }
}

main().catch((e: unknown) => {
  process.stderr.write(`${e instanceof Error ? e.message : String(e)}\n`)
  process.exit(1)
})
