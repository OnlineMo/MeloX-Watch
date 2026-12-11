import { DEFAULT_NATIVE_SETTINGS, choices, type NativeSettings } from "../settings/nativeSettingsSpec";
import { useSyncExternalStore } from "react";
import { engine } from "../audio/engine";
import { addEphemeral, albumById, LOCAL_PREFIX, TRACKS, trackById, trackOf, type Track } from "../data/catalog";
import { LocalAudio, localAudio } from "../local/audio";
import { flush as flushLocal, getPosition as getPos, onTimeUpdate, resetFor } from "../local/position";
import { local, localStore, pushNotice, queueHub, store as localSnap, type QPatch } from "../local/store";

export type Repeat = "off" | "all" | "one";
export type PlayMode = "seq" | "shuffle" | "all" | "one";

/** 默认值与 MeloX watchOS 端 @AppStorage 的默认值保持一致（少数为演示调整）。 */
export interface Settings extends NativeSettings {
  // 歌词
  wordByWord: boolean;
  showTrans: boolean;
  showRoma: boolean;
  romaScale: number;
  romaOpacity: number;
  wordAnim: "smooth" | "eco";
  glow: boolean;
  glowIntensity: number;
  blur: number;
  distBlur: number;
  dim: number;
  uniformBrowse: boolean;
  advance: number;
  lineScale: number;
  focusPos: number;
  longTone: number;
  longExpand: number;
  // 播放器外观
  bgBlur: number;
  bgDim: number;
  bgSat: number;
  /** 正在播放背景主题：auto=跟随封面，black=纯黑，blur=静态模糊，fluid=流体配色，custom=自定义图片 */
  theme: "auto" | "black" | "blur" | "fluid" | "custom";
  /** 自定义背景图片（dataURL）；为空时回退到封面 */
  themeImage: string;
  shrinkPaused: boolean;
  showArtist: boolean;
  // 播放
  sound: boolean;
  autoplay: boolean;
  prevBehavior: "restart" | "always";
  // 播放器控件
  showProgress: boolean;
  crownAction: "volume" | "seek" | "track";
  volButton: boolean;
  // 手表
  haptics: boolean;
  aod: boolean;
  theater: boolean;
  autoLowPower: boolean;
  lpThreshold: number;
}

export interface PlayCtx {
  type: "album" | "playlist" | "artist" | "songs" | "station" | "search";
  id: string;
  name: string;
}

export interface State {
  queue: string[];
  baseQueue: string[];
  index: number;
  playing: boolean;
  shuffle: boolean;
  repeat: Repeat;
  volume: number;
  favorites: string[];
  recents: string[];
  downloads: Record<string, number>;
  output: string;
  sleepAt: number | null;
  settings: Settings;
  ctx: PlayCtx;
  history: string[];
  /** 模拟电量（1–100） */
  battery: number;
  lowPower: boolean;
  /** 省电模式是否由低电量自动开启（电量回升后自动关闭） */
  lpAuto: boolean;
  /** 低电量期间用户手动关闭过，暂不再自动开启 */
  lpSnooze: boolean;
  notice: { id: number; text: string } | null;
}

const KEY = "mx-watch-v2";

export const DEFAULT_SETTINGS: Settings = {
  ...DEFAULT_NATIVE_SETTINGS,
  wordByWord: true,
  showTrans: true,
  showRoma: true,
  romaScale: 0.65,
  romaOpacity: 0.9,
  wordAnim: "smooth",
  glow: true,
  glowIntensity: 1,
  blur: 0.8,
  distBlur: 1.05,
  dim: 1,
  uniformBrowse: true,
  advance: 0.2,
  lineScale: 1.02,
  focusPos: 0.25,
  longTone: 0.95,
  longExpand: 0.05,
  bgBlur: 18,
  bgDim: 0.62,
  bgSat: 1.15,
  theme: "auto",
  themeImage: "",
  shrinkPaused: false,
  showArtist: true,
  sound: true,
  autoplay: true,
  prevBehavior: "restart",
  showProgress: true,
  crownAction: "volume",
  volButton: true,
  haptics: true,
  aod: true,
  theater: false,
  autoLowPower: true,
  lpThreshold: 20,
};

