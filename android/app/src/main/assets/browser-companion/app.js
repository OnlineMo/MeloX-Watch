import { element as e, icon, button, field, row, card, section, note, empty, bytes } from './components.js';
import { createTransport, permissions, CompanionError } from './transport.js';
import { themeManifest } from './wire.js';

const transport = createTransport();
const tabs = [
  { id: 'connect', title: '配对', heading: '连接手表', glyph: 'watch', subtitle: '核对连接信息，再选择所需权限。' },
  { id: 'library', title: '曲库', heading: '曲库', glyph: 'library', subtitle: '查看已授权手表上的歌曲、专辑、艺人和歌单。' },
  { id: 'transfer', title: '传歌', heading: '传歌', glyph: 'upload', subtitle: '只发送明确选择的音频，校验完成后入库。' },
  { id: 'themes', title: '主题', heading: '主题', glyph: 'palette', subtitle: '编辑本地草稿，发送后在手表上确认应用。' },
];
const colorTokens = [
  ['background', '背景', '#000000'], ['surface', '卡片', '#111114'], ['surfaceRaised', '浮层', '#1c1c1f'],
  ['surfacePressed', '按压', '#29292d'], ['textPrimary', '正文', '#ffffff'], ['textSecondary', '副文', '#c7c7cc'],
  ['accent', '强调', '#ff375f'], ['error', '错误', '#ffb4ab'], ['focus', '焦点', '#a1a1a6'], ['disabledText', '禁用文字', '#adadad'],
];
const defaultTheme = { name: 'MeloX', author: '本地编辑', license: { name: '本地配色草稿', text: '本地编辑的配色，仅用于明确选择的设备。' }, colors: Object.fromEntries(colorTokens.map(([id, , value]) => [id, value])), background: 'default', blurLevel: 0, darkMaskPercent: 50 };
const state = {
  tab: 'connect', session: null, phase: 'disconnected', error: '', operation: null,
  form: { code: '', requested: new Set(['read_library']) }, pendingPeer: null,
  catalog: { kind: 'tracks', query: '', page: null, parent: null, cursors: [], cursor: null },
  tasks: [], theme: structuredClone(defaultTheme), themePreview: structuredClone(defaultTheme),
  scroll: new Map(), expiry: null, playlistDraft: null, displayDraft: null, themeTransfer: null,
};
const app = document.querySelector('#app');
const live = document.querySelector('#announcements');
let dialog = null;
let fileInput = null;

function announce(message) { live.textContent = message; }
function connected() { return state.phase === 'connected' && state.session != null && transport.activeSession !== false && (!state.session.expiresAt || state.session.expiresAt > Date.now()); }
function allowed(permission) { return connected() && state.session.permissions.includes(permission); }
function busy() { return state.operation != null; }
function errorMessage(error) {
  const code = error instanceof CompanionError ? error.code : error?.name === 'AbortError' ? 'CANCELLED' : 'UNAVAILABLE';
  return ({ TRANSPORT_UNAVAILABLE: '暂时无法连接手表。请从手表开启的本地 HTTPS 入口重试。', NOT_CONNECTED: '请先连接并核对手表。', CANCELLED: '操作已取消。', EXPIRED: '连接已过期，请重新核对手表。', CONFLICT: '手表上的内容已改变。草稿保留，请重新读取后核对。', PERMISSION_DENIED: '此连接没有所需权限。', INTEGRITY_FAILED: '文件校验失败，尚未确认入库。', WRONG_TARGET: '连接目标已改变，请重新核对。', RESULT_UNCONFIRMED: '结果尚未确认。请查询原操作收据，并在手表上核对。', RECOVERY_REQUIRED: '会话清理尚未确认，请明确关闭会话后核对手表。', INCOMPATIBLE_BROWSER: '此浏览器不支持所需的有界流读取。', UNREADABLE_PALETTE: '配色对比度不足，请调整文字、焦点或背景颜色。', INVALID_INPUT: '请检查名称、配色和来源说明。', BUSY: '已有操作尚未结束，请稍后重试。', PAIRING_FAILED: '配对码不匹配，请重新核对手表当前的八位配对码。', PAIRING_LOCKED: '配对已锁定，请在手表上关闭并重新开启浏览器会话。' })[code] ?? '操作未完成，请检查连接后重试。';
}

/** One operation owns cancellation until its transport has actually returned. */
async function run(action) {
  if (busy()) return;
  const operation = { controller: new AbortController(), label: '正在处理' };
  state.operation = operation;
  state.error = '';
  render();
  try { await action(operation.controller.signal); }
  catch (error) {
    if (['UNAUTHENTICATED', 'EXPIRED', 'WRONG_TARGET', 'CLOSED', 'NOT_APPROVED'].includes(error.qualificationIssue ?? error.code)) {
      state.session = null; state.phase = 'disconnected'; state.pendingPeer = null; state.form.code = '';
      state.catalog.page = null; state.catalog.parent = null; state.catalog.cursors = [];
      if (state.expiry) clearTimeout(state.expiry);
      state.expiry = null;
      retainUnknownDrafts();
    }
    state.error = errorMessage(error); announce(state.error);
  }
  finally {
    if (state.operation === operation) state.operation = null;
    if (!state.session) retainUnknownDrafts();
    render();
  }
}

function retainUnknownDrafts() {
  closeDialog();
  if (!['uncertain', 'sending'].includes(state.playlistDraft?.status)) state.playlistDraft = null;
  if (!['uncertain', 'sending'].includes(state.displayDraft?.status)) state.displayDraft = null;
  if (!['uncertain', 'uploading'].includes(state.themeTransfer?.status)) state.themeTransfer = null;
}

