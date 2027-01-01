import { spawn, type ChildProcess } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { once } from 'node:events'
import { closeSync, existsSync, openSync } from 'node:fs'
import { createServer } from 'node:net'
import path from 'node:path'

// Windows 的 javapath 可能只是启动器，关闭它不会停止实际监听端口的 JVM。
export function javaExecutable(home?: string): string {
  const java = home && path.join(home, 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
  return java && existsSync(java) ? java : 'java'
}

async function probePort(port: number, host: string, optional = false): Promise<void> {
  const probe = createServer()
  let listening = false
  probe.listen(port, host)
  try {
    await once(probe, 'listening')
    listening = true
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code
    if (code === 'EADDRINUSE') {
      throw new Error(`E2E 端口 ${port} 已占用，请更换 E2E_PORT 或显式设置 E2E_REUSE_SERVER=1`)
    }
    if (optional && (code === 'EADDRNOTAVAIL' || code === 'EAFNOSUPPORT')) {
      return
    }
    throw error
  } finally {
    if (listening) {
      await new Promise<void>((resolve, reject) =>
        probe.close((err) => (err ? reject(err) : resolve())),
      )
    }
  }
}

export async function availableAddress(baseURL: string, port: number): Promise<string> {
  const url = new URL(baseURL)
  if (
    url.protocol !== 'http:' ||
    !['localhost', '127.0.0.1', '[::1]'].includes(url.hostname) ||
    !port ||
    Number(url.port || 80) !== port
  ) {
    throw new Error(
      '自动启动仅限本机 HTTP 且端口必须与 E2E_PORT 相同，复用服务请设置 E2E_REUSE_SERVER=1',
    )
  }
  const host = url.hostname === '[::1]' ? '::1' : '127.0.0.1'
  await probePort(port, host)
  if (url.hostname === 'localhost') {
    await probePort(port, '::1', true)
  }
  return host
}

// 预检后仍可能有另一个服务抢先启动。非复用时只接受本次 JVM 的响应。
export async function healthy(baseURL: string, marker?: string): Promise<boolean> {
  const response = await fetch(`${baseURL.replace(/\/$/, '')}/actuator/health`, {
    signal: AbortSignal.timeout(3000),
    redirect: marker ? 'manual' : 'follow',
  }).catch(() => null)
  if (!response) return false
  await response.body?.cancel()
  if (marker && response.headers.get('server') !== marker) {
    throw new Error('健康检查响应不属于本次启动的 JVM，请核对 E2E_PORT 和 E2E_BASE_URL')
  }
  return response.ok
}

export const artifacts = (root: string) => ({
  jar: path.join(root, 'backend', 'bi-app', 'target', 'bi-app.jar'),
  index: path.join(root, 'frontend', 'dist', 'index.html'),
})

/** 启动 root 下已构建的平台。marker 写入响应头和命令行，用来确认服务和进程属于本次启动。 */
export async function startServer(options: {
  root: string
  address: string
  port: number
  log: string
  detached?: boolean
}): Promise<{ server: ChildProcess; marker: string }> {
  const { root, address, port, detached = false } = options
  const { jar, index } = artifacts(root)
  const marker = `bi-e2e-${randomUUID()}`
  const log = openSync(options.log, 'w')
  try {
    const server = spawn(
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
        `--spring.web.resources.static-locations=file:${path.dirname(index)}${path.sep}`,
      ],
      { cwd: root, stdio: ['ignore', log, log], detached, windowsHide: true },
    )
    await once(server, 'spawn')
    return { server, marker }
  } finally {
    closeSync(log)
  }
}

export async function waitForHealth(
  baseURL: string,
  log: string,
  server?: ChildProcess,
  marker?: string,
): Promise<void> {
  const timeoutMs = 120_000
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const exit = server?.exitCode ?? server?.signalCode
    if (exit != null) throw new Error(`Server exited with ${exit}; see ${log}`)
    if (await healthy(baseURL, marker)) return
    await new Promise((r) => setTimeout(r, 1000))
  }
  throw new Error(`Server not healthy at ${baseURL} after ${timeoutMs / 1000}s`)
}

export async function stopServer(server: ChildProcess): Promise<void> {
  if (server.exitCode !== null || server.signalCode !== null) return
  const stopped = once(server, 'exit')
  server.kill()
  const force = setTimeout(() => server.kill('SIGKILL'), 10_000)
  try {
    await stopped
  } finally {
    clearTimeout(force)
  }
}
