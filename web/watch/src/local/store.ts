import { TRACKS as ALL_TRACKS, type Track } from "../data/catalog";
import type { TimedLine, Token } from "../data/lyrics";
import { parseLrc } from "./lrc";
import { lyricsToLrc, renderWav, writeFile } from "./sandbox";
import { readTags, readTags as readTagsFn, writeTagsTo, type Tags } from "./tags";
import { db } from "./db";
import type { LocalLyric, LocalPlaylist, LocalSettings, LocalSource, LocalState, LocalTrack, PlayError, ScanProgress, SourceKind, SourceMode, TrackStatus } from "./types";

/** 
 * 目录条目枚举（已进入规范，TS 5.9 的 lib.dom 仍未收录 ";
 */
type AsyncDir = FileSystemDirectoryHandle & { entries(): AsyncIterableIterator<[string, FileSystemHandle]> };

// ───────────────────────── store 骨架 ─────────────────────────

type Listener = () => void;

const KEY = "mx-local-v1";
const listeners = new Set<Listener>();
let timer = 0;

export const DEFAULT_RULES = {
  shortAudio: false,
  shortThreshold: 60,
  coverRefresh: "system" as const,
  excludedFolders: ["Android/data/cache", "MeloX演示音乐/Android/data/cache"],
  excludedFiles: [] as string[],
  version: 1,
};

export const DEFAULT_SETTINGS = {
  restorePos: true,
  saveInterval: 5,
  limitOn: false,
  limitCount: 2,
  gapless: true,
  backend: "chain" as const,
  speed: 1,
  preservePitch: true,
  eq: { on: false, preset: "平直", bands: [0, 0, 0, 0, 0] },
  gainMode: "off" as const,
  preamp: 0,
  balance: 0,
  volLimitOn: false,
  volLimit: 0.9,
  limiter: false,
  stripSuffix: false,
  keepAwake: false,
  lang: "zh" as const,
  showProgress: true,
};

export const EQ_PRESETS: Record<string, number[]> = {
  平直: [0, 0, 0, 0, 0],
  流行: [2, 4, 2, 0, 1],
  摇滚: [5, 2, -1, 2, 4],
  爵士: [-2, 1, 2, 1, -1],
  人声: [-3, 1, 4, 3, 0],
  低音: [6, 3, 0, -1, -2],
};

function emptyState(): LocalState {
  return {
    sources: [],
    tracks: {},
    playlists: [],
    rules: DEFAULT_RULES,
    settings: DEFAULT_SETTINGS,
    stats: { seconds: 0, sessions: 0, byDay: {}, detail: [], lastAt: 0, ruleVersion: 1 },
    history: [],
    favorites: [],
    scan: null,
    notice: null,
    transfer: null,
  };
}

let state: LocalState = emptyState();

// ── 与在线播放器一致的队列（曲目落盘后接管发声，见 audio.ts / store.ts 桥接） ──
export interface QPatch {
  queue?: string[];
  index?: number;
  playing?: boolean;
  dur?: number;
  pos?: number;
}
type QueueListener = (p: QPatch) => void;
const queueListeners = new Set<QueueListener>();
export const queueHub = {
  emit(p: QPatch) {
    queueListeners.forEach((l) => l(p));
  },
  subscribe(l: QueueListener) {
    queueListeners.add(l);
    return () => {
      queueListeners.delete(l);
    };
  },
};

// ── 快照缓存：useStore(selector) 必须拿到稳定引用 ──
type Sel<T> = (s: LocalStore) => T;

class LocalStore {
  readonly state: LocalState;
  /** 每次提交 +1；上层（catalog 适配层）用它缓存派生对象，保证引用稳定。 */
  rev = 0;
  private snapCache = new Map<Sel<unknown>, { state: LocalState; value: unknown }>();

  constructor(s: LocalState) {
    this.state = s;
  }

  read<T>(sel: Sel<T>): T {
    const hit = this.snapCache.get(sel as Sel<unknown>);
    if (hit && hit.state === this.state) return hit.value as T;
    const value = sel(this);
    this.snapCache.set(sel as Sel<unknown>, { state: this.state, value: value as unknown });
    return value;
  }

  src = (id: string | null | undefined) => (id ? this.state.sources.find((s) => s.id === id) : undefined);
  /** 本地歌词时间轴（已按 offset 修正），供 catalog 适配层使用。 */
  lyricsOf(key: string): TimedLine[] | null {
    const t = this.state.tracks[key];
    if (!t?.lyrics) return null;
    const off = t.lyrics.offset;
    if (!off) return t.lyrics.lines;
    return t.lyrics.lines.map((ln) => ({
      ...ln,
      start: Math.max(0, ln.start - off),
      end: Math.max(0.1, ln.end - off),
      tokens: ln.tokens.map((tk: Token) => ({ ...tk, s: Math.max(0, tk.s - off), e: Math.max(0, tk.e - off) })),
    }));
  }
  track = (key: string | null | undefined) => (key ? this.state.tracks[key] : undefined);
  get tracks() {
    return Object.values(this.state.tracks);
  }
  get playlists() {
    return this.state.playlists;
  }
  get sources() {
    return this.state.sources;
  }
  get settings() {
    return this.state.settings;
  }
  get rules() {
    return this.state.rules;
  }
  get stats() {
    return this.state.stats;
  }
  get scan() {
    return this.state.scan;
  }
}

export const store = new LocalStore(state);

function commit(next: LocalState) {
  state = next;
  const s = store as unknown as { state: LocalState; rev: number };
  s.state = next;
  s.rev += 1;
  window.clearTimeout(timer);
  timer = window.setTimeout(persist, 200);
  listeners.forEach((l) => l());
}

function commitPatch(patch: Partial<LocalState>) {
  commit({ ...state, ...patch });
}

const subscribe = (l: Listener) => {
  listeners.add(l);
  return () => {
    listeners.delete(l);
  };
};

export function useLocal<T>(sel: Sel<T>): T {
  return useSyncExternalStoreShim(subscribe, () => store.read(sel));
}

/** 极简 useSyncExternalStore 包装（避免在这里直接依赖 react 版本细节）。 */
import { useSyncExternalStore } from "react";
function useSyncExternalStoreShim<T>(s: (l: Listener) => () => void, g: () => T): T {
  return useSyncExternalStore(s, g);
}

// ── 持久化：曲库/歌单/设置写入 localStorage；授权句柄与副本写入 IndexedDB ──
// 双槽 + 递增代次 + 摘要：写入是“新槽提交”，读取时校验摘要并取代次最大者，
// 半写/旧 schema/损坏的设置不会覆盖上一个可解释的快照。
const SNAPSHOT_V = 3;

function summarize(obj: string) {
  // FNV-1a 32 位摘要：只用于发现截断/半写，不是安全校验
  let h = 0x811c9dc5;
  for (let i = 0; i < obj.length; i++) {
    h ^= obj.charCodeAt(i);
    h = Math.imul(h, 0x01000193) >>> 0;
  }
  return h.toString(16);
}

