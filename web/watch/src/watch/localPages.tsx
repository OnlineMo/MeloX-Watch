import { NativePickerRow, ResetNativeSettings } from "../settings/nativeSettingsControls";
import { useEffect, useMemo, useRef, useState } from "react";
import { engine } from "../audio/engine";
import { haptic } from "../audio/haptics";
import { Icon } from "../components/Icon";
import { Foot, Glass, Page, Row, Sec, SliderRow, ToggleRow, Waveform, useNow, useWatch, type Route } from "../components/ui";
import { LOCAL_PREFIX, albumById, allTracks, coverFor, fmtTime, isLocalId, playlistById, tintFor, trackOf, type Track } from "../data/catalog";
import { localAudio } from "../local/audio";
import { buildDemoLibrary, renderWav, lyricsToLrc } from "../local/sandbox";
import { db, requestPersist, storageEstimate, isMemoryOnly } from "../local/db";
import { EQ_PRESETS, ALL_TRACKS, download, exportLrc, local, store, useLocal } from "../local/store";
import { readTags, writeTagsTo, canWriteTags } from "../local/tags";
import type { LocalPlaylist, LocalSource, LocalTrack } from "../local/types";
import { playOnce, player, useStore } from "../store/store";

// ───────────────────────── 小工具 ─────────────────────────