const defaults: State = {
  queue: albumById.kashin.tracks.slice(),
  baseQueue: albumById.kashin.tracks.slice(),
  index: 0,
  playing: false,
  shuffle: false,
  repeat: "off",
  volume: 0.6,
  favorites: ["tide-1", "drive-1"],
  recents: ["album:kashin", "playlist:night", "album:bus"],
  downloads: { kashin: 1, bus: 1 },
  output: "watch",
  sleepAt: null,
  settings: DEFAULT_SETTINGS,
  ctx: { type: "album", id: "kashin", name: "花信風" },
  history: [],
  battery: 82,
  lowPower: false,
  lpAuto: false,
  lpSnooze: false,
  notice: null,
};

function load(): State {
  try {
    const raw = localStorage.getItem(KEY);
    if (!raw) return defaults;
    const p = JSON.parse(raw);
    const ok = (ids: unknown): ids is string[] => Array.isArray(ids) && ids.every((i) => typeof i === "string");
    const settings = { ...DEFAULT_SETTINGS };
    if (p.settings && typeof p.settings === "object") {
      for (const k of Object.keys(DEFAULT_SETTINGS) as (keyof Settings)[]) {
        if (k === "hasCrown") {
          settings.hasCrown = typeof p.settings.hasCrown === "boolean" ? p.settings.hasCrown : null;
          continue;
        }
        if (typeof p.settings[k] === typeof DEFAULT_SETTINGS[k]) (settings as Record<string, unknown>)[k] = p.settings[k];
      }
      for (const key of Object.keys(choices) as (keyof typeof choices)[]) {
        if (!choices[key].options.some((option) => option.v === settings[key])) settings[key] = DEFAULT_NATIVE_SETTINGS[key];
      }
      for (const key of ["horizontalMargin", "verticalMargin"] as const) {
        if (!Number.isInteger(settings[key]) || settings[key] < 0 || settings[key] > 24 || settings[key] % 2 !== 0)
          settings[key] = DEFAULT_NATIVE_SETTINGS[key];
      }
      if (!Number.isInteger(settings.scalePercent) || settings.scalePercent < 85 || settings.scalePercent > 120 || settings.scalePercent % 5 !== 0)
        settings.scalePercent = DEFAULT_NATIVE_SETTINGS.scalePercent;
    }
    return {
      ...defaults,
      volume: typeof p.volume === "number" ? Math.min(1, Math.max(0, p.volume)) : defaults.volume,
      favorites: ok(p.favorites) ? p.favorites.filter((i: string) => trackById[i]) : defaults.favorites,
      downloads:
        p.downloads && typeof p.downloads === "object"
          ? (Object.fromEntries(Object.entries(p.downloads).filter(([k, v]) => albumById[k] && v === 1)) as Record<string, number>)
          : defaults.downloads,
      history: ok(p.history) ? p.history.slice(0, 6) : [],
      output: typeof p.output === "string" ? p.output : "watch",
      battery: typeof p.battery === "number" ? Math.min(100, Math.max(1, Math.round(p.battery))) : defaults.battery,
      lowPower: p.lowPower === true,
      settings,
    };
  } catch {
    return defaults;
  }
}

let state: State = load();
const listeners = new Set<() => void>();
let saveTimer = 0;

function writePersistedState(snapshot: State) {
  const { volume, favorites, downloads, history, output, settings, battery, lowPower } = snapshot;
  const done = Object.fromEntries(Object.entries(downloads).filter(([, v]) => v === 1));
  localStorage.setItem(KEY, JSON.stringify({ volume, favorites, downloads: done, history, output, settings, battery, lowPower }));
}

function persist() {
  window.clearTimeout(saveTimer);
  saveTimer = window.setTimeout(() => {
    try {
      writePersistedState(state);
    } catch {
      /* storage unavailable */
    }
  }, 250);
}

export const getState = () => state;

function set(patch: Partial<State>) {
  state = { ...state, ...patch };
  persist();
  listeners.forEach((l) => l());
}

const subscribe = (l: () => void) => {
  listeners.add(l);
  return () => {
    listeners.delete(l);
  };
};

/** 选择器必须返回原始值或 state 中已有的引用。 */
export function useStore<T>(sel: (s: State) => T): T {
  return useSyncExternalStore(subscribe, () => sel(state));
}

