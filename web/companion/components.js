// One dependency chain keeps initial loading within the local server's two-connection budget.
import { CompanionError, sameRevision } from './transport.js';
export { CompanionError };
export { createTransport, permissions, themeManifest, sameRevision, validateThemeIcon } from './transport.js';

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

export function errorMessage(error) {
  const code = error instanceof CompanionError ? error.code : error?.name === 'AbortError' ? 'CANCELLED' : 'UNAVAILABLE';
  return ({ TRANSPORT_UNAVAILABLE: '暂时无法连接手表。请从手表开启的本地 HTTPS 入口重试。', NOT_CONNECTED: '请先连接并核对手表。', CANCELLED: '操作已取消。', EXPIRED: '连接已过期，请重新核对手表。', CONFLICT: '手表上的内容已改变。草稿保留，请重新读取后核对。', PERMISSION_DENIED: '此连接没有所需权限。', INTEGRITY_FAILED: '文件校验失败，尚未确认入库。', WRONG_TARGET: '连接目标已改变，请重新核对。', RESULT_UNCONFIRMED: '结果尚未确认。请查询原操作收据，并在手表上核对。', RECOVERY_REQUIRED: '会话清理尚未确认，请明确关闭会话后核对手表。', INCOMPATIBLE_BROWSER: '此浏览器不支持所需的有界流读取。', UNREADABLE_PALETTE: '配色对比度不足，请调整文字、焦点或背景颜色。', INVALID_INPUT: '请检查名称、配色、图片和来源说明。', INVALID_ICON: '请选择含实心图案和透明背景的完整 PNG，宽高各不超过 256 像素。', UNSUPPORTED_TYPE: '此格式不在当前接收路径的支持范围内。', QUOTA_EXCEEDED: '内容超过本次操作的资源限额，请减少文件或素材。', BUSY: '已有操作尚未结束，请稍后重试。', PAIRING_FAILED: '配对码不匹配，请重新核对手表当前的八位配对码。', PAIRING_LOCKED: '配对已锁定，请在手表上关闭并重新开启浏览器会话。' })[code] ?? '操作未完成，请检查连接后重试。';
}

/** Known drafts require a new read after disconnection; unknown operations retain receipt identity. */
export function retainEditDraft(draft) {
  if (!draft || draft.status === 'complete') return null;
  if (['uncertain', 'sending'].includes(draft.status)) return draft;
  draft.needsReview = true; draft.preview = null; draft.application = null;
  if (draft.input) { delete draft.input.operationId; draft.input.edit.confirmed = false; }
  return draft;
}