function canQueryDraft(draft) {
  const operationId = (draft?.input ?? draft?.application)?.operationId;
  return transport.canQueryMutation?.(operationId) === true;
}

function recordOperationId(draft) { return draft?.operationId ?? (draft?.input ?? draft?.application)?.operationId; }
function closeUnknownRecord(kind, draft) {
  const operationId = recordOperationId(draft);
  if (busy() || !transport.canArchiveResult?.(operationId, kind)) return;
  showDialog('关闭本页记录', '先在手表上核对原操作结果。关闭此页记录不会撤回、删除或重发手表上的内容。',
    e('div', { className: 'button-row' }, button('返回', closeDialog), button('已核对，关闭记录', () => {
      if (busy() || !transport.canArchiveResult?.(operationId, kind)) return;
      transport.archiveLocalResult(operationId, kind);
      if (kind === 'playlist' && state.playlistDraft === draft) state.playlistDraft = null;
      if (kind === 'display' && state.displayDraft === draft) state.displayDraft = null;
      if (kind === 'theme' && state.themeTransfer === draft) state.themeTransfer = null;
      if (kind === 'audio') { state.tasks = state.tasks.filter(task => task !== draft); draft.file = null; }
      closeDialog(); render();
    })));
}

function changeTab(id) {
  if (id === state.tab) return;
  state.operation?.controller.abort();
  state.scroll.set(state.tab, window.scrollY);
  closeDialog();
  state.tab = id;
  state.error = '';
  render();
  requestAnimationFrame(() => window.scrollTo(0, state.scroll.get(id) ?? 0));
  document.querySelector('#page-heading')?.focus({ preventScroll: true });
}

function render() {
  const tab = tabs.find(item => item.id === state.tab);
  const page = e('main', { id: 'page', className: 'page' },
    e('header', { className: 'page-header' }, e('h1', { id: 'page-heading', tabindex: -1 }, tab.heading), e('p', {}, tab.subtitle)), connectionStrip());
  if (state.error) page.append(e('p', { className: 'error', role: 'alert' }, state.error));
  if (state.phase === 'connecting' && state.pendingPeer) page.append(card(row({ glyph: 'shield', title: '核对手表上的伴侣指纹', subtitle: '两端指纹必须一致，再在手表上选择权限并批准。' }), e('p', { className: 'peer-id' }, state.pendingPeer.peer), row({ glyph: 'watch', title: '当前手表指纹' }), e('p', { className: 'peer-id' }, state.pendingPeer.target)));
  if (busy()) page.append(card(row({ glyph: 'repeat', title: '正在处理', subtitle: '取消后等待当前操作结束。', action: () => state.operation?.controller.abort(), value: '取消' })));
  const content = ({ connect: renderConnect, library: renderLibrary, transfer: renderTransfer, themes: renderTheme })[state.tab]();
  page.append(...content);
  const navigation = e('nav', { className: 'tabs', 'aria-label': '手机伴侣' }, tabs.map(item => e('button', { type: 'button', 'aria-current': state.tab === item.id ? 'page' : null, onclick: () => changeTab(item.id) }, icon(item.glyph, 23), e('span', {}, item.title))));
  app.replaceChildren(e('header', { className: 'desktop-header' }, e('div', { className: 'brand' }, e('span', { className: 'brand-mark' }, icon('watch', 22)), 'MeloX 手机伴侣'), e('span', { className: 'preview-label' }, transport.configured ? '本地连接' : '界面预览')), e('div', { className: 'app-shell' }, page), navigation);
}

function connectionStrip() {
  const title = transport.needsRecovery ? '会话需要核对' : connected() ? state.session.label || '已连接的手表' : state.phase === 'connecting' ? '正在连接手表' : '尚未连接手表';
  return e('div', { className: 'connection-strip', 'data-connected': connected() }, e('span', { className: 'status-dot' }),
    e('div', { className: 'strip-text' }, e('strong', {}, title), e('span', {}, connected() ? '此连接只使用已核对的权限' : transport.configured ? '本地草稿和文件选择仍可使用' : '本地主题草稿仍可使用')),
    e('button', { type: 'button', className: 'strip-action', disabled: busy(), onclick: () => transport.needsRecovery ? run(disconnect) : connected() ? connectionDetails() : connectDialog() }, transport.needsRecovery ? '关闭会话' : connected() ? '详情' : '连接'));
}

function renderConnect() {
  return [
    e('section', { className: 'hero' }, e('div', { className: 'hero-art' }, icon('watch', 43)), e('h2', {}, connected() ? '手表已连接' : '把音乐带到手表上'), e('p', {}, '在手表上打开传歌会话，核对连接信息。读取曲库、传歌和编辑各自选择权限。')),
    button(connected() ? '查看连接与权限' : '连接手表', () => connected() ? connectionDetails() : connectDialog(), { primary: true, glyph: 'watch', className: 'block', disabled: busy() }),
    section('连接权限'), card(permissions.map(permission => row({ glyph: permission.id === 'upload_audio' ? 'upload' : 'shield', title: permission.name, subtitle: permission.detail, value: allowed(permission.id) ? '已授权' : '未授权' }))),
    section('手表独立使用'), card(row({ glyph: 'music', title: '手表负责播放和数据', subtitle: '伴侣关闭或断开后，手表上的本地音乐和播放会话保持独立。' }), row({ glyph: 'shield', title: '连接信息只留在当前页面', subtitle: '不保存地址、验证码或连接凭据，不发送诊断。' })),
    !transport.configured && note('当前是界面预览，不读取连接地址、验证码或音频。真实连接将使用手表开启的本地 HTTPS 入口。'),
  ];
}

