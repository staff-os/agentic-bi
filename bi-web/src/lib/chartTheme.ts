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
      '#2563eb',
      '#0ea5e9',
      '#10b981',
      '#f59e0b',
      '#8b5cf6',
      '#ec4899',
      '#14b8a6',
      '#f97316',
    ],
    text: '#18181b',
    muted: '#71717a',
    axisLine: '#e4e4e7',
    splitLine: '#f4f4f5',
    tooltipBg: 'rgba(255, 255, 255, 0.96)',
    tooltipBorder: '#e4e4e7',
    tooltipShadow:
      '0 10px 25px -5px rgba(15, 23, 42, 0.12), 0 4px 10px -4px rgba(15, 23, 42, 0.08)',
    pieBorder: '#ffffff',
  },
  dark: {
    palette: [
      '#60a5fa',
      '#38bdf8',
      '#34d399',
      '#fbbf24',
      '#a78bfa',
      '#f472b6',
      '#2dd4bf',
      '#fb923c',
    ],
    text: '#f4f4f5',
    muted: '#a1a1aa',
    axisLine: '#27272a',
    splitLine: '#27272a',
    tooltipBg: 'rgba(24, 24, 27, 0.96)',
    tooltipBorder: '#3f3f46',
    tooltipShadow: '0 12px 28px -6px rgba(0, 0, 0, 0.48)',
    pieBorder: '#18181b',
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
