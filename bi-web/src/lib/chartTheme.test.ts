import { afterEach, describe, expect, it } from 'vitest'
import { barBorderRadius, chartTokens, currentTheme } from './chartTheme'

describe('chartTheme', () => {
  afterEach(() => {
    delete document.documentElement.dataset.theme
    document.documentElement.classList.remove('dark', 'light')
  })

  it('resolves the active theme from data-theme and dark class fallback', () => {
    expect(currentTheme()).toBe('light')

    document.documentElement.classList.add('dark')
    expect(currentTheme()).toBe('dark')

    document.documentElement.dataset.theme = 'blue-nssa'
    expect(currentTheme()).toBe('blue-nssa')

    document.documentElement.dataset.theme = 'light'
    expect(currentTheme()).toBe('light')
  })

  it('provides distinct palettes and surface colors per portal theme', () => {
    const light = chartTokens('light')
    const dark = chartTokens('dark')
    const nssa = chartTokens('blue-nssa')

    expect(light.palette).toHaveLength(8)
    expect(dark.palette[0]).not.toBe(light.palette[0])
    expect(nssa.palette[0]).toBe('#165dff')
    expect(dark.text).not.toBe(light.text)
  })

  it('computes rounded corners for vertical, horizontal, and stacked bars', () => {
    expect(barBorderRadius(false, false)).toEqual([6, 6, 0, 0])
    expect(barBorderRadius(true, false)).toEqual([0, 6, 6, 0])
    expect(barBorderRadius(false, true)).toEqual([0, 0, 0, 0])
  })
})
