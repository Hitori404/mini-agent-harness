import MarkdownIt from 'markdown-it'
import { katex } from '@mdit/plugin-katex'
import DOMPurify from 'dompurify'
import hljs from 'highlight.js/lib/core'
import javascript from 'highlight.js/lib/languages/javascript'
import typescript from 'highlight.js/lib/languages/typescript'
import java from 'highlight.js/lib/languages/java'
import python from 'highlight.js/lib/languages/python'
import json from 'highlight.js/lib/languages/json'
import bash from 'highlight.js/lib/languages/bash'
import sql from 'highlight.js/lib/languages/sql'
import xml from 'highlight.js/lib/languages/xml'
import css from 'highlight.js/lib/languages/css'

for (const [name, lang] of Object.entries({
  javascript,
  typescript,
  java,
  python,
  json,
  bash,
  sql,
  xml,
  css,
})) {
  hljs.registerLanguage(name, lang)
}
const markdown = new MarkdownIt({
  html: false,
  linkify: false,
  breaks: true,
  highlight(code, language) {
    return hljs.getLanguage(language) ? hljs.highlight(code, { language, ignoreIllegals: true }).value : ''
  },
})
markdown.use(katex, { trust: false, throwOnError: false, maxExpand: 500, maxSize: 10 })
markdown.disable('image')
markdown.validateLink = (url) => /^https?:\/\//i.test(url)
markdown.renderer.rules.link_open = (tokens, index, options, _env, renderer) => {
  tokens[index].attrSet('rel', 'noopener noreferrer')
  tokens[index].attrSet('target', '_blank')
  return renderer.renderToken(tokens, index, options)
}

export function renderAnswer(source: string) {
  return DOMPurify.sanitize(markdown.render(source), {
    ADD_ATTR: ['target'],
    FORBID_TAGS: ['script', 'img', 'iframe', 'form', 'input', 'style', 'object', 'embed', 'foreignObject'],
    ALLOW_DATA_ATTR: false,
  })
}
