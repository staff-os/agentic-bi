import type { PortalTheme } from './portal'

export interface ChartThemeTokens {
  palette: string[]
  text: string
  muted: string
  axisLine: string
  splitLine: string
  tooltipBg: string
  tooltipBorder: string
  tooltipShadow: string
  pieBorder: string
}

const THEMES: Record<PortalTheme, ChartThemeTokens> = {
  light: {
    palette: [
      '#18181b',
      '#0f766e',
      '#52525b',
      '#0d9488',
      '#71717a',
      '#be123c',
      '#3f3f46',
      '#a1a1aa',
    ],
    text: '#18181b',
    muted: '#71717a',
    axisLine: '#e4e4e7',
    splitLine: '#f4f4f5',
    tooltipBg: 'rgba(255, 255, 255, 0.98)',
    tooltipBorder: '#e4e4e7',
    tooltipShadow: '0 8px 24px -6px rgba(24, 24, 27, 0.12), 0 0 0 1px rgba(24, 24, 27, 0.06)',
    pieBorder: '#ffffff',
  },
  dark: {
    palette: [
      '#60a5fa',
      '#2dd4bf',
      '#94a3b8',
      '#34d399',
      '#fbbf24',
      '#f87171',
      '#818cf8',
      '#cbd5e1',
    ],
    text: '#f1f5f9',
    muted: '#94a3b8',
    axisLine: '#1e293b',
    splitLine: '#1e293b',
    tooltipBg: 'rgba(19, 29, 51, 0.96)',
    tooltipBorder: '#334155',
    tooltipShadow: '0 12px 28px -6px rgba(0, 0, 0, 0.55)',
    pieBorder: '#131d33',
  },
  'blue-nssa': {
    palette: [
      '#165dff',
      '#0fc6c2',
      '#722ed1',
      '#f7ba1e',
      '#00b42a',
      '#f53f3f',
      '#3491fa',
      '#ff7d00',
    ],
    text: '#14223a',
    muted: '#4b5e7a',
    axisLine: '#d4e0f2',
    splitLine: '#e8effa',
    tooltipBg: 'rgba(255, 255, 255, 0.97)',
    tooltipBorder: '#d4e0f2',
    tooltipShadow: '0 10px 24px -6px rgba(20, 34, 58, 0.14)',
    pieBorder: '#ffffff',
  },
}

/** Reads the active portal theme from `<html data-theme>`. Defaults to `light`. */
export function currentTheme(): PortalTheme {
  if (typeof document === 'undefined') return 'light'
  const raw = document.documentElement.dataset.theme
  if (raw === 'dark' || raw === 'blue-nssa' || raw === 'light') return raw
  return document.documentElement.classList.contains('dark') ? 'dark' : 'light'
}

/** Returns the visual tokens ECharts uses for the given portal theme. */
export function chartTokens(theme: PortalTheme = currentTheme()): ChartThemeTokens {
  return THEMES[theme]
}

/** Rounded corners for bar charts (none on stacked middle segments, top/right on single series). */
export function barBorderRadius(
  horizontal: boolean,
  stacked: boolean,
): [number, number, number, number] {
  if (stacked) return [0, 0, 0, 0]
  return horizontal ? [0, 6, 6, 0] : [6, 6, 0, 0]
}
