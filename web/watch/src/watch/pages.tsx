import { LayoutNativeSettings, LibraryNativeSettings, PlaybackNativeSettings, NativePickerPage, NativePickerRow, RotaryNativeSettings } from "../settings/nativeSettingsControls";
import { useNativeSettings } from "../settings/nativeSettings";
import { useEffect, useMemo, useRef, useState } from "react";
import { engine } from "../audio/engine";
import { haptic } from "../audio/haptics";
import { Icon } from "../components/Icon";
import { Foot, Glass, Page, Row, Sec, SliderRow, ToggleRow, Waveform, useNow, useWatch, type Route } from "../components/ui";
import {
  ALBUMS,
  ARTISTS,
  PLAYLISTS,
  STATIONS,
  TRACKS,
  albumById,
  artistById,
  coverOf,
  fmtTime,
  playlistById,
  totalMinutes,
  trackById,
  trackOf,
} from "../data/catalog";
import { getPosition, player, useCurrentTrack, useStore, type PlayCtx, type Settings } from "../store/store";
import { store as localStoreRef, useLocal } from "../local/store";
import { LOCAL_PREFIX, coverFor } from "../data/catalog";
import { AudioFxGroup, InterfaceGroup, LibraryToolsGroup, LocalSettingsPage, PlaybackAppearanceGroup, PlaybackBehaviorGroup, renderLocalRoute } from "./localPages";

export const OUTPUTS = [
  { id: "watch", name: "手表扬声器", icon: "watch" },
  { id: "buds", name: "蓝牙耳机", icon: "headphones" },
  { id: "room", name: "客厅音箱", icon: "speaker" },
];

const pct = (v: number) => `${Math.round(v * 100)}%`;
const clamp01 = (v: number) => (v < 0 ? 0 : v > 1 ? 1 : v);

/** 选歌后开始播放并回到播放器（与原项目的“自动播放所选内容”一致）。 */
function usePlay() {
  const { nav } = useWatch();
  return (ids: string[], i: number, ctx: PlayCtx, opts?: { shuffle?: boolean }) => {
    if (!ids.length) return;
    haptic("click");
    player.playTracks(ids, i, ctx, opts);
    nav.toPlayer(1);
  };
}

/** 把 "album:xxx" / "playlist:xxx" 解析成可展示的条目 */
function resolveKey(key: string): { title: string; sub: string; cover?: string; route: Route } | null {
  const [type, id] = key.split(":");
  if (type === "album" && albumById[id]) {
    const a = albumById[id];
    return { title: a.title, sub: a.artist, cover: a.cover, route: { name: "album", id } };
  }
  if (type === "playlist" && id === "fav") return { title: "喜爱的歌曲", sub: "播放列表", route: { name: "playlist", id } };
  if (type === "playlist" && playlistById[id]) {
    const p = playlistById[id];
    return { title: p.title, sub: "播放列表", cover: coverOf(p.tracks[0]), route: { name: "playlist", id } };
  }
  return null;
}

const FavTile = ({ size = 16 }: { size?: number }) => (
  <span className="mx-tile">
    <Icon name="heartFill" size={size} />
  </span>
);

function KeyRow({ k }: { k: string }) {
  const { nav } = useWatch();
  const r = resolveKey(k);
  if (!r) return null;
  return <Row art={r.cover} lead={r.cover ? undefined : <FavTile />} title={r.title} sub={r.sub} onClick={() => nav.push(r.route)} />;
}

function TrackRow({ id, no, art, sub, onPlay }: { id: string; no?: number; art?: boolean; sub?: string; onPlay: () => void }) {
  const cur = useStore((s) => s.queue[s.index]) === id;
  const playing = useStore((s) => s.playing);
  const fav = useStore((s) => s.favorites).includes(id);
  const t = trackOf(id);
  if (!t) return null;
  return (
    <Row
      plain
      art={art ? coverOf(id) : undefined}
      lead={art ? undefined : <span className="mx-row-no">{cur ? <Waveform on={playing} /> : no ?? t.no}</span>}
      title={t.title}
      sub={sub ?? (art ? t.artist : undefined)}
      accent={cur}
      right={
        <>
          {fav && <Icon name="heartFill" size={11} className="acc" />}
          {art ? cur && <Waveform on={playing} /> : <span className="mx-row-val">{fmtTime(t.dur)}</span>}
        </>
      }
      onClick={onPlay}
    />
  );
}

function Actions({ ids, ctx }: { ids: string[]; ctx: PlayCtx }) {
  const play = usePlay();
  return (
    <div data-es className="mx-actions">
      <Glass className="mx-cap" icon="play" size={13} label="播放" onClick={() => play(ids, 0, ctx, { shuffle: false })}>
        播放
      </Glass>
      <Glass className="mx-cap" icon="shuffle" size={14} label="随机播放" onClick={() => play(ids, 0, ctx, { shuffle: true })}>
        随机
      </Glass>
    </div>
  );
}

// ───────────────────────── 菜单（WatchMenuView） ─────────────────────────