const KB = 1024;
const fmtSize = (n: number) => (n < KB ? `${n} B` : n < KB * KB ? `${(n / KB).toFixed(0)} KB` : `${(n / KB / KB).toFixed(1)} MB`);
const fmtDur = (s: number) => (s >= 3600 ? `${Math.floor(s / 3600)} 小时 ${Math.round((s % 3600) / 60)} 分` : s >= 60 ? `${Math.floor(s / 60)} 分 ${Math.round(s % 60)} 秒` : `${Math.round(s)} 秒`);
const fmtDate = (t: number) => {
  const d = new Date(t);
  return `${d.getMonth() + 1}月${d.getDate()}日 ${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
};
const titleOf = (t?: LocalTrack | null) => (t ? t.alias || t.title : "（缺失）");
const fmt = (track: Track | undefined, id: string) => (track ? track.dur : 0) && id;
void fmt;

function usePlay() {
  const { nav } = useWatch();
  return (ids: string[], i: number, ctx: { type: "songs" | "album" | "playlist" | "artist"; id: string; name: string }, opts?: { shuffle?: boolean }) => {
    if (!ids.length) return;
    haptic("click");
    player.playTracks(ids, i, ctx, opts);
    nav.toPlayer(1);
  };
}

/** 本地曲目行（复用在线播放器同款 Row，状态与徽标按本地语义给出） */
function LRow({
  t,
  no,
  ctx,
  ids,
  i,
  right,
}: {
  t: LocalTrack;
  no?: number;
  ctx: { type: "songs" | "album" | "playlist" | "artist"; id: string; name: string };
  ids: string[];
  i: number;
  right?: React.ReactNode;
}) {
  const play = usePlay();
  const { nav } = useWatch();
  // 长按 0.45 秒打开曲目详情（轻点仍是播放，符合手表上的直觉）
  const timer = useRef(0);
  const longRef = useRef(false);
  const press = () => {
    longRef.current = false;
    window.clearTimeout(timer.current);
    timer.current = window.setTimeout(() => {
      longRef.current = true;
      haptic("click");
      nav.push({ name: "localTrack", trackKey: t.key });
    }, 450);
  };
  const release = () => window.clearTimeout(timer.current);
  const id = LOCAL_PREFIX + t.key;
  const cur = useStore((s) => s.queue[s.index]) === id;
  const playing = useStore((s) => s.playing);
  const fav = useLocal((s) => s.state.favorites.includes(t.key));
  const bad = t.status !== "ok";
  return (
    <div className="lz-press" onPointerDown={press} onPointerUp={release} onPointerLeave={release} onPointerCancel={release}>
    <Row
      plain
      lead={
        <span className="mx-row-no" data-bad={bad || undefined}>
          {cur ? <Waveform on={playing} /> : no ?? t.no ?? "♪"}
        </span>
      }
      art={undefined}
      title={titleOf(t)}
      sub={bad ? (t.status === "revoked" ? "授权失效 · 记录保留" : t.status === "missing" ? "文件缺失 · 记录保留" : "标签/解码异常") : `${t.artist} · ${t.album}`}
      accent={cur}
      dim={bad}
      right={
        <>
          {fav && <Icon name="heartFill" size={11} className="acc" />}
          {right ?? <span className="mx-row-val">{t.dur ? fmtTime(t.dur) : "--:--"}</span>}
        </>
      }
      onClick={() => {
        if (longRef.current) {
          longRef.current = false;
          return;
        }
        if (bad) return nav.push({ name: "localTrack", trackKey: t.key });
        play(ids, i, ctx);
      }}
    />
    </div>
  );
}

/** 无授权/空库时给接入入口，而不是一片空白（F-001 / F-121）。 */
function EmptyLibrary({ onPick, onDemo, text, busy }: { onPick: () => void; onDemo: () => void; text?: string; busy?: boolean }) {
  return (
    <div data-es className="mx-empty">
      <b>资料库里还没有本地音乐</b>
      {text ?? "授权一个文件夹，或导入几个音频文件；无需账号与网络。"}
      <div className="lz-empty-actions">
        <Glass className="mx-cap" icon="folder" size={14} label="添加来源" onClick={onPick}>
          添加来源
        </Glass>
        <Glass className="mx-cap" icon="sparkle" size={14} label="生成演示库" onClick={onDemo}>
          {busy ? "生成中…" : "演示库"}
        </Glass>
      </div>
    </div>
  );
}

// ───────────────────────── 首页（F-001） ─────────────────────────

export function LocalHome() {
  const { nav } = useWatch();
  const count = useLocal((s) => Object.keys(s.state.tracks).length);
  const favs = useLocal((s) => s.state.favorites.length);
  const sources = useLocal((s) => s.state.sources);
  const scan = useLocal((s) => s.state.scan);
  const stats = useLocal((s) => s.state.stats);
  const notice = useLocal((s) => s.state.notice);
  const [busy, setBusy] = useState(false);
  const [demo, setDemo] = useState<{ step: string; done: number; total: number } | null>(null);

  const makeDemo = async () => {
    if (busy) return;
    setBusy(true);
    try {
      await requestPersist();
      setDemo({ step: "准备沙盒…", done: 0, total: 1 });
      const handle = await buildDemoLibrary(ALL_TRACKS, STORE_ALBUMS, (p) => setDemo(p));
      await local.addDemoLibrary(handle);
      pushToast("演示库已生成，扫描完成");
    } catch (e) {
      pushToast((e as Error).message || "生成演示库失败");
    } finally {
      setBusy(false);
      setDemo(null);
    }
  };

  return (
    <Page title="本地音乐">
      {notice && <div data-es className="lz-banner">{notice.text}</div>}
      {scan && (
        <button type="button" data-es className="lz-scanbar" onClick={() => nav.push({ name: "localScan" })}>
          <span className="dot" />
          <span className="tx">
            <b>
              {scan.phase === "enumerate" ? "正在枚举文件…" : scan.phase === "parse" ? "正在解析" : scan.phase === "commit" ? "正在提交结果" : scan.phase === "done" ? "扫描完成" : scan.phase === "canceled" ? "已取消" : "扫描失败"}
            </b>
            <span>
              {scan.phase === "parse" ? `${scan.processed} / ${scan.total || "?"} · 失败 ${scan.failed}` : scan.note || scan.current || "轻点查看详情"}
            </span>
          </span>
          {scan.phase === "parse" && <i className="bar" style={{ width: `${scan.total ? Math.min(100, (scan.processed / scan.total) * 100) : 8}%` }} />}
        </button>
      )}

      {count === 0 ? (
        <EmptyLibrary busy={busy} onPick={() => nav.push({ name: "localAdd" })} onDemo={makeDemo} />
      ) : (
        <>
          <div data-es className="lz-hero">
            <div className="rows">
              <b>{count}</b>
              <span>首本地歌曲 · {sources.length} 个来源</span>
            </div>
            <div className="rows">
              <b>{Math.round(stats.seconds / 60)}</b>
              <span>分钟有效聆听</span>
            </div>
          </div>
          <Row
            icon="list"
            title="全部歌曲"
            sub={`${count} 首 · 排序、批量操作与标签`}
            chevron
            onClick={() => nav.push({ name: "localBrowse", by: "tracks" })}
          />
          <div data-es className="mx-actions">
            <Glass
              className="mx-cap"
              icon="play"
              size={13}
              label="播放全部"
              onClick={() => {
                const keys = Object.values(store.read((s) => s.tracks)).filter((t) => t.status === "ok").map((t) => LOCAL_PREFIX + t.key);
                if (!keys.length) return pushToast("没有可播放的曲目");
                player.playTracks(keys, 0, { type: "songs", id: "local", name: "本地音乐" }, { shuffle: false });
                nav.toPlayer(1);
              }}
            >
              播放全部
            </Glass>
            <Glass
              className="mx-cap"
              icon="shuffle"
              size={14}
              label="随机播放全部"
              onClick={() => {
                const keys = Object.values(store.read((s) => s.tracks)).filter((t) => t.status === "ok").map((t) => LOCAL_PREFIX + t.key);
                if (!keys.length) return pushToast("没有可播放的曲目");
                player.playTracks(keys, 0, { type: "songs", id: "local", name: "本地音乐" }, { shuffle: true });
                nav.toPlayer(1);
              }}
            >
              随机
            </Glass>
          </div>
          <Sec>浏览</Sec>
          <Row icon="folder" title="文件夹" sub="按授权目录分组" chevron onClick={() => nav.push({ name: "localBrowse", by: "folders" })} />
          <Row icon="clock" title="最近添加" chevron onClick={() => nav.push({ name: "localBrowse", by: "recent" })} />
          <Row icon="heartFill" title="喜爱的歌曲" sub={`${favs} 首`} chevron onClick={() => nav.push({ name: "localPlaylist", id: "fav" })} />
          <Foot>专辑、艺人与播放列表在「资料库」里和在线内容合并显示，这里只管文件本身。</Foot>
        </>
      )}

      <Sec>来源</Sec>
      <Row icon="folder" title="来源与授权" sub={`${sources.length} 个来源`} chevron onClick={() => nav.push({ name: "localSources" })} />
      <Row icon="plus" title="添加来源" sub="文件夹、导入文件、演示库" chevron onClick={() => nav.push({ name: "localAdd" })} />
      <Row icon="help" title="能力说明" sub="哪些格式能播、哪些只读" chevron onClick={() => nav.push({ name: "localHelp" })} />
      <Foot>扫描规则、导入导出、无线接收、统计与存储占用都在「设置 → 资料库」里；音效、播放行为、睡眠定时也在「设置」，与本机曲目共用同一个播放器。</Foot>
      {demo && (
        <div data-es className="lz-demo">
          <b>正在生成演示音乐库</b>
          <span>{demo.step}</span>
          <div className="bar">
            <i style={{ width: `${(demo.done / Math.max(1, demo.total)) * 100}%` }} />
          </div>
          <span className="hint">写入浏览器沙盒（OPFS）后会走真实扫描流程</span>
        </div>
      )}
    </Page>
  );
}

let toastId = 0;
export function pushToast(text: string) {
  const ev = new CustomEvent("mx-local-toast", { detail: { id: ++toastId, text } });
  window.dispatchEvent(ev);
}

const STORE_ALBUMS = [
  { id: "kashin", title: "花信風" },
  { id: "tide", title: "潮汐来信" },
  { id: "paper", title: "Paper Satellites" },
  { id: "slow", title: "慢热" },
  { id: "bus", title: "Late Bus Home" },
  { id: "garden", title: "白噪音花园" },
  { id: "drive", title: "真夜中ドライブ" },
  { id: "glass", title: "Glass Summer" },
];
export { STORE_ALBUMS };

// ───────────────────────── 添加来源（F-002 / F-003 / F-005 / F-007 / F-013） ─────────────────────────

const pickDirectory = async (): Promise<FileSystemDirectoryHandle | null> => {
  const w = window as unknown as { showDirectoryPicker?: (o?: { mode?: "read" | "readwrite"; id?: string }) => Promise<FileSystemDirectoryHandle> };
  if (!w.showDirectoryPicker) return null;
  try {
    return await w.showDirectoryPicker({ mode: "readwrite", id: "melox-local" });
  } catch {
    return null;
  }
};

export function LocalAdd() {
  const { nav } = useWatch();
  const [supported] = useState(() => typeof (window as unknown as { showDirectoryPicker?: unknown }).showDirectoryPicker === "function");
  const [busy, setBusy] = useState(false);
  const [perm, setPerm] = useState(true);

  const addFolder = async (ask: boolean) => {
    if (!supported) return pushToast("当前浏览器没有目录选择器，可用「导入文件」或演示库");
    if (ask) setPerm(false);
    const h = await pickDirectory();
    if (!h) {
      pushToast("已取消选择；没有产生任何授权记录");
      return;
    }
    setBusy(true);
    try {
      await requestPersist();
      const id = await local.addDirectory(h);
      pushToast("已保存读取授权，开始首次扫描");
      nav.push({ name: "localSource", id });
      await local.rescan(id);
    } catch (e) {
      pushToast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Page title="添加来源">
      {!perm ? (
        <>
          <Sec>保存读取授权</Sec>
          <div data-es className="lz-note">
            <b>浏览器会询问一次文件夹的读取权限</b>
            只读取授权目录内的音频与同名 LRC；不会复制整个目录，也不会申请其它文件权限。授权保存在本机，可随时在「来源与授权」里移除。
          </div>
          <div data-es className="mx-actions">
            <Glass className="mx-cap" icon="check" size={14} label="继续" onClick={() => addFolder(false)}>
              我明白，继续
            </Glass>
            <Glass className="mx-cap" icon="list" size={14} label="改用文件" onClick={() => nav.push({ name: "localFiles" })}>
              改用文件
            </Glass>
          </div>
          <Foot>拒绝或取消不会建立空库，也不会写入任何记录。</Foot>
        </>
      ) : (
        <>
          <Sec>文件夹</Sec>
          <Row icon="folder" title="选择文件夹" sub="递归扫描，保留读取授权" chevron onClick={() => addFolder(true)} />
          <Foot>目录内的音频与同名 LRC 会被读取；同一来源重复扫描会按身份去重。</Foot>
          <Sec>文件</Sec>
          <Row icon="note" title="导入文件" sub="可播放一次，或保留副本" chevron onClick={() => nav.push({ name: "localFiles" })} />
          <Sec>其它</Sec>
          <Row icon="album" title="媒体库（模拟）" sub="不申请权限，读取会话内示例条目" chevron onClick={async () => {
            setBusy(true);
            await local.addMediaStore();
            setBusy(false);
            pushToast("媒体库（模拟）已接入");
          }} />
          <Row icon="wifi" title="从手机接收" sub="需先开启无线接收会话" chevron onClick={() => nav.push({ name: "localTransfer" })} />
          <Row icon="sparkle" title="生成演示音乐库" sub="写入 OPFS 后按真实流程扫描" chevron onClick={async () => {
            setBusy(true);
            try {
              const h = await buildDemoLibrary(ALL_TRACKS, STORE_ALBUMS);
              await local.addDemoLibrary(h);
              pushToast("演示库已生成");
            } catch (e) {
              pushToast((e as Error).message);
            } finally {
              setBusy(false);
            }
          }} />
          {busy && <Foot>正在准备…</Foot>}
          <Sec>环境</Sec>
          <Row title="目录选择器" value={supported ? "可用" : "不可用"} />
          <Row title="持久存储" value={isMemoryOnly() ? "仅本次会话" : "IndexedDB 可用"} />
          <Foot>{supported ? "浏览器支持 File System Access，可保存授权句柄。" : "当前环境只能用「导入文件」（保留副本）或演示库。"}</Foot>
        </>
      )}
    </Page>
  );
}

// ───────────────────────── 导入文件（F-003 / F-004） ─────────────────────────

export function LocalFiles() {
  const { nav } = useWatch();
  const [mode, setMode] = useState<"copy" | "once">("copy");
  const [note, setNote] = useState<string>("");
  const pick = async () => {
    const input = document.createElement("input");
    input.type = "file";
    input.accept = "audio/*";
    input.multiple = mode === "copy";
    input.onchange = async () => {
      const files = Array.from(input.files ?? []);
      if (!files.length) return setNote("已取消；没有产生任何记录");
      if (mode === "once") {
        const r = await playOnce(files[0]);
        if (!r.ok) return setNote(`${r.reason}；未做任何修改`);
        nav.toPlayer(1);
        return;
      }
      const total = files.reduce((a, f) => a + f.size, 0);
      const id = await local.addFiles(files, "copy");
      setNote(`已暂存 ${files.length} 个文件（${fmtSize(total)}），开始扫描`);
      nav.push({ name: "localSource", id });
      await local.rescan(id);
    };
    input.click();
  };
  return (
    <Page title="导入文件">
      <Sec>方式</Sec>
      <Row title="保留副本" sub="复制到浏览器存储，可长期离线播放" check={mode === "copy"} role="radio" checked={mode === "copy"} onClick={() => setMode("copy")} />
      <Row title="只播放一次" sub="不写入资料库；关闭页面后失效" check={mode === "once"} role="radio" checked={mode === "once"} onClick={() => setMode("once")} />
      <Sec>体积说明</Sec>
      <div data-es className="lz-note">
        <b>保留副本会占用浏览器存储空间</b>
        单个文件的体积在导入前无法精确预知；空间不足或中途取消时，只清理本次写入的半成品，不会影响已有文件与音乐库。
      </div>
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="note" size={14} label="选择文件" onClick={pick}>
          选择文件
        </Glass>
      </div>
      {note && <Foot>{note}</Foot>}
      <Foot>支持格式取决于浏览器解码能力；FLAC/APE/DSD 等在能力页会如实标注。</Foot>
    </Page>
  );
}

// ───────────────────────── 来源列表与详情（F-002 / F-006 / F-008） ─────────────────────────

export function LocalSources() {
  const { nav } = useWatch();
  const sources = useLocal((s) => s.state.sources);
  return (
    <Page title="来源与授权">
      {sources.length === 0 ? (
        <div data-es className="mx-empty">
          <b>还没有任何来源</b>
          添加文件夹、导入文件或接入媒体库。
        </div>
      ) : (
        sources.map((s) => (
          <Row
            key={s.id}
            icon={s.kind === "directory" ? "folder" : s.kind === "media" ? "album" : s.kind === "transfer" ? "wifi" : "note"}
            title={s.name}
            sub={`${KIND_NAME[s.kind]} · ${s.trackKeys.length || Object.values(store.read((x) => x.tracks)).filter((t) => t.sourceId === s.id).length} 首 · ${s.lastScanAt ? fmtDate(s.lastScanAt) : "未扫描"}`}
            value={s.granted ? (s.persistent ? "持久" : "会话") : "失效"}
            chevron
            onClick={() => nav.push({ name: "localSource", id: s.id })}
          />
        ))
      )}
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="plus" size={14} label="添加来源" onClick={() => nav.push({ name: "localAdd" })}>
          添加来源
        </Glass>
      </div>
      <Foot>撤权不会删除文件，也不会删除收藏与歌单中的引用。</Foot>
    </Page>
  );
}

const KIND_NAME: Record<string, string> = { directory: "文件夹", files: "文件", media: "媒体库", transfer: "无线接收" };

export function LocalSourcePage({ id }: { id: string }) {
  const { nav } = useWatch();
  const src = useLocal((s) => s.state.sources.find((x) => x.id === id));
  const scan = useLocal((s) => (s.state.scan?.sourceId === id ? s.state.scan : null));
  const tracks = useLocal((s) => s.state.tracks);
  const mine = useMemo(() => Object.values(tracks).filter((t) => t.sourceId === id), [tracks, id]);
  const [confirmDel, setConfirmDel] = useState(false);
  if (!src) return <Page title="来源"><div data-es className="mx-empty"><b>来源不存在</b>可能已被移除。</div></Page>;
  return (
    <Page title="来源">
      <div data-es className="lz-src">
        <Icon name={src.kind === "directory" ? "folder" : "note"} size={30} />
        <b>{src.name}</b>
        <span>
          {KIND_NAME[src.kind]} · {src.mode === "copy" ? "保留副本" : "引用位置"} · {src.trackKeys.length || mine.length} 首
        </span>
      </div>
      {scan && (
        <div data-es className="lz-scanbar">
          <span className="dot" />
          <span className="tx">
            <b>{scan.phase === "parse" ? `正在解析 ${scan.processed}/${scan.total || "?"}` : scan.phase === "done" ? "扫描完成" : scan.phase === "canceled" ? "已取消" : scan.phase === "failed" ? "扫描失败" : "扫描中"}</b>
            <span>{scan.current || scan.note || "—"}</span>
          </span>
          {scan.phase === "parse" && <i className="bar" style={{ width: `${scan.total ? (scan.processed / scan.total) * 100 : 6}%` }} />}
        </div>
      )}
      <Sec>授权与状态</Sec>
      <Row title="读取授权" value={src.granted ? "有效" : "失效"} />
      <Row title="授权类型" value={src.persistent ? "持久（可重启后继续）" : "本次会话"} />
      <Row title="上次扫描" value={src.lastScanAt ? fmtDate(src.lastScanAt) : "—"} />
      <Row title="扫描代次" value={`第 ${src.gen} 代`} />
      {mine.some((t) => t.status === "revoked") && <Row title="失效记录" value={`${mine.filter((t) => t.status === "revoked").length} 首`} />}
      <Sec>操作</Sec>
      {scan && scan.phase === "parse" ? (
        <Row icon="xmark" title="取消扫描" sub="已提交批次保留，未提交批次丢弃" accent onClick={local.cancelScan} />
      ) : (
        <Row icon="arrowRight" title={src.lastScanAt ? "重新扫描" : "开始扫描"} onClick={() => void local.rescan(src.id)} />
      )}
      {!src.granted && (
        <Row
          icon="exchange"
          title="重新授权"
          sub="重新选择同名目录以核验身份"
          onClick={async () => {
            const h = await pickDirectory();
            if (!h) return pushToast("已取消");
            await local.regrant(src.id, h);
            pushToast("已重新授权并扫描");
          }}
        />
      )}
      <Row icon="list" title="查看曲目" chevron onClick={() => nav.push({ name: "localFolder", path: src.id })} />
      <Sec>移除</Sec>
      <Row icon="list" title="移除来源（保留索引记录）" sub="曲目变为「已失效」，收藏与歌单不断链" onClick={async () => {
        await local.removeSource(src.id, false);
        nav.pop();
      }} />
      <Row
        icon="xmark"
        title={confirmDel ? "确认移除来源与索引？" : "移除来源并清理索引"}
        sub={confirmDel ? "再点一次确认：不会删除磁盘文件" : "曲目与歌单成员关系会被删除"}
        accent
        onClick={async () => {
          if (!confirmDel) return setConfirmDel(true);
          await local.removeSource(src.id, true);
          nav.pop();
        }}
      />
      <Foot>移除来源不会触碰磁盘文件；删除原文件请在曲目页单独确认。</Foot>
    </Page>
  );
}

// ───────────────────────── 浏览：全部歌曲 / 专辑 / 艺人 / 文件夹 / 最近添加 ─────────────────────────

type SortKey = "title" | "artist" | "album" | "dur" | "added" | "play" | "path";

function useSortedList(list: LocalTrack[]) {
  const [sort, setSort] = useState<SortKey>("title");
  const [asc, setAsc] = useState(true);
  const sorted = useMemo(() => {
    const cmp = (a: LocalTrack, b: LocalTrack) => {
      let r = 0;
      if (sort === "title") r = titleOf(a).localeCompare(titleOf(b), "zh-Hans-CN", { numeric: true });
      else if (sort === "artist") r = `${a.artist}`.localeCompare(b.artist, "zh-Hans-CN") || titleOf(a).localeCompare(titleOf(b));
      else if (sort === "album") r = `${a.album}${String(a.no ?? 0).padStart(4, "0")}`.localeCompare(`${b.album}${String(b.no ?? 0).padStart(4, "0")}`, "zh-Hans-CN");
      else if (sort === "dur") r = a.dur - b.dur;
      else if (sort === "added") r = a.firstAddedAt - b.firstAddedAt;
      else if (sort === "play") r = a.playCount - b.playCount;
      else r = a.path.localeCompare(b.path, undefined, { numeric: true });
      return asc ? r : -r;
    };
    return list.slice().sort(cmp);
  }, [list, sort, asc]);
  const keys = Object.values(store.read((s) => s.tracks));
  void keys;
  return { sorted, sort, setSort, asc, setAsc };
}

const SORTS: { id: SortKey; name: string }[] = [
  { id: "title", name: "标题" },
  { id: "artist", name: "艺人" },
  { id: "album", name: "专辑" },
  { id: "dur", name: "时长" },
  { id: "added", name: "最近添加" },
  { id: "play", name: "播放次数" },
  { id: "path", name: "文件名" },
];

export function LocalBrowse({ by }: { by: "tracks" | "albums" | "artists" | "folders" | "recent" | "composer" }) {
  const { nav } = useWatch();
  const play = usePlay();
  const map = useLocal((s) => s.state.tracks);
  const list = useMemo(() => Object.values(map), [map]);
  const { sorted, sort, setSort, asc, setAsc } = useSortedList(by === "recent" ? list.slice().sort((a, b) => b.firstAddedAt - a.firstAddedAt) : list);
  const [showSort, setShowSort] = useState(false);
  const [showBatch, setShowBatch] = useState(false);

  if (by === "albums") {
    const groups = new Map<string, LocalTrack[]>();
    for (const t of list) {
      const k = t.album || "未知专辑";
      if (!groups.has(k)) groups.set(k, []);
      groups.get(k)!.push(t);
    }
    return (
      <Page title="专辑">
        {groups.size === 0 && <div data-es className="mx-empty"><b>没有专辑</b>扫描后会按专辑（专辑艺人）分组，同名不同艺人分开显示。</div>}
        {[...groups.entries()].map(([name, arr]) => (
          <Row key={name} art={arr[0].coverUrl ?? coverFor(trackOf(LOCAL_PREFIX + arr[0].key))} title={name} sub={`${arr[0].albumArtist} · ${arr.length} 首`} onClick={() => nav.push({ name: "localAlbum", album: name })} />
        ))}
        <Foot>标签里没有专辑时按文件夹名分组；分組只是视图，不会改标签。</Foot>
      </Page>
    );
  }

  if (by === "artists") {
    const groups = new Map<string, LocalTrack[]>();
    for (const t of list) {
      const k = t.artist || "未知艺人";
      if (!groups.has(k)) groups.set(k, []);
      groups.get(k)!.push(t);
    }
    return (
      <Page title="艺人">
        {groups.size === 0 && <div data-es className="mx-empty"><b>没有艺人</b>标签缺失时统一归到「未知艺人」，不会强行拆分多值字段。</div>}
        {[...groups.entries()].map(([name, arr]) => (
          <Row
            key={name}
            lead={<span className="mx-thumb lz-round" style={{ background: tintFor(trackOf(LOCAL_PREFIX + arr[0].key)) }}><Icon name="person" size={16} /></span>}
            title={name}
            sub={`${arr.length} 首`}
            onClick={() => nav.push({ name: "localArtist", artist: name })}
          />
        ))}
      </Page>
    );
  }

  if (by === "folders") {
    const sources = store.read((s) => s.state.sources);
    const groups = new Map<string, { name: string; src: string; items: LocalTrack[] }>();
    for (const t of list) {
      const key = `${t.sourceId}|${t.folder}`;
      const srcName = sources.find((s) => s.id === t.sourceId)?.name ?? "来源";
      const leaf = t.folder ? t.folder.split("/").pop() || t.folder : `${srcName}（根目录）`;
      if (!groups.has(key)) groups.set(key, { name: leaf, src: srcName, items: [] });
      groups.get(key)!.items.push(t);
    }
    return (
      <Page title="文件夹">
        {groups.size === 0 && <div data-es className="mx-empty"><b>没有文件夹</b>按授权目录内的相对路径分组。</div>}
        {[...groups.entries()].map(([key, g]) => (
          <Row key={key} icon="folder" title={g.name} sub={`${g.src} · ${g.items.length} 首`} chevron onClick={() => nav.push({ name: "localFolder", path: key })} />
        ))}
        <Foot>只显示已授权目录内的相对层级，不枚举无权访问的父目录。</Foot>
      </Page>
    );
  }

  const ids = sorted.map((t) => LOCAL_PREFIX + t.key);
  const ctx = { type: "songs" as const, id: "local", name: by === "recent" ? "最近添加" : "本地歌曲" };
  return (
    <Page title={by === "recent" ? "最近添加" : "全部歌曲"}>
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="play" size={13} label="播放全部" onClick={() => play(ids, 0, ctx, { shuffle: false })}>
          播放
        </Glass>
        <Glass className="mx-cap" icon="shuffle" size={14} label="随机播放" onClick={() => play(ids, 0, ctx, { shuffle: true })}>
          随机
        </Glass>
        <Glass className="mx-cap" icon="sliders" size={14} label="排序" on={showSort} onClick={() => setShowSort(!showSort)}>
          {by === "recent" ? "最近" : SORTS.find((s) => s.id === sort)?.name}
        </Glass>
      </div>
      <Row
        icon="list"
        title="批量操作"
        sub={showBatch ? "轻点收起" : "加入歌单、移出索引、删除原文件"}
        chevron
        onClick={() => setShowBatch(!showBatch)}
      />
      {showBatch && (
        <>
          <Row icon="plus" title="加入歌单" sub="多选后追加到一个歌单" onClick={() => nav.push({ name: "localBatch", by: "add" })} />
          <Row icon="xmark" title="移出索引" sub="保留原文件，重新扫描还能再发现" onClick={() => nav.push({ name: "localBatch", by: "remove" })} />
          <Row icon="trash" title="删除原文件" sub="不可恢复；逐个处理并如实报告失败" accent onClick={() => nav.push({ name: "localBatch", by: "delete" })} />
        </>
      )}
      {showSort && (
        <>
          <Sec>排序方式</Sec>
          {SORTS.map((s) => (
            <Row key={s.id} title={s.name} check={sort === s.id} role="radio" checked={sort === s.id} onClick={() => setSort(s.id)} />
          ))}
          <Row title={asc ? "升序（轻点切换）" : "降序（轻点切换）"} value={asc ? "↑" : "↓"} onClick={() => setAsc(!asc)} />
        </>
      )}
      {list.length === 0 && <div data-es className="mx-empty"><b>还没有歌曲</b>先添加一个来源，或生成演示库。</div>}
      {sorted.slice(0, 80).map((t, i) => (
        <LRow key={t.key} t={t} ctx={ctx} ids={ids} i={i} no={by === "recent" ? undefined : i + 1} right={by === "recent" ? <span className="mx-row-val">{fmtDate(t.firstAddedAt).split(" ")[0]}</span> : undefined} />
      ))}
      {sorted.length > 80 && <Foot>仅显示前 80 首；搜索与分组可缩小范围。</Foot>}
      <Foot>轻点播放，长按打开曲目详情（歌词、标签、删除）。排序偏好按视图分别记忆；缺值固定在末尾。</Foot>
    </Page>
  );
}

// ───────────────────────── 专辑 / 艺人 / 文件夹详情 ─────────────────────────

export function LocalAlbumPage({ album }: { album: string }) {
  const { nav } = useWatch();
  const play = usePlay();
  const map = useLocal((s) => s.state.tracks);
  const list = useMemo(
    () =>
      Object.values(map)
        .filter((t) => (t.album || "未知专辑") === album)
        .sort((a, b) => (a.disc ?? 1) - (b.disc ?? 1) || (a.no ?? 0) - (b.no ?? 0) || a.path.localeCompare(b.path)),
    [map, album],
  );
  const ids = list.map((t) => LOCAL_PREFIX + t.key);
  const ctx = { type: "album" as const, id: album, name: album };
  const first = list[0];
  return (
    <Page title="专辑">
      <div data-es className="mx-colhead">
        <img src={first ? coverFor(trackOf(LOCAL_PREFIX + first.key)) : undefined} alt="" draggable={false} />
        <h2>{album}</h2>
        <div className="meta">{first?.albumArtist} · {list.length} 首 · {Math.round(list.reduce((a, t) => a + t.dur, 0) / 60)} 分钟</div>
      </div>
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="play" size={13} label="播放" onClick={() => play(ids, 0, ctx, { shuffle: false })}>播放</Glass>
        <Glass className="mx-cap" icon="shuffle" size={14} label="随机" onClick={() => play(ids, 0, ctx, { shuffle: true })}>随机</Glass>
        <Glass className="mx-cap" icon="plus" size={14} label="加入歌单" onClick={() => nav.push({ name: "localBatch", by: "add" })}>歌单</Glass>
      </div>
      {list.map((t, i) => (
        <LRow key={t.key} t={t} no={t.no ?? i + 1} ctx={ctx} ids={ids} i={i} />
      ))}
    </Page>
  );
}

export function LocalArtistPage({ artist }: { artist: string }) {
  const { nav } = useWatch();
  const play = usePlay();
  const map = useLocal((s) => s.state.tracks);
  const list = useMemo(() => Object.values(map).filter((t) => (t.artist || "未知艺人") === artist), [map, artist]);
  const albums = useMemo(() => {
    const g = new Map<string, LocalTrack[]>();
    for (const t of list) {
      const k = t.album || "未知专辑";
      if (!g.has(k)) g.set(k, []);
      g.get(k)!.push(t);
    }
    return [...g.entries()];
  }, [list]);
  const ids = list.map((t) => LOCAL_PREFIX + t.key);
  const ctx = { type: "artist" as const, id: artist, name: artist };
  return (
    <Page title="艺人">
      <div data-es className="mx-colhead">
        <span className="lz-round lz-avatar" style={{ background: tintFor(trackOf(ids[0])) }}><Icon name="person" size={30} /></span>
        <h2>{artist}</h2>
        <div className="meta">{list.length} 首 · {albums.length} 张专辑</div>
      </div>
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="play" size={13} label="播放" onClick={() => play(ids, 0, ctx, { shuffle: false })}>播放</Glass>
        <Glass className="mx-cap" icon="shuffle" size={14} label="随机" onClick={() => play(ids, 0, ctx, { shuffle: true })}>随机</Glass>
      </div>
      <Sec>专辑</Sec>
      {albums.map(([name, arr]) => (
        <Row key={name} art={coverFor(trackOf(LOCAL_PREFIX + arr[0].key))} title={name} sub={`${arr.length} 首`} onClick={() => nav.push({ name: "localAlbum", album: name })} />
      ))}
      <Sec>歌曲</Sec>
      {list.map((t, i) => (
        <LRow key={t.key} t={t} no={i + 1} ctx={ctx} ids={ids} i={i} />
      ))}
    </Page>
  );
}

export function LocalFolderPage({ path }: { path: string }) {
  const { nav } = useWatch();
  const play = usePlay();
  const map = useLocal((s) => s.state.tracks);
  const [srcId, folder] = path.includes("|") ? path.split("|") : ["", path];
  const sources = useLocal((s) => s.state.sources);
  const src = sources.find((s) => s.id === srcId);
  const list = useMemo(
    () => Object.values(map).filter((t) => (srcId ? t.sourceId === srcId && t.folder === folder : t.sourceId === path)).sort((a, b) => a.path.localeCompare(b.path, undefined, { numeric: true })),
    [map, srcId, folder, path],
  );
  const ids = list.map((t) => LOCAL_PREFIX + t.key);
  const name = src ? `${src.name}${folder ? ` / ${folder}` : ""}` : srcId ? "文件夹" : "来源曲目";
  const ctx = { type: "songs" as const, id: path, name };
  return (
    <Page title="文件夹">
      <div data-es className="lz-colhead2">
        <Icon name="folder" size={26} />
        <b>{name}</b>
        <span>{list.length} 首 · {fmtSize(list.reduce((a, t) => a + t.size, 0))}</span>
      </div>
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="play" size={13} label="播放" onClick={() => play(ids, 0, ctx, { shuffle: false })}>播放</Glass>
        {src && folder && (
          <Glass className="mx-cap" icon="xmark" size={14} label="排除该目录" onClick={() => { local.excludeFolder(`${src.name}/${folder}`); nav.pop(); }}>
            排除
          </Glass>
        )}
      </div>
      {list.map((t, i) => (
        <LRow key={t.key} t={t} ctx={ctx} ids={ids} i={i} no={i + 1} />
      ))}
      {!list.length && <div data-es className="mx-empty"><b>这个文件夹没有可显示的曲目</b>可能被扫描规则排除，或文件不可读。</div>}
    </Page>
  );
}

// ───────────────────────── 本地曲目详情（F-020 / F-037…F-042 / F-052 / F-053 / F-063） ─────────────────────────

export function LocalTrackPage({ trackKey }: { trackKey: string }) {
  const { nav } = useWatch();
  const playlists = useLocal((s) => s.state.playlists);
  const t = useLocal((s) => s.state.tracks[trackKey]);
  const src = useLocal((s) => s.state.sources.find((x) => x.id === t?.sourceId));
  const fav = useLocal((s) => s.state.favorites.includes(trackKey));
  const [confirmDel, setConfirmDel] = useState(false);
  const [delLrc, setDelLrc] = useState(true);
  const [offset, setOffset] = useState(t?.lyrics?.offset ?? 0);
  const [seg, setSeg] = useState<"info" | "lyric" | "more">("info");
  if (!t) return <Page title="曲目"><div data-es className="mx-empty"><b>曲目已不存在</b>可能已被删除或移出索引。</div></Page>;
  const id = LOCAL_PREFIX + t.key;
  const ctx = { type: "songs" as const, id: "one", name: t.title };
  return (
    <Page title="曲目">
      <div data-es className="mx-colhead">
        <img src={coverFor(trackOf(id))} alt="" draggable={false} />
        <h2>{titleOf(t)}</h2>
        <div className="meta">{t.artist} · {t.album}</div>
      </div>
      {t.status !== "ok" && (
        <div data-es className="lz-warn">
          <b>{t.status === "revoked" ? "授权已失效" : t.status === "missing" ? "文件缺失" : "无法解码 / 标签异常"}</b>
          {t.statusNote ?? "记录与收藏保留，重新授权或重新扫描后可恢复。"}
        </div>
      )}
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="play" size={13} label="播放" onClick={() => t.status === "ok" && player.playTracks([id], 0, ctx)}>播放</Glass>
        <Glass className="mx-cap" icon={fav ? "heartFill" : "heart"} size={14} label="喜爱" on={fav} onClick={() => local.favorite(trackKey)}>{fav ? "已喜爱" : "喜爱"}</Glass>
        <Glass className="mx-cap" icon="lyrics" size={14} label="歌词" onClick={() => nav.push({ name: "localLyric", trackKey })}>歌词</Glass>
      </div>
      <div data-es className="mx-seg2">
        {(["info", "lyric", "more"] as const).map((s) => (
          <button key={s} type="button" aria-pressed={seg === s} onClick={() => setSeg(s)}>
            {s === "info" ? "信息" : s === "lyric" ? "歌词" : "更多"}
          </button>
        ))}
      </div>

      {seg === "info" && (
        <>
          <Row title="标题" value={titleOf(t)} />
          <Row title="艺人" value={t.artist} />
          <Row title="专辑" value={t.album} />
          <Row title="专辑艺人" value={t.albumArtist} />
          <Row title="曲号 / 碟号" value={`${t.no ?? "—"}${t.disc ? ` / ${t.disc}` : ""}`} />
          <Row title="时长" value={t.dur ? fmtTime(t.dur) : "未知"} />
          <Row title="格式" value={`${t.ext.toUpperCase()} · ${fmtSize(t.size)}`} />
          <Row title="来源" value={`${src?.name ?? "—"}（${src?.mode === "copy" ? "副本" : "引用"}）`} />
          <Row title="相对路径" value={t.path} />
          <Row title="首次添加" value={fmtDate(t.firstAddedAt)} />
          <Row title="播放次数" value={String(t.playCount)} />
          <Row title="标签读取" value={t.tagged ? "成功" : "未读取（使用文件名）"} />
          {t.alias && <Row title="显示名修正" value={t.alias} />}
        </>
      )}

      {seg === "lyric" && (
        <>
          <Row icon="lyrics" title={t.lyrics ? (t.lyrics.lineOnly ? "歌词（逐行）" : "歌词（逐字）") : "没有关联歌词"} sub={t.lyrics ? `${t.lyrics.lines.length} 行 · 来源 ${LYRIC_KIND[t.lyrics.kind]}${t.lyrics.path ? ` · ${t.lyrics.path}` : ""}` : "可从同目录 LRC 或手选文本关联"} chevron onClick={() => nav.push({ name: "localLyric", trackKey })} />
          {t.lyrics && !t.lyrics.lineOnly && (
            <>
              <Sec>时间偏移（正值延后）</Sec>
              <SliderRow label="歌词提前 / 延后" text={`${offset >= 0 ? "+" : ""}${offset.toFixed(1)} 秒`} value={offset} min={-10} max={10} step={0.1} bump={0.2} onChange={(v) => { setOffset(v); local.setLyricOffset(trackKey, v); }} />
              <Foot>只改变歌词时基，不改音频；与 LRC 自带 offset 分开保存。</Foot>
            </>
          )}
          {t.lyrics?.lineOnly && <Foot>这份歌词只有行时间，逐字动效会关闭，只做整行高亮。</Foot>}
        </>
      )}

      {seg === "more" && (
        <>
          <Sec>歌单</Sec>
          {playlists.length === 0 && <Foot>还没有歌单，可在首页新建。</Foot>}
          {playlists.map((p) => (
            <Row key={p.id} title={p.title} sub={`${p.trackKeys.length} 首`} right={p.trackKeys.includes(trackKey) ? <Icon name="check" size={15} className="acc" /> : <Icon name="plus" size={15} />} onClick={() => local.addToPlaylist(p.id, [trackKey])} />
          ))}
          <Row icon="plus" title="新建歌单并加入" onClick={() => {
            const pid = local.createPlaylist(`${t.title} 相关`, { trackKeys: [trackKey] });
            if (pid) pushToast("已新建歌单");
          }} />
          <Sec>标签</Sec>
          <Row icon="note" title="编辑显示名" sub="只改应用内显示，不写标签" chevron onClick={() => {
            const v = window.prompt("新的显示名（不改标签）", titleOf(t));
            if (v) local.rename(trackKey, v);
          }} />
          <Row icon="download" title="写回标签" sub={canWriteTags(t.ext) ? "WAV 支持写回；先校验再替换" : `${t.ext.toUpperCase()} 只读，不虚报支持`} chevron onClick={() => nav.push({ name: "localTag", trackKey })} />
          <Sec>文件</Sec>
          <Row icon="list" title="仅从索引移出" sub="原文件保留，重新扫描可再发现" onClick={() => { local.removeFromIndex(trackKey); nav.pop(); }} />
          <Row
            icon="xmark"
            title={confirmDel ? "确认删除原文件？" : "删除原文件"}
            sub={confirmDel ? `${t.path} · 不可恢复` : "删除物理文件（不是移出索引）"}
            accent
            onClick={() => {
              if (!confirmDel) return setConfirmDel(true);
              void local.deleteFile(trackKey, { deleteLrc: delLrc }).then((ok) => ok && nav.pop());
            }}
          />
          {confirmDel && <ToggleRow title="同时删除同名 LRC" on={delLrc} onChange={setDelLrc} />}
          <Foot>删除只影响这一个实体；其它副本、歌单中的其它曲目不受影响。</Foot>
        </>
      )}
    </Page>
  );
}

const LYRIC_KIND: Record<string, string> = { lrc: "同目录 LRC", manual: "手动关联", embedded: "内嵌", online: "在线（已确认）" };

// ───────────────────────── 歌词关联页（F-037 / F-038 / F-042） ─────────────────────────

export function LocalLyricPage({ trackKey }: { trackKey: string }) {
  const { nav } = useWatch();
  const t = useLocal((s) => s.state.tracks[trackKey]);
  const [text, setText] = useState("");
  const [preview, setPreview] = useState<{ lines: number; bad: number; lineOnly: boolean } | null>(null);
  const [busy, setBusy] = useState(false);
  if (!t) return <Page title="歌词"><div data-es className="mx-empty"><b>曲目不存在</b></div></Page>;
  const analyze = (v: string) => {
    setText(v);
    if (!v.trim()) return setPreview(null);
    import("../local/lrc").then(({ parseLrc }) => {
      const p = parseLrc(v);
      setPreview({ lines: p.lines.length, bad: p.badTimes, lineOnly: p.lineOnly });
    });
  };
  return (
    <Page title="歌词">
      <Sec>当前</Sec>
      <Row title="关联来源" value={t.lyrics ? LYRIC_KIND[t.lyrics.kind] : "无"} />
      {t.lyrics && <Row title="行数 / 时间轴" value={`${t.lyrics.lines.length} 行 · ${t.lyrics.lineOnly ? "仅行时间" : "含逐字"}`} />}
      {t.lyrics && <Row icon="xmark" title="解除关联" sub="回到自动匹配" onClick={() => local.clearLyrics(trackKey)} />}
      <Sec>从文件关联</Sec>
      <Row
        icon="folder"
        title="选择 .lrc 文件"
        sub="先预览再确认；取消不改动现有歌词"
        onClick={() => {
          const input = document.createElement("input");
          input.type = "file";
          input.accept = ".lrc,text/plain";
          input.onchange = async () => {
            const f = input.files?.[0];
            if (!f) return;
            setBusy(true);
            const raw = await f.text();
            analyze(raw);
            setBusy(false);
          };
          input.click();
        }}
      />
      <Sec>粘贴文本</Sec>
      <label data-es className="lz-field">
        <textarea
          value={text}
          onChange={(e) => analyze(e.target.value)}
          rows={4}
          placeholder={"[00:12.50]<00:12.50>第一句\n[00:16.20]<00:16.20>第二句"}
          spellCheck={false}
        />
      </label>
      {preview && (
        <div data-es className="lz-note">
          <b>{preview.lines} 行可解析{preview.lineOnly ? "（仅行时间）" : "（含逐字）"}</b>
          {preview.bad ? `已跳过 ${preview.bad} 个非法时间；` : ""}
          确认后会替换当前关联，可随时解除。
        </div>
      )}
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="check" size={14} label="确认关联" onClick={async () => {
          if (!preview?.lines) return pushToast("没有可用的时间行");
          await local.saveLyrics(trackKey, "manual", text, "手动粘贴");
          nav.pop();
        }}>
          确认
        </Glass>
        <Glass className="mx-cap" icon="download" size={14} label="导出 LRC" onClick={() => exportLrc(trackKey)}>
          导出
        </Glass>
      </div>
      {busy && <Foot>读取中…</Foot>}
      <Foot>解析在本地完成，不上传任何内容；支持一行多个时间标签与增强 LRC 的 {"<mm:ss.xx>"} 逐字标记。</Foot>
    </Page>
  );
}

// ───────────────────────── 标签编辑（F-063） ─────────────────────────

export function LocalTagPage({ trackKey }: { trackKey: string }) {
  const { nav } = useWatch();
  const t = useLocal((s) => s.state.tracks[trackKey]);
  const [draft, setDraft] = useState(() => ({ title: t?.title ?? "", artist: t?.artist ?? "", album: t?.album ?? "", albumArtist: t?.albumArtist ?? "", track: String(t?.no ?? ""), year: t?.year ?? "", genre: t?.genre ?? "" }));
  const [busy, setBusy] = useState(false);
  if (!t) return <Page title="标签"><div data-es className="mx-empty"><b>曲目不存在</b></div></Page>;
  const writable = canWriteTags(t.ext);
  const F = (k: keyof typeof draft, label: string) => (
    <label data-es className="lz-field">
      <span>{label}</span>
      <input value={draft[k]} onChange={(e) => setDraft({ ...draft, [k]: e.target.value })} spellCheck={false} />
    </label>
  );
  return (
    <Page title="标签">
      <div data-es className="lz-note">
        <b>{writable ? "写回原文件" : "只读格式"}</b>
        {writable ? "会先完整生成新文件并校验可解码，再替换原文件；音频载荷不变，失败时原文件保持可播。" : `${t.ext.toUpperCase()} 在当前版本只读取标签、不写回；可以在「更多」里改显示名。`}
      </div>
      {F("title", "标题")}
      {F("artist", "艺人")}
      {F("album", "专辑")}
      {F("albumArtist", "专辑艺人")}
      {F("track", "曲号")}
      {F("year", "年份")}
      {F("genre", "流派")}
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="check" size={14} label="写入" onClick={async () => {
          if (!writable) return pushToast("该格式不支持写回");
          setBusy(true);
          const ok = await local.writeTags(trackKey, draft);
          setBusy(false);
          if (ok) nav.pop();
        }}>
          写入
        </Glass>
        <Glass className="mx-cap" icon="eye" size={14} label="读一遍标签" onClick={async () => {
          const blob = await local.read(trackKey);
          if (!blob) return pushToast("读不到原文件");
          const tags = await readTags(blob, t.ext);
          pushToast(tags ? `读到 ${Object.keys(tags).length} 个字段` : "这个文件没有可读标签");
        }}>
          读标签
        </Glass>
      </div>
      {busy && <Foot>正在写入并校验…</Foot>}
      <Foot>只在当前音频上生效；CUE 逻辑分段的标签写入不在此版本范围内。</Foot>
    </Page>
  );
}

// ───────────────────────── 歌单（F-043…F-051 / F-092 / F-093） ─────────────────────────

export function LocalPlaylistPage({ id }: { id: string }) {
  const { nav } = useWatch();
  const play = usePlay();
  const favs = useLocal((s) => s.state.favorites);
  const map = useLocal((s) => s.state.tracks);
  const playlist = useLocal((s) => (id === "fav" ? null : s.state.playlists.find((p) => p.id === id)));
  const [editing, setEditing] = useState(false);
  const [title, setTitle] = useState(playlist?.title ?? "喜爱的歌曲");
  const [confirmDel, setConfirmDel] = useState(false);
  const [moveIdx, setMoveIdx] = useState(-1);

  const keys = id === "fav" ? favs : playlist?.trackKeys ?? [];
  const list = keys.map((k) => map[k]).filter(Boolean) as LocalTrack[];
  const ids = list.map((t) => LOCAL_PREFIX + t.key);
  const ctx = { type: "playlist" as const, id, name: id === "fav" ? "喜爱的歌曲" : playlist?.title ?? "歌单" };

  return (
    <Page title={id === "fav" ? "喜爱" : "歌单"}>
      <div data-es className="lz-colhead2">
        <Icon name={id === "fav" ? "heartFill" : playlist?.kind === "folder" ? "folder" : playlist?.kind === "smart" ? "sparkle" : "list"} size={26} />
        <b>{id === "fav" ? "喜爱的歌曲" : playlist?.title}</b>
        <span>{list.length} 首 · {Math.round(list.reduce((a, t) => a + t.dur, 0) / 60)} 分钟{playlist?.kind === "folder" ? " · 文件夹歌单" : playlist?.kind === "smart" ? " · 关键词歌单" : ""}</span>
      </div>
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="play" size={13} label="播放" onClick={() => ids.length && play(ids, 0, ctx, { shuffle: false })}>播放</Glass>
        {id !== "fav" && <Glass className="mx-cap" icon="shuffle" size={14} label="随机" onClick={() => ids.length && play(ids, 0, ctx, { shuffle: true })}>随机</Glass>}
        {id !== "fav" && <Glass className="mx-cap" icon="pencil" size={14} label="重命名" on={editing} onClick={() => setEditing(!editing)}>改名</Glass>}
      </div>
      {editing && id !== "fav" && (
        <>
          <label data-es className="lz-field">
            <span>名称（1–80 字符，可重名）</span>
            <input value={title} onChange={(e) => setTitle(e.target.value)} />
          </label>
          <div data-es className="mx-actions">
            <Glass className="mx-cap" icon="check" size={14} label="保存" onClick={() => { local.renamePlaylist(id, title); setEditing(false); }}>保存</Glass>
            <Glass className="mx-cap" icon="xmark" size={14} label="取消" onClick={() => { setTitle(playlist?.title ?? ""); setEditing(false); }}>取消</Glass>
          </div>
        </>
      )}
      {playlist?.kind === "folder" && <Foot>成员由绑定目录的完整扫描同步，不能手工增删；可以调整顺序。</Foot>}
      {list.length === 0 && (
        <div data-es className="mx-empty">
          <b>{id === "fav" ? "还没有喜爱的歌曲" : "这个歌单还是空的"}</b>
          {id === "fav" ? "在曲目页轻点「喜爱」，或长按列表加入。" : "在本地曲目里逐个加入即可。"}
        </div>
      )}
      {list.map((t, i) => {
        const bad = t.status !== "ok";
        return (
          <Row
            key={`${t.key}-${i}`}
            plain
            lead={<span className="mx-row-no">{i + 1}</span>}
            title={titleOf(t)}
            sub={bad ? "记录保留 · 无法播放" : t.artist}
            dim={bad}
            right={
              moveIdx === i ? (
                <>
                  <button type="button" className="lz-mini" aria-label="上移" onClick={(e) => { e.stopPropagation(); if (i > 0) local.moveInPlaylist(id, i, i - 1); }}>↑</button>
                  <button type="button" className="lz-mini" aria-label="下移" onClick={(e) => { e.stopPropagation(); if (i < list.length - 1) local.moveInPlaylist(id, i, i + 1); }}>↓</button>
                  <button type="button" className="lz-mini" aria-label="移除" onClick={(e) => { e.stopPropagation(); local.removeFromPlaylist(id, t.key); }}>✕</button>
                </>
              ) : (
                <span className="mx-row-val">{t.dur ? fmtTime(t.dur) : "--:--"}</span>
              )
            }
            onClick={() => {
              if (moveIdx === i) return;
              if (id === "fav") {
                local.favorite(t.key);
                return;
              }
              setMoveIdx(i);
              window.setTimeout(() => setMoveIdx(-1), 2600);
              if (!bad) play(ids, i, ctx);
            }}
          />
        );
      })}
      {id !== "fav" && (
        <>
          <Sec>管理</Sec>
          <Row icon="plus" title="继续添加" sub="从全部歌曲里多选" onClick={() => nav.push({ name: "localBatch", by: "add" })} />
          {playlist?.kind === "folder" && (
            <Row icon="arrowRight" title="从绑定目录同步" sub={`${playlist.sourceId ?? "来源"} / ${playlist.folderPath ?? ""}`} onClick={() => pushToast("完整成功扫描后才同步成员；半扫不清成员")} />
          )}
          <Row icon="download" title="导出 JSON" onClick={() => exportPlaylistJson(playlist!)} />
          <Row icon="download" title="导出 M3U8" onClick={() => exportM3u(playlist!, map)} />
          <Row icon="xmark" title={confirmDel ? "确认删除歌单？" : "删除歌单"} sub={confirmDel ? "只删除歌单关系，音乐与收藏保留" : "不影响音乐文件"} accent onClick={() => {
            if (!confirmDel) return setConfirmDel(true);
            local.deletePlaylist(id);
            nav.pop();
          }} />
        </>
      )}
      <Foot>轻点曲目会播放，同时出现 ↑ ↓ ✕ 便于排序与移除。</Foot>
    </Page>
  );
}

function exportPlaylistJson(p: LocalPlaylist) {
  const payload = {
    schemaVersion: 1,
    exportedAt: new Date().toISOString(),
    playlist: { name: p.title, kind: p.kind, createdAt: p.createdAt, updatedAt: p.updatedAt },
    members: p.trackKeys.map((k, i) => {
      const t = store.track(k);
      return { order: i + 1, title: t?.title, artist: t?.artist, album: t?.album, relativePath: t?.path, fingerprint: t?.fingerprint };
    }),
  };
  download(`${p.title}.melox.json`, new Blob([JSON.stringify(payload, null, 2)], { type: "application/json" }));
  pushToast("已导出 JSON 歌单（不含音频与授权）");
}

function exportM3u(p: LocalPlaylist, map: Record<string, LocalTrack>) {
  const lines = ["#EXTM3U"];
  for (const k of p.trackKeys) {
    const t = map[k];
    if (!t) continue;
    lines.push(`#EXTINF:${Math.round(t.dur)},${t.artist} - ${titleOf(t)}`);
    lines.push(t.path);
  }
  download(`${p.title}.m3u8`, new Blob([lines.join("\n")], { type: "audio/x-mpegurl" }));
  pushToast("已导出 M3U8（UTF-8，相对路径）");
}

