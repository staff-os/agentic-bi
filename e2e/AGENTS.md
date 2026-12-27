# E2E

Cucumber scenarios with Playwright as the browser layer.

## Commands (from `e2e`)

- Install once: `npm install` and `npm run e2e:install`
- Deterministic suite (builds the web app and jar if missing, starts the jar in the `e2e` profile on port `18080` by default): `npm run e2e`
- Smoke only: `npm run e2e:smoke`
- Accessibility scan (opt-in, not a merge gate): `npm run e2e:accessibility`
- Against a running server (e.g. local dev backend on `8080`): `E2E_REUSE_SERVER=1 E2E_BASE_URL=http://localhost:8080 npm run e2e`
- Extra JVM flags for the server: `E2E_JAVA_OPTS="..."`. On Windows hosts where Tomcat fails with
  "Unable to establish loopback connection", use `E2E_JAVA_OPTS=-Djdk.net.unixdomain.tmpdir=C:\Windows\Temp`.
- Validate Gherkin and step bindings without a browser: `npm run check:scenarios`
- 修改服务启动或就绪检查时，运行 `node --test support/test-server.test.ts`，再连续启动两轮真实回归。自动启动只接受本轮 JVM 的健康响应，端口被占用时停止；显式复用不关闭目标服务。

## Rules

- `scripts/run-cucumber.ts` is the only orchestrator: server lifetime, Cucumber, teardown. It fails a
  run where zero scenarios started, so a wrong tag expression cannot pass.
- Tags: `@smoke` (every PR), `@core` (every PR touching bi-*), `@axe` + `@wcag-aa` (opt-in scans),
  `@external-model` (real model calls, opt-in). Default selection excludes `@axe` and `@external-model`.
- Each actor gets its own BrowserContext (`BiWorld.actor`); cross-actor scenarios switch actors with
  another `Given I am signed in as`.
- Wait with locator assertions, never fixed sleeps (`waitForTimeout` is a lint error).
- Assert concrete outcomes (rows, caliber, conclusion text, status), not only that something rendered.
- The demo data is fixed by `bi.platform.demo.anchor` in `application-e2e.yml`; scenarios may rely on
  its planted anomaly (华东 直播 drop last week) and its events.