function Scrubber() {
  const track = useCurrentTrack();
  const fill = useRef<HTMLElement>(null);
  const cur = useRef<HTMLSpanElement>(null);
  const rem = useRef<HTMLSpanElement>(null);
  const bar = useRef<HTMLDivElement>(null);
  const dragging = useRef(false);

  useEffect(() => {
    let raf = 0;
    let lastSec = -1;
    const loop = () => {
      raf = requestAnimationFrame(loop);
      const pos = getPosition();
      if (fill.current) fill.current.style.width = `${clamp01(pos / track.dur) * 100}%`;
      const sec = Math.floor(pos);
      if (sec !== lastSec) {
        lastSec = sec;
        if (cur.current) cur.current.textContent = fmtTime(pos);
        if (rem.current) rem.current.textContent = `-${fmtTime(track.dur - pos)}`;
      }
    };
    loop();
    return () => cancelAnimationFrame(raf);
  }, [track]);

  const seekTo = (clientX: number) => {
    const r = bar.current?.getBoundingClientRect();
    if (r && r.width > 0) player.seek(clamp01((clientX - r.left) / r.width) * track.dur);
  };

  return (
    <div data-es className="mx-scrub">
      <div className="nm">{track.title}</div>
      <div
        ref={bar}
        className="bar"
        role="slider"
        tabIndex={0}
        aria-label="播放进度"
        aria-valuemin={0}
        aria-valuemax={Math.round(track.dur)}
        aria-valuenow={Math.round(getPosition())}
        onPointerDown={(e) => {
          e.stopPropagation();
          dragging.current = true;
          e.currentTarget.setPointerCapture(e.pointerId);
          seekTo(e.clientX);
        }}
        onPointerMove={(e) => dragging.current && seekTo(e.clientX)}
        onPointerUp={() => (dragging.current = false)}
        onPointerCancel={() => (dragging.current = false)}
        onKeyDown={(e) => {
          if (e.key === "ArrowLeft" || e.key === "ArrowRight") {
            e.stopPropagation();
            player.seek(getPosition() + (e.key === "ArrowRight" ? 5 : -5));
          }
        }}
      >
        <i ref={fill} />
      </div>
      <div className="tm">
        <span ref={cur}>0:00</span>
        <span ref={rem}>-{fmtTime(track.dur)}</span>
      </div>
    </div>
  );
}

function Menu() {
  const { nav } = useWatch();
  const track = useCurrentTrack();
  const fav = useStore((s) => s.favorites).includes(track.id);
  const shuffle = useStore((s) => s.shuffle);
  const repeat = useStore((s) => s.repeat);
  const sleepAt = useStore((s) => s.sleepAt);
  const now = useNow(1000);
  const remMin = sleepAt ? Math.max(1, Math.ceil((sleepAt - now) / 60000)) : 0;
  const tap = (fn: () => void) => () => {
    haptic("click");
    fn();
  };
  return (
    <Page title="音乐">
      <Sec>播放</Sec>
      <Scrubber />
      <Row icon={fav ? "heartFill" : "heart"} title={fav ? "已喜爱" : "喜爱"} role="switch" checked={fav} onClick={tap(() => player.toggleFavorite(track.id))} />
      <Row icon="shuffle" title={shuffle ? "关闭随机播放" : "开启随机播放"} onClick={tap(player.toggleShuffle)} />
      <Row
        icon={repeat === "one" ? "repeat1" : "repeat"}
        title={`循环：${repeat === "off" ? "关闭" : repeat === "all" ? "列表循环" : "单曲循环"}`}
        onClick={tap(player.cycleRepeat)}
      />
      <Row
        icon="moon"
        title="睡眠定时"
        value={sleepAt ? `${remMin} 分钟` : "关闭"}
        onClick={tap(() => player.setSleep(!sleepAt ? 15 : remMin <= 15 ? 30 : remMin <= 30 ? 60 : null))}
      />
      <Sec>发现</Sec>
      <Row icon="play" title="现在收听" chevron onClick={() => nav.push({ name: "listen" })} />
      <Row icon="library" title="资料库" chevron onClick={() => nav.push({ name: "library" })} />
      <Row icon="radio" title="广播" chevron onClick={() => nav.push({ name: "radio" })} />
      <Row icon="search" title="搜索" chevron onClick={() => nav.push({ name: "search" })} />
      <Sec>设备</Sec>
      <Row icon="output" title="音频输出" chevron onClick={() => nav.push({ name: "output" })} />
      <Row icon="gear" title="设置" chevron onClick={() => nav.push({ name: "settings" })} />
    </Page>
  );
}

// ───────────────────────── 浏览 ─────────────────────────

const PICKS: { key: string; tag: string }[] = [
  { key: "album:drive", tag: "新发行" },
  { key: "playlist:weekend", tag: "为你打造" },
  { key: "album:glass", tag: "热门专辑" },
];

function ListenNow() {
  const { nav } = useWatch();
  const recents = useStore((s) => s.recents);
  return (
    <Page title="现在收听">
      {PICKS.map(({ key, tag }) => {
        const r = resolveKey(key)!;
        return (
          <button type="button" key={key} data-es className="mx-card" onClick={() => nav.push(r.route)}>
            <img src={r.cover} alt="" draggable={false} />
            <span className="cap">
              <small>{tag}</small>
              <b>{r.title}</b>
              <span>{r.sub}</span>
            </span>
          </button>
        );
      })}
      <Sec>最近播放</Sec>
      {recents.map((k) => (
        <KeyRow key={k} k={k} />
      ))}
    </Page>
  );
}

function Library() {
  const { nav } = useWatch();
  const count = useLocal((s) => Object.keys(s.state.tracks).length);
  const scanning = useLocal((s) => !!s.state.scan && s.state.scan.phase !== "done");
  const sources = useLocal((s) => s.state.sources.length);
  return (
    <Page title="资料库">
      <Sec>本机</Sec>
      <Row
        icon="folder"
        title="本地音乐"
        sub={scanning ? "正在扫描…" : count ? `${count} 首 · ${sources} 个来源 · 离线可播` : "选择文件夹、导入文件或生成演示库"}
        right={count ? undefined : <span className="mx-row-val">接入</span>}
        chevron
        onClick={() => nav.push({ name: "local" })}
      />
      <Sec>在线</Sec>
      <Row icon="list" title="播放列表" chevron onClick={() => nav.push({ name: "playlists" })} />
      <Row icon="person" title="艺人" chevron onClick={() => nav.push({ name: "artists" })} />
      <Row icon="album" title="专辑" chevron onClick={() => nav.push({ name: "albums" })} />
      <Row icon="note" title="歌曲" chevron onClick={() => nav.push({ name: "songs" })} />
      <Row icon="download" title="已下载" chevron onClick={() => nav.push({ name: "downloaded" })} />
      <Sec>最近添加</Sec>
      {ALBUMS.slice(0, 4).map((a) => (
        <KeyRow key={a.id} k={`album:${a.id}`} />
      ))}
      <Foot>在线曲库、已下载与本地文件共用同一个播放队列与播放器设置。</Foot>
    </Page>
  );
}