export const currentTrack = (s: State = state): Track => trackOf(s.queue[s.index]) ?? TRACKS[0];
export const useCurrentTrack = () => {
  const id = useStore((s) => s.queue[s.index]);
  return trackOf(id) ?? TRACKS[0];
};

export const playMode = (shuffle: boolean, repeat: Repeat): PlayMode =>
  repeat === "one" ? "one" : repeat === "all" ? "all" : shuffle ? "shuffle" : "seq";

// ── 播放进度（不放进 state，避免每帧重渲染） ──
let basePos = 0;
let baseAt = performance.now();

function setPos(p: number) {
  basePos = p;
  baseAt = performance.now();
}

export function getPosition(): number {
  const tr = currentTrack();
  // 本地文件：位置以真实音频元素为准（暂停、拖动、卡顿都如实反映）；
  // 尚未载入实体（刚从在线切过来）时不假装按时钟推进，避免进度环跳到最后。
  if (tr.localKey) return localAudio.key === tr.localKey ? getPos(tr.dur) : Math.min(tr.dur, basePos);
  const d = tr.dur;
  return state.playing ? Math.min(d, basePos + (performance.now() - baseAt) / 1000) : Math.min(d, basePos);
}

/** 本地曲目切回在线曲目时把位置交还给合成器。 */
export function takeLocalPosition() {
  const p = getPosition();
  setPos(p);
  return p;
}

const shuffled = <T,>(a: T[]) => {
  const r = a.slice();
  for (let i = r.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [r[i], r[j]] = [r[j], r[i]];
  }
  return r;
};

function addRecent(ctx: PlayCtx) {
  if (ctx.type !== "album" && ctx.type !== "playlist") return state.recents;
  const key = `${ctx.type}:${ctx.id}`;
  return [key, ...state.recents.filter((k) => k !== key)].slice(0, 6);
}

// ── 电量与省电模式 ──
let noticeId = 0;
/** 电量 / 阈值 / 开关变化后调用：低于阈值自动开启省电，回升后把自动开启的关掉。 */
function evaluateBattery() {
  const { battery, lowPower, lpAuto, lpSnooze, settings } = state;
  const low = settings.autoLowPower && battery <= settings.lpThreshold;
  if (low) {
    if (!lowPower && !lpSnooze) set({ lowPower: true, lpAuto: true, notice: { id: ++noticeId, text: `电量 ${battery}%，已开启省电模式` } });
  } else if (lowPower && lpAuto) {
    set({ lowPower: false, lpAuto: false, lpSnooze: false, notice: { id: ++noticeId, text: "已关闭省电模式" } });
  } else if (lpSnooze) set({ lpSnooze: false });
}

