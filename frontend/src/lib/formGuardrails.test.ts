import { describe, expect, it } from 'vitest'

const componentSources = import.meta.glob<string>('../components/**/*.tsx', {
  query: '?raw',
  import: 'default',
  eager: true,
})

async function readText(relativePath: string): Promise<string> {
  const modName = 'node:fs'
  const fs = (await import(/* @vite-ignore */ modName)) as {
    readFileSync: (file: URL, encoding: string) => string
  }
  return fs.readFileSync(new URL(relativePath, import.meta.url), 'utf8')
}

/**
 * HeroUI v3 (`@heroui/styles`) defines unprefixed structural classes whose layout rules conflict
 * with plain HTML form controls (for example `.radio { display: flex; flex-direction: column }`).
 * Native BI form markup must use `bi-*` primitives (`.bi-choice`, `.bi-choice-group`, etc.)
 * instead of these colliding class names.
 */
const FORBIDDEN_FORM_CLASSES = ['radio', 'radio-group', 'checkbox', 'checkbox-group', 'fieldset']

describe('form layout & CSS collision guardrails', () => {
  it('keeps action layouts inside native table cells', () => {
    const cellLayout = /<t[dh]\b[^>]*?\bclassName=["']([^"']*)["']/g
    const layouts = /^(?:row-actions|actions|head-actions|(?:inline-)?(?:flex|grid))$/
    const violations: string[] = []
    for (const [file, content] of Object.entries(componentSources)) {
      for (const [, classes = ''] of content.matchAll(cellLayout)) {
        if (classes.split(/\s+/).some((name) => layouts.test(name))) {
          violations.push(`${file}：请将 ${classes} 移到单元格内部容器`)
        }
      }
    }
    expect(violations).toEqual([])
  })

  it('never uses HeroUI-colliding form class names in TSX components', () => {
    const violations: string[] = []
    const classAttr = /className\s*=\s*(?:"([^"]+)"|'([^']+)'|\{`([^`]+)`\})/g

    expect(Object.keys(componentSources).length).toBeGreaterThan(0)
    for (const [file, content] of Object.entries(componentSources)) {
      let match: RegExpExecArray | null
      while ((match = classAttr.exec(content)) !== null) {
        const raw = (match[1] ?? match[2] ?? match[3] ?? '').replace(/\$\{[^}]*\}/g, ' ')
        const tokens = raw.split(/\s+/).filter(Boolean)
        for (const forbidden of FORBIDDEN_FORM_CLASSES) {
          if (tokens.includes(forbidden)) {
            const line = content.slice(0, match.index).split('\n').length
            violations.push(`${file}:${line} uses forbidden .${forbidden}`)
          }
        }
      }
    }

    expect(violations).toEqual([])
  })

  it('keeps multi-column labelled form rows top-aligned so hints/errors never shift inputs', async () => {
    const modulesCss = await readText('../styles/bi-modules.css')
    const rowRule = /\.field-row,\s*\.row\s*\{([^}]*)\}/.exec(modulesCss)
    expect(rowRule, 'expected .field-row, .row rule in bi-modules.css').not.toBeNull()
    expect(rowRule?.[1]).toContain('align-items: flex-start')
    expect(rowRule?.[1]).not.toContain('align-items: flex-end')
  })

  it('defines bi-* form layout primitives with horizontal choices and top-aligned grids', async () => {
    const componentsCss = await readText('../styles/bi-components.css')
    const choiceRule = /\.bi-choice\s*\{([^}]*)\}/.exec(componentsCss)
    expect(choiceRule).not.toBeNull()
    expect(choiceRule?.[1]).toContain('display: inline-flex')
    expect(choiceRule?.[1]).toContain('flex-direction: row')
    expect(choiceRule?.[1]).toContain('align-items: center')

    const grid2Rule = /\.bi-form-grid-2\s*\{([^}]*)\}/.exec(componentsCss)
    expect(grid2Rule).not.toBeNull()
    expect(grid2Rule?.[1]).toContain('align-items: start')

    const grid3Rule = /\.bi-form-grid-3\s*\{([^}]*)\}/.exec(componentsCss)
    expect(grid3Rule).not.toBeNull()
    expect(grid3Rule?.[1]).toContain('align-items: start')
  })

  it('wraps every native dialog body after <h3> in a padded container (form / .bi-dialog-body / .widget-dialog-layout)', () => {
    const violations: string[] = []
    for (const [file, content] of Object.entries(componentSources)) {
      if (file.endsWith('/BiDialog.tsx')) continue
      const dialogRe = /<dialog\b[^>]*>([\s\S]*?)<\/dialog>/g
      let match: RegExpExecArray | null
      while ((match = dialogRe.exec(content)) !== null) {
        const inner = match[1] ?? ''
        // After closing </h3>, the next tag inside <dialog> must be <form or <div className="bi-dialog-body" / "widget-dialog-layout"
        const afterH3 = /<\/h3>\s*(<[a-zA-Z0-9]+[^>]*>)/.exec(inner)
        if (!afterH3) continue
        const nextTag = afterH3[1] ?? ''
        const validWrapper =
          /^<form\b/.test(nextTag) ||
          /^<div\b[^>]*className=["'][^"']*(?:bi-dialog-body|widget-dialog-layout)/.test(nextTag)
        if (!validWrapper) {
          violations.push(`${file} places unpadded ${nextTag} directly inside <dialog>`)
        }
      }
    }
    expect(violations).toEqual([])
  })

  it('wraps <dt>/<dd> pairs inside <dl className="props"> in <div> so grid columns stay paired', () => {
    const violations: string[] = []
    for (const [file, content] of Object.entries(componentSources)) {
      const dlRe = /<dl\b[^>]*className=["'][^"']*\bprops\b[^"']*["'][^>]*>([\s\S]*?)<\/dl>/g
      let match: RegExpExecArray | null
      while ((match = dlRe.exec(content)) !== null) {
        const body = match[1] ?? ''
        if (/^\s*<dt\b/.test(body)) {
          violations.push(`${file} has unwrapped <dt> directly inside <dl className="props">`)
        }
      }
    }
    expect(violations).toEqual([])
  })

  it('retains unified typography, alert, and legacy sub-view form rules against Tailwind Preflight resets', async () => {
    const componentsCss = await readText('../styles/bi-components.css')
    const modulesCss = await readText('../styles/bi-modules.css')

    // Alert error banners & inline form controls across tables and analysis workbench
    expect(componentsCss).toContain('.notice.bad')
    expect(componentsCss).toContain('.help-text')
    expect(componentsCss).toContain('.fields-tab table.fields')
    expect(componentsCss).toContain('.config-zones')
    expect(componentsCss).toContain('.field-list')

    // Legacy sub-view typography & spacing rules previously lost during Tailwind v4 migration
    expect(modulesCss).toContain('.dm-preview')
    expect(modulesCss).toContain('.freshness-tab h3:first-child')
    expect(modulesCss).toContain('.rule-row label')
    expect(modulesCss).toContain('.perm-block h4')
    expect(modulesCss).toContain('dialog:not(.bi-dialog) fieldset')
    expect(modulesCss).toContain("dialog:not(.bi-dialog) button:not([class*='button'])")
  })
})