function Playlists() {
  const { nav } = useWatch();
  const favCount = useStore((s) => s.favorites).length;
  const localPls = useLocal((st) => st.state.playlists);
  const localFavs = useLocal((st) => st.state.favorites.length);
  return (
    <Page title="播放列表">
      <Sec>在线</Sec>
      <Row lead={<FavTile />} title="喜爱的歌曲" sub={`${favCount} 首歌曲`} onClick={() => nav.push({ name: "playlist", id: "fav" })} />
      {PLAYLISTS.map((p) => (
        <Row key={p.id} art={coverOf(p.tracks[0])} title={p.title} sub={p.desc} onClick={() => nav.push({ name: "playlist", id: p.id })} />
      ))}
      <Sec>本机</Sec>
      <Row icon="heartFill" title="本机喜爱的歌曲" sub={`${localFavs} 首`} chevron onClick={() => nav.push({ name: "localPlaylist", id: "fav" })} />
      {localPls.map((p) => (
        <Row
          key={p.id}
          icon={p.kind === "folder" ? "folder" : p.kind === "smart" ? "sparkle" : "list"}
          title={p.title}
          sub={`${p.trackKeys.length} 首${p.kind === "folder" ? " · 文件夹" : p.kind === "smart" ? " · 关键词" : ""}`}
          chevron
          onClick={() => nav.push({ name: "localPlaylist", id: p.id })}
        />
      ))}
      <Row icon="plus" title="新建本机歌单" sub="普通、关键词或文件夹歌单" chevron onClick={() => nav.push({ name: "localEdit" })} />
      <Foot>在线与本机歌单共享同一个播放队列；本机歌单引用文件指纹，移出索引后记录会保留。</Foot>
    </Page>
  );
}

function PlaylistPage({ id }: { id: string }) {
  const play = usePlay();
  const favs = useStore((s) => s.favorites);
  const isFav = id === "fav";
  const p = playlistById[id];
  const ids = isFav ? favs : p?.tracks ?? [];
  const title = isFav ? "喜爱的歌曲" : p?.title ?? "播放列表";
  const ctx: PlayCtx = { type: "playlist", id, name: title };
  return (
    <Page title="播放列表">
      <div data-es className="mx-colhead">
        {isFav ? <FavTile size={36} /> : <img src={coverOf(ids[0])} alt="" draggable={false} />}
        <h2>{title}</h2>
        <div className="meta">{isFav ? "你标记为喜爱的歌曲" : p?.desc}</div>
      </div>
      {ids.length ? (
        <>
          <Actions ids={ids} ctx={ctx} />
          {ids.map((tid, i) => (
            <TrackRow key={tid} id={tid} art onPlay={() => play(ids, i, ctx)} />
          ))}
          <Foot>
            {ids.length} 首歌曲 · {totalMinutes(ids)} 分钟
          </Foot>
        </>
      ) : (
        <div data-es className="mx-empty">
          <b>还没有歌曲</b>在菜单的“播放”中轻点“喜爱”即可添加。
        </div>
      )}
    </Page>
  );
}

function Albums() {
  const { nav } = useWatch();
  const localAlbums = useMemo(() => {
    const g = new Map<string, { n: number; cover?: string; artist: string }>();
    for (const t of Object.values(localStoreRef.read((st) => st.tracks))) {
      const k = t.album || "未知专辑";
      const cur = g.get(k);
      if (cur) cur.n++;
      else g.set(k, { n: 1, cover: coverFor(trackOf(LOCAL_PREFIX + t.key)), artist: t.albumArtist || t.artist });
    }
    return [...g.entries()];
  }, [useLocal((st) => st.state.tracks)]);
  return (
    <Page title="专辑">
      <Sec>在线</Sec>
      {ALBUMS.map((a) => (
        <Row key={a.id} art={a.cover} title={a.title} sub={a.artist} onClick={() => nav.push({ name: "album", id: a.id })} />
      ))}
      <Sec>本机</Sec>
      {localAlbums.length === 0 && (
        <Row icon="folder" title="还没有本地专辑" sub="导入或扫描本地音乐后会出现在这里" chevron onClick={() => nav.push({ name: "localAdd" })} />
      )}
      {localAlbums.map(([name, g]) => (
        <Row key={name} art={g.cover} title={name} sub={`${g.artist} · 本机 · ${g.n} 首`} onClick={() => nav.push({ name: "localAlbum", album: name })} />
      ))}
    </Page>
  );
}