export const player = {
  setBattery(v: number) {
    const b = Math.min(100, Math.max(1, Math.round(v)));
    if (b === state.battery) return;
    set({ battery: b });
    evaluateBattery();

  },
  /** 手动开关省电模式；低电量时手动关闭后不会立刻被自动重新开启。 */
  setLowPower(on: boolean) {
    const st = state.settings;
    set({ lowPower: on, lpAuto: false, lpSnooze: !on && st.autoLowPower && state.battery <= st.lpThreshold });
  },
  /** 播放一组曲目。shuffle: true 强制随机；false 强制顺序；省略则沿用当前随机状态。 */
  playTracks(ids: string[], start: number, ctx: PlayCtx, opts?: { shuffle?: boolean }) {
    if (!ids.length) return;
    const sh = opts?.shuffle ?? state.shuffle;
    let queue = ids.slice();
    let index = Math.min(Math.max(0, start), ids.length - 1);
    if (opts?.shuffle) {
      queue = shuffled(ids);
      index = 0;
    } else if (sh) {
      queue = [ids[index], ...shuffled(ids.filter((_, i) => i !== index))];
      index = 0;
    }
    engine.unlock();
    setPos(0);
    localAudio.stop();
    set({ queue, baseQueue: ids.slice(), index, playing: true, ctx, shuffle: sh, recents: addRecent(ctx) });
  },
  toggle() {
    const tr = currentTrack();
    if (state.playing) {
      const p = getPosition();
      if (tr.localKey) {
        localAudio.pause();
        flushLocal(tr.localKey);
      }
      set({ playing: false });
      setPos(p);
    } else {
      engine.unlock();
      const d = tr.dur;
      if (tr.localKey) {
        // 本地文件：由桥接层按恢复位置加载并播放（见 loadLocal）
        setPos(basePos >= d - 0.05 ? 0 : basePos);
        set({ playing: true });
      } else {
        setPos(basePos >= d - 0.05 ? 0 : basePos);
        set({ playing: true });
      }
    }
  },
  pause() {
    if (state.playing) player.toggle();
  },
  seek(t: number) {
    const tr = currentTrack();
    const v = Math.min(Math.max(0, t), Math.max(0, tr.dur - 0.1));
    if (tr.localKey && localAudio.key === tr.localKey) {
      localAudio.seek(v);
      flushLocal(tr.localKey);
    }
    setPos(v);
    listeners.forEach((l) => l());
  },
  jumpTo(i: number) {
    if (i < 0 || i >= state.queue.length) return;
    engine.unlock();
    setPos(0);
    localAudio.stop();
    set({ index: i, playing: true });
  },
  next(auto = false) {
    const s = state;
    if (auto && s.repeat === "one") {
      if (currentTrack().localKey) {
        localAudio.seek(0);
        resetFor(currentTrack().localKey ?? null);
      }
      setPos(0);
      listeners.forEach((l) => l());
      return;
    }
    if (s.index + 1 < s.queue.length) {
      setPos(0);
      localAudio.stop();
      set({ index: s.index + 1 });
    } else if (s.repeat !== "off") {
      setPos(0);
      localAudio.stop();
      set({ index: 0 });
    } else if (s.settings.autoplay) {
      // 自动播放：队列结束后续上资料库里的其他歌曲
      const more = shuffled(TRACKS.map((t) => t.id).filter((id) => !s.queue.includes(id))).slice(0, 5);
      const extra = more.length ? more : shuffled(TRACKS.map((t) => t.id)).slice(0, 5);
      setPos(0);
      localAudio.stop();
      set({ queue: [...s.queue, ...extra], baseQueue: [...s.baseQueue, ...extra], index: s.index + 1 });
    } else {
      setPos(0);
      localAudio.stop();
      set({ index: 0, playing: false });
    }
  },
  prev() {
    // 与原项目一致：默认“超过 5 秒时从头播放”
    const restart = state.settings.prevBehavior === "restart" && getPosition() > 5;
    if (restart || state.index === 0) {
      const tr0 = currentTrack();
      if (tr0.localKey) {
        localAudio.seek(0);
        resetFor(tr0.localKey);
      }
      setPos(0);
      listeners.forEach((l) => l());
    } else {
      setPos(0);
      localAudio.stop();
      set({ index: state.index - 1 });
    }
  },
  setVolume(v: number) {
    set({ volume: Math.round(Math.min(1, Math.max(0, v)) * 1000) / 1000 });
  },
  /** 本地处理链参数发生变化时立即重算（EQ/增益/平衡/限幅/速度/音量上限）。 */
  applyLocalChain() {
    localAudio.apply(localSnap.settings, state.volume);
  },
  setShuffle(on: boolean) {
    const s = state;
    if (on === s.shuffle) return;
    const cur = s.queue[s.index];
    if (on) {
      const rest = s.queue.filter((_, i) => i !== s.index);
      set({ shuffle: true, queue: [cur, ...shuffled(rest)], index: 0 });
    } else {
      const i = s.baseQueue.indexOf(cur);
      set({ shuffle: false, queue: s.baseQueue.slice(), index: Math.max(0, i) });
    }
  },
  toggleShuffle() {
    player.setShuffle(!state.shuffle);
  },
  cycleRepeat() {
    set({ repeat: state.repeat === "off" ? "all" : state.repeat === "all" ? "one" : "off" });
  },
  /** 队列页右上角按钮：顺序 → 随机 → 列表循环 → 单曲循环 */
  cycleMode() {
    const m = playMode(state.shuffle, state.repeat);
    if (m === "seq") player.setShuffle(true);
    else if (m === "shuffle") {
      player.setShuffle(false);
      set({ repeat: "all" });
    } else if (m === "all") set({ repeat: "one" });
    else set({ repeat: "off" });
  },
  toggleFavorite(id: string) {
    const has = state.favorites.includes(id);
    set({ favorites: has ? state.favorites.filter((f) => f !== id) : [id, ...state.favorites] });
  },
  setSetting<K extends keyof Settings>(k: K, v: Settings[K]) {
    if ((k === "sound" || k === "theater") && state.settings.sound) engine.unlock();
    set({ settings: { ...state.settings, [k]: v } });
    if (k === "autoLowPower" || k === "lpThreshold") evaluateBattery();

  },
  /** 首问和设备声明先确认本地保存；失败保留原状态，不假装已完成选择。 */
  setCrownPresence(hasCrown: boolean | null): boolean {
    if (hasCrown !== null && typeof hasCrown !== "boolean") return false;
    const next = { ...state, settings: { ...state.settings, hasCrown } };
    try { writePersistedState(next); } catch { return false; }
    window.clearTimeout(saveTimer);
    state = next;
    listeners.forEach((listener) => listener());
    return true;
  },
  /** 本地播放设置（独立于在线播放器设置，单独持久化在 mx-local-v1）。 */
  setLocal<K extends keyof import("../local/types").LocalSettings>(k: K, v: import("../local/types").LocalSettings[K]) {
    local.setSetting(k, v);
    if (["backend", "speed", "preservePitch", "gainMode", "preamp", "balance", "volLimitOn", "volLimit", "limiter"].includes(k)) {
      const st = localSnap.settings;
      localAudio.state.backend = st.backend;
      localAudio.state.rate = st.speed;
      localAudio.state.eq = st.eq.on;
      localAudio.state.limiter = st.limiter;
      localAudio.state.balance = st.balance;
      localAudio.state.gainDb = st.gainMode === "off" ? st.preamp : st.preamp;
      player.applyLocalChain();
    }
  },
  setEqBand(i: number, v: number) {
    local.setEqBand(i, v);
    localAudio.state.eq = localSnap.settings.eq.on;
    player.applyLocalChain();
  },
  setEqPreset(name: string) {
    local.setEqPreset(name);
    localAudio.state.eq = localSnap.settings.eq.on;
    player.applyLocalChain();
  },
  toggleEq() {
    local.setSetting("eq", { ...localSnap.settings.eq, on: !localSnap.settings.eq.on });
    localAudio.state.eq = localSnap.settings.eq.on;
    player.applyLocalChain();
  },
  setOutput(id: string) {
    set({ output: id });
  },
  setSleep(minutes: number | null) {
    set({ sleepAt: minutes ? Date.now() + minutes * 60000 : null });
  },
  startDownload(albumId: string) {
    if (state.downloads[albumId] !== undefined) return;
    set({ downloads: { ...state.downloads, [albumId]: 0.02 } });
    const timer = window.setInterval(() => {
      const cur = state.downloads[albumId];
      if (cur === undefined || cur >= 1) return window.clearInterval(timer);
      const nextV = Math.min(1, cur + 0.05 + Math.random() * 0.07);
      set({ downloads: { ...state.downloads, [albumId]: nextV } });
      if (nextV >= 1) window.clearInterval(timer);
    }, 160);
  },
  removeDownload(albumId: string) {
    const d = { ...state.downloads };
    delete d[albumId];
    set({ downloads: d });
  },
  addHistory(term: string) {
    const t = term.trim();
    if (!t) return;
    set({ history: [t, ...state.history.filter((h) => h !== t)].slice(0, 5) });
  },
  clearHistory() {
    set({ history: [] });
  },
};

