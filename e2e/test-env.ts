/** Where the platform under test runs, and how the browser behaves. */
export const port = Number(process.env.E2E_PORT ?? 18080)
export const baseURL = process.env.E2E_BASE_URL ?? `http://localhost:${port}`
/** Reuse a server that is already running instead of starting the jar. */
export const reuseExistingServer = process.env.E2E_REUSE_SERVER === '1'
export const headless = process.env.E2E_HEADED !== '1'
export const slowMo = Number(process.env.E2E_SLOW_MO ?? 0)