function AlbumPage({ id }: { id: string }) {
  const { nav } = useWatch();
  const play = usePlay();
  const dl = useStore((s) => s.downloads[id]);
  const a = albumById[id];
  const ctx: PlayCtx = { type: "album", id, name: a.title };
  return (
    <Page title="专辑">
      <div data-es className="mx-colhead">
        <img src={a.cover} alt="" draggable={false} />
        <h2>{a.title}</h2>
        <button type="button" className="by" onClick={() => nav.push({ name: "artist", id: a.artistId })}>
          {a.artist}
        </button>
        <div className="meta">
          {a.genre} · {a.year}
        </div>
      </div>
      <Actions ids={a.tracks} ctx={ctx} />
      {a.tracks.map((tid, i) => (
        <TrackRow key={tid} id={tid} onPlay={() => play(a.tracks, i, ctx)} />
      ))}
      <div style={{ height: 8 }} />
      <Row
        icon={dl === 1 ? "check" : "download"}
        title={dl === undefined ? "下载专辑" : dl < 1 ? `正在下载 ${Math.round(dl * 100)}%` : "已下载"}
        sub={dl === 1 ? "轻点移除下载" : undefined}
        onClick={() => {
          haptic("click");
          if (dl === 1) player.removeDownload(id);
          else player.startDownload(id);
        }}
      />
      <Foot>
        {a.tracks.length} 首歌曲 · {totalMinutes(a.tracks)} 分钟
      </Foot>
    </Page>
  );
}

function Artists() {
  const { nav } = useWatch();
  const localArtists = useMemo(() => {
    const g = new Map<string, { n: number; cover?: string }>();
    for (const t of Object.values(localStoreRef.read((st) => st.tracks))) {
      const k = t.artist || "未知艺人";
      const cur = g.get(k);
      if (cur) cur.n++;
      else g.set(k, { n: 1, cover: coverFor(trackOf(LOCAL_PREFIX + t.key)) });
    }
    return [...g.entries()];
  }, [useLocal((st) => st.state.tracks)]);
  return (
    <Page title="艺人">
      <Sec>在线</Sec>
      {ARTISTS.map((a) => (
        <Row key={a.id} art={a.cover} artRound title={a.name} onClick={() => nav.push({ name: "artist", id: a.id })} />
      ))}
      <Sec>本机</Sec>
      {localArtists.length === 0 && (
        <Row icon="folder" title="还没有本地艺人" sub="导入或扫描本地音乐后会出现在这里" chevron onClick={() => nav.push({ name: "localAdd" })} />
      )}
      {localArtists.map(([name, g]) => (
        <Row key={name} art={g.cover} artRound title={name} sub={`本机 · ${g.n} 首`} onClick={() => nav.push({ name: "localArtist", artist: name })} />
      ))}
    </Page>
  );
}

function ArtistPage({ id }: { id: string }) {
  const { nav } = useWatch();
  const play = usePlay();
  const a = artistById[id];
  const ids = a.albums.flatMap((al) => albumById[al].tracks);
  const ctx: PlayCtx = { type: "artist", id, name: a.name };
  return (
    <Page title="艺人">
      <div data-es className="mx-colhead">
        <img data-round="true" src={a.cover} alt="" draggable={false} />
        <h2>{a.name}</h2>
        <div className="meta">{albumById[a.albums[0]].genre}</div>
      </div>
      <Actions ids={ids} ctx={ctx} />
      <Sec>专辑</Sec>
      {a.albums.map((al) => (
        <Row key={al} art={albumById[al].cover} title={albumById[al].title} sub={String(albumById[al].year)} onClick={() => nav.push({ name: "album", id: al })} />
      ))}
      <Sec>歌曲</Sec>
      {ids.map((tid, i) => (
        <TrackRow key={tid} id={tid} no={i + 1} onPlay={() => play(ids, i, ctx)} />
      ))}
    </Page>
  );
}

const SORTED = TRACKS.map((t) => t.id).sort((a, b) => trackById[a].title.localeCompare(trackById[b].title, "zh-Hans-CN"));

function Songs() {
  const { nav } = useWatch();
  const play = usePlay();
  const localMap = useLocal((st) => st.state.tracks);
  const localList = useMemo(
    () => Object.values(localMap).sort((a, b) => (a.title || "").localeCompare(b.title || "", "zh-Hans-CN")),
    [localMap],
  );
  const localIds = localList.map((t) => LOCAL_PREFIX + t.key);
  const ctxOnline: PlayCtx = { type: "songs", id: "all", name: "歌曲" };
  const ctxLocal: PlayCtx = { type: "songs", id: "local", name: "本机歌曲" };
  return (
    <Page title="歌曲">
      <Row icon="shuffle" title="随机播放" sub={`在线 ${SORTED.length} 首${localIds.length ? ` · 本机 ${localIds.length} 首` : ""}`} onClick={() => play(SORTED, 0, ctxOnline, { shuffle: true })} />
      <Sec>在线</Sec>
      {SORTED.map((tid, i) => (
        <TrackRow key={tid} id={tid} art onPlay={() => play(SORTED, i, ctxOnline)} />
      ))}
      <Sec>本机</Sec>
      {localIds.length === 0 && (
        <Row icon="folder" title="还没有本地歌曲" sub="扫描文件夹或导入文件后显示在这里" chevron onClick={() => nav.push({ name: "localAdd" })} />
      )}
      {localIds.length > 0 && (
        <Glass className="mx-cap" icon="shuffle" size={14} label="随机播放本机" onClick={() => play(localIds, 0, ctxLocal, { shuffle: true })}>
          本机随机播放
        </Glass>
      )}
      {localList.map((t, i) => (
        <Row
          key={t.key}
          plain
          art={coverFor(trackOf(localIds[i]))}
          title={t.title || t.path.split("/").pop() || "未命名"}
          sub={t.artist || "未知艺人"}
          accent={false}
          right={<span className="mx-row-val">{fmtTime(t.dur)}</span>}
          onClick={() => play(localIds, i, ctxLocal)}
        />
      ))}
    </Page>
  );
}