evaluateBattery();

/** 调试入口（也方便在控制台核对真实音频状态；local 用于核对本地库真实数据）。 */
declare global {
  interface Window {
    __mx: {
      player: typeof player;
      getState: typeof getState;
      getPosition: typeof getPosition;
      localAudio: typeof localAudio;
      local: typeof local;
      localStore: typeof localStore;
      snapshot: () => { gen: number; body: string } | null;
    };
  }
}
if (typeof window !== "undefined") {
  window.__mx = {
    player,
    getState,
    getPosition,
    localAudio,
    local,
    localStore,
    snapshot: () => {
      let best: { gen: number; body: string } | null = null;
      for (const slot of ["mx-local-v1:a", "mx-local-v1:b"]) {
        try {
          const p = JSON.parse(localStorage.getItem(slot) || "null");
          if (p && (!best || p.gen > best.gen)) best = { gen: p.gen, body: p.body };
        } catch {
          /* 忽略损坏槽 */
        }
      }
      return best;
    },
  };
}

// ── 全局节拍器：推进曲目、驱动合成器、睡眠定时、模拟耗电 ──
let drain = 0;
window.setInterval(() => {
  // 演示用耗电：播放时约 30 秒掉 1%（省电模式减半），暂停时慢 5 倍
  drain += 45 * (state.playing ? 1 : 0.2);
  if (drain >= (state.lowPower ? 60000 : 30000)) {
    drain = 0;
    if (state.battery > 1) player.setBattery(state.battery - 1);
  }
  const s = state;
  const tr = currentTrack(s);
  if (s.playing && getPosition() >= tr.dur - 0.03) player.next(true);
  if (s.sleepAt && Date.now() >= s.sleepAt) {
    player.pause();
    set({ sleepAt: null });
  }
  const st = state.settings;
  if (!tr.localKey) engine.tick(tr, getPosition(), state.playing, st.sound && !st.theater, state.volume);
  // 本地文件由 <audio> 自带的 timeupdate / ended 事件驱动，见下方桥接
}, 45);