function persist() {
  try {
    const { sources, tracks, playlists, rules, settings, stats, history, favorites } = state;
    const body = JSON.stringify({
      v: SNAPSHOT_V,
      ts: Date.now(),
      sources: sources.map((s) => ({ ...s, trackKeys: [] })),
      tracks,
      playlists,
      rules,
      settings,
      stats,
      history,
      favorites,
    });
    const gen = (Number(localStorage.getItem(`${KEY}:gen`)) || 0) + 1;
    const slot = `${KEY}:${gen % 2 ? "a" : "b"}`;
    localStorage.setItem(slot, JSON.stringify({ gen, sum: summarize(body), body }));
    localStorage.setItem(`${KEY}:gen`, String(gen));
  } catch {
    /* 存储不可用 */
  }
}

/** 读取两个槽中校验通过、代次最大的快照。 */
function loadSnapshot(): string | null {
  const rawOld = localStorage.getItem(KEY);
  let best: { gen: number; body: string } | null = null;
  for (const slot of [`${KEY}:a`, `${KEY}:b`]) {
    try {
      const p = JSON.parse(localStorage.getItem(slot) || "null");
      if (!p || typeof p.body !== "string" || p.sum !== summarize(p.body)) continue;
      if (!best || p.gen > best.gen) best = { gen: p.gen, body: p.body };
    } catch {
      /* 槽损坏：忽略，继续用另一槽 */
    }
  }
  if (best) return best.body;
  return rawOld; // 兼容旧版本
}

function hydrate(raw: string | null): LocalState {
  const base = emptyState();
  if (!raw) return base;
  try {
    const p = JSON.parse(raw);
    if (!p || (p.v !== 2 && p.v !== 3)) return base;
    return {
      ...base,
      sources: Array.isArray(p.sources) ? (p.sources as LocalSource[]).map((s) => ({ ...s, trackKeys: [] })) : [],
      tracks: p.tracks && typeof p.tracks === "object" ? (p.tracks as Record<string, LocalTrack>) : {},
      playlists: Array.isArray(p.playlists) ? (p.playlists as LocalPlaylist[]) : [],
      rules: { ...DEFAULT_RULES, ...(p.rules ?? {}) },
      settings: { ...DEFAULT_SETTINGS, ...(p.settings ?? {}), eq: { ...DEFAULT_SETTINGS.eq, ...(p.settings?.eq ?? {}) } },
      stats: { ...base.stats, ...(p.stats ?? {}) },
      history: Array.isArray(p.history) ? p.history.slice(0, 20) : [],
      favorites: Array.isArray(p.favorites) ? p.favorites : [],
    };
  } catch {
    return base;
  }
}

// ───────────────────────── 工具 ─────────────────────────

let uidN = 0;
export const uid = (p: string) => `${p}-${Date.now().toString(36).slice(-4)}${(uidN++).toString(36)}`;

export const AUDIO_EXT = ["mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "webm", "mp4", "ape", "dsf", "dff"];
const MIME: Record<string, string> = {
  mp3: "audio/mpeg",
  m4a: "audio/mp4",
  aac: "audio/aac",
  flac: "audio/flac",
  wav: "audio/wav",
  ogg: "audio/ogg",
  oga: "audio/ogg",
  opus: "audio/opus",
  webm: "audio/webm",
  mp4: "audio/mp4",
  ape: "audio/x-ape",
  dsf: "audio/x-dsf",
  dff: "audio/x-dff",
};
const extOf = (name: string) => (name.includes(".") ? name.slice(name.lastIndexOf(".") + 1).toLowerCase() : "");

/** 稳定派生色：同一张专辑文件夹总是同一颜色（与歌曲数量、扫描顺序无关）。 */
export function tintOf(seed: string): string {
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) % 360;
  return `hsl(${h}, 58%, 46%)`;
}

const naturalCmp = (a: string, b: string) =>
  a.localeCompare(b, "zh-Hans-CN", { numeric: true, sensitivity: "base" });

/** 浏览器支持的编码子集：FLAC/APE/DSD 等明确标为不支持，不虚构播放能力（F-055）。 */
export function supportedExt(ext: string): boolean {
  const a = document.createElement("audio");
  if (ext === "ape" || ext === "dsf" || ext === "dff") return false;
  const mime = MIME[ext];
  if (mime) return a.canPlayType(mime) !== "";
  return ["mp3", "wav", "m4a", "aac", "ogg", "opus", "webm"].includes(ext);
}

export const isExcluded = (rules: LocalState["rules"], relPath: string) => {
  const p = relPath.replace(/\\/g, "/");
  for (const f of rules.excludedFiles) if (p === f || p.endsWith(`/${f}`)) return true;
  for (const d of rules.excludedFolders) {
    const dd = d.replace(/\/+$/, "");
    if (p === dd || p.startsWith(`${dd}/`)) return true;
  }
  return false;
};

function ymd(t: number) {
  const d = new Date(t);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}
function hour(t: number) {
  return new Date(t).getHours();
}

const TZ = Intl.DateTimeFormat().resolvedOptions().timeZone || "local";

// ───────────────────────── 身份与位置 ─────────────────────────

const locId = (sourceId: string, entityKey: string) => `${sourceId}::${entityKey}`;

/** TrackKey：稳定逻辑身份（来源 + 相对路径 + 指纹）。移动/撤权不改变收藏与歌单引用。 */
const trackKeyOf = (sourceId: string, rel: string, fp: string) => `${sourceId}|${rel.toLowerCase()}|${fp}`;

async function getSourceHandle(src: LocalSource): Promise<FileSystemDirectoryHandle | null> {
  if (!src.handleKey) return null;
  const h = await db.get<FileSystemDirectoryHandle>(src.handleKey);
  return h ?? null;
}

/** 从目录句柄读一个文件，用于播放或读 LRC。 */
async function fileFromSource(src: LocalSource, entityKey: string): Promise<Blob | null> {
  const h = await db.get<Blob>(`copy:${src.id}:${entityKey}`);
  if (h) return h;
  const root = await getSourceHandle(src);
  if (!root) return null;
  const parts = entityKey.split("/");
  let dir: FileSystemDirectoryHandle = root;
  try {
    for (const p of parts.slice(0, -1)) dir = await dir.getDirectoryHandle(p);
    const fh = await dir.getFileHandle(parts[parts.length - 1]);
    return await fh.getFile();
  } catch {
    return null;
  }
}

// ───────────────────────── 模拟 MediaStore（会话内） ─────────────────────────

interface MediaEntry {
  id: string;
  name: string;
  rel: string;
  artist: string;
  album: string;
  dur: number;
  url: string;
  blob: Blob;
  size: number;
  mtime: number;
  absent?: boolean;
}
let mediaLib: MediaEntry[] | null = null;

async function buildMediaLib(tracks: Track[]): Promise<MediaEntry[]> {
  const out: MediaEntry[] = [];
  for (const t of tracks.slice(0, 8)) {
    const blob = renderWav(t, 22);
    out.push({
      id: `media-${t.id}`,
      name: `${t.title}.wav`,
      rel: `Music/${t.albumTitle}/${String(t.no).padStart(2, "0")} ${t.title}.wav`,
      artist: t.artist,
      album: t.albumTitle,
      dur: 22,
      url: "",
      blob,
      size: blob.size,
      mtime: Date.now() - 86400000 * (t.no + 1),
    });
  }
  return out;
}