// ───────────────────────── 新建 / 编辑歌单（F-044 / F-092 / F-093） ─────────────────────────

export function LocalEdit() {
  const { nav } = useWatch();
  const [kind, setKind] = useState<"manual" | "folder" | "smart">("manual");
  const [title, setTitle] = useState("");
  const [keyword, setKeyword] = useState("");
  const [folder, setFolder] = useState("");
  const sources = useLocal((s) => s.state.sources);
  const map = useLocal((s) => s.state.tracks);
  const preview = useMemo(() => {
    if (kind === "smart" && keyword.trim()) {
      const k = keyword.trim();
      return Object.values(map).filter((t) => `${titleOf(t)} ${t.artist} ${t.album} ${t.path}`.includes(k)).length;
    }
    if (kind === "folder" && folder) return Object.values(map).filter((t) => `${t.sourceId}|${t.folder}` === folder).length;
    return 0;
  }, [kind, keyword, folder, map]);
  const folders = useMemo(() => {
    const g = new Map<string, number>();
    for (const t of Object.values(map)) {
      const k = `${t.sourceId}|${t.folder}`;
      g.set(k, (g.get(k) ?? 0) + 1);
    }
    return [...g.entries()];
  }, [map]);
  return (
    <Page title="新建歌单">
      <Sec>类型</Sec>
      <Row title="普通歌单" sub="手工添加与排序" check={kind === "manual"} role="radio" checked={kind === "manual"} onClick={() => setKind("manual")} />
      <Row title="文件夹歌单" sub="绑定一个授权子目录，完整扫描后同步" check={kind === "folder"} role="radio" checked={kind === "folder"} onClick={() => setKind("folder")} />
      <Row title="关键词歌单" sub="按路径关键词生成一次快照" check={kind === "smart"} role="radio" checked={kind === "smart"} onClick={() => setKind("smart")} />
      <Sec>信息</Sec>
      <label data-es className="lz-field">
        <span>名称（1–80 字符）</span>
        <input value={title} onChange={(e) => setTitle(e.target.value)} placeholder="例如：深夜通勤" />
      </label>
      {kind === "folder" && (
        <Row title={folder ? folders.find(([k]) => k === folder)?.[0].split("|")[1] || "根目录" : "选择文件夹"} value={`${preview} 首`} chevron onClick={() => setFolder(folders[0] ? (folder ? "" : folders[0][0]) : "")} />
      )}
      {kind === "smart" && (
        <label data-es className="lz-field">
          <span>路径关键词（字面匹配）</span>
          <input value={keyword} onChange={(e) => setKeyword(e.target.value)} placeholder="例如：kashin" />
        </label>
      )}
      {kind !== "manual" && <Foot>预览 {preview} 首；确认后才建立歌单，不会持续后台同步（文件夹歌单除外）。</Foot>}
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="check" size={14} label="创建" onClick={() => {
          const name = title.trim() || (kind === "smart" ? keyword.trim() : "新歌单");
          if (kind === "folder" && !folder) return pushToast("请先选择文件夹");
          if (kind === "smart" && !keyword.trim()) return pushToast("关键词不能为空");
          const trackKeys =
            kind === "folder"
              ? Object.values(map).filter((t) => `${t.sourceId}|${t.folder}` === folder).map((t) => t.key)
              : kind === "smart"
                ? Object.values(map).filter((t) => `${titleOf(t)} ${t.artist} ${t.album} ${t.path}`.includes(keyword.trim())).map((t) => t.key)
                : [];
          const id = local.createPlaylist(name, {
            kind,
            trackKeys,
            sourceId: kind === "folder" ? folder.split("|")[0] : undefined,
            folderPath: kind === "folder" ? folder.split("|")[1] : undefined,
            keyword: kind === "smart" ? keyword.trim() : undefined,
            autoSync: kind === "folder",
          });
          if (id) {
            pushToast(kind === "folder" ? "文件夹歌单已创建（完整扫描后同步成员）" : "歌单已创建");
            nav.pop();
          }
        }}>
          创建
        </Glass>
        <Glass className="mx-cap" icon="xmark" size={14} label="取消" onClick={() => nav.pop()}>取消</Glass>
      </div>
      <Foot>{sources.length === 0 ? "还没有来源，创建空歌单也可以。" : "最多 80 个 Unicode 字符；重名不会覆盖已有歌单。"}</Foot>
    </Page>
  );
}

