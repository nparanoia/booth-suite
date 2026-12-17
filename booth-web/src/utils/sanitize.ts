import DOMPurify from 'dompurify'

/** 商品详情 HTML 可能来自后台录入，展示前去掉脚本和事件属性。 */
export function sanitizeHtml(html: string | null | undefined) {
  if (!html) return ''
  return DOMPurify.sanitize(html, {
    USE_PROFILES: { html: true },
  })
}

function escapeRawHtml(text: string): string {
  return text
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
}

function renderInline(line: string): string {
  return escapeRawHtml(line)
    .replace(/`([^`\n]+)`/g, '<code>$1</code>')
    .replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>')
}

/** 将客服 Markdown（粗体、行内代码、无序/有序列表、换行）转为经 DOMPurify 净化的安全 HTML。 */
export function renderMarkdown(text: string | null | undefined): string {
  if (!text) return ''
  const lines = text.replaceAll('\r\n', '\n').split('\n')
  const html: string[] = []
  let listTag: 'ul' | 'ol' | null = null
  let paragraphLines: string[] = []

  const flushParagraph = () => {
    if (paragraphLines.length) {
      html.push(`<p>${paragraphLines.map(renderInline).join('<br />')}</p>`)
      paragraphLines = []
    }
  }
  const closeList = () => {
    if (listTag) {
      html.push(`</${listTag}>`)
      listTag = null
    }
  }

  for (const rawLine of lines) {
    const trimmed = rawLine.trim()
    const bulletMatch = trimmed.match(/^[-*•]\s+(.+)$/)
    const orderedMatch = trimmed.match(/^\d+[.)]\s+(.+)$/)
    if (bulletMatch) {
      flushParagraph()
      if (listTag !== 'ul') {
        closeList()
        listTag = 'ul'
        html.push('<ul>')
      }
      html.push(`<li>${renderInline(bulletMatch[1])}</li>`)
    } else if (orderedMatch) {
      flushParagraph()
      if (listTag !== 'ol') {
        closeList()
        listTag = 'ol'
        html.push('<ol>')
      }
      html.push(`<li>${renderInline(orderedMatch[1])}</li>`)
    } else if (!trimmed) {
      flushParagraph()
      closeList()
    } else {
      closeList()
      paragraphLines.push(rawLine)
    }
  }
  flushParagraph()
  closeList()
  return sanitizeHtml(html.join(''))
}