// ───────────────────────── 扫描引擎（有界并发 2、批 6、代次校验、可取消） ─────────────────────────

const scanTokens = new Map<string, { canceled: boolean; gen: number }>();

export function cancelScan() {
  const cur = state.scan;
  if (!cur) return;
  const tok = scanTokens.get(cur.sourceId);
  if (tok) tok.canceled = true;
  commitPatch({ scan: { ...cur, phase: "canceled", note: "已取消；已提交的批次保留" } });
  window.setTimeout(() => {
    if (state.scan?.phase === "canceled") commitPatch({ scan: null });
  }, 1200);
}

export interface ScannedFile {
  entityKey: string;
  rel: string;
  name: string;
  folder: string;
  blob: Blob;
  size: number;
  mtime: number;
  ext: string;
}

async function collectFiles(root: FileSystemDirectoryHandle): Promise<ScannedFile[]> {
  const out: ScannedFile[] = [];
  const walk = async (dir: FileSystemDirectoryHandle, prefix: string) => {
    for await (const [name, h] of (dir as AsyncDir).entries()) {
      const rel = prefix ? `${prefix}/${name}` : name;
      if (h.kind === "directory") {
        if (isExcluded(state.rules, rel)) continue;
        await walk(h as FileSystemDirectoryHandle, rel);
      } else if (h.kind === "file") {
        const ext = extOf(name);
        if (!AUDIO_EXT.includes(ext)) continue;
        if (isExcluded(state.rules, rel)) continue;
        try {
          const f = await (h as FileSystemFileHandle).getFile();
          out.push({ entityKey: rel, rel, name, folder: prefix, blob: f, size: f.size, mtime: f.lastModified, ext });
        } catch {
          /* 读不到：稍后按“暂不可读”处理 */
        }
      }
    }
  };
  await walk(root, "");
  out.sort((a, b) => naturalCmp(a.rel, b.rel));
  return out;
}

/** 读 LRC：同目录同名（可带 .zh / .orig 后缀），大小写无语义，多个候选时按优先级挑选。 */
async function findLrc(root: FileSystemDirectoryHandle | null, rel: string): Promise<{ path: string; text: string } | null> {
  if (!root) return null;
  const parts = rel.split("/");
  const base = parts[parts.length - 1];
  const stem = base.slice(0, base.lastIndexOf("."));
  const dirName = parts.slice(0, -1);
  try {
    let dir: FileSystemDirectoryHandle = root;
    for (const p of dirName) dir = await dir.getDirectoryHandle(p);
    const names: string[] = [];
    for await (const [name, h] of (dir as AsyncDir).entries()) if (h.kind === "file") names.push(name);
    const lower = (n: string) => n.toLowerCase();
    const wanted = [`${stem}.lrc`, `${stem}.zh.lrc`, `${stem}.orig.lrc`, `${stem}.trans.lrc`, `${stem}.jp.lrc`].map(lower);
    const hits = names.filter((n) => wanted.includes(lower(n)));
    if (!hits.length) return null;
    hits.sort((a, b) => wanted.indexOf(lower(a)) - wanted.indexOf(lower(b)));
    const pick = hits[0];
    const fh = await dir.getFileHandle(pick);
    const f = await fh.getFile();
    if (f.size > 1024 * 1024) return null; // 1 MiB 上限
    const text = await f.text();
    return { path: `${[...dirName, pick].join("/")}`, text };
  } catch {
    return null;
  }
}

function lyricFromLrc(path: string, text: string): LocalLyric | null {
  const p = parseLrc(text);
  if (!p.lines.length) return null;
  return { kind: "lrc", path, lines: p.lines, lineOnly: p.lineOnly, offset: 0, updatedAt: Date.now() };
}

const delay = (ms: number) => new Promise((r) => window.setTimeout(r, ms));

export interface ScanOptions {
  sourceId: string;
  /** 演示用：在扫描过程中插入若干“失败”文件，用来展示如实的分阶段计数 */
  injectFailure?: boolean;
  speed?: number;
}