function Downloaded() {
  const { nav } = useWatch();
  const dls = useStore((s) => s.downloads);
  const ids = Object.keys(dls).filter((k) => albumById[k]);
  return (
    <Page title="已下载">
      {ids.length ? (
        <>
          {ids.map((k) => {
            const a = albumById[k];
            const v = dls[k];
            return (
              <Row key={k} art={a.cover} title={a.title} sub={v < 1 ? `正在下载 ${Math.round(v * 100)}%` : a.artist} onClick={() => nav.push({ name: "album", id: k })} />
            );
          })}
          <Foot>已下载的音乐无需连接网络即可播放。</Foot>
        </>
      ) : (
        <div data-es className="mx-empty">
          <b>没有已下载的音乐</b>打开任意专辑，轻点“下载专辑”。
        </div>
      )}
    </Page>
  );
}

function Radio() {
  const play = usePlay();
  return (
    <Page title="广播">
      {STATIONS.map((st) => (
        <button
          type="button"
          key={st.id}
          data-es
          className="mx-station"
          style={{ background: st.bg }}
          onClick={() => play(st.pool, 0, { type: "station", id: st.id, name: st.name }, { shuffle: true })}
        >
          {st.live && (
            <span className="live">
              <Icon name="radio" size={12} />
              直播
            </span>
          )}
          <b>{st.name}</b>
          <span className="d">{st.desc}</span>
        </button>
      ))}
      <Foot>电台会连续播放相近风格的音乐。</Foot>
    </Page>
  );
}

const SUGGEST = ["花信風", "City Pop", "夜航船", "纯音乐", "Summer", "慢热"];

function Search() {
  const { nav } = useWatch();
  const play = usePlay();
  const history = useStore((s) => s.history);
  const [q, setQ] = useState("");
  const term = q.trim().toLowerCase();
  const localMap = useLocal((st) => st.state.tracks);
  const res = useMemo(() => {
    if (!term) return null;
    const hit = (s: string) => s.toLowerCase().includes(term);
    const local = Object.values(localMap)
      .filter((t) => hit(`${t.title} ${t.artist} ${t.album}`))
      .sort((a, b) => (a.title || "").localeCompare(b.title || "", "zh-Hans-CN"));
    return {
      local,
      tracks: TRACKS.filter((t) => {
        const al = albumById[t.albumId];
        return hit(`${t.title} ${t.artist} ${al.title} ${al.genre} ${t.lyrics ? "" : "纯音乐 instrumental"}`);
      })
        .map((t) => t.id)
        .slice(0, 10),
      albums: ALBUMS.filter((a) => hit(`${a.title} ${a.artist} ${a.genre}`)),
      artists: ARTISTS.filter((a) => hit(a.name)),
    };
  }, [term, localMap]);
  const commit = () => player.addHistory(q);
  const none = res && !res.tracks.length && !res.albums.length && !res.artists.length && !res.local.length;

  return (
    <Page title="搜索">
      <label data-es className="mx-search">
        <Icon name="search" size={15} />
        <input
          value={q}
          onChange={(e) => setQ(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") {
              commit();
              e.currentTarget.blur();
            }
          }}
          placeholder="艺人、歌曲、专辑"
          aria-label="搜索"
          enterKeyHint="search"
          autoComplete="off"
          spellCheck={false}
        />
        {q && (
          <button type="button" aria-label="清除" onClick={() => setQ("")}>
            <Icon name="xmark" size={13} />
          </button>
        )}
      </label>

      {!res && (
        <>
          {history.length > 0 && (
            <>
              <Sec>最近搜索</Sec>
              {history.map((h) => (
                <Row key={h} icon="clock" title={h} onClick={() => setQ(h)} />
              ))}
              <Row title="清除记录" accent onClick={() => player.clearHistory()} />
            </>
          )}
          <Sec>试试搜索</Sec>
          <div data-es className="mx-chips">
            {SUGGEST.map((s) => (
              <button type="button" key={s} className="mx-chip" onClick={() => setQ(s)}>
                {s}
              </button>
            ))}
          </div>
        </>
      )}

      {none && (
        <div data-es className="mx-empty">
          <b>无结果</b>在线与本机都没有找到“{q.trim()}”，换个关键词试试。
        </div>
      )}

      {res && res.artists.length > 0 && <Sec>艺人</Sec>}
      {res?.artists.map((a) => (
        <Row key={a.id} art={a.cover} artRound title={a.name} onClick={() => (commit(), nav.push({ name: "artist", id: a.id }))} />
      ))}
      {res && res.albums.length > 0 && <Sec>专辑</Sec>}
      {res?.albums.map((a) => (
        <Row key={a.id} art={a.cover} title={a.title} sub={a.artist} onClick={() => (commit(), nav.push({ name: "album", id: a.id }))} />
      ))}
      {res && res.tracks.length > 0 && <Sec>歌曲</Sec>}
      {res?.tracks.map((tid, i) => (
        <TrackRow key={tid} id={tid} art onPlay={() => (commit(), play(res.tracks, i, { type: "search", id: term, name: `“${q.trim()}”` }))} />
      ))}
      {res && res.local.length > 0 && <Sec>本机歌曲</Sec>}
      {res?.local.map((t, i) => {
        const ids = res.local.map((x) => LOCAL_PREFIX + x.key);
        return (
          <Row
            key={t.key}
            plain
            art={coverFor(trackOf(ids[i]))}
            title={t.title || t.path.split("/").pop() || "未命名"}
            sub={t.artist || "未知艺人"}
            right={<span className="mx-row-val">{fmtTime(t.dur)}</span>}
            onClick={() => (commit(), play(ids, i, { type: "search", id: `local:${term}`, name: `“${q.trim()}”` }))}
          />
        );
      })}
    </Page>
  );
}

// ───────────────────────── 设置（WatchSettingsView 及子页） ─────────────────────────

