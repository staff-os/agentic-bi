/**
 * The only E2E orchestrator: builds what is missing, starts the platform (Spring Boot jar in the
 * e2e profile, serving the built web app), waits for health, runs Cucumber, enforces that at
 * least one scenario ran, and always stops the server.
 *
 *   npm run e2e -- --tags "@dialogue"
 *   node scripts/run-cucumber.ts [--headed] [--] <Cucumber 参数>
 */
import { spawn, type ChildProcess } from 'node:child_process'
import { existsSync } from 'node:fs'
import { readFile, rm } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { cucumberArgs } from '../support/cucumber-args.ts'
import { assertScenariosStarted } from '../support/cucumber-messages.ts'
import {
  artifacts,
  availableAddress,
  startServer,
  stopServer,
  waitForHealth,
} from '../support/test-server.ts'
import { baseURL, port, reuseExistingServer } from '../test-env.ts'

const e2eDir = fileURLToPath(new URL('..', import.meta.url))
const root = path.resolve(e2eDir, '..')
const isWindows = process.platform === 'win32'
const { headed, forward } = cucumberArgs(process.argv.slice(2))
if (headed) process.env.E2E_HEADED = '1'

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

async function main(): Promise<void> {
  const backend = path.join(root, 'backend')
  const web = path.join(root, 'frontend')
  const { jar, index } = artifacts(root)
  let server: ChildProcess | null = null
  let marker: string | undefined
  const log = path.join(e2eDir, '.server.log')
  if (!reuseExistingServer) {
    const address = await availableAddress(baseURL, port)
    if (process.env.E2E_FORCE_BUILD === '1' || !existsSync(index)) {
      await run('npm', ['run', 'build'], web)
    }
    if (process.env.E2E_FORCE_BUILD === '1' || !existsSync(jar)) {
      await run(
        isWindows ? 'mvnw.cmd' : './mvnw',
        ['-q', 'package', '-pl', 'bi-app', '-am', '-DskipTests', '-Dquality.skip=true'],
        backend,
      )
    }
    ;({ server, marker } = await startServer({ root, address, port, log }))
  }
  try {
    await waitForHealth(baseURL, log, server ?? undefined, marker)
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
    if (server) await stopServer(server)
  }
}

main().catch((e: unknown) => {
  process.stderr.write(`${e instanceof Error ? e.message : String(e)}\n`)
  process.exit(1)
})
