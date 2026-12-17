import { describe, it, expect } from 'vitest'
import { renderMarkdown, sanitizeHtml } from '@/utils/sanitize'

describe('sanitizeHtml', () => {
  it('strips dangerous scripts and event handlers while keeping search highlight tags', () => {
    const dirty = '<em onclick="alert(1)">无线</em>耳机<script>alert(2)</script><img src=x onerror=alert(3)>'
    const clean = sanitizeHtml(dirty)

    expect(clean).toContain('<em>无线</em>耳机')
    expect(clean).not.toContain('<script')
    expect(clean).not.toContain('onclick')
    expect(clean).not.toContain('onerror')
  })

  it('returns empty string for null or empty inputs', () => {
    expect(sanitizeHtml(null)).toBe('')
    expect(sanitizeHtml('')).toBe('')
  })
})

describe('renderMarkdown', () => {
  it('renders bold, inline code and lists while neutralizing embedded html scripts', () => {
    const md = '状态：**已完成**\n- 单号：`20261030`\n- 备注：<script>alert(1)</script>'
    const html = renderMarkdown(md)

    expect(html).toContain('<strong>已完成</strong>')
    expect(html).toContain('<ul>')
    expect(html).toContain('<code>20261030</code>')
    expect(html).not.toContain('<script>')
  })
})
