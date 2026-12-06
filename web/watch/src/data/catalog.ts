import kashin from "../assets/covers/kashin.jpg";
import tide from "../assets/covers/tide.jpg";
import paper from "../assets/covers/paper.jpg";
import slow from "../assets/covers/slow.jpg";
import bus from "../assets/covers/bus.jpg";
import garden from "../assets/covers/garden.jpg";
import drive from "../assets/covers/drive.jpg";
import glass from "../assets/covers/glass.jpg";
import { buildLyrics, LYRICS, type TimedLine } from "./lyrics";
import { store, localStore } from "../local/store";
import type { LocalTrack } from "../local/types";

// 曲库中的艺人、专辑、曲目均为演示用虚构内容。
// 除在线曲库外，这里还负责把「本地曲目」适配成同一个 Track 形状：
// 本地曲目 id 使用 "L:" 前缀，播放队列、歌词页与正在播放页因此无需分支。

export type Style = "pop" | "city" | "band" | "lofi" | "ambient";

export interface Track {
  id: string;
  title: string;
  artist: string;
  artistId: string;
  albumId: string;
  albumTitle: string;
  no: number;
  dur: number;
  bpm: number;
  root: number;
  minor: boolean;
  style: Style;
  prog: number[];
  lyrics: TimedLine[] | null;
  /** 本地曲目：来自哪个授权来源（在线曲目为 undefined） */
  localKey?: string;
  /** 本地曲目的实体位置与封面派生色 */
  localPath?: string;
  tint?: string;
}

export interface Album {
  id: string;
  title: string;
  artist: string;
  artistId: string;
  year: number;
  genre: string;
  cover: string;
  tint: string;
  tracks: string[];
}

export interface Artist {
  id: string;
  name: string;
  cover: string;
  albums: string[];
}

export interface Playlist {
  id: string;
  title: string;
  desc: string;
  tracks: string[];
}

export interface Station {
  id: string;
  name: string;
  desc: string;
  live?: boolean;
  bg: string;
  pool: string[];
}

interface TDef {
  t: string;
  ly?: string;
  bpm?: number;
  root?: number;
  minor?: boolean;
  style?: Style;
  dur?: number;
}
interface ADef extends Omit<Album, "tracks"> {
  bpm: number;
  root: number;
  minor: boolean;
  style: Style;
  tracks: TDef[];
}

const PROGS: Record<Style, number[][]> = {
  pop: [
    [0, 4, 5, 3],
    [5, 3, 0, 4],
    [0, 5, 3, 4],
  ],
  city: [
    [3, 4, 2, 5],
    [1, 4, 0, 5],
    [3, 2, 1, 4],
  ],
  band: [
    [0, 5, 2, 6],
    [0, 3, 5, 4],
    [5, 3, 0, 4],
  ],
  lofi: [
    [1, 4, 0, 5],
    [3, 2, 1, 0],
    [0, 5, 1, 4],
  ],
  ambient: [
    [0, 3, 0, 4],
    [0, 5, 3, 0],
    [3, 0, 4, 0],
  ],
};

