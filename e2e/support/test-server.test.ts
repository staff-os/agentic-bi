import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { once } from 'node:events'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import { createServer } from 'node:http'
import { createServer as createTcpServer } from 'node:net'
import path from 'node:path'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { promisify } from 'node:util'
import { availableAddress, healthy, javaExecutable } from './test-server.ts'

test('有可用 JAVA_HOME 时直接启动 JVM，否则沿用 PATH', async (t) => {
  const home = await mkdtemp(path.join(process.cwd(), 'jdk-test-'))
  t.after(() => rm(home, { recursive: true, force: true }))
  assert.equal(javaExecutable(), 'java')
  assert.equal(javaExecutable(home), 'java')
  const java = path.join(home, 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
  await mkdir(path.dirname(java))
  await writeFile(java, '')
  assert.equal(javaExecutable(home), java)
})

test('自动启动时拒绝访问其他端口或远端服务', async () => {
  await assert.rejects(availableAddress('http://localhost:8080', 18080), /E2E_PORT/)
  await assert.rejects(availableAddress('http://example.org:18080', 18080), /E2E_REUSE_SERVER/)
})

test('旧服务健康时仍阻止自动启动，不关闭旧服务，显式复用除外', async (t) => {
  const old = createServer((req, res) => {
    res.setHeader('Server', 'bi-e2e-previous')
    res.writeHead(req.url === '/actuator/health' ? 200 : 404).end()
  })
  old.listen(0, '127.0.0.1')
  await once(old, 'listening')
  t.after(() => {
    old.close()
  })
  const address = old.address()
  assert.ok(address && typeof address === 'object')
  const url = `http://localhost:${address.port}`
  const runner = fileURLToPath(new URL('../scripts/run-cucumber.ts', import.meta.url))
  await assert.rejects(
    promisify(execFile)(process.execPath, [runner], {
      env: {
        ...process.env,
        E2E_BASE_URL: url,
        E2E_PORT: String(address.port),
        E2E_REUSE_SERVER: '0',
      },
      timeout: 10_000,
    }),
    /已占用/,
  )
  await assert.rejects(healthy(url, 'bi-e2e-current'), /不属于本次启动/)
  assert.equal(await healthy(url, 'bi-e2e-previous'), true)
  assert.equal(await healthy(url), true)
})

test('端口预检返回前已释放探测句柄，并拦截 localhost 对应的 ::1 占用', async (t) => {
  const seed = createTcpServer()
  seed.listen(0, '127.0.0.1')
  await once(seed, 'listening')
  const address = seed.address()
  assert.ok(address && typeof address === 'object')
  const port = address.port
  await new Promise<void>((resolve, reject) =>
    seed.close((err) => (err ? reject(err) : resolve())),
  )

  const host = await availableAddress(`http://127.0.0.1:${port}`, port)
  assert.equal(host, '127.0.0.1')
  const rebound = createTcpServer()
  rebound.listen(port, host)
  await once(rebound, 'listening')
  await new Promise<void>((resolve, reject) =>
    rebound.close((err) => (err ? reject(err) : resolve())),
  )

  const ipv6 = createTcpServer()
  ipv6.listen(0, '::1')
  try {
    await once(ipv6, 'listening')
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code
    if (code === 'EADDRNOTAVAIL' || code === 'EAFNOSUPPORT') return
    throw error
  }
  t.after(() => {
    ipv6.close()
  })
  const v6addr = ipv6.address()
  assert.ok(v6addr && typeof v6addr === 'object')
  await assert.rejects(availableAddress(`http://localhost:${v6addr.port}`, v6addr.port), /已占用/)
})