export async function scan(sourceId: string, opts: ScanOptions = { sourceId }): Promise<void> {
  const src = state.sources.find((s) => s.id === sourceId);
  if (!src) return;
  if (state.scan && state.scan.phase !== "canceled") {
    pushNotice("已有扫描在进行，请先等待或取消");
    return;
  }
  const gen = src.gen + 1;
  const tok = { canceled: false, gen };
  scanTokens.set(sourceId, tok);
  const progress: ScanProgress = {
    sourceId,
    gen,
    phase: "enumerate",
    total: 0,
    processed: 0,
    failed: 0,
    added: 0,
    updated: 0,
    current: "",
    startedAt: Date.now(),
  };
  const putScan = (p: Partial<ScanProgress>) => {
    if (tok.canceled) return;
    commitPatch({ scan: { ...(state.scan ?? progress), ...p } });
  };
  commitPatch({
    scan: progress,
    sources: state.sources.map((s) => (s.id === sourceId ? { ...s, status: "scanning", gen } : s)),
  });

  const fail = async (note: string) => {
    commitPatch({
      scan: { ...(state.scan ?? progress), phase: "failed", note },
      sources: state.sources.map((s) => (s.id === sourceId ? { ...s, status: "failed" } : s)),
    });
    window.setTimeout(() => {
      if (state.scan?.phase === "failed") commitPatch({ scan: null });
    }, 2600);
  };

  // 1) 枚举
  let files: ScannedFile[] = [];
  try {
    if (src.kind === "media") {
      if (!mediaLib) mediaLib = await buildMediaLib(ALL_TRACKS);
      const all = mediaLib.filter((m) => !m.absent);
      files = all.map((m) => ({
        entityKey: m.rel,
        rel: m.rel,
        name: m.name,
        folder: m.rel.split("/").slice(0, -1).join("/"),
        blob: m.blob,
        size: m.size,
        mtime: m.mtime,
        ext: "wav",
      }));
      await delay(260);
    } else if (src.mode === "copy" && src.kind !== "directory") {
      // 副本来源：文件在 IndexedDB 中，键就是 entityKey
      const keys = await db.keys(`copy:${src.id}:`);
      files = [];
      for (const k of keys) {
        const blob = await db.get<Blob>(k);
        if (!blob) continue;
        const name = k.slice(`copy:${src.id}:`.length);
        files.push({ entityKey: name, rel: name, name, folder: "", blob, size: blob.size, mtime: Date.now(), ext: extOf(name) });
      }
    } else {
      const root = await getSourceHandle(src);
      if (!root) {
        await fail("授权已失效：浏览器不再保留该目录的读取权，请重新授权");
        return;
      }
      files = await collectFiles(root);
    }
  } catch (e) {
    await fail(`枚举失败：${(e as Error).message || "未知错误"}`);
    return;
  }
  if (tok.canceled) return;
  putScan({ phase: "parse", total: files.length });

  // 2) 有界解析（并发 2、批 6），每批提交后释放 UI
  const root = src.mode === "handle" && src.kind === "directory" ? await getSourceHandle(src) : null;
  const CONC = 2;
  const BATCH = 6;
  type Done = { file: ScannedFile; dur: number; playable: boolean; error?: string; lrc?: LocalLyric | null; tags?: Tags | null };
  const done: Done[] = [];

  const probe = async (f: ScannedFile): Promise<Done & { tags?: Tags | null }> => {
    const okExt = supportedExt(f.ext);
    if (!okExt) return { file: f, dur: 0, playable: false, error: "当前浏览器不支持该编码", lrc: null, tags: null };
    try {
      const dur = await new Promise<number>((resolve, reject) => {
        const a = document.createElement("audio");
        const url = URL.createObjectURL(f.blob);
        const finish = (d: number) => {
          a.removeEventListener("loadedmetadata", ok);
          a.removeEventListener("error", bad);
          URL.revokeObjectURL(url);
          resolve(d);
        };
        const ok = () => finish(Number.isFinite(a.duration) ? a.duration : 0);
        const bad = () => {
          URL.revokeObjectURL(url);
          reject(new Error("文件无法解码"));
        };
        a.addEventListener("loadedmetadata", ok, { once: true });
        a.addEventListener("error", bad, { once: true });
        a.preload = "metadata";
        a.src = url;
        window.setTimeout(() => finish(a.duration || 0), 6000);
      });
      const lrc = routeHasLrc(src) ? await findLrc(root, f.rel) : null;
      const tags = await readTagsFn(f.blob, f.ext);
      return { file: f, dur, playable: true, lrc: lrc ? lyricFromLrc(lrc.path, lrc.text) : null, tags };
    } catch (e) {
      return { file: f, dur: 0, playable: false, error: (e as Error).message, lrc: null };
    }
  };

  let i = 0;
  let failed = 0;
  while (i < files.length) {
    if (tok.canceled) return;
    const batch = files.slice(i, i + BATCH);
    const results: Done[] = new Array(batch.length);
    let ptr = 0;
    const worker = async () => {
      while (ptr < batch.length && !tok.canceled) {
        const idx = ptr++;
        const f = batch[idx];
        putScan({ current: f.rel });
        results[idx] = await probe(f);
        if (opts.injectFailure && idx === batch.length - 1 && i === 0) {
          results[idx] = { ...results[idx], playable: false, error: "示例：文件暂不可读" };
        }
        await delay(opts.speed ?? 24);
      }
    };
    await Promise.all(Array.from({ length: CONC }, worker));
    if (tok.canceled) return;
    done.push(...results.filter(Boolean));
    failed += results.filter((r) => r && !r.playable).length;
    putScan({ processed: done.length, failed });
    i += BATCH;
    await delay(0);
  }

  // 3) 提交（只在当前代次有效）
  if (tok.canceled) return;
  if (!state.sources.some((s) => s.id === sourceId && s.gen === gen)) return;
  putScan({ phase: "commit", current: "" });
  await delay(60);
  const now = Date.now();
  const tracks = { ...state.tracks };
  const rule = state.rules;
  let added = 0;
  let updated = 0;
  let filtered = 0;
  const keys: string[] = [];
  const prevKeys = new Set(Object.keys(state.tracks).filter((k) => state.tracks[k].sourceId === sourceId));

  for (const d of done) {
    const f = d.file;
    // 短音频（严格小于阈值才过滤，等于阈值保留）
    if (rule.shortAudio && d.playable && d.dur > 0 && d.dur < rule.shortThreshold) {
      filtered++;
      continue;
    }
    const fp = `${Math.round(f.size)}-${Math.round(f.mtime / 1000)}`;
    const key = trackKeyOf(sourceId, f.rel, fp);
    const locationId = locId(sourceId, f.entityKey);
    const stem = f.name.slice(0, f.name.lastIndexOf("."));
    const folderTitle = f.folder ? f.folder.split("/").pop() || f.folder : src.name;
    const known = tracks[key];
    const status: TrackStatus = d.playable ? "ok" : /编码|解码/.test(d.error ?? "") ? "badTag" : "badTag";
    const tg = d.tags ?? null;
    const base: LocalTrack = {
      key,
      // 真实标签优先；没有标签时用文件名（去掉序号），艺人/专辑标注「未知」
      title: known?.alias ? known.title : tg?.title || known?.title || stem.replace(/^\d+\s*/, ""),
      artist: tg?.artist || known?.artist || "未知艺人",
      album: tg?.album || known?.album || folderTitle,
      albumArtist: tg?.albumArtist || tg?.artist || known?.albumArtist || "未知艺人",
      no: Number(tg?.track?.split("/")[0] ?? "") || known?.no || (Number(stem.match(/^(\d+)/)?.[1] ?? 0) || undefined),
      year: tg?.year || known?.year,
      genre: tg?.genre || known?.genre,
      dur: d.playable ? d.dur : known?.dur ?? 0,
      size: f.size,
      mtime: f.mtime,
      ext: f.ext,
      mime: MIME[f.ext] ?? "",
      path: f.rel,
      folder: f.folder,
      sourceId,
      locationId,
      fingerprint: fp,
      firstAddedAt: known?.firstAddedAt ?? now,
      addedAt: now,
      tagVersion: tg ? 2 : 1,
      tagged: !!tg,
      status,
      statusNote: d.error,
      entityKey: f.entityKey,
      coverId: known?.coverId,
      coverUrl: known?.coverUrl,
      tint: known?.tint ?? tintOf(`${src.name}/${f.folder || ""}`),
      lyrics: d.lrc !== undefined ? d.lrc ?? undefined : known?.lyrics,
      playCount: known?.playCount ?? 0,
      lastPlayedAt: known?.lastPlayedAt,
      alias: known?.alias,
    };
    tracks[key] = base;
    keys.push(key);
    if (prevKeys.has(key)) updated++;
    else added++;
  }

  // 只有完整成功才把未见位置标缺失；取消/部分失败保留旧记录（F-008 / F-010）
  for (const k of prevKeys) {
    if (!keys.includes(k) && state.tracks[k]) {
      tracks[k] = { ...state.tracks[k], status: "missing", statusNote: "本次完整扫描未找到（记录保留）" };
    }
  }
  // 过滤掉的不算缺失
  for (const k of Object.keys(tracks)) {
    if (tracks[k].sourceId === sourceId && !keys.includes(k) && !tracks[k].statusNote) {
      tracks[k] = { ...tracks[k], status: "missing", statusNote: "本次扫描未找到" };
    }
  }

  commitPatch({
    tracks,
    sources: state.sources.map((s) =>
      s.id === sourceId
        ? {
            ...s,
            status: "complete",
            lastScanAt: now,
            scanned: done.length,
            failed,
            added,
            updated,
            removed: 0,
            trackKeys: keys,
            note: filtered ? `已按规则过滤 ${filtered} 个短音频` : undefined,
          }
        : s,
    ),
    scan: { ...(state.scan ?? progress), phase: "done", processed: done.length, failed, added, updated, note: filtered ? `过滤 ${filtered} 个短音频` : undefined },
  });
  window.setTimeout(() => {
    if (state.scan?.phase === "done") commitPatch({ scan: null });
  }, 1600);
}