function localEntryInformation() {
  showDialog('本地连接入口', '当前页面仅展示伴侣界面，不读取连接地址、验证码或音频。真实连接请从手表开启的本地 HTTPS 入口进入。', button('返回', closeDialog, { className: 'block' }));
}

function connectDialog() {
  if (busy()) return;
  if (!transport.configured) return localEntryInformation();
  const form = e('form', { onsubmit: event => {
    event.preventDefault();
    if (!form.reportValidity() || requested.size === 0) return;
    state.form.requested = requested;
    const input = { code: state.form.code, permissions: [...requested] };
    state.form.code = '';
    closeDialog();
    run(async signal => {
      state.phase = 'connecting';
      state.pendingPeer = null;
      try {
        const session = await transport.connect(input, { signal, onPeer: peer => { if (!signal.aborted && state.phase === 'connecting') { state.pendingPeer = peer; render(); } } });
        if (signal.aborted) throw new DOMException('Cancelled', 'AbortError');
        if (!session || typeof session.target !== 'string' || !Array.isArray(session.permissions)) throw new CompanionError('UNAVAILABLE');
        state.session = session;
        state.phase = 'connected';
        state.pendingPeer = null;
        state.form.code = '';
        if (state.expiry) clearTimeout(state.expiry);
        if (session.expiresAt) state.expiry = setTimeout(expireSession, Math.max(0, session.expiresAt - Date.now()));
        announce('已连接经过核对的手表。');
      } catch (error) { state.phase = 'disconnected'; state.pendingPeer = null; throw error; }
    });
  } });
  const requested = new Set(state.form.requested);
  form.append(note('当前页面来自手表的本地 HTTPS 入口。核对浏览器地址与手表显示的地址。'),
    field('手表显示的八位配对码', state.form.code, value => { state.form.code = value; }, { required: true, type: 'text', inputmode: 'numeric', maxlength: 8, pattern: '[0-9]{8}', autocomplete: 'off', spellcheck: false, placeholder: '输入八位配对码' }),
    e('h3', {}, '选择权限'), permissions.map(permission => e('label', { className: 'permission' }, e('input', { type: 'checkbox', checked: requested.has(permission.id), onchange: event => event.target.checked ? requested.add(permission.id) : requested.delete(permission.id) }), e('span', {}, e('strong', {}, permission.name), e('small', {}, permission.detail)))),
    e('label', { className: 'permission' }, e('input', { type: 'checkbox', required: true }), e('span', {}, e('strong', {}, '已核对手表上的连接信息'), e('small', {}, '仅连接当前手表，连接成功以手表实际确认结果为准。'))),
    e('div', { className: 'button-row' }, button('取消', closeDialog), e('button', { type: 'submit', className: 'button primary' }, '核对并连接')));
  showDialog('连接手表', '在手表上开启浏览器会话，并核对当前八位配对码。', form);
}

function connectionDetails() {
  if (!connected()) return connectDialog();
  showDialog('当前连接', state.session.label || '已核对的手表', e('p', { className: 'peer-id' }, state.session.target),
    permissions.filter(permission => allowed(permission.id)).map(permission => row({ glyph: 'check', title: permission.name })),
    e('div', { className: 'button-row' }, button('返回', closeDialog), button('断开连接', () => { closeDialog(); run(disconnect); })));
}

async function disconnect() {
  if (state.expiry) clearTimeout(state.expiry);
  state.expiry = null;
  state.session = null;
  state.phase = 'disconnected';
  state.pendingPeer = null;
  state.catalog.page = null;
  state.catalog.parent = null;
  state.catalog.cursors = [];
  retainUnknownDrafts();
  state.form.code = '';
  try { await transport.disconnect(); }
  finally { render(); }
  announce('连接已关闭，曲库缓存已清空。');
}

function expireSession() {
  state.operation?.controller.abort();
  state.session = null;
  state.phase = 'disconnected';
  state.pendingPeer = null; state.form.code = '';
  state.catalog.page = null;
  state.catalog.parent = null;
  state.catalog.cursors = [];
  retainUnknownDrafts();
  state.error = errorMessage(new CompanionError('EXPIRED'));
  transport.disconnect().catch(() => {});
  render();
  announce(state.error);
}

