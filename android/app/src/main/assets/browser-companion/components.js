// One dependency chain keeps initial loading within the local server's two-connection budget.
export { createTransport, permissions, CompanionError, themeManifest, sameRevision, validateThemeIcon } from './transport.js';

const paths = {
  watch: ['M8 6h8a3 3 0 0 1 3 3v6a3 3 0 0 1-3 3H8a3 3 0 0 1-3-3V9a3 3 0 0 1 3-3Z', 'M9 6V2h6v4M9 18v4h6v-4', 'M12 9v3l2 1'],
  library: ['M4 4h4v16H4ZM10 4h4v16h-4ZM16 5l4-1 3 15-4 1Z'],
  upload: ['M12 16V3M7 8l5-5 5 5', 'M4 15v5a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-5'],
  palette: ['M20 12a8 8 0 1 0-8 8h2a2 2 0 0 0 1-3 2 2 0 0 1 1-3h2a2 2 0 0 0 2-2Z', 'M7 9h.01M10 6h.01M15 7h.01'],
  music: ['M10 18V5l10-2v13', 'M10 16c-5-2-8 5-3 5 2 0 3-1 3-3M20 14c-5-2-8 5-3 5 2 0 3-1 3-3'],
  shield: ['M12 3 4 6v6c0 4 3 7 8 9 5-2 8-5 8-9V6Z', 'm8 12 3 3 5-6'],
  search: ['M17 11a6 6 0 1 1-12 0 6 6 0 0 1 12 0ZM16 16l5 5'],
  arrow: ['m9 5 7 7-7 7'],
  back: ['m15 5-7 7 7 7'],
  close: ['m6 6 12 12M18 6 6 18'],
  check: ['m4 12 5 5L20 6'],
  plus: ['M12 4v16M4 12h16'],
  repeat: ['M4 8h15l-3-3M20 16H5l3 3M4 8v4M20 16v-4'],
  folder: ['M3 6h7l2 2h9v12H3Z'],
  album: ['M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Z', 'M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6Z'],
  artist: ['M12 3a4 4 0 1 0 0 8 4 4 0 0 0 0-8ZM4 21v-2a8 8 0 0 1 16 0v2'],
  playlist: ['M4 5h15M4 10h10M4 15h8M18 10v8', 'M18 17c-4-1-6 4-2 4 1 0 2-1 2-3'],
  help: ['M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Z', 'M9 9a3 3 0 1 1 5 2c-1 1-2 1-2 3M12 17h.01'],
};

export function icon(name, size = 24) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  for (const [key, value] of Object.entries({ viewBox: '0 0 24 24', width: size, height: size, fill: 'none', stroke: 'currentColor', 'stroke-width': 1.7, 'stroke-linecap': 'round', 'stroke-linejoin': 'round', 'aria-hidden': true, focusable: false })) svg.setAttribute(key, String(value));
  for (const d of paths[name] ?? paths.watch) {
    const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    path.setAttribute('d', d);
    svg.append(path);
  }
  return svg;
}

/** External text is always a text node; device metadata never becomes HTML. */
export function element(tag, attrs = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(attrs)) {
    if (value == null || value === false) continue;
    if (key.startsWith('on') && typeof value === 'function') node.addEventListener(key.slice(2), value);
    else if (key === 'className') node.className = value;
    else if (key === 'checked' || key === 'disabled' || key === 'hidden') node[key] = !!value;
    else if (key === 'value') node.value = value;
    else node.setAttribute(key, String(value));
  }
  for (const child of children.flat(Infinity)) {
    if (child != null && child !== false) node.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
  return node;
}

export function button(label, action, { glyph, primary = false, disabled = false, className = '', ...attrs } = {}) {
  return element('button', { type: 'button', className: `button ${primary ? 'primary' : ''} ${className}`, disabled, onclick: action, ...attrs }, glyph && icon(glyph, 20), label);
}

export function field(label, value, changed, attrs = {}) {
  const input = element('input', { value, autocomplete: 'off', maxlength: 256, ...attrs, oninput: event => changed(event.target.value) });
  return element('label', { className: 'field' }, element('span', {}, label), input);
}

export function row({ glyph = 'watch', title, subtitle, value, action, disabled = false }) {
  const content = [element('span', { className: 'row-icon' }, icon(glyph)), element('span', { className: 'row-body' }, element('span', { className: 'row-title' }, title), subtitle && element('span', { className: 'row-subtitle' }, subtitle)), value && element('span', { className: 'row-value' }, value), action && icon('arrow', 16)];
  return element(action ? 'button' : 'div', { className: 'row', ...(action ? { type: 'button', onclick: action, disabled } : {}) }, content);
}

export function card(...children) { return element('section', { className: 'card' }, children); }
export function section(title, action) { return element('div', { className: 'section-title' }, element('h2', {}, title), action); }
export function note(text) { return element('p', { className: 'footnote' }, text); }
export function empty(title, text, glyph = 'library') { return element('section', { className: 'empty' }, icon(glyph, 38), element('h2', {}, title), element('p', {}, text)); }

export function bytes(value) {
  if (!Number.isFinite(value) || value < 0) return '未知大小';
  if (value < 1024) return `${value} B`;
  if (value < 1024 ** 2) return `${(value / 1024).toFixed(1)} KB`;
  return `${(value / 1024 ** 2).toFixed(1)} MB`;
}