const routeHasLrc = (s: LocalSource) => s.mode === "handle" || s.kind === "directory";

// ───────────────────────── 播放记录：历史与统计（F-019 / F-085） ─────────────────────────

let sessionTrack = "";
/** 由播放器节拍器调用：deltaSec 为本次真实聆听的秒数（暂停/准备不累计）。 */
export function noteListening(key: string, deltaSec: number) {
  if (!key || deltaSec <= 0) return;
  const now = Date.now();
  if (sessionTrack !== key) {
    sessionTrack = key;
    commitPatch({ history: [key, ...state.history.filter((k) => k !== key)].slice(0, 20) });
  }
  const h = hour(now);
  const slot = h < 5 ? "night" : h < 12 ? "morning" : h < 18 ? "afternoon" : "evening";
  const day = `${ymd(now)}@${slot}#${TZ}`;
  const detail = state.stats.detail;
  const last = detail[0];
  let nextDetail = detail;
  if (last && last.key === key && now - last.at < 60000) {
    nextDetail = [{ ...last, sec: last.sec + deltaSec, at: now }, ...detail.slice(1)];
  } else {
    nextDetail = [{ key, at: now, sec: deltaSec }, ...detail].slice(0, 200);
  }
  commitPatch({
    stats: {
      ...state.stats,
      seconds: state.stats.seconds + deltaSec,
      byDay: { ...state.stats.byDay, [day]: (state.stats.byDay[day] ?? 0) + deltaSec },
      detail: nextDetail,
      lastAt: now,
    },
  });
  // 播放次数：有效聆听累计达到 min(30 秒, 曲长 50%) 记一次；seek 不重复计数
  const t = state.tracks[key];
  if (t) {
    const target = Math.min(30, (t.dur || 30) * 0.5) || 30;
    const acc = playAcc.get(key) ?? 0;
    const next = acc + deltaSec;
    playAcc.set(key, next);
    if (acc < target && next >= target) {
      commitPatch({
        tracks: { ...state.tracks, [key]: { ...(state.tracks[key] ?? t), playCount: (state.tracks[key]?.playCount ?? 0) + 1, lastPlayedAt: now } },
      });
    }
  }
}

const playAcc = new Map<string, number>();
export const resetPlayAcc = (key?: string) => (key ? playAcc.delete(key) : playAcc.clear());

// ───────────────────────── 通知 ─────────────────────────

let noticeId = 0;
export function pushNotice(text: string) {
  commitPatch({ notice: { id: ++noticeId, text } });
}

// ───────────────────────── 对外 API ─────────────────────────