const DEFS: ADef[] = [
  {
    id: "kashin", title: "花信風", artist: "星野レイ", artistId: "hoshino", year: 2025, genre: "J-Pop",
    cover: kashin, tint: "#f29bb4", bpm: 96, root: 62, minor: false, style: "pop",
    tracks: [
      { t: "花信風", ly: "kashin1" },
      { t: "ソーダ色の午後", ly: "kashin2", bpm: 118, root: 64 },
      { t: "花信風 (Piano Ver.)", style: "ambient", bpm: 66, dur: 98 },
    ],
  },
  {
    id: "tide", title: "潮汐来信", artist: "夜航船", artistId: "yehang", year: 2024, genre: "华语独立",
    cover: tide, tint: "#2c6170", bpm: 84, root: 57, minor: true, style: "band",
    tracks: [
      { t: "潮汐来信", ly: "tide1" },
      { t: "灯塔以北", ly: "tide2", bpm: 92, root: 59 },
      { t: "退潮 (Instrumental)", style: "ambient", bpm: 60, dur: 104 },
    ],
  },
  {
    id: "paper", title: "Paper Satellites", artist: "Juniper Vale", artistId: "juniper", year: 2023, genre: "独立民谣",
    cover: paper, tint: "#ee7a1c", bpm: 102, root: 55, minor: false, style: "pop",
    tracks: [
      { t: "Paper Satellites", ly: "paper1" },
      { t: "Postcards from Later", ly: "paper2", bpm: 88, root: 60 },
      { t: "Orbit (Interlude)", style: "ambient", bpm: 64, dur: 72 },
    ],
  },
  {
    id: "slow", title: "慢热", artist: "陆知遥", artistId: "luzhiyao", year: 2025, genre: "华语流行",
    cover: slow, tint: "#b5512c", bpm: 78, root: 53, minor: false, style: "lofi",
    tracks: [
      { t: "慢热", ly: "slow1" },
      { t: "晚一点见", ly: "slow2", bpm: 90, root: 58, style: "pop" },
      { t: "客厅里的雨 (Interlude)", bpm: 70, dur: 80 },
    ],
  },
  {
    id: "bus", title: "Late Bus Home", artist: "Nocturne Lab", artistId: "nocturne", year: 2024, genre: "Lo-Fi",
    cover: bus, tint: "#5446c8", bpm: 74, root: 50, minor: true, style: "lofi",
    tracks: [
      { t: "Late Bus Home", dur: 112 },
      { t: "Vending Machine Glow", bpm: 80, root: 53, dur: 96 },
      { t: "Last Stop, Rain", bpm: 68, root: 48, dur: 124 },
    ],
  },
  {
    id: "garden", title: "白噪音花园", artist: "午后三点", artistId: "wuhou", year: 2022, genre: "氛围 / 钢琴",
    cover: garden, tint: "#86a17d", bpm: 60, root: 60, minor: false, style: "ambient",
    tracks: [
      { t: "苔藓", dur: 118 },
      { t: "晨雾练习曲", bpm: 66, root: 65, dur: 102 },
      { t: "温室里的钢琴", bpm: 56, root: 58, dur: 131 },
    ],
  },
  {
    id: "drive", title: "真夜中ドライブ", artist: "KUROFUNE CLUB", artistId: "kurofune", year: 2025, genre: "City Pop",
    cover: drive, tint: "#d85aa6", bpm: 112, root: 57, minor: false, style: "city",
    tracks: [
      { t: "真夜中ドライブ", ly: "drive1" },
      { t: "ネオンの海", ly: "drive2", bpm: 104, root: 52 },
      { t: "Bayside Interlude", bpm: 96, dur: 76 },
    ],
  },
  {
    id: "glass", title: "Glass Summer", artist: "The Velvet Tides", artistId: "velvet", year: 2024, genre: "独立流行",
    cover: glass, tint: "#1eb4c6", bpm: 120, root: 52, minor: false, style: "pop",
    tracks: [
      { t: "Glass Summer", ly: "glass1" },
      { t: "Pool Lights", ly: "glass2", bpm: 94, root: 57 },
      { t: "Sunburn (Instrumental)", bpm: 108, dur: 88 },
    ],
  },
];

export const TRACKS: Track[] = [];
export const ALBUMS: Album[] = DEFS.map((d) => {
  const ids = d.tracks.map((td, i) => {
    const bpm = td.bpm ?? d.bpm;
    const style = td.style ?? d.style;
    const built = td.ly ? buildLyrics(LYRICS[td.ly], bpm) : null;
    const tr: Track = {
      id: `${d.id}-${i + 1}`,
      title: td.t,
      artist: d.artist,
      artistId: d.artistId,
      albumId: d.id,
      albumTitle: d.title,
      no: i + 1,
      dur: built ? built.dur : td.dur ?? 100,
      bpm,
      root: td.root ?? d.root,
      minor: td.minor ?? d.minor,
      style,
      prog: PROGS[style][i % PROGS[style].length],
      lyrics: built ? built.lines : null,
    };
    TRACKS.push(tr);
    return tr.id;
  });
  return {
    id: d.id, title: d.title, artist: d.artist, artistId: d.artistId, year: d.year,
    genre: d.genre, cover: d.cover, tint: d.tint, tracks: ids,
  };
});

export const trackById: Record<string, Track> = Object.fromEntries(TRACKS.map((t) => [t.id, t]));
export const albumById: Record<string, Album> = Object.fromEntries(ALBUMS.map((a) => [a.id, a]));