// ───────────────────────── 批量选择（F-027 / F-088） ─────────────────────────

export function LocalBatch({ by }: { by: "add" | "remove" | "delete" }) {
  const { nav } = useWatch();
  const map = useLocal((s) => s.state.tracks);
  const playlists = useLocal((s) => s.state.playlists);
  const list = useMemo(() => Object.values(map), [map]);
  const [sel, setSel] = useState<Set<string>>(new Set());
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState("");
  const [target, setTarget] = useState(playlists[0]?.id ?? "");
  const all = sel.size === list.length && list.length > 0;
  const toggle = (k: string) =>
    setSel((s) => {
      const n = new Set(s);
      if (n.has(k)) n.delete(k);
      else n.add(k);
      return n;
    });
  return (
    <Page title={by === "add" ? "加入歌单" : by === "remove" ? "移出索引" : "删除原文件"}>
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon={all ? "xmark" : "check"} size={14} label={all ? "取消全选" : "全选"} onClick={() => setSel(all ? new Set() : new Set(list.map((t) => t.key)))}>
          {all ? "取消全选" : "全选"}
        </Glass>
        <Glass className="mx-cap" icon="list" size={14} label="已选数量">{`已选 ${sel.size}`}</Glass>
      </div>
      {by === "add" && (
        <>
          <Sec>目标歌单</Sec>
          {playlists.length === 0 && <Foot>还没有歌单，先在首页新建一个。</Foot>}
          {playlists.map((p) => (
            <Row key={p.id} title={p.title} sub={`${p.trackKeys.length} 首`} check={target === p.id} role="radio" checked={target === p.id} onClick={() => setTarget(p.id)} />
          ))}
        </>
      )}
      <Sec>曲目</Sec>
      {list.map((t) => (
        <Row
          key={t.key}
          title={titleOf(t)}
          sub={`${t.artist} · ${t.album}`}
          right={sel.has(t.key) ? <Icon name="check" size={16} className="acc" /> : <span className="lz-box" />}
          onClick={() => toggle(t.key)}
        />
      ))}
      <Foot>{by === "delete" ? "批量删除会逐个处理；被占用或没有写权限的文件会如实失败，不会扩大范围。" : "选择顺序会保留为歌单成员顺序。"}</Foot>
      {result && (
        <div data-es className="lz-note">
          <b>执行结果</b>
          {result}
        </div>
      )}
      <div data-es className="mx-actions">
        <Glass
          className="mx-cap"
          icon={by === "delete" ? "xmark" : "check"}
          size={14}
          label="执行"
          onClick={async () => {
            if (!sel.size) return pushToast("还没有选择曲目");
            const keys = [...sel];
            if (by === "add") {
              if (!target) return pushToast("请选择目标歌单");
              local.addToPlaylist(target, keys);
              nav.pop();
              return;
            }
            setBusy(true);
            const r = await local.deleteMany(keys, by === "delete");
            setBusy(false);
            setSel(new Set());
            const res = r as { ok?: number; failed?: number; errors?: string[] } | undefined;
            if (by === "delete" && res && (res.failed ?? 0) > 0) {
              setResult(`已删除 ${res.ok ?? 0} 首，失败 ${res.failed} 首${res.errors?.length ? `：${res.errors.slice(0, 3).join("；")}` : ""}`);
              return;
            }
            nav.pop();
          }}
        >
          {by === "delete" ? "删除所选" : by === "remove" ? "移出所选" : "执行"}
        </Glass>
      </div>
      {busy && <Foot>正在处理…</Foot>}
    </Page>
  );
}