function renderLibrary() {
  const catalog = state.catalog;
  const controls = e('div', { className: 'segments', 'aria-label': '曲库分类' }, [['tracks', '歌曲'], ['albums', '专辑'], ['artists', '艺人'], ['playlists', '歌单']].map(([kind, title]) => e('button', { type: 'button', 'aria-pressed': catalog.kind === kind, disabled: busy(), onclick: () => { state.catalog = { kind, query: '', page: null, parent: null, cursors: [], cursor: null }; render(); } }, title)));
  const search = e('form', { className: 'search', onsubmit: event => { event.preventDefault(); readCatalog(null); } }, icon('search', 19), e('input', { type: 'search', value: catalog.query, disabled: busy(), placeholder: '在手表曲库中搜索', 'aria-label': '搜索曲库', maxlength: 256, autocomplete: 'off', oninput: event => { catalog.query = event.target.value; } }), e('button', { type: 'submit', disabled: busy() || !allowed('read_library') }, '搜索'));
  const content = [controls, search, button('从手表读取', () => readCatalog(null), { className: 'block', glyph: 'repeat', disabled: busy() || !allowed('read_library') })];
  if (catalog.parent) content.push(button('返回分类', () => { catalog.parent = null; catalog.page = null; catalog.cursors = []; readCatalog(null); }, { className: 'block', glyph: 'back', disabled: busy() }));
  if (catalog.parent && ['albums', 'artists'].includes(catalog.kind) && allowed('write_display_metadata')) content.push(button('编辑显示名称', beginDisplayEdit, { className: 'block', disabled: busy() || transport.hasUnconfirmedMutation }));
  if (state.playlistDraft) content.push(mutationCard(state.playlistDraft, '歌单修改', showPlaylistDraft, queryPlaylistDraft, retryPlaylistDraft));
  if (state.displayDraft) content.push(mutationCard(state.displayDraft, '显示信息修改', showDisplayDraft, queryDisplayDraft, retryDisplayDraft));
  if (!catalog.page) content.push(empty(allowed('read_library') ? '准备查看手表曲库' : '尚未读取曲库', allowed('read_library') ? '轻点“从手表读取”。搜索和分页只查询已授权目标。' : '连接并授予读取权限后，查看真实歌曲和分类。'));
  else {
    content.push(section(catalog.parent?.title ?? ({ tracks: '歌曲', albums: '专辑', artists: '艺人', playlists: '歌单' })[catalog.kind], catalog.kind === 'playlists' && !catalog.parent && allowed('write_playlists') ? button('新建', createPlaylistDialog, { className: 'compact', glyph: 'plus', disabled: busy() || transport.hasUnconfirmedMutation }) : null),
      note(`本页 ${catalog.page.rows.length} 项 · 共 ${catalog.page.totalCount ?? '未知'} 项`),
      catalog.page.rows.length ? card(catalog.page.rows.map(item => row({ glyph: ({ albums: 'album', artists: 'artist', playlists: 'playlist' })[catalog.kind] ?? 'music', title: item.title || '未命名', subtitle: item.subtitle || (item.available === false ? '当前无法播放' : null), action: catalog.kind === 'tracks' ? () => trackDetails(item) : () => openCatalogItem(item), disabled: busy() }))) : empty('没有匹配内容', '更换关键词或重新读取，已有音乐不会被修改。'),
      e('div', { className: 'button-row' }, button('上一页', previousPage, { disabled: busy() || catalog.cursors.length === 0 }), button('下一页', nextPage, { disabled: busy() || !catalog.page.nextCursor })));
  }
  return content;
}

function catalogRequest(cursor) {
  const current = state.catalog;
  return { kind: current.parent ? ({ playlists: 'playlist_members', albums: 'album_tracks', artists: 'artist_tracks' })[current.kind] : current.kind, query: current.query, parentId: current.parent?.id ?? null, cursor };
}

function readCatalog(cursor, history = null) {
  if (!allowed('read_library')) return;
  return run(async signal => {
    const catalog = state.catalog;
    const request = catalogRequest(cursor);
    const page = await transport.catalog(request, { signal });
    const current = catalogRequest(cursor);
    if (signal.aborted || catalog !== state.catalog || Object.keys(request).some(key => request[key] !== current[key])) throw new DOMException('Cancelled', 'AbortError');
    if (!page || !Array.isArray(page.rows) || page.rows.length > 100) throw new CompanionError('UNAVAILABLE');
    catalog.page = page;
    catalog.cursor = cursor;
    if (history) catalog.cursors = history;
    else if (cursor == null) catalog.cursors = [];
    announce(`已读取 ${page.rows.length} 项。`);
  });
}

function nextPage() {
  if (!state.catalog.page?.nextCursor || busy()) return;
  const history = [...state.catalog.cursors, state.catalog.cursor].slice(-3);
  const next = state.catalog.page.nextCursor;
  readCatalog(next, history);
}
function previousPage() { if (!busy() && state.catalog.cursors.length) readCatalog(state.catalog.cursors.at(-1), state.catalog.cursors.slice(0, -1)); }

function openCatalogItem(item) {
  if (state.catalog.parent) return trackDetails(item);
  state.catalog.parent = item;
  state.catalog.page = null;
  state.catalog.cursors = [];
  readCatalog(null);
}

function trackDetails(item) {
  const content = [row({ glyph: 'music', title: item.title || '未命名', subtitle: item.subtitle }), note(item.available === false ? '手表报告此项当前不可播放。' : '曲库信息来自当前已授权目标。')];
  if (state.catalog.kind === 'playlists' && state.catalog.parent && allowed('write_playlists')) {
    content.push(button('从歌单移除', () => playlistEditDialog({ type: 'remove', memberId: item.id }, '从当前歌单移除此成员。原音频保持不变。'), { className: 'block', disabled: busy() }));
  }
  content.push(button('返回', closeDialog, { className: 'block' }));
  showDialog('曲目信息', '', content);
}

function createPlaylistDialog(retained = '') {
  let name = retained;
  const input = field('歌单名称', retained, value => { name = value; }, { maxlength: 160, required: true });
  showDialog('新建歌单', '核对名称后，向当前手表发送一次明确创建请求。', input,
    e('div', { className: 'button-row' }, button('取消', closeDialog), button('创建', () => { if (!name.trim()) return; playlistEditDialog({ type: 'create', name: name.trim() }, `创建“${name.trim()}”。`); }, { primary: true })));
}

function playlistEditDialog(edit, summary) {
  if (transport.hasUnconfirmedMutation || state.playlistDraft?.status === 'uncertain') return showPlaylistDraft();
  const target = state.session?.target;
  const revision = state.catalog.page?.revision;
  const playlistId = state.catalog.parent?.id ?? null;
  state.playlistDraft = { summary, status: 'draft', error: '', input: { target, revision, playlistId,
    libraryRevision: state.catalog.page?.libraryRevision ?? null, operationId: crypto.randomUUID(), edit: structuredClone(edit) } };
  showPlaylistDraft();
}