// ───────────────────────── 本地播放桥接 ─────────────────────────
/**
 * 队列里出现 "L:" 前缀的曲目时：
 * 1. 从授权来源读文件 → <audio> 载入（失败按 missing / revoked / unsupported 区分）；
 * 2. 通过 WebAudio 处理链发声，位置以音频元素为准；
 * 3. 监听 timeupdate / ended / error，把真实状态回写给 UI 与统计。
 * 在线曲目继续用 WebAudio 合成器，两者共用同一份队列与模式。
 */
let localLoadSeq = 0;
let autoRetry = 0;
/** 一次性播放：只在本会话内存里留一份，不写资料库，刷新即消失 */
const onceCache = new Map<string, Blob>();

/** 把文件当成临时曲目直接播放（不写入资料库；关闭页面即失效）。返回是否成功。 */
export async function playOnce(file: File): Promise<{ ok: boolean; reason?: string }> {
  const key = `once:${Date.now().toString(36)}`;
  const probe = new LocalAudio();
  let dur = 0;
  try {
    dur = (await probe.load(key, file)).duration;
  } catch {
    probe.el.removeAttribute("src");
    return { ok: false, reason: "当前浏览器无法解码这个文件" };
  }
  probe.stop();
  onceCache.set(key, file);
  const name = file.name.replace(/\.[a-z0-9]+$/i, "");
  addEphemeral(LOCAL_PREFIX + key, {
    id: LOCAL_PREFIX + key,
    title: name || "临时播放",
    artist: "临时播放 · 不写入资料库",
    artistId: "local:temp",
    albumId: "local:temp",
    albumTitle: "临时播放",
    no: 1,
    dur: Math.max(1, Math.round(dur)),
    bpm: 92,
    root: 57,
    minor: false,
    style: "lofi",
    prog: [1, 4, 0, 5],
    lyrics: null,
    localKey: key,
    localPath: file.name,
    tint: "#5b6472",
  });
  player.playTracks([LOCAL_PREFIX + key], 0, { type: "songs", id: "once", name: "临时播放" });
  return { ok: true };
}

export async function loadLocal(forcePos?: number): Promise<void> {
  const tr = currentTrack();
  if (!tr.localKey) return;
  const key = tr.localKey;
  const seq = ++localLoadSeq;
  const wantPlay = getState().playing;
  // 已经有这首歌的实体在播：只同步播放状态
  if (localAudio.key === key) {
    localAudio.apply(localSnap.settings, getState().volume);
    if (wantPlay) await localAudio.play();
    else localAudio.pause();
    return;
  }
  localAudio.stop();
  resetFor(key);
  const blob = (await local.read(key)) ?? onceCache.get(key);
  if (seq !== localLoadSeq) return;
  if (!blob) {
    const t = localStore.track(key);
    const why = t?.status === "revoked" ? "授权已失效，请重新授权来源" : "文件不存在或无法读取";
    pushNotice(`播放失败：${why}`);
    player.next(true);
    return;
  }
  try {
    await localAudio.load(key, blob);
  } catch {
    if (seq !== localLoadSeq) return;
    const t = localStore.track(key);
    local.setStatus(key, "badTag", "当前浏览器无法解码该文件");
    pushNotice(`无法解码「${t?.title ?? key}」，已跳到下一首`);
    player.next(true);
    return;
  }
  if (seq !== localLoadSeq) return;
  localAudio.state.backend = localSnap.settings.backend;
  localAudio.state.rate = localSnap.settings.speed;
  localAudio.state.eq = localSnap.settings.eq.on;
  localAudio.state.limiter = localSnap.settings.limiter;
  localAudio.state.balance = localSnap.settings.balance;
  localAudio.state.gainDb = localSnap.settings.preamp;
  localAudio.apply(localSnap.settings, getState().volume);
  const start = forcePos ?? getPosition();
  if (start > 0.2) localAudio.seek(Math.min(start, Math.max(0, localAudio.duration - 0.5)));
  if (wantPlay) await localAudio.play();
  autoRetry = 0;
}

