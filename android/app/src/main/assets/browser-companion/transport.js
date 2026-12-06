import { BrowserClient, localRuntime } from './browser-client.js';
export { WireError as CompanionError, themeManifest, sameRevision, validateThemeIcon } from './browser-client.js';

export const permissions = Object.freeze([
  { id: 'read_library', name: '读取曲库', detail: '查看歌曲、专辑、艺人和歌单' },
  { id: 'upload_audio', name: '上传音频', detail: '发送明确选择的音频文件' },
  { id: 'write_playlists', name: '管理歌单', detail: '创建、编辑和删除歌单关系' },
  { id: 'write_display_metadata', name: '编辑显示信息', detail: '管理专辑、艺人显示别名' },
  { id: 'upload_theme', name: '上传主题', detail: '发送主题草稿，等待手表确认' },
]);

/** The UI receives a reviewed browser transport; it never invents an authenticated peer. */
export class DisconnectedTransport {
  get configured() { return false; }
  async connect() { throw new Error('TRANSPORT_UNAVAILABLE'); }
  async disconnect() {}
}

export function createTransport() { return localRuntime() ? new BrowserClient() : new DisconnectedTransport(); }