function mutationCard(draft, title, inspect, query, retry) {
  const unknown = draft.status === 'uncertain';
  return card(row({ glyph: unknown ? 'help' : draft.status === 'complete' ? 'check' : 'playlist', title,
    subtitle: draft.summary, value: draft.status === 'complete' ? '已确认' : unknown ? '未确认' : '草稿', action: inspect, disabled: busy() }),
    draft.error && note(draft.error), unknown && e('div', { className: 'button-row' },
      button('查询原操作结果', query, { disabled: busy() || !canQueryDraft(draft) }),
      button('用原请求重试', retry, { disabled: busy() || !canQueryDraft(draft) || transport.needsRecovery })),
    unknown && !canQueryDraft(draft) && note('原连接已结束或不可查询，请在手表上核对原修改。此页记录不表示已撤回。'),
    unknown && transport.canArchiveResult?.(recordOperationId(draft), draft === state.playlistDraft ? 'playlist' : 'display') &&
      button('核对并关闭本页记录', () => closeUnknownRecord(draft === state.playlistDraft ? 'playlist' : 'display', draft), { disabled: busy() }));
}

function showPlaylistDraft() {
  const draft = state.playlistDraft; if (!draft) return;
  const confirmed = draft.status === 'complete', unknown = draft.status === 'uncertain';
  showDialog('核对歌单修改', draft.summary, draft.error && note(draft.error),
    e('div', { className: 'button-row' }, button('返回', closeDialog),
      unknown ? button('查询原操作结果', queryPlaylistDraft, { disabled: busy() || !canQueryDraft(draft) }) :
      confirmed ? button('关闭已确认记录', () => { state.playlistDraft = null; closeDialog(); render(); }) :
      button(draft.status === 'rejected' ? '保留草稿并重新编辑' : '应用到手表', () => {
        if (draft.status === 'rejected') {
          const retained = draft.input.edit.type === 'create' ? draft.input.edit.name : null;
          state.playlistDraft = null; closeDialog();
          if (retained != null) createPlaylistDialog(retained); else readCatalog(null);
          return;
        }
        if (!allowed('write_playlists') || state.session.target !== draft.input.target) return;
        closeDialog();
        run(async signal => {
          draft.status = 'sending'; draft.input.edit.confirmed = true;
          try {
            const result = await transport.editPlaylist(draft.input, { signal });
            if (!result.committed) throw new CompanionError('RESULT_UNCONFIRMED');
            draft.status = 'complete'; draft.error = ''; state.catalog.page = null; announce('手表已确认歌单修改。');
          } catch (error) { draft.status = error.code === 'RESULT_UNCONFIRMED' ? 'uncertain' : 'draft'; draft.error = errorMessage(error); throw error; }
        });
      }, { primary: true, disabled: busy() || !allowed('write_playlists') })));
}

function queryPlaylistDraft() { return inspectMutation(state.playlistDraft, false); }
function retryPlaylistDraft() { return inspectMutation(state.playlistDraft, true); }
function queryDisplayDraft() { return inspectMutation(state.displayDraft, false); }
function retryDisplayDraft() { return inspectMutation(state.displayDraft, true); }

function inspectMutation(draft, retry) {
  const input = draft?.input ?? draft?.application;
  if (!draft || draft.status !== 'uncertain' || busy() || !canQueryDraft(draft) || input?.target !== state.session?.target) return;
  closeDialog();
  return run(async signal => {
    try {
      const result = await (retry ? transport.retryMutation(input.operationId, { signal }) : transport.readMutationReceipt(input.operationId, { signal }));
      if (result.committed) { draft.status = 'complete'; draft.error = ''; state.catalog.page = null; announce('手表已确认原修改。'); }
      else if (result.rejected) {
        draft.status = 'rejected'; draft.error = errorMessage(new CompanionError(result.issue));
        if (draft === state.displayDraft) { draft.preview = null; draft.application = null; draft.requestId = crypto.randomUUID(); }
        announce('原请求已拒绝，草稿保留。');
      }
      else { draft.error = '尚未取得已提交收据。再次发送会先查询，并沿用原请求。'; announce(draft.error); }
    } catch (error) { draft.error = errorMessage(error); throw error; }
  });
}

function beginDisplayEdit() {
  if (!allowed('write_display_metadata') || busy()) return;
  if (state.displayDraft?.status === 'uncertain') return showDisplayDraft();
  const parent = state.catalog.parent, kind = state.catalog.kind, target = state.session.target;
  if (!parent || !['albums', 'artists'].includes(kind)) return;
  return run(async signal => {
    const actual = await transport.readDisplay({ target, kind, entityId: parent.id }, { signal });
    if (signal.aborted || target !== state.session?.target || parent !== state.catalog.parent || kind !== state.catalog.kind) throw new DOMException('Cancelled', 'AbortError');
    state.displayDraft = { target, kind, entityId: parent.id, actual, name: actual.name, preview: null,
      requestId: crypto.randomUUID(), application: null, status: 'draft', error: '', summary: actual.name };
  }).then(() => { if (state.displayDraft && allowed('write_display_metadata') && !busy()) showDisplayDraft(); });
}