export const local = {
  // 来源
  async addDirectory(handle: FileSystemDirectoryHandle) {
    // 键必须先算好再写：两次 Date.now() 可能跨毫秒，导致存的键与记录的键不一致
    const handleKey = `handle:${handle.name}:${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 6)}`;
    const persist = await db.set(handleKey, handle);
    const id = uid("src");
    const src: LocalSource = {
      id,
      kind: "directory",
      mode: "handle",
      name: handle.name,
      handleKey,
      persistent: persist,
      granted: true,
      createdAt: Date.now(),
      lastScanAt: null,
      gen: 0,
      status: "idle",
      scanned: 0,
      failed: 0,
      added: 0,
      updated: 0,
      removed: 0,
      trackKeys: [],
    };
    commitPatch({ sources: [...state.sources, src] });
    return id;
  },
  async addFromHandles(handles: FileSystemDirectoryHandle[], kind: SourceKind = "directory") {
    const ids: string[] = [];
    for (const h of handles) {
      if (state.sources.some((s) => s.name === h.name && s.kind === kind)) continue;
      ids.push(await local.addDirectory(h));
    }
    return ids;
  },
  /** 单个文件：默认可「播放一次」或「保留副本」；保留副本才会入库（F-003 / F-004）。 */
  async addFiles(files: File[], mode: SourceMode) {
    const id = uid("src");
    const src: LocalSource = {
      id,
      kind: "files",
      mode,
      name: files.length === 1 ? files[0].name : `${files.length} 个文件`,
      persistent: mode === "copy",
      granted: true,
      createdAt: Date.now(),
      lastScanAt: null,
      gen: 0,
      status: "idle",
      scanned: 0,
      failed: 0,
      added: 0,
      updated: 0,
      removed: 0,
      trackKeys: [],
    };
    commitPatch({ sources: [...state.sources, src] });
    if (mode === "copy") {
      for (const f of files) await db.set(`copy:${id}:${f.name}`, f);
    }
    return id;
  },
  /** 把 Blob 作为保留副本入库（线上曲目转存、无线接收共用）。 */
  async addCopies(name: string, items: { name: string; blob: Blob; lrc?: string }[], kind: SourceKind = "transfer") {
    const id = uid("src");
    const src: LocalSource = {
      id,
      kind,
      mode: "copy",
      name,
      persistent: true,
      granted: true,
      createdAt: Date.now(),
      lastScanAt: null,
      gen: 0,
      status: "idle",
      scanned: 0,
      failed: 0,
      added: 0,
      updated: 0,
      removed: 0,
      trackKeys: [],
    };
    commitPatch({ sources: [...state.sources, src] });
    for (const it of items) await db.set(`copy:${id}:${it.name}`, it.blob);
    await scan(id);
    // 扫描后把随附 LRC 关联到逻辑身份
    const tracks = { ...state.tracks };
    let touched = false;
    for (const it of items) {
      if (!it.lrc) continue;
      const key = Object.keys(tracks).find((k) => tracks[k].sourceId === id && tracks[k].path === it.name);
      if (!key) continue;
      const ly = lyricFromLrc(it.name.replace(/\.\w+$/, "") + ".lrc", it.lrc);
      if (ly) {
        tracks[key] = { ...tracks[key], lyrics: ly };
        touched = true;
      }
    }
    if (touched) commitPatch({ tracks });
    return id;
  },
  async addDemoLibrary(handle: FileSystemDirectoryHandle) {
    const id = await local.addDirectory(handle);
    await scan(id);
    return id;
  },
  /** 模拟媒体库（Android 手表上的 MediaStore）：不申请任何权限，先说明再授权。 */
  async addMediaStore() {
    const id = uid("src");
    const src: LocalSource = {
      id,
      kind: "media",
      mode: "handle",
      name: "媒体库（模拟）",
      persistent: false,
      granted: true,
      createdAt: Date.now(),
      lastScanAt: null,
      gen: 0,
      status: "idle",
      scanned: 0,
      failed: 0,
      added: 0,
      updated: 0,
      removed: 0,
      trackKeys: [],
    };
    commitPatch({ sources: [...state.sources, src] });
    await scan(id);
    return id;
  },
  async removeSource(id: string, removeRecords: boolean) {
    const src = state.sources.find((s) => s.id === id);
    if (!src) return;
    if (src.handleKey) await db.del(src.handleKey);
    if (removeRecords) {
      const tracks: Record<string, LocalTrack> = {};
      for (const [k, t] of Object.entries(state.tracks)) if (t.sourceId !== id) tracks[k] = t;
      const removed = Object.keys(state.tracks).length - Object.keys(tracks).length;
      const playlists = state.playlists.map((p) => ({ ...p, trackKeys: p.trackKeys.filter((k) => tracks[k]), rev: p.rev + 1 }));
      commitPatch({ tracks, playlists, sources: state.sources.filter((s) => s.id !== id) });
      pushNotice(`已移除来源与 ${removed} 条索引记录（文件未删除）`);
    } else {
      commitPatch({ sources: state.sources.filter((s) => s.id !== id) });
      pushNotice("已移除来源，索引记录保留为「已失效」");
    }
  },
  /** 重新授权：重新选中同一目录后核验并再扫描（F-006）。 */
  async regrant(sourceId: string, handle: FileSystemDirectoryHandle) {
    const src = state.sources.find((s) => s.id === sourceId);
    if (!src) return;
    const handleKey = `handle:${sourceId}`;
    await db.set(handleKey, handle);
    commitPatch({
      sources: state.sources.map((s) => (s.id === sourceId ? { ...s, handleKey, granted: true, persistent: true, status: "idle" } : s)),
    });
    await scan(sourceId);
  },
  async rescan(id: string) {
    await scan(id);
  },
  cancelScan,

  // 曲目
  async read(key: string): Promise<Blob | null> {
    const t = state.tracks[key];
    if (!t) return null;
    const src = state.sources.find((s) => s.id === t.sourceId);
    if (!src) return null;
    if (src.kind === "media") {
      if (!mediaLib) mediaLib = await buildMediaLib(ALL_TRACKS);
      const m = mediaLib.find((x) => x.rel === t.entityKey && !x.absent);
      if (!m) {
        commitPatch({ tracks: { ...state.tracks, [key]: { ...t, status: "missing", statusNote: "媒体库中已不存在" } } });
        return null;
      }
      return m.blob;
    }
    const blob = await fileFromSource(src, t.entityKey);
    if (!blob) {
      commitPatch({ tracks: { ...state.tracks, [key]: { ...t, status: src.granted ? "missing" : "revoked", statusNote: src.granted ? "文件已不存在" : "授权已失效" } } });
      return null;
    }
    return blob;
  },
  setStatus(key: string, status: TrackStatus, note?: string) {
    const t = state.tracks[key];
    if (!t) return;
    commitPatch({ tracks: { ...state.tracks, [key]: { ...t, status, statusNote: note } } });
  },
  /** 把标签写回原文件（WAV），先完整生成并校验，再替换；失败保持原文件可播。 */
  async writeTags(key: string, tags: Tags): Promise<boolean> {
    const t = state.tracks[key];
    if (!t) return false;
    const src = state.sources.find((s) => s.id === t.sourceId);
    if (!src) return false;
    const blob = await local.read(key);
    if (!blob) {
      pushNotice("读不到原文件，无法写入标签");
      return false;
    }
    let next: Blob;
    try {
      next = await writeTagsTo(blob, t.ext, tags);
    } catch (e) {
      pushNotice((e as Error).message);
      return false;
    }
    // 写回来源
    if (src.kind === "media") {
      if (!mediaLib) mediaLib = await buildMediaLib(ALL_TRACKS);
      const m = mediaLib.find((x) => x.rel === t.entityKey);
      if (m) m.blob = next;
    } else if (src.mode === "copy" || src.kind === "files") {
      await db.set(`copy:${src.id}:${t.entityKey}`, next);
    } else {
      const root = await getSourceHandle(src);
      if (!root) {
        pushNotice("授权已失效，无法写入原文件");
        return false;
      }
      try {
        const parts = t.entityKey.split("/");
        let dir = root;
        for (const p of parts.slice(0, -1)) dir = await dir.getDirectoryHandle(p);
        await writeFile(dir, parts[parts.length - 1], next);
      } catch {
        pushNotice("写入失败：没有写权限或被占用");
        return false;
      }
    }
    commitPatch({
      tracks: {
        ...state.tracks,
        [key]: {
          ...t,
          title: tags.title || t.title,
          artist: tags.artist || t.artist,
          album: tags.album || t.album,
          albumArtist: tags.albumArtist || tags.artist || t.albumArtist,
          no: Number(tags.track ?? "") || t.no,
          year: tags.year || t.year,
          genre: tags.genre || t.genre,
          tagged: true,
          tagVersion: t.tagVersion + 1,
          size: next.size,
          alias: undefined,
        },
      },
    });
    pushNotice("标签已写回原文件（音频载荷未改动）");
    return true;
  },
  readTagsFor: readTags,
  rename(key: string, title: string) {
    const t = state.tracks[key];
    const v = title.trim();
    if (!t || !v) return;
    commitPatch({ tracks: { ...state.tracks, [key]: { ...t, title: v, alias: v } } });
    pushNotice("已更新显示名（不改标签）");
  },
  favorite(key: string) {
    const has = state.favorites.includes(key);
    commitPatch({ favorites: has ? state.favorites.filter((k) => k !== key) : [key, ...state.favorites] });
  },
  async saveLyrics(key: string, kind: LocalLyric["kind"], text: string, sourceLabel?: string) {
    const t = state.tracks[key];
    if (!t) return;
    const p = parseLrc(text);
    if (!p.lines.length) {
      pushNotice("没有解析到有效时间行，旧歌词保持不变");
      return;
    }
    const ly: LocalLyric = { kind, path: sourceLabel, lines: p.lines, lineOnly: p.lineOnly, offset: t.lyrics?.offset ?? 0, updatedAt: Date.now() };
    commitPatch({ tracks: { ...state.tracks, [key]: { ...t, lyrics: ly } } });
    pushNotice(p.badTimes ? `已关联歌词（跳过 ${p.badTimes} 个非法时间）` : "已关联歌词");
  },
  setLyricOffset(key: string, off: number) {
    const t = state.tracks[key];
    if (!t?.lyrics) return;
    const clamped = Math.max(-10, Math.min(10, off));
    commitPatch({ tracks: { ...state.tracks, [key]: { ...t, lyrics: { ...t.lyrics, offset: clamped } } } });
  },
  clearLyrics(key: string) {
    const t = state.tracks[key];
    if (!t) return;
    const { lyrics: _drop, ...rest } = t;
    void _drop;
    commitPatch({ tracks: { ...state.tracks, [key]: rest } });
    pushNotice("已解除歌词关联");
  },
  /** 「仅本次移出」：从索引删除但保留文件；另提供「删除原文件」（F-052 / F-053）。 */
  removeFromIndex(key: string) {
    const tracks = { ...state.tracks };
    delete tracks[key];
    commitPatch({
      tracks,
      playlists: state.playlists.map((p) => ({ ...p, trackKeys: p.trackKeys.filter((k) => k !== key), rev: p.rev + 1 })),
      favorites: state.favorites.filter((k) => k !== key),
    });
    pushNotice("已移出索引（原文件保留，重新扫描可再发现）");
  },
  async deleteFile(key: string, opts: { deleteLrc?: boolean } = {}): Promise<boolean> {
    const t = state.tracks[key];
    if (!t) return false;
    const src = state.sources.find((s) => s.id === t.sourceId);
    if (!src) return false;
    let ok = false;
    if (src.kind === "media") {
      if (!mediaLib) mediaLib = await buildMediaLib(ALL_TRACKS);
      const m = mediaLib.find((x) => x.rel === t.entityKey);
      if (m) {
        m.absent = true;
        ok = true;
      }
    } else if (src.mode === "copy" || src.kind === "files") {
      await db.del(`copy:${src.id}:${t.entityKey}`);
      ok = true;
    } else {
      const root = await getSourceHandle(src);
      if (!root) {
        pushNotice("授权已失效，无法删除原文件");
        return false;
      }
      try {
        const parts = t.entityKey.split("/");
        let dir = root;
        for (const p of parts.slice(0, -1)) dir = await dir.getDirectoryHandle(p);
        // 浏览器对 OPFS / 手选目录都要求用户手势内的删除确认由站点自己完成
        await dir.removeEntry(parts[parts.length - 1]);
        if (opts.deleteLrc && t.lyrics?.kind === "lrc" && t.lyrics.path) {
          const lp = t.lyrics.path.split("/");
          let ld = root;
          for (const p of lp.slice(0, -1)) ld = await ld.getDirectoryHandle(p);
          try {
            await ld.removeEntry(lp[lp.length - 1]);
          } catch {
            /* LRC 可能已被一起删除 */
          }
        }
        ok = true;
      } catch {
        ok = false;
      }
    }
    if (ok) {
      const tracks = { ...state.tracks };
      delete tracks[key];
      commitPatch({ tracks, favorites: state.favorites.filter((k) => k !== key), playlists: state.playlists.map((p) => ({ ...p, trackKeys: p.trackKeys.filter((k) => k !== key), rev: p.rev + 1 })) });
      pushNotice("已删除原文件（不可恢复）");
    } else {
      pushNotice("删除失败：文件被占用或没有写权限");
    }
    return ok;
  },
  /** 批量执行（F-052）：如实返回成功 / 失败，失败原因取回给界面，不做「看起来成功」的兜底。 */
  async deleteMany(keys: string[], deleteFiles: boolean): Promise<{ ok: number; failed: number; errors: string[] }> {
    let ok = 0;
    const errors: string[] = [];
    for (const k of keys) {
      if (!deleteFiles) {
        local.removeFromIndex(k);
        ok++;
        continue;
      }
      const done = await local.deleteFile(k);
      if (done) ok++;
      else errors.push(`${localStore.track(k)?.title ?? k}：删除失败或没有写权限`);
    }
    pushNotice(deleteFiles ? `已删除 ${ok} 个原文件${errors.length ? `，${errors.length} 首失败` : ""}` : `已从索引移出 ${ok} 首（文件保留）`);
    return { ok, failed: errors.length, errors };
  },

  // 设置与规则
  setSetting<K extends keyof LocalState["settings"]>(k: K, v: LocalState["settings"][K]) {
    commitPatch({ settings: { ...state.settings, [k]: v } });
  },
  setEqBand(i: number, db: number) {
    const bands = state.settings.eq.bands.slice();
    bands[i] = Math.max(-12, Math.min(12, db));
    commitPatch({ settings: { ...state.settings, eq: { ...state.settings.eq, bands, preset: "自定义" } } });
  },
  setEqPreset(name: string) {
    const bands = EQ_PRESETS[name] ?? state.settings.eq.bands;
    commitPatch({ settings: { ...state.settings, eq: { ...state.settings.eq, preset: name, bands: bands.slice() } } });
  },
  setRule<K extends keyof LocalState["rules"]>(k: K, v: LocalState["rules"][K]) {
    commitPatch({ rules: { ...state.rules, [k]: v } });
  },
  excludeFolder(path: string) {
    const p = path.replace(/^\/+/, "");
    if (!p || state.rules.excludedFolders.includes(p)) return;
    commitPatch({ rules: { ...state.rules, excludedFolders: [...state.rules.excludedFolders, p] } });
    pushNotice(`已排除“${p}”，已有曲目保留、关系不变`);
  },
  unexcludeFolder(path: string) {
    commitPatch({ rules: { ...state.rules, excludedFolders: state.rules.excludedFolders.filter((p) => p !== path) } });
  },
  excludeFile(rel: string) {
    if (state.rules.excludedFiles.includes(rel)) return;
    commitPatch({ rules: { ...state.rules, excludedFiles: [...state.rules.excludedFiles, rel] } });
    pushNotice(`已排除该文件，重新扫描后不再出现`);
  },
  resetRules() {
    commitPatch({ rules: { ...DEFAULT_RULES } });
    pushNotice("扫描规则已恢复默认");
  },

  // 歌单
  createPlaylist(title: string, opts: Partial<LocalPlaylist> = {}) {
    const t = title.trim();
    if (!t) {
      pushNotice("名称不能为空");
      return null;
    }
    if (Array.from(t).length > 80) {
      pushNotice("名称最多 80 个字符");
      return null;
    }
    const p: LocalPlaylist = {
      id: uid("pl"),
      title: t,
      kind: opts.kind ?? "manual",
      desc: opts.desc ?? "",
      trackKeys: opts.trackKeys ?? [],
      createdAt: Date.now(),
      updatedAt: Date.now(),
      rev: 1,
      sourceId: opts.sourceId,
      folderPath: opts.folderPath,
      keyword: opts.keyword,
      autoSync: opts.autoSync ?? false,
    };
    commitPatch({ playlists: [...state.playlists, p] });
    return p.id;
  },
  renamePlaylist(id: string, title: string) {
    const t = title.trim();
    if (!t) return;
    commitPatch({
      playlists: state.playlists.map((p) => (p.id === id ? { ...p, title: t, updatedAt: Date.now(), rev: p.rev + 1 } : p)),
    });
  },
  deletePlaylist(id: string) {
    commitPatch({ playlists: state.playlists.filter((p) => p.id !== id) });
    pushNotice("已删除歌单，音乐与收藏不受影响");
  },
  addToPlaylist(id: string, keys: string[]) {
    const p = state.playlists.find((x) => x.id === id);
    if (!p) return;
    const add = keys.filter((k) => state.tracks[k] && !p.trackKeys.includes(k));
    if (!add.length) {
      pushNotice("所选歌曲已在歌单中");
      return;
    }
    commitPatch({
      playlists: state.playlists.map((x) => (x.id === id ? { ...x, trackKeys: [...x.trackKeys, ...add], updatedAt: Date.now(), rev: x.rev + 1 } : x)),
    });
    pushNotice(`已加入 ${add.length} 首`);
  },
  removeFromPlaylist(id: string, key: string) {
    commitPatch({
      playlists: state.playlists.map((p) => (p.id === id ? { ...p, trackKeys: p.trackKeys.filter((k) => k !== key), updatedAt: Date.now(), rev: p.rev + 1 } : p)),
    });
  },
  moveInPlaylist(id: string, from: number, to: number) {
    commitPatch({
      playlists: state.playlists.map((p) => {
        if (p.id !== id) return p;
        const arr = p.trackKeys.slice();
        if (from < 0 || from >= arr.length || to < 0 || to >= arr.length) return p;
        const [x] = arr.splice(from, 1);
        arr.splice(to, 0, x);
        return { ...p, trackKeys: arr, updatedAt: Date.now(), rev: p.rev + 1 };
      }),
    });
  },

  // 无线接收（演示）：只生成会话与计数，不接触任何真实网络协议
  openTransfer(minutes = 10) {
    const code = String(Math.floor(100000 + Math.random() * 900000));
    commitPatch({ transfer: { open: true, code, startedAt: Date.now(), minutes, received: 0 } });
  },
  closeTransfer() {
    commitPatch({ transfer: null });
  },
  simulateReceive() {
    const t = state.transfer;
    if (!t) return;
    commitPatch({ transfer: { ...t, received: t.received + 1 } });
    pushNotice(`已收到第 ${t.received + 1} 个文件（演示）`);
  },

  /**
   * 恢复备份（F-107）：先校验 schema 与种类，再按 merge / replace 写回。
   * 备份里只有键与路径，不恢复授权，所以曲目需要重新授权来源后才会重新出现。
   */
  restoreBackup(raw: unknown, mode: "merge" | "replace"): { ok: boolean; reason?: string; favorites: number; playlists: number } {
    const b = raw as { schemaVersion?: number; kind?: string; favorites?: unknown; playlists?: unknown; settings?: unknown; rules?: unknown };
    if (!b || typeof b !== "object") return { ok: false, reason: "文件不是 JSON 对象", favorites: 0, playlists: 0 };
    if (b.schemaVersion !== 1) return { ok: false, reason: `不支持的 schemaVersion：${String(b.schemaVersion)}`, favorites: 0, playlists: 0 };
    if (b.kind !== "melox-local-backup") return { ok: false, reason: "不是本应用导出的备份", favorites: 0, playlists: 0 };
    const live = new Set(Object.keys(state.tracks));
    const favs = (Array.isArray(b.favorites) ? b.favorites : []).filter((k): k is string => typeof k === "string" && live.has(k));
    const lists: LocalPlaylist[] = [];
    if (Array.isArray(b.playlists)) {
      for (const p of b.playlists as Partial<LocalPlaylist>[]) {
        if (!p || typeof p.title !== "string") continue;
        const keys = (Array.isArray(p.trackKeys) ? p.trackKeys : [])
          .map((k) => (typeof k === "string" ? k : (k as { logicalKey?: string })?.logicalKey))
          .filter((k): k is string => typeof k === "string" && live.has(k));
        const now = Date.now();
        lists.push({
          kind: p.kind ?? "manual",
          desc: typeof p.desc === "string" ? p.desc : "备份恢复",
          createdAt: typeof p.createdAt === "number" ? p.createdAt : now,
          updatedAt: now,
          autoSync: false,
          ...p,
          id: mode === "merge" ? `bp-${Math.random().toString(36).slice(2, 8)}` : (p.id ?? `bp-${Math.random().toString(36).slice(2, 8)}`),
          title: p.title,
          trackKeys: keys,
          rev: 0,
        } as LocalPlaylist);
      }
    }
    const settings = mode === "replace" && b.settings && typeof b.settings === "object" ? { ...state.settings, ...(b.settings as Partial<LocalSettings>) } : state.settings;
    commitPatch({
      favorites: mode === "replace" ? favs : [...new Set([...state.favorites, ...favs])],
      playlists: mode === "replace" ? lists : [...state.playlists, ...lists],
      settings,
    });
    pushNotice(`${mode === "replace" ? "已替换" : "已合并"}：收藏 ${favs.length}、歌单 ${lists.length}（曲目需重新授权来源后出现）`);
    return { ok: true, favorites: favs.length, playlists: lists.length };
  },

  // 状态与恢复
  resetAll() {
    commit(emptyState());
    resetPlayAcc();
    pushNotice("本地资料已清空（演示库文件保留在浏览器沙盒中）");
  },
  clearHistory() {
    commitPatch({ history: [] });
  },
  clearStats() {
    commitPatch({ stats: { ...emptyState().stats } });
  },
  async restorePlayback() {
    const raw = await db.get<{ key: string; pos: number }>("playback:last");
    if (!raw || !state.tracks[raw.key]) return null;
    return raw;
  },
  savePlayback(key: string, pos: number) {
    void db.set("playback:last", { key, pos });
  },
};

