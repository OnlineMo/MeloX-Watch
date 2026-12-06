import type { TimedLine } from "../data/lyrics";

/** 本地曲目在库中的可用状态（F-011 / F-050：坏标签、撤权、缺失、正常分开）。 */
export type TrackStatus = "ok" | "missing" | "revoked" | "badTag";
export type SourceKind = "directory" | "files" | "media" | "transfer";
export type SourceMode = "handle" | "copy";
export type ScanStatus = "idle" | "scanning" | "complete" | "partial" | "canceled" | "failed";
export type LyricKind = "lrc" | "manual" | "embedded" | "online";

/** 授权来源：目录（持久读取权）/ 单文件或副本（保留副本）/ 媒体库（模拟）/ 无线接收。 */
export interface LocalSource {
  id: string;
  kind: SourceKind;
  mode: SourceMode;
  name: string;
  /** 目录来源才有：IndexedDB 中保存的 FileSystemDirectoryHandle 键 */
  handleKey?: string;
  /** 持久授权；浏览器里等价于 handle 仍可读 */
  persistent: boolean;
  granted: boolean;
  createdAt: number;
  lastScanAt: number | null;
  /** 扫描代次：旧代次回调不得覆盖新结果（F-008 / F-010） */
  gen: number;
  status: ScanStatus;
  scanned: number;
  failed: number;
  added: number;
  updated: number;
  removed: number;
  /** 本代次提交的逻辑身份（TrackKey） */
  trackKeys: string[];
  note?: string;
}

export interface LocalLyric {
  kind: LyricKind;
  /** 同目录 LRC / 手选文件路径 */
  path?: string;
  lines: TimedLine[];
  /** 只有行时间时为 true：逐行高亮，不假装有字时间 */
  lineOnly: boolean;
  /** 带符号偏移（秒），正值延后；媒体时间 − 偏移（F-041） */
  offset: number;
  updatedAt: number;
}

/** 本地曲目：TrackKey 是逻辑身份，locationId 是访问位置（可多来源）。 */
export interface LocalTrack {
  key: string;
  title: string;
  artist: string;
  album: string;
  albumArtist: string;
  no?: number;
  disc?: number;
  year?: string;
  genre?: string;
  dur: number;
  size: number;
  mtime: number;
  ext: string;
  mime: string;
  /** 展示用相对路径 */
  path: string;
  folder: string;
  sourceId: string;
  locationId: string;
  fingerprint: string;
  firstAddedAt: number;
  addedAt: number;
  tagVersion: number;
  /** 标签是否成功读取（坏标签单独记录，不影响音频） */
  tagged: boolean;
  status: TrackStatus;
  statusNote?: string;
  /** 来源内的实体句柄键（目录来源）或副本键（copy） */
  entityKey: string;
  coverId?: string;
  coverUrl?: string;
  /** 封面派生色（从音频文件夹名稳定生成，用于模糊背景与霓虹） */
  tint?: string;
  hasEmbeddedLyrics?: boolean;
  lyrics?: LocalLyric;
  playCount: number;
  lastPlayedAt?: number;
  /** 用户显示名修正（F-126），不写回标签 */
  alias?: string;
}

export interface ScanRules {
  /** F-089 短音频：严格小于阈值才过滤；等于阈值纳入 */
  shortAudio: boolean;
  shortThreshold: number;
  /** F-091 封面来源：system 缩略图 / app 受控提取 */
  coverRefresh: "system" | "app";
  /** F-090 排除目录（相对路径精确匹配 / 前缀子树） */
  excludedFolders: string[];
  excludedFiles: string[];
  version: number;
}

export type PlaylistKind = "manual" | "folder" | "smart";

export interface LocalPlaylist {
  id: string;
  title: string;
  kind: PlaylistKind;
  desc: string;
  trackKeys: string[];
  createdAt: number;
  updatedAt: number;
  rev: number;
  /** 文件夹歌单绑定 */
  sourceId?: string;
  folderPath?: string;
  /** 关键词歌单 */
  keyword?: string;
  autoSync: boolean;
}

export interface EQBands {
  on: boolean;
  preset: string;
  bands: number[]; // 60 / 230 / 910 / 3600 / 14000 Hz，单位 dB
}

export interface LocalSettings {
  /** F-030 恢复播放位置 */
  restorePos: boolean;
  /** F-030 每 5 秒及暂停/seek/切歌保存 */
  saveInterval: number;
  /** F-080 单曲次数限制 */
  limitOn: boolean;
  limitCount: number;
  /** F-059 无缝播放（Web 端为有界预载，非严格样本级） */
  gapless: boolean;
  /** F-078 后端：受控 WebAudio PCM 链 / 系统直通 */
  backend: "chain" | "direct";
  /** F-056 速度 */
  speed: number;
  preservePitch: boolean;
  eq: EQBands;
  /** F-058 ReplayGain */
  gainMode: "off" | "track" | "album";
  preamp: number;
  /** F-077 左右增益（-100…100，0 为居中） */
  balance: number;
  /** F-076 音量上限 */
  volLimitOn: boolean;
  volLimit: number;
  /** F-123 峰值限幅 */
  limiter: boolean;
  /** F-105 播放页隐藏成对括号后缀 */
  stripSuffix: boolean;
  /** F-103 歌词页保持亮屏 */
  keepAwake: boolean;
  /** F-117 语言：仅界面文案，不改歌曲 */
  lang: "zh" | "en";
  /** F-101 主页面进度显示 */
  showProgress: boolean;
}

export interface StatsDetail {
  key: string;
  at: number;
  sec: number;
}

export interface LocalStats {
  seconds: number;
  sessions: number;
  byDay: Record<string, number>;
  detail: StatsDetail[];
  lastAt: number;
  /** 播放次数记录规则版本 */
  ruleVersion: number;
}

export interface ScanProgress {
  sourceId: string;
  gen: number;
  phase: "enumerate" | "parse" | "commit" | "done" | "canceled" | "failed";
  total: number;
  processed: number;
  failed: number;
  added: number;
  updated: number;
  current: string;
  startedAt: number;
  note?: string;
}

export interface LocalState {
  sources: LocalSource[];
  tracks: Record<string, LocalTrack>;
  playlists: LocalPlaylist[];
  rules: ScanRules;
  settings: LocalSettings;
  stats: LocalStats;
  history: string[];
  favorites: string[];
  scan: ScanProgress | null;
  notice: { id: number; text: string } | null;
  transfer: { open: boolean; code: string; startedAt: number; minutes: number; received: number } | null;
}

/** 无法播放时的原因码（F-036 分开处理） */
export type PlayError = "missing" | "revoked" | "unsupported" | "noauth";
