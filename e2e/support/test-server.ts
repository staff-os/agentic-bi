import { once } from 'node:events'
import { existsSync } from 'node:fs'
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