function showDisplayDraft() {
  const draft = state.displayDraft; if (!draft) return;
  const unknown = draft.status === 'uncertain', complete = draft.status === 'complete';
  let submit = null;
  const preview = draft.preview && card(row({ title: '当前名称', subtitle: draft.preview.name }), row({ title: '预览名称', subtitle: draft.preview.proposedName }));
  const input = field('显示名称', draft.name, value => {
    if (draft.name !== value) {
      draft.name = value; draft.preview = null; draft.requestId = crypto.randomUUID(); draft.application = null; draft.status = 'draft';
      preview?.remove();
      if (submit) { submit.textContent = '预览修改'; submit.disabled = busy() || !allowed('write_display_metadata') || !draft.name.trim(); }
    }
  }, { maxlength: 4096, required: true, disabled: unknown || complete || busy() });
  if (!unknown && !complete) submit = button(draft.preview ? '确认修改' : '预览修改', () => submitDisplayDraft(draft), { primary: true, disabled: busy() || !allowed('write_display_metadata') || !draft.name.trim() });
  showDialog('编辑显示名称', draft.actual.name, input, draft.error && note(draft.error),
    preview,
    e('div', { className: 'button-row' }, button('返回', closeDialog),
      unknown ? button('查询原操作结果', queryDisplayDraft, { disabled: busy() || !canQueryDraft(draft) }) :
      complete ? button('关闭已确认记录', () => { state.displayDraft = null; closeDialog(); render(); }) :
      submit,
      !unknown && !complete && button('读取最新状态', () => refreshDisplayDraft(draft), { disabled: busy() || !allowed('write_display_metadata') })));
}

function submitDisplayDraft(draft) {
  if (busy() || draft !== state.displayDraft || !allowed('write_display_metadata') || draft.target !== state.session.target || !draft.name.trim()) return;
  closeDialog();
  return run(async signal => {
    try {
      if (!draft.preview) {
        const result = await transport.previewDisplay({ target: draft.target, kind: draft.kind, entityId: draft.entityId,
          revision: draft.actual.revision, libraryRevision: draft.actual.libraryRevision, patch: { type: 'rename', name: draft.name }, requestId: draft.requestId }, { signal });
        if (signal.aborted || draft !== state.displayDraft) throw new DOMException('Cancelled', 'AbortError');
        draft.preview = result; draft.error = ''; draft.status = 'preview'; draft.summary = `${result.name} → ${result.proposedName}`;
      } else {
        draft.application ??= { target: draft.target, operationId: crypto.randomUUID(), previewId: draft.preview.previewId, revision: draft.preview.revision, confirmed: true };
        draft.status = 'sending';
        const result = await transport.editDisplay(draft.application, { signal });
        if (!result.committed) throw new CompanionError('RESULT_UNCONFIRMED');
        draft.status = 'complete'; draft.error = ''; state.catalog.page = null; announce('手表已确认显示信息修改。');
      }
    } catch (error) { draft.status = error.code === 'RESULT_UNCONFIRMED' ? 'uncertain' : 'draft'; draft.error = errorMessage(error); throw error; }
  }).then(() => { if (draft === state.displayDraft && draft.status !== 'complete' && allowed('write_display_metadata') && !busy()) showDisplayDraft(); });
}

function refreshDisplayDraft(draft) {
  if (busy() || draft.status === 'uncertain' || draft !== state.displayDraft || !allowed('write_display_metadata')) return;
  closeDialog();
  return run(async signal => {
    const actual = await transport.readDisplay({ target: draft.target, kind: draft.kind, entityId: draft.entityId }, { signal });
    if (signal.aborted || draft !== state.displayDraft) throw new DOMException('Cancelled', 'AbortError');
    draft.actual = actual; draft.preview = null; draft.application = null; draft.requestId = crypto.randomUUID(); draft.status = 'draft'; draft.error = '';
  }).then(() => { if (draft === state.displayDraft && allowed('write_display_metadata') && !busy()) showDisplayDraft(); });
}

function chooseFiles() {
  if (busy()) return;
  if (!transport.configured) return localEntryInformation();
  fileInput?.remove();
  fileInput = e('input', { type: 'file', accept: 'audio/*,.mp3,.flac,.m4a,.aac,.ogg,.opus,.wav,.ape,.dsf,.dff', multiple: true, hidden: true, onchange: event => {
    const files = [...(event.target.files ?? [])];
    if (files.length + state.tasks.length > 32) { state.error = '本次队列最多保留 32 个文件，请先移除已结束项。'; render(); return; }
    for (const file of files) {
      if (file.size < 1 || file.size > 1024 ** 3) { state.error = '请选择非空且不超过 1 GB 的文件。'; continue; }
      state.tasks.push({ id: crypto.randomUUID(), file, name: file.name, size: file.size, status: 'queued', sent: 0, target: null, operationId: crypto.randomUUID() });
    }
    event.target.value = '';
    render();
    announce(`已选择 ${files.length} 个文件，尚未发送。`);
  } });
  document.body.append(fileInput);
  fileInput.click();
}

function renderTransfer() {
  const queued = state.tasks.filter(task => task.status === 'queued').length;
  return [
    e('button', { type: 'button', className: 'dropzone', onclick: chooseFiles, disabled: busy() || !transport.configured }, icon('upload', 35), e('strong', {}, '选择音频文件'), e('span', {}, transport.configured ? '文件保留在当前页面，轻点“发送”后才上传。' : '界面预览不打开文件选择器。'), e('span', {}, '手表根据实际文件格式、空间和校验结果决定是否入库。')),
    e('div', { className: 'stats' }, [['本次文件', state.tasks.length], ['已确认入库', state.tasks.filter(task => task.status === 'done').length], ['等待发送', queued]].map(([label, value]) => e('div', { className: 'stat' }, e('strong', {}, value), e('span', {}, label)))),
    button('发送到当前手表', sendFilesDialog, { primary: true, className: 'block', glyph: 'upload', disabled: busy() || !allowed('upload_audio') || queued === 0 }),
    section('传输队列', button('移除已结束项', () => { state.tasks = state.tasks.filter(task => task.status !== 'done'); render(); }, { className: 'compact', disabled: busy() })),
    state.tasks.length ? card(state.tasks.map(transferTask)) : empty('队列是空的', '选择所需文件，核对目标后一次发送一个。', 'upload'),
    note('本页面不保存音频副本。刷新或关闭页面后，需要重新选择尚未完成的文件。'),
  ];
}