/** 恢复队列（F-030）：整队、模式、当前曲与位置；位置恢复关闭时从 0 且暂停。 */
export function restoreQueue(q: { queue: string[]; index: number; pos?: number; playing?: boolean }) {
  if (!q.queue.length) return;
  const idx = Math.min(Math.max(0, q.index), q.queue.length - 1);
  setPos(q.pos ?? 0);
  set({ queue: q.queue.slice(), baseQueue: q.queue.slice(), index: idx, playing: false });
  if (q.pos && q.pos > 0.5 && currentTrack().localKey) {
    void loadLocal(q.pos);
  }
}

// audio 元素事件 → 状态
localAudio.el.addEventListener("timeupdate", () => {
  const tr = currentTrack();
  if (tr.localKey && localAudio.key === tr.localKey) onTimeUpdate(tr.localKey);
});
localAudio.el.addEventListener("ended", () => {
  const tr = currentTrack();
  if (tr.localKey && localAudio.key === tr.localKey) {
    flushLocal(tr.localKey);
    player.next(true);
  }
});
localAudio.el.addEventListener("error", () => {
  const tr = currentTrack();
  if (!tr.localKey || localAudio.key !== tr.localKey) return;
  // 同一首最多自动重载 1 次，仍失败则跳过（最多连续 3 首）
  if (autoRetry < 1) {
    autoRetry++;
    void loadLocal(localAudio.el.currentTime);
    return;
  }
  pushNotice("音频读取失败，已跳到下一首");
  autoRetry = 0;
  player.next(true);
});

// 队列索引/曲目变化或播放状态变化时同步实体播放器
let lastSync = { index: -1, key: "", playing: false };
window.setInterval(() => {
  const s = getState();
  const tr = currentTrack(s);
  const id = s.queue[s.index] ?? "";
  const changed = id !== lastSync.key || s.index !== lastSync.index || s.playing !== lastSync.playing;
  if (!changed) return;
  const prev = lastSync;
  lastSync = { index: s.index, key: id, playing: s.playing };
  if (!tr.localKey) {
    if (localAudio.active) localAudio.stop();
    return;
  }
  if (id !== prev.key) {
    flushLocal(localStore.track(prev.key) ? prev.key.replace(/^L:/, "") : null);
  }
  if (localAudio.key === tr.localKey) {
    if (s.playing && localAudio.el.paused) void localAudio.play();
    else if (!s.playing && !localAudio.el.paused) {
      localAudio.pause();
      flushLocal(tr.localKey);
    }
    return;
  }
  void loadLocal();
}, 120);

// 音量变化时同步到处理链（表冠 / 另一块表 / 键盘都会走这里）
let lastVol = getState().volume;
window.setInterval(() => {
  const v = getState().volume;
  if (v === lastVol) return;
  lastVol = v;
  if (localAudio.active) localAudio.apply(localSnap.settings, v);
}, 200);

// 队列恢复的指令来自本地层（开始时的“上次播放位置”）
queueHub.subscribe((p: QPatch) => {
  if (p.queue && p.index !== undefined) {
    restoreQueue({ queue: p.queue, index: p.index, pos: p.pos, playing: p.playing });
  } else if (p.pos !== undefined) {
    setPos(p.pos);
    if (currentTrack().localKey) void loadLocal(p.pos);
  }
});