// ───────────────────────── 导入 / 导出（F-051 / F-094 / F-095 / F-068 / F-069） ─────────────────────────

export function LocalImport() {
  const map = useLocal((s) => s.state.tracks);
  const [msg, setMsg] = useState("");
  const [pend, setPend] = useState<string>("");
  const [pending, setPending] = useState<null | ((m: "merge" | "replace") => void)>(null);
  const importFile = (accept: string, kind: "m3u" | "json" | "backup") => {
    const input = document.createElement("input");
    input.type = "file";
    input.accept = accept;
    input.onchange = async () => {
      const f = input.files?.[0];
      if (!f) return;
      if (f.size > 8 * 1024 * 1024) return setMsg("文件超过 8 MiB 上限，已拒绝（不半导入）");
      const text = await f.text();
      if (kind === "m3u") {
        const items = text.split(/\r?\n/).map((s) => s.trim()).filter((s) => s && !s.startsWith("#EXTM3U"));
        const paths = items.filter((s) => !s.startsWith("#EXTINF"));
        let matched = 0;
        const keys: string[] = [];
        for (const p of paths) {
          const hit = Object.values(map).find((t) => t.path === p || t.path.endsWith(p) || p.endsWith(t.path));
          if (hit) {
            keys.push(hit.key);
            matched++;
          }
        }
        const name = f.name.replace(/\.(m3u8?|M3U8?)$/, "");
        const id = local.createPlaylist(name || "导入的歌单", { trackKeys: keys, desc: `M3U 导入 · 匹配 ${matched}/${paths.length}` });
        setMsg(`已新建歌单「${name}」：匹配 ${matched} 首，未匹配 ${paths.length - matched} 首（占位保留，可重新关联）`);
        void id;
        return;
      }
      try {
        const data = JSON.parse(text);
        if (kind === "json" && data?.schemaVersion === 1 && data.playlist) {
          const hitKeys: string[] = [];
          let miss = 0;
          for (const m of data.members ?? []) {
            const hit = Object.values(map).find((t) => (m.fingerprint && t.fingerprint === m.fingerprint) || (m.relativePath && t.path === m.relativePath));
            if (hit) hitKeys.push(hit.key);
            else miss++;
          }
          local.createPlaylist(String(data.playlist.name ?? "导入歌单"), { trackKeys: hitKeys, desc: `JSON 导入 · ${hitKeys.length} 匹配 / ${miss} 缺失` });
          setMsg(`JSON 歌单已导入：${hitKeys.length} 首匹配，${miss} 首未匹配（不恢复授权）`);
          return;
        }
        if (kind === "backup") {
          const inspect = (m: "merge" | "replace") => {
            const r = local.restoreBackup(data, m);
            setMsg(r.ok ? `${m === "replace" ? "已替换" : "已合并"}：收藏 ${r.favorites} 首、歌单 ${r.playlists} 个。曲目本身需要重新授权来源后才会出现。` : `备份被拒绝：${r.reason}；现有资料未改变`);
          };
          setPending(() => inspect);
          setPend("备份校验通过，选择如何处理现有资料");
          return;
        }
        setMsg("无法识别的文件：schema 或版本不兼容，现有资料未改变");
      } catch {
        setMsg("文件损坏或不是 JSON，现库保持原样");
      }
    };
    input.click();
  };
  return (
    <Page title="导入 / 导出">
      {pending && (
        <>
          <Sec>恢复方式</Sec>
          <Row title="合并" sub="保留现有收藏与歌单，把备份里的追加上去" chevron onClick={() => { setPending(null); pending("merge");}} />
          <Row title="替换" sub="用备份覆盖现有收藏、歌单与偏好" accent chevron onClick={() => { setPending(null); pending("replace"); }} />
        </>
      )}
      <Sec>歌单</Sec>
      <Row icon="download" title="导入 M3U / M3U8" sub="相对路径在已授权来源内解析" onClick={() => importFile(".m3u,.m3u8", "m3u")} />
      <Row icon="download" title="导入 JSON 歌单" sub="schemaVersion = 1" onClick={() => importFile(".json,application/json", "json")} />
      <Foot>导入会新建歌单；超出限额（8 MiB）或损坏会明确拒绝，不会半导入。</Foot>
      <Sec>备份</Sec>
      <Row icon="upload" title="导出备份" sub="收藏 / 歌单 / 偏好，默认不含音频" onClick={() => exportBackup()} />
      <Row icon="download" title="恢复备份" sub="先校验版本与完整性，再选择合并或替换" onClick={() => importFile(".json,application/json", "backup")} />
      <Sec>导出当前歌单</Sec>
      {Object.keys(map).length === 0 ? (
        <Foot>还没有曲目。</Foot>
      ) : (
        store.playlists.length === 0 ? <Foot>到歌单页可以导出 JSON / M3U8。</Foot> : <Foot>打开任意歌单页即可导出 JSON 或 M3U8。</Foot>
      )}
      {(msg || pend) && (
        <div data-es className="lz-note">
          <b>{pending ? "待确认" : "结果"}</b>
          {pending ? pend : msg}
        </div>
      )}
    </Page>
  );
}

