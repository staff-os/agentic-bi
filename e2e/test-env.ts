/** Where the platform under test runs, and how the browser behaves. */
export const port = Number(process.env.E2E_PORT ?? 18080)
/** Where a scenario serves the external snapshot; application-e2e.yml reads the same variable. */
export const snapshotPort = Number(process.env.E2E_SNAPSHOT_PORT ?? 18089)
/** Where a scenario receives enterprise messages; application-e2e.yml reads the same variable. */
export const pushPort = Number(process.env.E2E_PUSH_PORT ?? 18090)
/** Where a scenario runs the company's identity provider; application-e2e.yml reads the same variable. */
export const oidcPort = Number(process.env.E2E_OIDC_PORT ?? 18091)
export const baseURL = process.env.E2E_BASE_URL ?? `http://localhost:${port}`
/** Reuse a server that is already running instead of starting the jar. */
export const reuseExistingServer = process.env.E2E_REUSE_SERVER === '1'
export const headless = process.env.E2E_HEADED !== '1'
export const slowMo = Number(process.env.E2E_SLOW_MO ?? 0)