export const ARTISTS: Artist[] = ALBUMS.map((a) => ({ id: a.artistId, name: a.artist, cover: a.cover, albums: [a.id] }));
export const artistById: Record<string, Artist> = Object.fromEntries(ARTISTS.map((a) => [a.id, a]));

export const PLAYLISTS: Playlist[] = [
  { id: "night", title: "深夜通勤", desc: "末班车上的蓝色时刻", tracks: ["bus-1", "tide-2", "slow-2", "drive-2", "bus-3", "glass-2"] },
  { id: "weekend", title: "周末慢生活", desc: "把闹钟关掉的早晨", tracks: ["slow-1", "paper-1", "garden-1", "kashin-1", "paper-2", "garden-3"] },
  { id: "run", title: "跑步节拍", desc: "跟着鼓点迈步", tracks: ["glass-1", "kashin-2", "drive-1", "paper-1", "drive-2"] },
  { id: "jp", title: "日系精选", desc: "J-Pop 与 City Pop", tracks: ["kashin-1", "drive-1", "kashin-2", "drive-2", "kashin-3"] },
];
export const playlistById: Record<string, Playlist> = Object.fromEntries(PLAYLISTS.map((p) => [p.id, p]));

const instrumental = TRACKS.filter((t) => !t.lyrics).map((t) => t.id);
export const STATIONS: Station[] = [
  { id: "pulse", name: "Pulse 1", desc: "此刻最新的音乐", live: true, bg: "linear-gradient(135deg,#ff4d5f 0%,#c2185b 55%,#5b1a8a 100%)", pool: TRACKS.map((t) => t.id) },
  { id: "mando", name: "华语流行电台", desc: "夜航船、陆知遥等", bg: "linear-gradient(135deg,#1f6f78 0%,#16404d 60%,#0c1f2b 100%)", pool: [...albumById.tide.tracks, ...albumById.slow.tracks] },
  { id: "city", name: "City Pop 电台", desc: "霓虹、海风与合成器", bg: "linear-gradient(135deg,#ff7ab8 0%,#8a5cf6 55%,#1fb6d1 100%)", pool: [...albumById.drive.tracks, ...albumById.kashin.tracks, ...albumById.glass.tracks] },
  { id: "focus", name: "专注纯音乐电台", desc: "无人声，适合工作", bg: "linear-gradient(135deg,#6f8f6a 0%,#3d5a4a 55%,#1e2c2a 100%)", pool: instrumental },
];

export const coverOf = (trackId: string) => (isLocalId(trackId) ? LOCAL_COVER : albumById[trackById[trackId]?.albumId ?? "bus"]?.cover ?? LOCAL_COVER);

// ───────────────────────── 本地曲目适配 ─────────────────────────

export const LOCAL_PREFIX = "L:";
export const isLocalId = (id: string | undefined | null): boolean => !!id && id.startsWith(LOCAL_PREFIX);
export const localKeyOf = (id: string) => id.slice(LOCAL_PREFIX.length);