function transferTask(task) {
  const unknown = task.status === 'uncertain';
  const queryable = transport.canQueryUpload?.(task.operationId) === true;
  const archivable = transport.canArchiveResult?.(task.operationId, 'audio') === true;
  return e('div', { className: 'task' },
    e('div', { className: 'task-title' }, icon(task.status === 'done' ? 'check' : 'music', 20), e('strong', {}, task.name),
      e('button', { type: 'button', 'aria-label': unknown ? `核对并关闭 ${task.name} 的本页记录` : `移除 ${task.name}`,
        disabled: busy() || unknown && !archivable, onclick: () => {
          if (unknown) closeUnknownRecord('audio', task);
          else { state.tasks = state.tasks.filter(item => item !== task); render(); }
        } }, icon('close', 18))),
    e('span', { className: 'row-subtitle' }, `${bytes(task.size)} · ${{ queued: '等待发送', uploading: '正在发送', done: '手表已确认入库', failed: '未完成', cancelled: '已取消', uncertain: '结果尚未确认' }[task.status]}`),
    task.status === 'uploading' && e('progress', { max: task.size || 1, value: task.sent, 'data-progress-id': task.id, 'aria-label': `${task.name} 的传输进度` }),
    task.error && e('p', { className: 'footnote' }, task.error),
    ['failed', 'cancelled'].includes(task.status) && task.file && button('用原文件重试', () => { task.status = 'queued'; task.sent = 0; task.error = ''; render(); }, { className: 'compact', disabled: busy() || transport.needsRecovery }),
    unknown && button('查询原传输结果', () => queryUploadReceipt(task), { className: 'compact', disabled: busy() || !queryable }),
    unknown && !queryable && note('原连接已结束或不可查询，请在手表上核对原传输结果。'));
}

function sendFilesDialog() {
  if (!allowed('upload_audio') || busy()) return;
  const target = state.session.target;
  const files = state.tasks.filter(task => task.status === 'queued');
  showDialog('核对传输目标', `向“${state.session.label || '当前手表'}”发送 ${files.length} 个文件。`, e('p', { className: 'peer-id' }, target),
    e('div', { className: 'button-row' }, button('取消', closeDialog), button('发送', () => {
      if (!allowed('upload_audio') || state.session.target !== target) return;
      closeDialog();
      run(async signal => {
        for (const task of files) {
          if (signal.aborted) throw new DOMException('Cancelled', 'AbortError');
          if (transport.needsRecovery) throw new CompanionError('RECOVERY_REQUIRED');
          if (!allowed('upload_audio') || state.session.target !== target) throw new CompanionError('WRONG_TARGET');
          if (task.target != null && task.target !== target) throw new CompanionError('WRONG_TARGET');
          task.target = target;
          task.status = 'uploading';
          render();
          try {
            const receipt = await transport.upload(task.file, { target, operationId: task.operationId, signal, onProgress: sent => { if (Number.isFinite(sent) && sent >= task.sent && sent <= task.size) { task.sent = sent; const progress = document.querySelector(`[data-progress-id="${task.id}"]`); if (progress) progress.value = sent; } } });
            if (!receipt?.committed) throw new CompanionError('INTEGRITY_FAILED');
            task.status = 'done';
            task.sent = task.size;
            task.file = null;
          } catch (error) { task.status = error.code === 'RESULT_UNCONFIRMED' ? 'uncertain' : error.code === 'RECOVERY_REQUIRED' ? 'failed' : signal.aborted ? 'cancelled' : 'failed'; task.error = errorMessage(error); throw error; }
        }
        announce('手表已确认本次传输。');
      });
    }, { primary: true })));
}

function queryUploadReceipt(task) {
  if (busy() || !state.session || task.target !== state.session.target || task.status !== 'uncertain' || !transport.canQueryUpload?.(task.operationId)) return;
  return run(async signal => {
    const result = await transport.readUploadReceipt(task.operationId, { signal });
    if (!result.committed) throw new CompanionError('RESULT_UNCONFIRMED');
    task.status = 'done'; task.sent = task.size; task.file = null; task.error = '';
    announce('原传输已确认入库，请关闭此会话完成清理。');
  });
}

function renderTheme() {
  const theme = state.theme;
  const previewTheme = state.themePreview;
  const preview = e('div', { className: 'theme-preview', 'aria-label': '本地主题预览' }, icon('music', 37), e('strong', {}, previewTheme.name || '主题预览'), e('span', {}, '本地草稿'));
  preview.style.setProperty('background', previewTheme.colors.background);
  preview.style.setProperty('color', previewTheme.colors.textPrimary);
  const colorFields = e('div', { className: 'color-fields' }, colorTokens.map(([id, title]) => field(title, theme.colors[id], value => { theme.colors[id] = value; }, { maxlength: 7, pattern: '#[0-9a-fA-F]{6}', spellcheck: false })));
  return [preview, section('主题草稿'), card(field('主题名称', theme.name, value => { theme.name = value; }, { maxlength: 160 }), field('作者', theme.author, value => { theme.author = value; }, { maxlength: 160 })),
    section('来源说明'), card(field('许可名称', theme.license.name, value => { theme.license.name = value; }, { maxlength: 512 }), field('许可说明', theme.license.text, value => { theme.license.text = value; }, { maxlength: 16 * 1024 })),
    section('配色'), card(colorFields), note('颜色使用 #RRGGBB 格式。手表重新校验对比度、主题内容和资源，确认后才应用。'),
    button('更新本地预览', () => { if (!validTheme()) return; state.themePreview = structuredClone(theme); render(); }, { className: 'block', disabled: busy() }),
    button('发送主题草稿', themeDialog, { primary: true, className: 'block', glyph: 'upload', disabled: busy() || !allowed('upload_theme') || state.themeTransfer?.status === 'uncertain' || transport.needsRecovery }),
    state.themeTransfer && themeTransferCard(),
    note('尚未发送的草稿只留在当前页面。发送成功表示手表收到草稿，应用结果以手表确认后的实际状态为准。'),
  ];
}