function exportBackup() {
  const snap = store;
  const s = snap.state;
  const payload = {
    schemaVersion: 1,
    kind: "melox-local-backup",
    exportedAt: new Date().toISOString(),
    app: "MeloX Watch UI · Local Music",
    favorites: s.favorites,
    playlists: s.playlists.map((p) => ({ ...p, trackKeys: p.trackKeys.map((k) => ({ logicalKey: k, path: snap.track(k)?.path, fingerprint: snap.track(k)?.fingerprint })) })),
    settings: s.settings,
    rules: s.rules,
    stats: { seconds: s.stats.seconds, sessions: s.stats.sessions, detail: s.stats.detail.slice(0, 50) },
    privacy: "不含路径以外的身份信息、凭据或音频；恢复后需重新授权来源",
  };
  download(`melox-backup-${new Date().toISOString().slice(0, 10)}.json`, new Blob([JSON.stringify(payload, null, 2)], { type: "application/json" }));
  pushToast("已导出备份（不含音频）");
}

// ───────────────────────── 播放与音效（LP-06 / F-056…F-081） ─────────────────────────

/** 音效与处理链（EQ、增益、平衡、限幅、速度、后端）——嵌入 设置 → 音频与音效。 */
export function AudioFxGroup() {
  const { nav } = useWatch();
  const s = useLocal((st) => st.state.settings);
  return (
    <>
      <Sec>本地文件播放</Sec>
      <NativePickerRow id="nativeBackend" />
      <NativePickerRow id="processingPath" />
      <ToggleRow title="无缝播放下首" on={s.gapless} onChange={(v) => player.setLocal("gapless", v)} />
      <Foot>网页版用有界预载衔接，不是样本级 gapless；跨采样率会普通切换。</Foot>
      <Sec>速度</Sec>
      <SliderRow label="播放速度" text={`${s.speed.toFixed(2)}×`} value={s.speed} min={0.5} max={2} step={0.1} onChange={(v) => player.setLocal("speed", v)} />
      <ToggleRow title="保持音高" on={s.preservePitch} onChange={(v) => player.setLocal("preservePitch", v)} />
      <Sec>增益</Sec>
      <Row disabled={s.backend === "direct"} dim={s.backend === "direct"} title="ReplayGain" sub={s.gainMode === "off" ? "关闭" : s.gainMode === "track" ? "按曲目" : "按专辑"} value={`${s.gainMode}`} onClick={() => player.setLocal("gainMode", s.gainMode === "off" ? "track" : s.gainMode === "track" ? "album" : "off")} />
      <SliderRow disabled={s.backend === "direct"} label="前置增益" text={`${s.preamp.toFixed(0)} dB`} value={s.preamp} min={-12} max={12} step={1} onChange={(v) => player.setLocal("preamp", v)} />
      <Foot>没有 ReplayGain 标签时按 0 dB 处理并提示，不猜测、不偷换模式。</Foot>
      <Sec>均衡器</Sec>
      <ToggleRow disabled={s.backend === "direct"} title="启用均衡器" on={s.eq.on} onChange={() => player.toggleEq()} />
      <Row disabled={s.backend === "direct"} dim={s.backend === "direct"} title="预设" value={s.eq.preset} chevron onClick={() => nav.push({ name: "localEq" })} />
      <Sec>声道与保护</Sec>
      <SliderRow disabled={s.backend === "direct"} label="左右平衡" text={s.balance === 0 ? "居中" : s.balance < 0 ? `偏左 ${Math.round(-s.balance * 100)}%` : `偏右 ${Math.round(s.balance * 100)}%`} value={s.balance} min={-1} max={1} step={0.05} onChange={(v) => player.setLocal("balance", v)} />
      <ToggleRow disabled={s.backend === "direct"} title="峰值限幅" on={s.limiter} onChange={(v) => player.setLocal("limiter", v)} />
      <Foot>限幅为末级保护，避免 EQ 与增益叠加后削波。单声道文件左右平衡不可用。</Foot>
      <Sec>音量</Sec>
      <ToggleRow title="音量上限" on={s.volLimitOn} onChange={(v) => player.setLocal("volLimitOn", v)} />
      <SliderRow label="上限值" text={`${Math.round(s.volLimit * 100)}%`} value={s.volLimit} min={0.2} max={1} step={0.05} disabled={!s.volLimitOn} onChange={(v) => player.setLocal("volLimit", v)} />
      <Foot>对应实现计划里的 F-076：限制应用输出，不改系统铃声。</Foot>
      <div data-es className="mx-actions">
        <Glass className="mx-cap" icon="eye" size={14} label="查看实际链路" onClick={() => pushToast(localAudio.state.backend === "chain" ? "实际：PCM → 增益 → EQ → 平衡 → 限幅 → 输出" : "实际：系统直通，仅主音量")}>实际链路</Glass>
      </div>
    </>
  );
}

// ───────────────────────── 均衡器（F-057） ─────────────────────────


const BANDS_HZ = ["60", "230", "910", "3.6k", "14k"];

export function LocalEq() {
  const s = useLocal((st) => st.state.settings.eq);
  return (
    <Page title="均衡器">
      <Sec>预设</Sec>
      {Object.keys(EQ_PRESETS).map((name) => (
        <Row key={name} title={name} check={s.preset === name} role="radio" checked={s.preset === name} onClick={() => local.setEqPreset(name)} />
      ))}
      <Row title="自定义" check={s.preset === "自定义"} role="radio" checked={s.preset === "自定义"} onClick={() => local.setEqBand(0, s.bands[0])} />
      <Sec>增益</Sec>
      {s.bands.map((db, i) => (
        <SliderRow
          key={i}
          label={`${BANDS_HZ[i]} Hz`}
          text={`${db > 0 ? "+" : ""}${db.toFixed(0)} dB`}
          value={db}
          min={-12}
          max={12}
          step={1}
          disabled={!s.on}
          onChange={(v) => local.setEqBand(i, v)}
        />
      ))}
      <Foot>五个频段的增益会立即应用到处理链；关闭均衡器时保留曲线但直通。</Foot>
    </Page>
  );
}