export function readTime(value) { return value ? new Date(value).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' }) : '未读取'; }


export function pendingChoices(choices, revision) { return choices.filter(item => !item.libraryRevision || !sameRevision(item.libraryRevision, revision)); }


export function themeSnapshot(theme) {
  const { icons, ...fields } = theme;
  return { ...structuredClone(fields), icons: Object.fromEntries(Object.entries(icons ?? {}).map(([role, value]) => {
    const { file, ...metadata } = value; return [role, { ...structuredClone(metadata), file }];
  })) };
}


export function recordOperationId(draft) { return draft?.operationId ?? (draft?.input ?? draft?.application)?.operationId; }

export function companionHeader(title, subtitle, { back, disabled = false } = {}) {
  return element('header', { className: back ? 'detail-header' : 'page-header' },
    back && element('button', { type: 'button', className: 'detail-back', onclick: back, disabled }, icon('back', 18), '返回'),
    element('h1', { id: 'page-heading', tabindex: -1 }, title), !back && element('p', {}, subtitle));
}

export function companionShell(page, tabs, current, { configured, connected, transferring, changeTab, search, searchDisabled }) {
  const navigation = element('nav', { className: 'tabbars', 'aria-label': '手机伴侣' },
    element('div', { className: 'tabpill' }, tabs.map(item => element('button', { type: 'button', 'aria-current': current === item.id ? 'page' : null, onclick: () => changeTab(item.id) },
      icon(item.glyph, 21), element('span', {}, item.title),
      (item.id === 'connect' && connected || item.id === 'transfer' && transferring) && element('span', { className: `tab-dot ${item.id === 'connect' ? 'connected' : ''}`, 'aria-hidden': true })))),
    element('button', { type: 'button', className: 'tabsearch', 'aria-label': '搜索手表曲库', onclick: search, disabled: searchDisabled }, icon('search', 22)));
  return [element('header', { className: 'desktop-header' }, element('div', { className: 'brand' }, element('span', { className: 'brand-mark' }, icon('watch', 22)), 'MeloX 手机伴侣'),
    element('nav', { className: 'preview-links', 'aria-label': '预览外框' }, element('span', { className: 'preview-label' }, configured ? '本地连接' : '界面预览'),
      element('a', { className: 'repository-link', href: 'https://github.com/OnlineMo/MeloX-Watch', target: '_blank', rel: 'noopener noreferrer', referrerpolicy: 'no-referrer' }, 'GitHub'))),
    element('div', { className: 'app-shell' }, element('span', { className: 'phone-notch', 'aria-hidden': true }), element('div', { className: 'phone-screen' }, page, navigation))];
}

export function catalogHero(parent, kind, page) {
  const glyph = ({ albums: 'album', artists: 'artist', playlists: 'playlist' })[kind];
  const count = page?.totalCount;
  const validCount = typeof count === 'bigint' ? count >= 0n : Number.isSafeInteger(count) && count >= 0;
  return element('section', { className: 'detail-hero' },
    element('div', { className: 'detail-art', 'data-kind': kind, 'aria-hidden': true }, icon(glyph, 66)),
    element('h2', {}, parent.title || '未命名'), parent.subtitle && element('p', { className: 'detail-subtitle' }, parent.subtitle),
    validCount && element('p', { className: 'detail-meta' }, `${count} 项歌曲`));
}

/** Preview pixels describe the local draft; no device or playback state is inferred. */
export function themeEditor(theme, colorTokens, iconRows, { disabled = false, previewIcons = [] } = {}) {
  const backgrounds = [['default', '默认'], ['black', '纯黑'], ['coverBlur', '封面模糊'], ['fluid', '流体']];
  const accentChoices = ['#ff3b4e', '#ff9f0a', '#30d158', '#0a84ff', '#bf5af2', '#64d2ff'];
  const previewColors = { accent: '#ff375f', background: '#000000', textPrimary: '#ffffff' };
  const title = element('strong', { className: 'mini-title' });
  const mini = element('div', { className: 'theme-mini', 'aria-hidden': true }, element('span', { className: 'mini-caption' }, '本地预览'), element('div', { className: 'mini-art' }, icon('music', 26)), element('div', { className: 'mini-line' }), title);
  if (previewIcons.length) mini.append(element('div', { className: 'mini-controls' }, previewIcons));
  const summaries = ['强调色', '背景', '图标'].map(label => element('div', {}, element('span', {}, label), element('strong')));
  const preview = element('div', { className: 'theme-preview', 'aria-label': '本地主题草稿预览' }, mini, element('div', { className: 'theme-meta' }, summaries));
  let swatches, segments, colors;
  const update = () => {
    for (const key of Object.keys(previewColors)) {
      if (typeof theme.colors[key] === 'string' && /^#[0-9a-fA-F]{6}$/.test(theme.colors[key])) previewColors[key] = theme.colors[key];
    }
    title.textContent = theme.name || '未命名主题';
    mini.dataset.mode = theme.background;
    mini.style.setProperty('--preview-accent', previewColors.accent);
    mini.style.setProperty('--preview-background', previewColors.background);
    mini.style.setProperty('color', previewColors.textPrimary);
    summaries[0].querySelector('strong').textContent = theme.colors.accent.toUpperCase();
    summaries[1].querySelector('strong').textContent = backgrounds.find(([id]) => id === theme.background)?.[1] ?? '默认';
    summaries[2].querySelector('strong').textContent = Object.keys(theme.icons).length ? `${Object.keys(theme.icons).length} 项自选` : '内置';
    swatches?.querySelectorAll('button').forEach(node => node.setAttribute('aria-pressed', String(node.dataset.color === theme.colors.accent.toLowerCase())));
    segments?.querySelectorAll('button').forEach(node => node.setAttribute('aria-pressed', String(node.dataset.mode === theme.background)));
    colors?.querySelectorAll('input').forEach(node => { const value = theme.colors[node.dataset.colorToken]; if (node.value !== value) node.value = value; });
  };
  swatches = element('div', { className: 'swatches', 'aria-label': '强调色' }, accentChoices.map(color => {
    const choice = element('button', { type: 'button', className: 'swatch', 'data-color': color, 'aria-label': `强调色 ${color}`, disabled, onclick: () => { theme.colors.accent = color; update(); } }, icon('check', 16));
    choice.style.setProperty('--swatch-color', color); return choice;
  }));
  segments = element('div', { className: 'segments theme-segments', 'aria-label': '主题背景' }, backgrounds.map(([id, label]) => element('button', { type: 'button', 'data-mode': id, disabled, onclick: () => { theme.background = id; update(); } }, label)));
  colors = element('div', { className: 'color-fields' }, colorTokens.map(([id, label]) => field(label, theme.colors[id], value => { theme.colors[id] = value; update(); }, { disabled, 'data-color-token': id, maxlength: 7, pattern: '#[0-9a-fA-F]{6}', spellcheck: false })));
  update();
  return [section('主题草稿'), preview, card(field('主题名称', theme.name, value => { theme.name = value; update(); }, { disabled, maxlength: 160 })),
    section('强调色'), swatches, section('背景'), segments, note('封面模糊在手表播放时取当前歌曲封面；这里仅显示本地草稿示意。'),
    element('details', { className: 'theme-advanced' }, element('summary', {}, '详细配色与来源'),
      section('配色'), card(colors), note('颜色使用 #RRGGBB 格式。发送前与手表接收时均校验对比度。'),
      section('背景细节'), card(field('模糊级别（0–20）', theme.blurLevel, value => { theme.blurLevel = Number(value); }, { type: 'number', min: 0, max: 20, step: 1, disabled }), field('暗色遮罩（0–100%）', theme.darkMaskPercent, value => { theme.darkMaskPercent = Number(value); }, { type: 'number', min: 0, max: 100, step: 1, disabled })),
      section('来源说明'), card(field('作者', theme.author, value => { theme.author = value; }, { disabled, maxlength: 160 }), field('许可名称', theme.license.name, value => { theme.license.name = value; }, { disabled, maxlength: 512 }), field('许可说明', theme.license.text, value => { theme.license.text = value; }, { disabled, maxlength: 16 * 1024 }))),
    element('details', { className: 'theme-advanced' }, element('summary', {}, '图标资源'), card(iconRows), note('图标使用带实心图案和透明背景的本地 PNG，宽高各不超过 256 像素。每项来源说明随主题传给已核对的手表。'))];
}