type PickerKey = "wordAnim" | "prevBehavior" | "crownAction";
const PICKERS: Record<PickerKey, { title: string; options: { v: string; name: string; sub?: string }[] }> = {
  wordAnim: {
    title: "逐字动效",
    options: [
      { v: "smooth", name: "流畅", sub: "最高 60 帧" },
      { v: "eco", name: "省电", sub: "限制为 30 帧" },
    ],
  },
  crownAction: {
    title: "旋转控制",
    options: [
      { v: "volume", name: "音量", sub: "旋转调节播放器音量" },
      { v: "seek", name: "播放进度", sub: "旋转快进或快退" },
      { v: "track", name: "切换歌曲", sub: "旋转一格切到上 / 下一首" },
    ],
  },
  prevBehavior: {
    title: "上一首按钮",
    options: [
      { v: "restart", name: "超过 5 秒时从头播放" },
      { v: "always", name: "始终播放上一首" },
    ],
  },
};

function PickerRow({ id, disabled = false }: { id: PickerKey; disabled?: boolean }) {
  const { nav } = useWatch();
  const v = useStore((s) => s.settings[id]);
  const p = PICKERS[id];
  return <Row title={p.title} sub={p.options.find((o) => o.v === v)?.name} chevron disabled={disabled} dim={disabled} onClick={() => nav.push({ name: "picker", id })} />;
}

function PickerPage({ id }: { id: string }) {
  return id.startsWith("native:") ? <NativePickerPage id={id.slice(7)} /> : <ReferencePickerPage id={id} />;
}

function ReferencePickerPage({ id }: { id: string }) {
  const { nav } = useWatch();
  const key = (id in PICKERS ? id : "wordAnim") as PickerKey;
  const v = useStore((s) => s.settings[key]);
  const p = PICKERS[key];
  return (
    <Page title={p.title}>
      {p.options.map((o) => (
        <Row
          key={o.v}
          title={o.name}
          sub={o.sub}
          check={v === o.v}
          role="radio"
          checked={v === o.v}
          onClick={() => {
            haptic("click");
            player.setSetting(key, o.v as Settings[PickerKey]);
            window.setTimeout(nav.pop, 180);
          }}
        />
      ))}
    </Page>
  );
}

function SettingsRoot() {
  const { nav } = useWatch();
  return (
    <Page title="设置">
      <Sec>播放器</Sec>
      <Row icon="speaker" title="音频与音效" chevron onClick={() => nav.push({ name: "setAudio" })} />
      <Row icon="repeat" title="播放行为" chevron onClick={() => nav.push({ name: "setPlayback" })} />
      <Row icon="tap" title="播放器控件" chevron onClick={() => nav.push({ name: "setControls" })} />
      <Sec>外观</Sec>
      <Row icon="album" title="主题与背景" sub="内置主题与自定义背景" chevron onClick={() => nav.push({ name: "localThemes" })} />
      <Row icon="eye" title="播放器外观" sub="背景模糊、封面与信息显示" chevron onClick={() => nav.push({ name: "setAppearance" })} />
      <Sec>歌词</Sec>
      <Row icon="lyrics" title="歌词动效" sub="逐字、翻译、辉光、焦点与提前量" chevron onClick={() => nav.push({ name: "setLyrics" })} />
      <Sec>资料库</Sec>
      <Row icon="library" title="来源与扫描" sub="授权来源、扫描规则、导入导出、无线接收" chevron onClick={() => nav.push({ name: "setLibrary" })} />
      <Sec>手表</Sec>
      <Row icon="watch" title="触感与显示" chevron onClick={() => nav.push({ name: "setWatch" })} />
      <Row icon="battery" title="电池与省电" chevron onClick={() => nav.push({ name: "setBattery" })} />
      <Sec>数据</Sec>
      <Row icon="folder" title="存储与数据" chevron onClick={() => nav.push({ name: "setStorage" })} />
      <Row icon="note" title="关于" chevron onClick={() => nav.push({ name: "about" })} />
    </Page>
  );
}

/** 设置 → 音乐库：来源、规则与导入导出（本地文件是音乐库的一部分，不是一个独立设置）。 */
function SetLibrary() {
  return (
    <Page title="音乐库">
      <LibraryToolsGroup />
      <LibraryNativeSettings />
    </Page>
  );
}

/** 设置 → 存储与数据：用量、主题、清空。 */
function SetStorage() {
  return <LocalSettingsPage />;
}

function SetAudio() {
  const volume = useStore((s) => s.volume);
  const sound = useStore((s) => s.settings.sound);
  return (
    <Page title="音频">
      <Sec>播放器音量</Sec>
      <SliderRow label="当前音量" text={pct(volume)} value={volume} min={0} max={1} onChange={player.setVolume} />
      <Foot>在“正在播放”页转动数码表冠也可以调节音量。</Foot>
      <Sec>输出</Sec>
      <ToggleRow
        title="声音"
        on={sound}
        onChange={(v) => {
          if (v) engine.unlock();
          player.setSetting("sound", v);
        }}
      />
      <Foot>伴奏由浏览器实时合成；关闭后仅静音，播放进度不受影响。</Foot>
      <AudioFxGroup />
    </Page>
  );
}

function SetPlayback() {
  const s = useStore((st) => st.settings);
  const repeat = useStore((st) => st.repeat);
  const shuffle = useStore((st) => st.shuffle);
  return (
    <Page title="播放行为">
      <Sec>播放队列</Sec>
      <Row
        title="循环模式"
        sub={repeat === "off" ? "关闭" : repeat === "all" ? "列表循环" : "单曲循环"}
        onClick={() => {
          haptic("click");
          player.cycleRepeat();
        }}
      />
      <ToggleRow title="随机播放" on={shuffle} onChange={player.setShuffle} />
      <Sec>操作</Sec>
      <ToggleRow title="队列结束后自动续播" on={s.autoplay} onChange={(v) => player.setSetting("autoplay", v)} />
      <PickerRow id="prevBehavior" />
      <Foot>队列播完后，继续播放资料库中的其他歌曲。</Foot>
      <PlaybackBehaviorGroup />
      <PlaybackNativeSettings />
    </Page>
  );
}

