import { createHash, createSign, generateKeyPairSync, randomUUID } from 'node:crypto'
import { createServer, type Server } from 'node:http'
import { oidcPort } from '../../test-env.ts'

const issuer = `http://127.0.0.1:${oidcPort}/realms/e2e`
const client = 'bi-e2e'
// One key for the whole run: the platform keeps the keys it has fetched.
const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 })
const kid = randomUUID()

const part = (value: unknown): string => Buffer.from(JSON.stringify(value)).toString('base64url')

function idToken(claims: Record<string, unknown>): string {
  const now = Math.floor(Date.now() / 1000)
  const text = [
    part({ alg: 'RS256', kid, typ: 'JWT' }),
    part({ iss: issuer, aud: client, iat: now, exp: now + 300, ...claims }),
  ].join('.')
  return `${text}.${createSign('RSA-SHA256').update(text).sign(privateKey, 'base64url')}`
}

/** A stand-in for the company's identity provider: signs in whoever is named on its page. */
export async function startIdentityProvider(): Promise<Server> {
  const codes = new Map<string, { nonce: string; challenge: string; sub: string; name: string }>()
  const server = createServer((req, res) => {
    const url = new URL(req.url ?? '/', issuer)
    const json = (status: number, body: unknown) =>
      res.writeHead(status, { 'Content-Type': 'application/json' }).end(JSON.stringify(body))
    const path = url.pathname.replace('/realms/e2e', '')
    if (path === '/.well-known/openid-configuration') {
      json(200, {
        issuer,
        authorization_endpoint: `${issuer}/auth`,
        token_endpoint: `${issuer}/token`,
        jwks_uri: `${issuer}/keys`,
        response_types_supported: ['code'],
        subject_types_supported: ['public'],
        id_token_signing_alg_values_supported: ['RS256'],
      })
    } else if (path === '/keys') {
      json(200, {
        keys: [{ ...publicKey.export({ format: 'jwk' }), kid, use: 'sig', alg: 'RS256' }],
      })
    } else if (path === '/auth') {
      const q = Object.fromEntries(url.searchParams)
      const field = (name: string) =>
        `<input type="hidden" name="${name}" value="${encodeURIComponent(q[name] ?? '')}">`
      const hidden = ['redirect_uri', 'state', 'nonce', 'code_challenge'].map(field).join('')
      res
        .writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' })
        .end(
          `<!doctype html><html lang="zh-CN"><title>企业身份</title><h1>企业身份</h1>` +
            `<form action="/realms/e2e/decide">${hidden}` +
            `<label>工号 <input name="sub"></label><label>姓名 <input name="name"></label>` +
            `<button name="answer" value="yes">同意</button>` +
            `<button name="answer" value="no">拒绝</button></form></html>`,
        )
    } else if (path === '/decide') {
      const value = (name: string) => decodeURIComponent(url.searchParams.get(name) ?? '')
      const back = new URL(value('redirect_uri'))
      back.searchParams.set('state', value('state'))
      if (url.searchParams.get('answer') === 'yes') {
        const code = randomUUID()
        codes.set(code, {
          nonce: value('nonce'),
          challenge: value('code_challenge'),
          sub: url.searchParams.get('sub') ?? '',
          name: url.searchParams.get('name') ?? '',
        })
        back.searchParams.set('code', code)
      } else {
        back.searchParams.set('error', 'access_denied')
      }
      res.writeHead(302, { Location: back.href }).end()
    } else if (path === '/token') {
      let body = ''
      req.setEncoding('utf8')
      req.on('data', (s: string) => {
        body += s
      })
      req.on('end', () => {
        const form = new URLSearchParams(body)
        const issued = codes.get(form.get('code') ?? '')
        codes.delete(form.get('code') ?? '')
        const challenge = createHash('sha256')
          .update(form.get('code_verifier') ?? '')
          .digest('base64url')
        if (!issued || issued.challenge !== challenge) {
          json(400, { error: 'invalid_grant' })
          return
        }
        const { sub, name, nonce } = issued
        const groups = ['/全员', '/销售/华南']
        const claims = { sub, name, nonce, roles: ['viewer'], clearance: 0, groups }
        json(200, { token_type: 'Bearer', access_token: 'opaque', id_token: idToken(claims) })
      })
    } else {
      json(404, {})
    }
  })
  await new Promise<void>((resolve) => server.listen(oidcPort, '127.0.0.1', resolve))
  return server
}