function validTheme() {
  try { themeManifest(state.theme, '00000000-0000-0000-0000-000000000000'); return true; }
  catch (error) { state.error = errorMessage(error); render(); return false; }
}

function themeDialog() {
  if (!validTheme() || !allowed('upload_theme')) return;
  const target = state.session.target;
  const draft = structuredClone(state.theme);
  showDialog('核对主题草稿', `向“${state.session.label || '当前手表'}”发送“${draft.name}”。`,
    note('手表上的现有主题保持，直到在那里完成确认。'), e('div', { className: 'button-row' }, button('取消', closeDialog), button('发送草稿', () => {
      if (!allowed('upload_theme') || state.session.target !== target || transport.needsRecovery || state.themeTransfer?.status === 'uncertain') return;
      closeDialog();
      state.themeTransfer = { target, draft, operationId: crypto.randomUUID(), status: 'queued', error: '' };
      sendTheme(state.themeTransfer);
    }, { primary: true })));
}

function themeTransferCard() {
  const task = state.themeTransfer;
  return card(row({ glyph: task.status === 'done' ? 'check' : 'palette', title: task.draft.name,
    subtitle: { queued: '尚未发送', uploading: '正在发送', done: '已收到草稿，等待手表确认', failed: '未完成', uncertain: '结果尚未确认' }[task.status] }),
    task.error && note(task.error), task.status === 'uncertain' && button('查询原主题收据', queryThemeReceipt, { disabled: busy() || !transport.canQueryUpload?.(task.operationId) }),
    task.status === 'uncertain' && !transport.canQueryUpload?.(task.operationId) && note('原连接已结束或不可查询，请在手表上核对是否收到草稿。'),
    task.status === 'uncertain' && transport.canArchiveResult?.(task.operationId, 'theme') && button('核对并关闭本页记录', () => closeUnknownRecord('theme', task), { disabled: busy() }),
    ['failed', 'queued'].includes(task.status) && button('用原草稿重试', () => sendTheme(task), { disabled: busy() || !allowed('upload_theme') || transport.needsRecovery }),
    task.status === 'done' && button('关闭接收记录', () => { state.themeTransfer = null; render(); }, { disabled: busy() }));
}

function sendTheme(task) {
  if (busy() || task !== state.themeTransfer || !allowed('upload_theme') || task.target !== state.session.target || transport.needsRecovery) return;
  return run(async signal => {
    task.status = 'uploading'; task.error = '';
    try {
      const result = await transport.uploadTheme(task.draft, { target: task.target, operationId: task.operationId, signal });
      if (!result.committed || !result.awaitingConfirmation) throw new CompanionError('RESULT_UNCONFIRMED');
      task.status = 'done'; announce('主题草稿已送达，等待手表确认。');
    } catch (error) { task.status = error.code === 'RESULT_UNCONFIRMED' ? 'uncertain' : 'failed'; task.error = errorMessage(error); throw error; }
  });
}

function queryThemeReceipt() {
  const task = state.themeTransfer;
  if (!task || task.status !== 'uncertain' || busy() || !transport.canQueryUpload?.(task.operationId) || task.target !== state.session?.target) return;
  return run(async signal => {
    const result = await transport.readUploadReceipt(task.operationId, { signal });
    if (!result.committed || !result.awaitingConfirmation) throw new CompanionError('RESULT_UNCONFIRMED');
    task.status = 'done'; task.error = ''; announce('已确认收到原主题草稿，请在手表上核对应用。');
  });
}

function showDialog(title, description, ...children) {
  closeDialog();
  dialog = e('dialog', { 'aria-labelledby': 'dialog-heading', onclose: event => {
    const closed = event.currentTarget;
    closed.remove();
    if (dialog === closed) dialog = null;
  } },
    e('button', { type: 'button', className: 'dialog-close', 'aria-label': '关闭', onclick: closeDialog }, icon('close', 20)),
    e('h2', { id: 'dialog-heading' }, title), description && e('p', {}, description), children);
  document.body.append(dialog);
  dialog.showModal();
}
function closeDialog() { const current = dialog; dialog = null; if (current) { current.close(); current.remove(); } }

window.addEventListener('pagehide', () => {
  closeDialog();
  fileInput?.remove();
  fileInput = null;
  state.tasks = [];
  state.operation?.controller.abort();
  if (state.expiry) clearTimeout(state.expiry);
  state.session = null;
  state.form.code = '';
  state.pendingPeer = null;
  state.catalog.page = null;
  state.catalog.parent = null;
  state.catalog.cursors = [];
  state.playlistDraft = null; state.displayDraft = null; state.themeTransfer = null;
  transport.disconnect().catch(() => {});
});
window.addEventListener('pageshow', event => { if (event.persisted) render(); });
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState !== 'hidden') return;
  state.operation?.controller.abort();
  state.session = null; state.phase = 'disconnected'; state.pendingPeer = null;
  state.form.code = ''; state.catalog.page = null; state.catalog.parent = null; state.catalog.cursors = [];
  retainUnknownDrafts();
  if (state.expiry) clearTimeout(state.expiry);
  state.expiry = null;
  transport.disconnect().catch(() => { state.error = errorMessage(new CompanionError('RECOVERY_REQUIRED')); });
});

render();
