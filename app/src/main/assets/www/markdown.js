/**
 * Safe, zero-dependency Markdown renderer with <think> extraction,
 * XSS escaping, GFM tables, and copyable code blocks.
 */
window.SaraMarkdown = (function () {
  function escapeHtml(str) {
    return String(str || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  function extractThinking(rawText) {
    let text = String(rawText || '');
    const thoughts = [];

    text = text.replace(/<think>([\s\S]*?)<\/think>/gi, (_, inner) => {
      const cleaned = inner.trim();
      if (cleaned) thoughts.push(cleaned);
      return '';
    });

    // Handle still-streaming unclosed <think> block
    let thinkingOpen = false;
    const openIdx = text.search(/<think>/i);
    if (openIdx !== -1) {
      const partial = text.slice(openIdx).replace(/^<think>/i, '').trim();
      if (partial) thoughts.push(partial);
      text = text.slice(0, openIdx);
      thinkingOpen = true;
    }

    return {
      content: text.replace(/^\s+/, ''),
      thinking: thoughts.join('\n\n'),
      thinkingOpen,
    };
  }

  function renderInline(raw) {
    const codeTokens = [];
    let s = String(raw || '').replace(/`([^`\n]+)`/g, (_, code) => {
      const idx = codeTokens.push(`<code>${escapeHtml(code)}</code>`) - 1;
      return `\u0000IC${idx}\u0000`;
    });

    s = escapeHtml(s);

    // Safe https links only
    s = s.replace(/\[([^\]]+)\]\((https:\/\/[^)\s]+)\)/g, (_, label, url) => {
      return `<a href="${url}" data-ext-link="${url}" rel="noopener noreferrer">${label}</a>`;
    });

    // Bold, italic, strikethrough
    s = s.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
    s = s.replace(/__([^_]+)__/g, '<strong>$1</strong>');
    s = s.replace(/(^|[^\*])\*([^*\n]+)\*/g, '$1<em>$2</em>');
    s = s.replace(/~~([^~]+)~~/g, '<del>$1</del>');

    // Restore inline code
    s = s.replace(/\u0000IC(\d+)\u0000/g, (_, i) => codeTokens[Number(i)] || '');
    return s;
  }

  function buildCodeBlock(lang, code) {
    const cleanLang = escapeHtml((lang || 'code').trim().slice(0, 24) || 'code');
    const escaped = escapeHtml(code.replace(/\n$/, ''));
    const rawAttr = encodeURIComponent(code.replace(/\n$/, ''));
    return `
      <div class="code-card">
        <div class="code-header">
          <span class="code-lang">${cleanLang}</span>
          <button class="code-copy-btn" type="button" data-copy-code="${rawAttr}" aria-label="Copy code">
            <span class="tiny-svg">${window.SaraIcons.copy}</span>
            <span>Copy</span>
          </button>
        </div>
        <pre><code>${escaped}</code></pre>
      </div>
    `;
  }

  function isTableRow(line) {
    return /^\|?.+\|.+\|?$/.test(line.trim());
  }

  function isTableSeparator(line) {
    return /^\|?(\s*:?-{3,}:?\s*\|)+\s*:?-{3,}:?\s*\|?$/.test(line.trim());
  }

  function splitTableRow(line) {
    let trimmed = line.trim();
    if (trimmed.startsWith('|')) trimmed = trimmed.slice(1);
    if (trimmed.endsWith('|')) trimmed = trimmed.slice(0, -1);
    return trimmed.split('|').map((c) => c.trim());
  }

  function renderMarkdown(rawText) {
    const text = String(rawText || '');
    if (!text.trim()) return '';

    const blocks = [];
    // Extract fenced code blocks first (including unclosed trailing fence while streaming)
    const normalized = text.replace(/\r\n/g, '\n');
    const withPlaceholders = normalized.replace(/```([a-zA-Z0-9_+#.-]*)\n([\s\S]*?)(?:```|$)/g, (_, lang, code) => {
      const idx = blocks.push(buildCodeBlock(lang, code)) - 1;
      return `\n\u0000CB${idx}\u0000\n`;
    });

    const lines = withPlaceholders.split('\n');
    const html = [];
    let i = 0;

    while (i < lines.length) {
      const line = lines[i];
      const trimmed = line.trim();

      if (!trimmed) {
        i += 1;
        continue;
      }

      const cbMatch = trimmed.match(/^\u0000CB(\d+)\u0000$/);
      if (cbMatch) {
        html.push(blocks[Number(cbMatch[1])] || '');
        i += 1;
        continue;
      }

      // Headings
      const hMatch = trimmed.match(/^(#{1,4})\s+(.+)$/);
      if (hMatch) {
        const level = Math.min(4, Math.max(1, hMatch[1].length));
        html.push(`<h${level}>${renderInline(hMatch[2])}</h${level}>`);
        i += 1;
        continue;
      }

      // Horizontal rule
      if (/^([-*_]){3,}$/.test(trimmed)) {
        html.push('<hr />');
        i += 1;
        continue;
      }

      // Blockquote
      if (trimmed.startsWith('>')) {
        const quoteLines = [];
        while (i < lines.length && lines[i].trim().startsWith('>')) {
          quoteLines.push(lines[i].trim().replace(/^>\s?/, ''));
          i += 1;
        }
        html.push(`<blockquote>${quoteLines.map(renderInline).join('<br />')}</blockquote>`);
        continue;
      }

      // GFM Table
      if (i + 1 < lines.length && isTableRow(line) && isTableSeparator(lines[i + 1])) {
        const headers = splitTableRow(line);
        i += 2;
        const rows = [];
        while (i < lines.length && lines[i].trim() && isTableRow(lines[i])) {
          rows.push(splitTableRow(lines[i]));
          i += 1;
        }
        const thead = `<thead><tr>${headers.map((h) => `<th>${renderInline(h)}</th>`).join('')}</tr></thead>`;
        const tbody = `<tbody>${rows.map((r) => `<tr>${r.map((c) => `<td>${renderInline(c)}</td>`).join('')}</tr>`).join('')}</tbody>`;
        html.push(`<div class="table-wrap"><table>${thead}${tbody}</table></div>`);
        continue;
      }

      // Unordered list
      if (/^[-*+]\s+/.test(trimmed)) {
        const items = [];
        while (i < lines.length && /^[-*+]\s+/.test(lines[i].trim())) {
          items.push(`<li>${renderInline(lines[i].trim().replace(/^[-*+]\s+/, ''))}</li>`);
          i += 1;
        }
        html.push(`<ul>${items.join('')}</ul>`);
        continue;
      }

      // Ordered list
      if (/^\d+\.\s+/.test(trimmed)) {
        const items = [];
        while (i < lines.length && /^\d+\.\s+/.test(lines[i].trim())) {
          items.push(`<li>${renderInline(lines[i].trim().replace(/^\d+\.\s+/, ''))}</li>`);
          i += 1;
        }
        html.push(`<ol>${items.join('')}</ol>`);
        continue;
      }

      // Paragraph
      const para = [];
      while (i < lines.length) {
        const cur = lines[i].trim();
        if (
          !cur ||
          /^\u0000CB\d+\u0000$/.test(cur) ||
          /^(#{1,4})\s+/.test(cur) ||
          cur.startsWith('>') ||
          /^[-*+]\s+/.test(cur) ||
          /^\d+\.\s+/.test(cur) ||
          /^([-*_]){3,}$/.test(cur)
        ) {
          break;
        }
        para.push(renderInline(cur));
        i += 1;
      }
      if (para.length) {
        html.push(`<p>${para.join('<br />')}</p>`);
      }
    }

    return html.join('');
  }

  return {
    escapeHtml,
    extractThinking,
    render: renderMarkdown,
  };
})();