/** 程序化生成的本地封面（SVG）：用专辑名散列出色相，与在线封面同一套圆角/尺寸。 */
export const LOCAL_COVER = (() => {
  const svg = (h: number, h2: number) => {
    const s = `<svg xmlns="http://www.w3.org/2000/svg" width="300" height="300" viewBox="0 0 300 300">
<defs>
<linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
<stop offset="0" stop-color="hsl(${h},62%,52%)"/><stop offset="1" stop-color="hsl(${h2},64%,30%)"/>
</linearGradient>
<filter id="b"><feGaussianBlur stdDeviation="18"/></filter>
</defs>
<rect width="300" height="300" fill="url(#g)"/>
<circle cx="70" cy="228" r="96" fill="hsl(${h2},70%,66%)" opacity=".5" filter="url(#b)"/>
<circle cx="236" cy="72" r="74" fill="#fff" opacity=".28" filter="url(#b)"/>
<g fill="none" stroke="#fff" stroke-linecap="round" stroke-opacity=".85">
<path d="M120 196V112a6 6 0 0 1 4.7-5.9l52-11a6 6 0 0 1 7.3 5.9v80" stroke-width="7"/>
<path d="M120 132l64-13.6" stroke-width="7"/>
<circle cx="107" cy="200" r="15" fill="#fff" stroke="none"/>
<circle cx="171" cy="186" r="15" fill="#fff" stroke="none"/>
</g></svg>`;
    return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(s)}`;
  };
  return svg(212, 268);
})();

const localCovers = new Map<string, string>();
export function localCoverFor(tint: string, seed: string): string {
  const hit = localCovers.get(seed);
  if (hit) return hit;
  const m = /hsl\((\d+)/.exec(tint);
  const h = m ? Number(m[1]) : 212;
  const svg = LOCAL_COVER.replace(/hsl\(212,62%,52%\)/, `hsl(${h},58%,50%)`).replace(/hsl\(268,64%,30%\)/, `hsl(${(h + 44) % 360},54%,30%)`);
  const url = decodeURIComponent(svg).includes(`hsl(${h},58%,50%)`) ? svg : LOCAL_COVER;
  localCovers.set(seed, url);
  return url;
}

const stripExt = (name: string) => name.replace(/\.[^.]+$/, "");

/** 把一条本地索引记录适配成 Track（歌词走本地时间轴，带 offset 修正）。 */
export function localToTrack(t: LocalTrack, lyrics: TimedLine[] | null): Track {
  return {
    id: LOCAL_PREFIX + t.key,
    title: t.alias || t.title,
    artist: t.artist,
    artistId: `local:${t.albumArtist}`,
    albumId: `local:${t.album}`,
    albumTitle: t.album,
    no: t.no ?? 0,
    dur: Math.max(1, t.dur || 1),
    bpm: 92,
    root: 57,
    minor: false,
    style: "lofi",
    prog: [1, 4, 0, 5],
    lyrics,
    localKey: t.key,
    localPath: t.path,
    tint: t.tint ?? "#5b6472",
  };
}

/**
 * 单曲查询：先查本地（按 key），再查在线。
 * 结果按 (key, 本地库版本) 缓存 —— useSyncExternalStore 要求快照引用稳定，
 * 否则每次渲染都会拿到新对象，导致无限重渲染。
 */
const trackCache = new Map<string, { rev: number; track: Track }>();
/** 一次性播放的临时曲目（不写入资料库，刷新即失效） */
const ephemeral = new Map<string, Track>();

export function addEphemeral(id: string, track: Track) {
  ephemeral.set(id, track);
}

export function dropEphemeral(id: string) {
  ephemeral.delete(id);
}

export function trackOf(id: string): Track | undefined {
  if (!isLocalId(id)) return trackById[id];
  const eph = ephemeral.get(id);
  if (eph) return eph;
  const key = localKeyOf(id);
  const rev = store.rev;
  const hit = trackCache.get(key);
  if (hit && hit.rev === rev) return hit.track;
  const t = store.track(key);
  if (!t) {
    trackCache.delete(key);
    return undefined;
  }
  const built = localToTrack(t, localStore.lyricsOf(key));
  if (trackCache.size > 400) trackCache.clear();
  trackCache.set(key, { rev, track: built });
  return built;
}

/** 所有库内曲目（在线曲库 + 本地索引），用于汇总视图与搜索。 */
export function allTracks(): Track[] {
  return [...TRACKS, ...Object.keys(store.state.tracks).map((k) => trackOf(LOCAL_PREFIX + k)).filter(Boolean) as Track[]];
}

export const localTrackCount = () => Object.keys(store.state.tracks).length;

/** 封面：本地曲目用派生封面（将来可换成受控提取的真实封面），在线曲目用专辑封面。 */
export function coverFor(track: Track | undefined): string {
  if (!track) return LOCAL_COVER;
  if (track.localKey) {
    const lt = store.track(track.localKey);
    if (lt?.coverUrl) return lt.coverUrl;
    return localCoverFor(track.tint ?? "#5b6472", track.albumId);
  }
  return albumById[track.albumId]?.cover ?? LOCAL_COVER;
}

export const tintFor = (track: Track | undefined) => (track?.localKey ? track.tint ?? "#5b6472" : albumById[track?.albumId ?? "bus"]?.tint ?? "#5b6472");
export { stripExt };

export const fmtTime = (s: number) => {
  const v = Math.max(0, Math.floor(s));
  return `${Math.floor(v / 60)}:${String(v % 60).padStart(2, "0")}`;
};

export const totalMinutes = (ids: string[]) => Math.max(1, Math.round(ids.reduce((a, id) => a + trackById[id].dur, 0) / 60));