function SetAppearance() {
  const { shape } = useWatch();
  const round = shape === "round";
  const s = useStore((st) => st.settings);
  const set = player.setSetting;
  return (
    <Page title="播放器外观">
      <Sec>进度</Sec>
      <ToggleRow title="显示进度条" on={s.showProgress} onChange={(v) => set("showProgress", v)} />
      <Foot>{round ? "圆屏：播放进度沿屏幕边缘的表圈走一圈。" : "方屏：播放进度环绕封面描边一周。"}关闭后，仅在拖动进度时临时显示。</Foot>
      <Sec>背景</Sec>
      <ToggleRow title="动态模糊" on={s.dynamicBlurEnabled} onChange={(v) => set("dynamicBlurEnabled", v)} />
      <SliderRow label="模糊半径" text={String(Math.round(s.bgBlur))} value={s.bgBlur} min={8} max={32} onChange={(v) => set("bgBlur", v)} />
      <SliderRow label="变暗程度" text={pct(s.bgDim)} value={s.bgDim} min={0.35} max={0.85} onChange={(v) => set("bgDim", v)} />
      <SliderRow label="饱和度" text={pct(s.bgSat)} value={s.bgSat} min={0.5} max={1.5} onChange={(v) => set("bgSat", v)} />
      <Sec>封面与信息</Sec>
      <ToggleRow title="暂停时缩小封面" on={s.shrinkPaused} onChange={(v) => set("shrinkPaused", v)} />
      <ToggleRow title="显示歌手" on={s.showArtist} onChange={(v) => set("showArtist", v)} />
      <ToggleRow title="队列放在歌词右侧" on={s.queueAfterLyrics} onChange={(v) => set("queueAfterLyrics", v)} />
      <ToggleRow title="显示音量按钮" on={s.volButton} onChange={(v) => set("volButton", v)} />
      <Foot>
        轻点音量按钮会{round ? "在表圈上显示音量弧" : "展开音量轨（可直接拖动）"}。若表冠正用于其他操作，会临时切换为调节音量，3 秒无操作后恢复。
      </Foot>
      <PlaybackAppearanceGroup />
      <Foot>外观更改会立即应用到正在播放界面；在线与本机曲目共用。</Foot>
      <LayoutNativeSettings />
    </Page>
  );
}

function SetLyrics() {
  const s = useStore((st) => st.settings);
  const set = player.setSetting;
  return (
    <Page title="歌词动效">
      <Sec>内容</Sec>
      <ToggleRow title="逐字高亮" on={s.wordByWord} onChange={(v) => set("wordByWord", v)} />
      <ToggleRow title="显示翻译" on={s.showTrans} onChange={(v) => set("showTrans", v)} />
      <ToggleRow title="显示发音（罗马音）" on={s.showRoma} onChange={(v) => set("showRoma", v)} />
      <SliderRow label="罗马音大小" text={pct(s.romaScale)} value={s.romaScale} min={0.45} max={0.85} disabled={!s.showRoma} onChange={(v) => set("romaScale", v)} />
      <SliderRow label="罗马音亮度" text={pct(s.romaOpacity)} value={s.romaOpacity} min={0.4} max={1} disabled={!s.showRoma} onChange={(v) => set("romaOpacity", v)} />

      <Sec>逐字与时间轴刷新率</Sec>
      <PickerRow id="wordAnim" />
      <Foot>“流畅”使用最高 60 帧连续进度，“省电”限制为 30 帧。</Foot>

      <Sec>辉光</Sec>
      <ToggleRow title="歌词辉光" on={s.glow} onChange={(v) => set("glow", v)} />
      <SliderRow label="逐字光效强度" text={pct(s.glowIntensity)} value={s.glowIntensity} min={0} max={1.5} disabled={!s.glow} onChange={(v) => set("glowIntensity", v)} />
      <Foot>辉光出现在句中被拖长的长音上。</Foot>

      <Sec>渐进模糊</Sec>
      <SliderRow label="基础模糊强度" text={pct(s.blur)} value={s.blur} min={0} max={1.5} onChange={(v) => set("blur", v)} />
      <SliderRow label="默认逐句模糊加强" text={pct(s.distBlur)} value={s.distBlur} min={0} max={1.5} onChange={(v) => set("distBlur", v)} />
      <SliderRow label="非焦点歌词变暗" text={pct(s.dim)} value={s.dim} min={0} max={1} onChange={(v) => set("dim", v)} />
      <ToggleRow title="手动浏览时统一变暗" on={s.uniformBrowse} onChange={(v) => set("uniformBrowse", v)} />

      <Sec>时序与焦点</Sec>
      <SliderRow label="歌词提前量" text={`${s.advance.toFixed(2)} 秒`} value={s.advance} min={-0.5} max={0.8} step={0.05} onChange={(v) => set("advance", v)} />
      <SliderRow label="当前歌词大小" text={s.lineScale.toFixed(2)} value={s.lineScale} min={1} max={1.15} step={0.01} onChange={(v) => set("lineScale", v)} />
      <SliderRow label="焦点垂直位置" text={`距顶部 ${pct(s.focusPos)}`} value={s.focusPos} min={0.12} max={0.5} step={0.01} onChange={(v) => set("focusPos", v)} />

      <Sec>逐字动效</Sec>
      <SliderRow label="长音判定阈值" text={`${s.longTone.toFixed(2)} 秒`} value={s.longTone} min={0.3} max={1.5} step={0.05} onChange={(v) => set("longTone", v)} />
      <SliderRow label="长音膨胀大小" text={pct(s.longExpand)} value={s.longExpand} min={0} max={0.15} step={0.01} onChange={(v) => set("longExpand", v)} />
    </Page>
  );
}