// ───────────────────────── 外观（主题、背景、封面与歌词显示） ─────────────────────────

// ───────────────────────── 扫描规则（F-089 / F-090 / F-091） ─────────────────────────

export function LocalRules() {
  const { nav } = useWatch();
  const r = useLocal((s) => s.state.rules);
  const sources = useLocal((s) => s.state.sources);
  return (
    <Page title="扫描规则">
      <Sec>短音频</Sec>
      <ToggleRow title="过滤短音频" on={r.shortAudio} onChange={(v) => local.setRule("shortAudio", v)} />
      <SliderRow label="阈值（严格小于）" text={`${r.shortThreshold} 秒`} value={r.shortThreshold} min={10} max={120} step={5} disabled={!r.shortAudio} onChange={(v) => local.setRule("shortThreshold", v)} />
      <Foot>等于阈值的文件会保留；未知时长不会被过滤。过滤只影响候选，不删文件。</Foot>
      <Sec>封面</Sec>
      <Row title="封面来源" value={r.coverRefresh === "system" ? "系统缩略图" : "应用提取"} onClick={() => local.setRule("coverRefresh", r.coverRefresh === "system" ? "app" : "system")} />
      <Foot>只刷新派生缓存，不改音频；批量提取会分批进行，播放优先。</Foot>
      <Sec>排除的目录</Sec>
      {r.excludedFolders.length === 0 && <Foot>没有排除项。</Foot>}
      {r.excludedFolders.map((f) => (
        <Row key={f} icon="folder" title={f} right={<button type="button" className="lz-mini" aria-label="取消排除" onClick={() => local.unexcludeFolder(f)}>✕</button>} />
      ))}
      <Row icon="plus" title="排除当前文件夹" sub="从文件夹浏览里选择" chevron onClick={() => nav.push({ name: "localBrowse", by: "folders" })} />
      {r.excludedFiles.length > 0 && (
        <>
          <Sec>排除的文件</Sec>
          {r.excludedFiles.map((f) => (
            <Row key={f} title={f} right={<button type="button" className="lz-mini" aria-label="取消排除" onClick={() => local.setRule("excludedFiles", r.excludedFiles.filter((x) => x !== f))}>✕</button>} />
          ))}
        </>
      )}
      <Row icon="arrowRight" title="恢复默认规则" onClick={local.resetRules} />
      <Foot>规则变化不会让旧扫描发布完整结论；排除不等于文件消失，已有曲目的收藏与歌单关系保留。</Foot>
      {sources.length > 0 && <Foot>{sources.length} 个来源可用；规则改动后建议重新扫描以应用新的候选范围。</Foot>}
    </Page>
  );
}

// ───────────────────────── 扫描日志 ─────────────────────────

export function LocalScanPage() {
  const { nav } = useWatch();
  const scan = useLocal((s) => s.state.scan);
  const sources = useLocal((s) => s.state.sources);
  const now = useNow(400);
  void now;
  const src = scan ? sources.find((s) => s.id === scan.sourceId) : null;
  return (
    <Page title="扫描">
      {!scan ? (
        <div data-es className="mx-empty">
          <b>当前没有扫描任务</b>
          在来源页点「重新扫描」即可开始；已完成的结果会写入索引。
        </div>
      ) : (
        <>
          <div data-es className="lz-src">
            <Icon name="waveform" size={26} />
            <b>{src?.name ?? "来源"}</b>
            <span>
              {scan.phase === "enumerate" ? "枚举" : scan.phase === "parse" ? "解析" : scan.phase === "commit" ? "提交" : scan.phase === "done" ? "完成" : scan.phase === "canceled" ? "已取消" : "失败"} · 第 {scan.gen} 代
            </span>
          </div>
          <Sec>进度</Sec>
          <Row title="已处理" value={`${scan.processed}${scan.total ? ` / ${scan.total}` : "（总量未知）"}`} />
          <Row title="失败" value={String(scan.failed)} />
          <Row title="新增 / 更新" value={`${scan.added} / ${scan.updated}`} />
          <Row title="当前文件" value={scan.current || "—"} />
          {scan.phase === "parse" && <div data-es className="lz-progress"><i style={{ width: `${scan.total ? Math.min(100, (scan.processed / scan.total) * 100) : 8}%` }} /></div>}
          {scan.note && <Foot>{scan.note}</Foot>}
          <div data-es className="mx-actions">
            {scan.phase === "parse" || scan.phase === "enumerate" ? (
              <Glass className="mx-cap" icon="xmark" size={14} label="取消扫描" onClick={local.cancelScan}>取消</Glass>
            ) : (
              <Glass className="mx-cap" icon="arrowRight" size={14} label="去来源" onClick={() => scan.sourceId && nav.push({ name: "localSource", id: scan.sourceId })}>查看来源</Glass>
            )}
          </div>
          <Foot>取消会停止枚举新文件；已提交批次保留，未提交批次丢弃，旧回调不会覆盖重试结果。</Foot>
        </>
      )}
      <Sec>所有来源</Sec>
      {sources.map((s) => (
        <Row key={s.id} icon="folder" title={s.name} sub={s.lastScanAt ? `上次 ${fmtDate(s.lastScanAt)}` : "从未扫描"} value={`${s.failed ? `失败 ${s.failed}` : "正常"}`} onClick={() => nav.push({ name: "localSource", id: s.id })} />
      ))}
    </Page>
  );
}

// ───────────────────────── 聆听统计（F-085） ─────────────────────────

export function LocalStats() {
  const stats = useLocal((s) => s.state.stats);
  const map = useLocal((s) => s.state.tracks);
  const [confirm, setConfirm] = useState(false);
  const days = Object.entries(stats.byDay).sort((a, b) => (a[0] < b[0] ? 1 : -1));
  const top = useMemo(() => {
    const g = new Map<string, { sec: number; count: number }>();
    for (const d of stats.detail) {
      const cur = g.get(d.key) ?? { sec: 0, count: 0 };
      g.set(d.key, { sec: cur.sec + d.sec, count: cur.count + 1 });
    }
    return [...g.entries()].sort((a, b) => b[1].sec - a[1].sec).slice(0, 5);
  }, [stats.detail]);
  return (
    <Page title="聆听统计">
      <div data-es className="lz-hero">
        <div className="rows">
          <b>{fmtDur(stats.seconds)}</b>
          <span>累计有效聆听</span>
        </div>
        <div className="rows">
          <b>{stats.detail.length}</b>
          <span>明细记录</span>
        </div>
      </div>
      <Sec>按时段</Sec>
      {days.length === 0 && <Foot>还没有聆听记录。播放任意本地曲目超过 1 秒后开始累计。</Foot>}
      {days.slice(0, 8).map(([k, v]) => {
        const [d, rest] = k.split("@");
        const [slot] = rest.split("#");
        const label = `${d} · ${{ night: "凌晨", morning: "上午", afternoon: "下午", evening: "夜晚" }[slot] ?? slot}`;
        return <Row key={k} title={label} value={fmtDur(v)} />;
      })}
      <Sec>最近明细</Sec>
      {stats.detail.slice(0, 8).map((d, i) => (
        <Row key={i} title={map[d.key] ? titleOf(map[d.key]) : d.key.slice(0, 10)} sub={fmtDate(d.at)} value={fmtDur(d.sec)} onClick={() => map[d.key] && undefined} />
      ))}
      <Sec>常听</Sec>
      {top.map(([k, v]) => (
        <Row key={k} title={map[k] ? titleOf(map[k]) : "（记录保留）"} value={fmtDur(v.sec)} />
      ))}
      <Sec>清理</Sec>
      <Row icon="xmark" title={confirm ? "确认清空统计？" : "清空聆听统计"} sub={confirm ? "再点一次确认；不会删除音乐与收藏" : "只清统计，不影响历史与文件"} accent onClick={() => {
        if (!confirm) return setConfirm(true);
        local.clearStats();
        setConfirm(false);
      }} />
      <Foot>准备、暂停与失败不累计；速度改变不影响统计，因为只记真实聆听秒数。</Foot>
    </Page>
  );
}

// ───────────────────────── 本地设置 ─────────────────────────

/** 进度显示是播放器层设置，这里直接读写同一份状态，避免两个开关各说各话。 */
function ProgressToggle() {
  const on = useStore((s) => s.settings.showProgress);
  return <ToggleRow title="播放页显示进度" on={on} onChange={(v) => player.setSetting("showProgress", v)} />;
}

/** 播放行为（恢复位置 / 保存间隔 / 单曲循环次数）——嵌入 设置 → 播放行为。 */
export function PlaybackBehaviorGroup() {
  const s = useLocal((st) => st.state.settings);
  return (
    <>
      <Sec>本地文件</Sec>
      <ToggleRow title="恢复上次播放位置" on={s.restorePos} onChange={(v) => player.setLocal("restorePos", v)} />
      <SliderRow label="自动保存间隔" text={`${s.saveInterval} 秒`} value={s.saveInterval} min={2} max={30} step={1} onChange={(v) => player.setLocal("saveInterval", v)} />
      <Foot>关闭位置恢复后，下次从 0 开始并保持暂停。</Foot>
      <Sec>单曲循环次数</Sec>
      <ToggleRow title="限制单曲循环次数" on={s.limitOn} onChange={(v) => player.setLocal("limitOn", v)} />
      <SliderRow label="次数（含本轮）" text={`${s.limitCount} 次`} value={s.limitCount} min={1} max={9} step={1} disabled={!s.limitOn} onChange={(v) => player.setLocal("limitCount", v)} />
    </>
  );
}

/** 界面（进度条 / 末尾括号 / 歌词亮屏）——嵌入 设置 → 播放器控件。 */
export function InterfaceGroup() {
  const s = useLocal((st) => st.state.settings);
  return (
    <>
      <Sec>本地列表</Sec>
      <ProgressToggle />
      <ToggleRow title="隐藏末尾成对括号" on={s.stripSuffix} onChange={(v) => player.setLocal("stripSuffix", v)} />
      <ToggleRow title="歌词页保持亮屏" on={s.keepAwake} onChange={(v) => player.setLocal("keepAwake", v)} />
      <Foot>隐藏括号只影响播放页标题，完整名称仍在详情页可见。</Foot>
    </>
  );
}

/** 音乐库（来源 / 扫描规则 / 统计 / 导入导出 / 无线接收 / 帮助）——嵌入 设置 → 音乐库。 */
/** 设置 → 资料库：所有与「曲库从哪来、怎么扫、怎么进出」有关的开关 */
export function LibraryToolsGroup({ compact = false }: { compact?: boolean }) {
  const { nav } = useWatch();
  const sources = useLocal((st) => st.state.sources.length);
  const transfer = useLocal((st) => st.state.transfer);
  if (compact) {
    return (
      <>
        <Sec>来源</Sec>
        <Row icon="folder" title="来源与授权" sub={`${sources} 个来源`} chevron onClick={() => nav.push({ name: "localSources" })} />
        <Row icon="plus" title="添加来源" sub="文件夹、导入文件、演示库" chevron onClick={() => nav.push({ name: "localAdd" })} />
        <Foot>扫描规则、导入导出与统计在「设置 → 资料库」里。</Foot>
      </>
    );
  }
  return (
    <>
      <Sec>来源</Sec>
      <Row icon="folder" title="来源与授权" sub={`${sources} 个来源`} chevron onClick={() => nav.push({ name: "localSources" })} />
      <Row icon="plus" title="添加来源" sub="文件夹、导入文件、演示库" chevron onClick={() => nav.push({ name: "localAdd" })} />
      <Row icon="waveform" title="扫描规则" sub="短音频排除、隐藏目录、扩展名" chevron onClick={() => nav.push({ name: "localRules" })} />
      <Sec>数据</Sec>
      <Row icon="clock" title="聆听统计" chevron onClick={() => nav.push({ name: "localStats" })} />
      <Row icon="exchange" title="导入 / 导出" sub="歌单 M3U8 · 备份" chevron onClick={() => nav.push({ name: "localImport" })} />
      <Row icon="wifi" title="无线接收" sub={transfer?.open ? `接收中 · 验证码 ${transfer.code}` : "需手动开启"} chevron onClick={() => nav.push({ name: "localTransfer" })} />
      <Sec>帮助</Sec>
      <Row icon="help" title="能力说明" sub="哪些格式能播、哪些只读" chevron onClick={() => nav.push({ name: "localHelp" })} />
    </>
  );
}