// ───────────────────────── 初始化 ─────────────────────────

let ready = false;
export function initLocal() {
  if (ready) return;
  ready = true;
  commit(hydrate(loadSnapshot()));
  // 上次会话的播放位置（F-030）：恢复为暂停状态
  void local.restorePlayback().then((last) => {
    if (last && state.settings.restorePos) {
      queueHub.emit({ queue: [last.key], index: 0, pos: last.pos, playing: false });
    }
  });
}

export const localStore = store;

/** 队列中某首曲目的可播放信息（给播放器用）。 */
export function trackOf(key: string): LocalTrack | undefined {
  return store.track(key);
}

export function lyricLinesFor(key: string | null, kind: "local" | "online"): TimedLine[] | null {
  if (!key || kind !== "local") return null;
  const t = state.tracks[key];
  if (!t?.lyrics) return null;
  const off = t.lyrics.offset;
  if (!off) return t.lyrics.lines;
  return t.lyrics.lines.map((ln) => ({
    ...ln,
    start: Math.max(0, ln.start - off),
    end: Math.max(0.1, ln.end - off),
    tokens: ln.tokens.map((tk: Token) => ({ ...tk, s: Math.max(0, tk.s - off), e: Math.max(0, tk.e - off) })),
  }));
}

export function lyricMeta(key: string | null) {
  if (!key) return null;
  const t = state.tracks[key];
  return t?.lyrics ? { kind: t.lyrics.kind, lineOnly: t.lyrics.lineOnly, offset: t.lyrics.offset, path: t.lyrics.path } : null;
}

/** 播放失败的原因分类（F-036）。 */
export function playErrorOf(key: string): PlayError | null {
  const t = state.tracks[key];
  if (!t) return "missing";
  const src = state.sources.find((s) => s.id === t.sourceId);
  if (!src) return "missing";
  if (t.status === "revoked" || (!src.granted && src.mode === "handle")) return "revoked";
  if (t.status === "missing") return "missing";
  if (t.status === "badTag" || !supportedExt(t.ext)) return "unsupported";
  return null;
}

export { ALL_TRACKS };
export type { Track };

/** 导出 LRC 到本地文件（从曲目关联歌词反向生成增强 LRC）。 */
export function exportLrc(key: string) {
  const t = state.tracks[key];
  if (!t?.lyrics) return;
  const fake = { ...t, albumTitle: t.album, lyrics: t.lyrics.lines } as unknown as Track;
  const text = lyricsToLrc(fake);
  if (!text) return;
  download(`${t.title}.lrc`, new Blob([text], { type: "text/plain;charset=utf-8" }));
}

export function download(name: string, blob: Blob) {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = name;
  a.click();
  window.setTimeout(() => URL.revokeObjectURL(a.href), 4000);
}

export { writeFile };