/** 进度条、表冠旋转控制、音量按钮。说明文案随屏幕形状变化。 */
function SetControls() {
  const { shape } = useWatch();
  const s = useStore((st) => st.settings);
  const native = useNativeSettings();
  const round = shape === "round";
  return (
    <Page title="播放器控件">
      <Sec>进度</Sec>
      <NativePickerRow id="progressGesture" />
      <Sec>{round ? "数码表冠与表圈" : "数码表冠"}</Sec>
      <RotaryNativeSettings />
      <PickerRow id="crownAction" disabled={!native.rotaryEnabled} />
      <Foot>在“正在播放”页转动{round ? "表冠或旋转表圈" : "表冠"}时执行的操作。</Foot>
      <InterfaceGroup />
    </Page>
  );
}

function SetBattery() {
  const battery = useStore((st) => st.battery);
  const lowPower = useStore((st) => st.lowPower);
  const lpAuto = useStore((st) => st.lpAuto);
  const s = useStore((st) => st.settings);
  return (
    <Page title="电池与省电">
      <Sec>电量</Sec>
      <SliderRow label="模拟电量" text={`${battery}%`} value={battery} min={1} max={100} step={1} bump={5} onChange={player.setBattery} />
      <Foot>演示用：电量会随播放缓慢下降，也可以直接在这里调整。</Foot>
      <Sec>省电模式</Sec>
      <ToggleRow title="省电模式" sub={lowPower && lpAuto ? "已因低电量自动开启" : undefined} on={lowPower} onChange={player.setLowPower} />
      <Foot>关闭玻璃与背景模糊，播放器背景改为纯黑；歌词去掉模糊和辉光并限制为 30 帧；停用始终显示，更快熄屏。</Foot>
      <ToggleRow title="低电量时自动开启" on={s.autoLowPower} onChange={(v) => player.setSetting("autoLowPower", v)} />
      <SliderRow
        label="开启阈值"
        text={`${s.lpThreshold}%`}
        value={s.lpThreshold}
        min={5}
        max={50}
        step={5}
        disabled={!s.autoLowPower}
        onChange={(v) => player.setSetting("lpThreshold", v)}
      />
      <Foot>电量降到阈值及以下时自动开启；回到阈值以上后，自动开启的省电模式会自动关闭。</Foot>
    </Page>
  );
}

function SetWatch() {
  const s = useStore((st) => st.settings);
  return (
    <Page title="触感与显示">
      <ToggleRow title="触感反馈" on={s.haptics} onChange={(v) => player.setSetting("haptics", v)} />
      <Foot>转动表冠、切换开关和翻页时给出轻微的“嗒”声；在支持的手机上同时振动。</Foot>
      <ToggleRow title="始终显示" on={s.aod} onChange={(v) => player.setSetting("aod", v)} />
      <Foot>放下手腕后屏幕变暗但保持显示。关闭后屏幕会熄灭，轻点或按下表冠唤醒。省电模式下此项不生效。</Foot>
    </Page>
  );
}

function Output() {
  const out = useStore((st) => st.output);
  return (
    <Page title="音频输出">
      {OUTPUTS.map((o) => (
        <Row
          key={o.id}
          icon={o.icon}
          title={o.name}
          check={out === o.id}
          role="radio"
          checked={out === o.id}
          onClick={() => {
            haptic("click");
            player.setOutput(o.id);
          }}
        />
      ))}
      <Foot>演示环境中仅切换显示的设备，声音始终从本机播放。</Foot>
    </Page>
  );
}

function About() {
  return (
    <Page title="关于">
      <Row title="版本" value="2.1 (26)" />
      <Row title="曲库" value={`${TRACKS.length} 首`} />
      <Foot>
        界面布局、歌词动效与默认参数参照开源项目 MeloX 的 watchOS 端实现。曲目、艺人与歌词均为演示用原创内容，伴奏为实时合成；封面为生成图像与 Pexels
        图库摄影。
      </Foot>
    </Page>
  );
}

export function renderRoute(r: Route) {
  if (r.name.startsWith("local")) return renderLocalRoute(r);
  switch (r.name) {
    case "player":
      return null;
    case "menu":
      return <Menu />;
    case "listen":
      return <ListenNow />;
    case "library":
      return <Library />;
    case "playlists":
      return <Playlists />;
    case "playlist":
      return <PlaylistPage id={r.id} />;
    case "albums":
      return <Albums />;
    case "album":
      return <AlbumPage id={r.id} />;
    case "artists":
      return <Artists />;
    case "artist":
      return <ArtistPage id={r.id} />;
    case "songs":
      return <Songs />;
    case "downloaded":
      return <Downloaded />;
    case "radio":
      return <Radio />;
    case "search":
      return <Search />;
    case "settings":
      return <SettingsRoot />;
    case "setAudio":
      return <SetAudio />;
    case "setPlayback":
      return <SetPlayback />;
    case "setAppearance":
      return <SetAppearance />;
    case "setLyrics":
      return <SetLyrics />;
    case "setWatch":
      return <SetWatch />;
    case "setControls":
      return <SetControls />;
    case "setBattery":
      return <SetBattery />;
    case "setLibrary":
      return <SetLibrary />;
    case "setStorage":
      return <SetStorage />;
    case "picker":
      return <PickerPage id={r.id} />;
    case "output":
      return <Output />;
    case "about":
      return <About />;
  }
}