export function LocalSettingsPage() {
  const [usage, setUsage] = useState<{ usage: number; quota: number } | null>(null);
  const [confirm, setConfirm] = useState(false);
  useEffect(() => {
    void storageEstimate().then(setUsage);
  }, []);
  return (
    <Page title="存储与数据">
      <Sec>浏览器存储</Sec>
      <Row title="已用空间" value={usage ? `${fmtSize(usage.usage)}${usage.quota ? ` / ${fmtSize(usage.quota)}` : ""}` : isMemoryOnly() ? "仅本次会话" : "—"} />
      <Row title="索引与设置" sub="来源、曲目、歌单、统计" value={`${Object.keys(store.read((st) => st.tracks)).length} 首`} />
      <Foot>授权目录本身不占浏览器空间；副本与演示库写在这里。</Foot>
      <Sec>清理</Sec>
      <Row
        icon="xmark"
        title={confirm ? "确认清空本地资料？" : "清空本地资料"}
        sub={confirm ? "再点一次确认：不删除沙盒中的演示文件" : "来源、索引、歌单、统计与设置"}
        accent
        onClick={() => {
          if (!confirm) return setConfirm(true);
          local.resetAll();
          setConfirm(false);
        }}
      />
      <Foot>清空只影响本应用的记录；磁盘上的音频与浏览器沙盒里的演示文件不会被删除。</Foot>
      <ResetNativeSettings />
    </Page>
  );
}

// ───────────────────────── 主题（F-065 / F-096 / F-099 / F-100） ─────────────────────────

const THEMES = [
  { id: "auto", name: "自动（跟随封面）", desc: "切歌时背景跟着封面换" },
  { id: "blur", name: "静态封面模糊", desc: "停在当前封面，切歌不换背景" },
  { id: "fluid", name: "流体配色", desc: "按曲目生成多色渐变并缓慢流动" },
  { id: "black", name: "纯黑", desc: "最省电，歌词最清晰" },
  { id: "custom", name: "自定义图片", desc: "导入一张图片作为背景" },
] as const;

/** 把用户选中的图片压成 960px 内的 JPEG dataURL，避免把原始大图写进设置里 */
function readImageAsBackdrop(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      const scale = Math.min(1, 960 / Math.max(img.width, img.height));
      const c = document.createElement("canvas");
      c.width = Math.round(img.width * scale);
      c.height = Math.round(img.height * scale);
      const g = c.getContext("2d");
      URL.revokeObjectURL(url);
      if (!g) return reject(new Error("浏览器不支持画布"));
      g.drawImage(img, 0, 0, c.width, c.height);
      resolve(c.toDataURL("image/jpeg", 0.82));
    };
    img.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error("这个文件不是可用的图片"));
    };
    img.src = url;
  });
}

export function LocalThemes() {
  const theme = useStore((s) => s.settings.theme);
  const image = useStore((s) => s.settings.themeImage);
  const blur = useStore((s) => s.settings.bgBlur);
  const dim = useStore((s) => s.settings.bgDim);
  const sat = useStore((s) => s.settings.bgSat);
  const file = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);

  const pick = (id: (typeof THEMES)[number]["id"]) => {
    if (id === "custom" && !image) {
      file.current?.click();
      return;
    }
    player.setSetting("theme", id);
    haptic("click");
    pushToast(`已应用：${THEMES.find((t) => t.id === id)?.name}`);
  };

  const importImage = async (f: File | undefined) => {
    if (!f) return;
    setBusy(true);
    try {
      const data = await readImageAsBackdrop(f);
      player.setSetting("themeImage", data);
      player.setSetting("theme", "custom");
      pushToast("背景图片已应用");
    } catch (e) {
      pushToast((e as Error).message);
    } finally {
      setBusy(false);
      if (file.current) file.current.value = "";
    }
  };

  return (
    <Page title="主题与背景">
      <Sec>主题</Sec>
      {THEMES.map((t) => (
        <Row
          key={t.id}
          title={t.name}
          sub={t.id === "custom" && image ? "已导入 · 轻点重新选择" : t.desc}
          check={theme === t.id}
          role="radio"
          checked={theme === t.id}
          onClick={() => pick(t.id)}
        />
      ))}
      {theme === "custom" && (
        <Row icon="upload" title={busy ? "正在处理图片…" : "重新选择图片"} chevron onClick={() => file.current?.click()} />
      )}
      <input
        ref={file}
        type="file"
        accept="image/*"
        hidden
        aria-label="选择背景图片"
        onChange={(e) => void importImage(e.target.files?.[0])}
      />
      <Foot>选择立即生效，可在正在播放页看到；自定义图片会压缩后存进浏览器。</Foot>
      <Sec>背景参数</Sec>
      <SliderRow label="模糊半径" text={String(Math.round(blur))} value={blur} min={0} max={32} onChange={(v) => player.setSetting("bgBlur", v)} />
      <SliderRow label="暗遮罩" text={`${Math.round(dim * 100)}%`} value={dim} min={0} max={0.9} step={0.02} onChange={(v) => player.setSetting("bgDim", v)} />
      <SliderRow label="饱和度" text={`${Math.round(sat * 100)}%`} value={sat} min={0.5} max={1.5} step={0.01} onChange={(v) => player.setSetting("bgSat", v)} />
      <Foot>纯黑主题下这些参数不生效。</Foot>
    </Page>
  );
}


// ───────────────────────── 无线接收（F-066） ─────────────────────────

export function LocalTransfer() {
  const { nav } = useWatch();
  const t = useLocal((s) => s.state.transfer);
  const now = useNow(1000);
  const [note, setNote] = useState("");
  /** 网页里真正可用的「对端」通道：对方选的音频经文件选择进入本机，走与导入完全相同的落盘与扫描流程 */
  const receiveFromPeer = async () => {
    const input = document.createElement("input");
    input.type = "file";
    input.accept = "audio/*";
    input.multiple = true;
    input.onchange = async () => {
      const files = Array.from(input.files ?? []);
      if (!files.length) return setNote("已取消；会话保持开启");
      if (!t?.open) return setNote("会话未开启，先开启再接收");
      const id = await local.addFiles(files, "copy");
      local.simulateReceive();
      setNote(`已接收 ${files.length} 个文件（${fmtSize(files.reduce((a, f) => a + f.size, 0))}），开始扫描`);
      nav.push({ name: "localSource", id });
      await local.rescan(id);
    };
    input.click();
  };
  const left = t ? Math.max(0, Math.ceil((t.startedAt + t.minutes * 60000 - now) / 1000)) : 0;
  return (
    <Page title="无线接收">
      {t?.open ? (
        <>
          <div data-es className="lz-src">
            <Icon name="wifi" size={28} />
            <b>已开启 · 剩余 {Math.floor(left / 60)}:{String(left % 60).padStart(2, "0")}</b>
            <span>验证码 {t.code} · 已收到 {t.received} 个文件</span>
          </div>
          <Sec>说明</Sec>
          <div data-es className="lz-note">
            <b>只接收，不读取曲库</b>
            真实实现需要局域网 TLS + 双方核对一次性验证码；接收会话限时开启，退出即拒绝新请求。网页演示不会打开任何网络端口，也不会泄露曲库。
          </div>
          <div data-es className="mx-actions">
            <Glass className="mx-cap" icon="download" size={14} label="接收文件" onClick={() => void receiveFromPeer()}>接收文件</Glass>
            <Glass className="mx-cap" icon="xmark" size={14} label="关闭会话" onClick={local.closeTransfer}>关闭</Glass>
          </div>
          {note && <div data-es className="lz-note"><b>本次接收</b>{note}</div>}
        </>
      ) : (
        <>
          <div data-es className="lz-note">
            <b>默认关闭</b>
            开启后显示 6 位验证码，10 分钟内有效；对端需先通过验证才会上传所选音频。上传完成并校验通过才入库，取消或断网不会覆盖已有音乐。
          </div>
          <div data-es className="mx-actions">
            <Glass className="mx-cap" icon="wifi" size={14} label="开启接收" onClick={() => local.openTransfer(10)}>开启接收（10 分钟）</Glass>
          </div>
        </>
      )}
      <Sec>能力边界</Sec>
      <Row title="局域网协议" value="演示不联网" />
      <Row title="对端通道" value="本机文件选择（不联网）" />
      <Row title="传输进度" value={t?.open ? "会话内可见" : "—"} />
      <Foot>对应实现计划 F-066：认证、限时、限字节；同名文件另存或询问，路径不信任对端文件名。</Foot>
    </Page>
  );
}

// ───────────────────────── 帮助与能力矩阵（F-072 / F-073 / F-118…F-121） ─────────────────────────

const FORMATS = [
  { ext: "MP3", mime: "audio/mpeg" },
  { ext: "M4A / AAC", mime: "audio/mp4" },
  { ext: "WAV", mime: "audio/wav" },
  { ext: "FLAC", mime: "audio/flac" },
  { ext: "OGG", mime: "audio/ogg" },
  { ext: "Opus", mime: "audio/opus" },
  { ext: "APE", mime: "audio/x-ape" },
  { ext: "DSF / DFF", mime: "audio/x-dsf" },
];

export function LocalHelp() {
  const { nav } = useWatch();
  const can = (mime: string) => {
    const a = document.createElement("audio");
    const v = a.canPlayType(mime);
    return v === "probably" ? "支持" : v === "maybe" ? "可能支持" : "不支持";
  };
  return (
    <Page title="帮助">
      <Sec>本地音乐是什么</Sec>
      <div data-es className="lz-note">
        <b>无需账号与网络</b>
        授权文件夹或导入文件后即可离线播放、看歌词、建歌单。存储在本机浏览器里，不会上传；清理浏览器数据会一起清掉副本与记录。
      </div>
      <Sec>格式能力（按当前浏览器实测）</Sec>
      {FORMATS.map((f) => (
        <Row key={f.ext} title={f.ext} value={can(f.mime)} />
      ))}
      <Foot>FLAC / APE / DSD 的解码依赖平台；标“不支持”的格式不会入库为可播曲目，只留下可解释的记录。</Foot>
      <Sec>文件权限</Sec>
      <div data-es className="lz-note">
        <b>读、写、删是三种独立权限</b>
        授权读取不等于能写回标签或删除；删除原文件不可恢复，请先确认路径与数量。
      </div>
      <Sec>统计与隐私</Sec>
      <Row title="聆听统计" value="仅本机" />
      <Row title="联网行为" value="除字体外无请求" />
      <Row title="诊断信息" value="不含路径与身份" />
      <Foot>歌词解析、标签读取与扫描都在本地完成。网页演示的字体可能从 CDN 加载。</Foot>
      <Sec>相关设置</Sec>
      <Row icon="folder" title="来源与授权" chevron onClick={() => nav.push({ name: "localSources" })} />
      <Row icon="gear" title="设置 · 音乐库" chevron onClick={() => nav.push({ name: "setLibrary" })} />
      <Row icon="waveform" title="扫描规则" chevron onClick={() => nav.push({ name: "localRules" })} />
      <Foot>版本 2.2 · 需求对照：实现计划 F-001–F-128 中能在网页真实复现的部分。</Foot>
    </Page>
  );
}

// ───────────────────────── 路由 ─────────────────────────

export function renderLocalRoute(r: Route) {
  switch (r.name) {
    case "local":
      return <LocalHome />;
    case "localAdd":
      return <LocalAdd />;
    case "localFiles":
      return <LocalFiles />;
    case "localSources":
      return <LocalSources />;
    case "localSource":
      return <LocalSourcePage id={r.id} />;
    case "localBrowse":
      return <LocalBrowse by={r.by} />;
    case "localAlbum":
      return <LocalAlbumPage album={r.album} />;
    case "localArtist":
      return <LocalArtistPage artist={r.artist} />;
    case "localFolder":
      return <LocalFolderPage path={r.path} />;
    case "localTrack":
      return <LocalTrackPage key={r.trackKey} trackKey={r.trackKey} />;
    case "localTag":
      return <LocalTagPage key={r.trackKey} trackKey={r.trackKey} />;
    case "localLyric":
      return <LocalLyricPage key={r.trackKey} trackKey={r.trackKey} />;
    case "localPlaylist":
      return <LocalPlaylistPage id={r.id} />;
    case "localEdit":
      return <LocalEdit />;
    case "localBatch":
      return <LocalBatch by={r.by} />;
    case "localImport":
      return <LocalImport />;
    case "localEq":
      return <LocalEq />;
    case "localRules":
      return <LocalRules />;
    case "localScan":
      return <LocalScanPage />;
    case "localStats":
      return <LocalStats />;
    case "localThemes":
      return <LocalThemes />;
    case "localTransfer":
      return <LocalTransfer />;
    case "localHelp":
      return <LocalHelp />;
    default:
      return null;
  }
}

export { engine, albumById, playlistById, allTracks, isLocalId, renderWav, lyricsToLrc, writeTagsTo, db, localAudio };
export type { LocalSource, LocalPlaylist };
