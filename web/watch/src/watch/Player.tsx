import { useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties, type ReactNode } from "react";
import { haptic } from "../audio/haptics";
import { Icon } from "../components/Icon";
import { Glass, Header, Row, ScrollView, Waveform, cancelScroll, gesture, smoothScroll, useWatch, type Shape } from "../components/ui";
import { coverFor, coverOf, fmtTime, trackOf } from "../data/catalog";
import { getPosition, playMode, player, useCurrentTrack, useStore } from "../store/store";
import { local, useLocal } from "../local/store";

const clamp01 = (v: number) => (v < 0 ? 0 : v > 1 ? 1 : v);
/** smootherStep，与原项目 TextRenderer 中一致 */
const ss = (v: number) => {
  const p = clamp01(v);
  return p * p * p * (p * (p * 6 - 15) + 10);
};

// ───────────────────────── 背景（WatchNowPlayingBackground） ─────────────────────────

/** 流体主题：按种子色生成一版随曲目变化的多色渐变（同一首稳定，不闪烁） */
function fluid(seed: string) {
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) % 360;
  const h2 = (h + 58) % 360;
  const h3 = (h + 212) % 360;
  return `radial-gradient(120% 90% at 18% 12%, hsl(${h} 72% 42%) 0%, transparent 62%),
          radial-gradient(110% 85% at 88% 24%, hsl(${h2} 78% 38%) 0%, transparent 58%),
          radial-gradient(120% 100% at 50% 96%, hsl(${h3} 66% 30%) 0%, transparent 66%),
          linear-gradient(160deg, hsl(${h} 34% 14%), hsl(${h3} 30% 9%))`;
}

function Background({ cover, seed }: { cover: string; seed: string }) {
  const blur = useStore((s) => s.settings.bgBlur);
  const dim = useStore((s) => s.settings.bgDim);
  const sat = useStore((s) => s.settings.bgSat);
  const theme = useStore((s) => s.settings.theme);
  const custom = useStore((s) => s.settings.themeImage);
  const [layers, setLayers] = useState([cover]);
  useEffect(() => {
    setLayers((l) => (l[l.length - 1] === cover ? l : [l[l.length - 1], cover]));
  }, [cover]);
  // 纯黑主题：不放封面，直接黑底（省电、歌词最清晰）
  if (theme === "black") return <div className="mx-npbg" data-theme="black" />;
  // 流体主题：每首一份稳定渐变
  if (theme === "fluid") {
    return (
      <div className="mx-npbg" data-theme="fluid" style={{ "--bg-blur": `${blur}px`, "--bg-dim": dim, "--bg-sat": sat, background: fluid(seed) } as CSSProperties} />
    );
  }
  // 静态模糊 / 自定义图片：不随切歌换层
  if (theme === "blur" || (theme === "custom" && custom)) {
    // 静态：固定用进入该主题时的那张图，切歌不再换背景
    const src = theme === "custom" && custom ? custom : layers[0];
    return (
      <div className="mx-npbg" data-theme={theme} data-static="true" style={{ "--bg-blur": `${blur}px`, "--bg-dim": dim, "--bg-sat": sat } as CSSProperties}>
        <img src={src} alt="" draggable={false} />
      </div>
    );
  }
  return (
    <div className="mx-npbg" data-theme="auto" style={{ "--bg-blur": `${blur}px`, "--bg-dim": dim, "--bg-sat": sat } as CSSProperties}>
      {layers.map((c) => (
        <img key={c} src={c} alt="" draggable={false} />
      ))}
    </div>
  );
}

// ───────────────────────── 横向翻页（TabView .page，不显示页码） ─────────────────────────

function Pager({ page, count, order, onPage, children }: { page: number; count: number; order: boolean; onPage: (p: number) => void; children: ReactNode }) {
  const { scale } = useWatch();
  const root = useRef<HTMLDivElement>(null);
  const track = useRef<HTMLDivElement>(null);
  const d = useRef({ on: false, decided: false, x: 0, y: 0, dx: 0, t: 0, pointer: -1 });
  const suppress = useRef(false);
  const pageRef = useRef(page);
  pageRef.current = page;
  const placedOrder = useRef(order);
  const currentOrder = useRef(order);
  currentOrder.current = order;
  const routeScroll = useRef(new Map<string, number>());
  useLayoutEffect(() => {
    if (placedOrder.current === order) return;
    const drag = d.current;
    drag.on = false;
    if (drag.pointer >= 0 && root.current?.hasPointerCapture(drag.pointer)) root.current.releasePointerCapture(drag.pointer);
    if (gesture.owner === "pager") gesture.owner = null;
    const el = track.current;
    if (!el) return;
    // Routes retain their keyed DOM and scroll position; physical reordering has no page animation.
    el.style.transition = "none";
    el.style.transform = `translateX(${-page * 100}%)`;
    // Moving a keyed section can reset its native nested scroll offset even though its node survives.
    for (const [route, top] of routeScroll.current) {
      const scroll = el.querySelector<HTMLElement>(`[data-np-page="${route}"] [data-scroll]`);
      if (scroll) scroll.scrollTop = Math.min(top, Math.max(0, scroll.scrollHeight - scroll.clientHeight));
    }
    placedOrder.current = order;
    el.getBoundingClientRect();
    const frame = window.requestAnimationFrame(() => { el.style.transition = ""; });
    return () => { window.cancelAnimationFrame(frame); el.style.transition = ""; };
  }, [order, page]);

  useEffect(() => {
    const el = root.current;
    if (!el) return;
    let cool = 0;
    const onWheel = (e: WheelEvent) => {
      if (Math.abs(e.deltaX) <= Math.abs(e.deltaY) || Math.abs(e.deltaX) < 18) return;
      e.preventDefault();
      const now = performance.now();
      if (now < cool) return;
      cool = now + 520;
      const next = Math.min(count - 1, Math.max(0, pageRef.current + (e.deltaX > 0 ? 1 : -1)));
      if (next !== pageRef.current) onPage(next);
    };
    el.addEventListener("wheel", onWheel, { passive: false });
    return () => el.removeEventListener("wheel", onWheel);
  }, [count, onPage]);

  const end = () => {
    const s = d.current;
    if (!s.on) return;
    s.on = false;
    if (!s.decided) return;
    const W = root.current?.clientWidth ?? 200;
    const ldx = s.dx / scale;
    const vel = ldx / Math.max(1, performance.now() - s.t);
    let target = page;
    if (ldx < -W * 0.22 || vel < -0.35) target = page + 1;
    else if (ldx > W * 0.22 || vel > 0.35) target = page - 1;
    target = Math.min(count - 1, Math.max(0, target));
    const el = track.current;
    if (el) {
      el.style.transition = "";
      el.style.transform = `translateX(${-target * 100}%)`;
    }
    if (target !== page) {
      haptic("tick");
      onPage(target);
    }
    suppress.current = true;
    window.setTimeout(() => {
      suppress.current = false;
      if (gesture.owner === "pager") gesture.owner = null;
    }, 0);
  };

  return (
    <div
      ref={root}
      className="mx-pager"
      onScrollCapture={(event) => {
        if (placedOrder.current !== currentOrder.current) return;
        const scroll = event.target;
        if (!(scroll instanceof HTMLElement) || !scroll.hasAttribute("data-scroll")) return;
        const route = scroll.closest<HTMLElement>("[data-np-page]")?.dataset.npPage;
        if (route && ["0", "1", "2"].includes(route)) routeScroll.current.set(route, scroll.scrollTop);
      }}
      onPointerDown={(e) => {
        if (e.pointerType === "mouse" && e.button !== 0) return;
        d.current = { on: true, decided: false, x: e.clientX, y: e.clientY, dx: 0, t: performance.now(), pointer: e.pointerId };
      }}
      onPointerMove={(e) => {
        const s = d.current;
        if (!s.on) return;
        const dx = e.clientX - s.x;
        const dy = e.clientY - s.y;
        if (!s.decided) {
          if (gesture.owner && gesture.owner !== "pager") {
            s.on = false;
            return;
          }
          if (Math.abs(dx) > 7 && Math.abs(dx) > Math.abs(dy) * 1.3) {
            s.decided = true;
            gesture.owner = "pager";
            try {
              root.current?.setPointerCapture(e.pointerId);
            } catch {
              /* noop */
            }
          } else {
            if (Math.abs(dy) > 12) s.on = false;
            return;
          }
        }
        let eff = dx;
        if ((page === 0 && dx > 0) || (page === count - 1 && dx < 0)) eff = dx * 0.28;
        s.dx = eff;
        const el = track.current;
        if (el) {
          el.style.transition = "none";
          el.style.transform = `translateX(calc(${-page * 100}% + ${eff / scale}px))`;
        }
      }}
      onPointerUp={end}
      onPointerCancel={end}
      onClickCapture={(e) => {
        if (suppress.current) {
          e.stopPropagation();
          e.preventDefault();
        }
      }}
    >
      <div ref={track} className="mx-track" style={{ transform: `translateX(${-page * 100}%)` }}>
        {children}
      </div>
    </div>
  );
}

// ───────────────────────── 队列（WatchQueueView） ─────────────────────────

const MODE = {
  seq: { icon: "sequence", name: "顺序播放" },
  shuffle: { icon: "shuffle", name: "随机播放" },
  all: { icon: "repeat", name: "列表循环" },
  one: { icon: "repeat1", name: "单曲循环" },
} as const;

function QueuePage({ active }: { active: boolean }) {
  const queue = useStore((s) => s.queue);
  const index = useStore((s) => s.index);
  const playing = useStore((s) => s.playing);
  const mode = playMode(
    useStore((s) => s.shuffle),
    useStore((s) => s.repeat),
  );
  const ref = useRef<HTMLDivElement>(null);
  const first = useRef(true);
  const activeNow = useRef(active);
  activeNow.current = active;

  // 当前歌曲滚动到中间（proxy.scrollTo(anchor: .center)，0.25s）
  useEffect(() => {
    const el = ref.current;
    const row = el?.querySelector<HTMLElement>("[data-cur]");
    if (!el || !row) return;
    const top = row.offsetTop - el.clientHeight / 2 + row.offsetHeight / 2;
    if (!activeNow.current || first.current) el.scrollTop = Math.max(0, top);
    else smoothScroll(el, top, 250);
    first.current = false;
    // Returning to the same queue keeps its browse position; only its source or current instance locates again.
  }, [index, queue]);

  return (
    <>
      <ScrollView scrollRef={ref}>
        {queue.map((id, i) => {
          const t = trackOf(id);
          if (!t) return null;
          return (
            <Row
              key={`${id}-${i}`}
              plain
              current={i === index}
              art={coverOf(id)}
              title={t.title}
              sub={t.artist}
              right={i === index ? playing ? <Waveform on /> : <Icon name="pause" size={17} className="acc" /> : undefined}
              onClick={() => (i === index ? player.toggle() : player.jumpTo(i))}
            />
          );
        })}
      </ScrollView>
      <div className="mx-topfade" />
      <div className="mx-hr">
        <Glass
          icon={MODE[mode].icon}
          size={15}
          label={`播放模式：${MODE[mode].name}`}
          onClick={() => {
            haptic("click");
            player.cycleMode();
          }}
        />
      </div>
    </>
  );
}

// ───────────────────────── 正在播放（WatchNowPlayingView） ─────────────────────────

/**
 * 进度轨迹（形状专属）：
 * - 圆屏：沿屏幕边缘的表圈一周
 * - 方屏：环绕封面描边（封面 56…152 × 44…140，外扩 4pt）
 * 均从 12 点方向顺时针。
 */
function traceD(shape: Shape, sw: number, art: number, top: number) {
  if (shape === "round") {
    const c = sw / 2;
    const r = c - 4;
    return `M ${c} ${c - r} A ${r} ${r} 0 1 1 ${c - 0.01} ${c - r} Z`;
  }
  const cx = sw / 2;
  const [x0, y0, x1, y1, r] = [cx - art / 2 - 4, top - 4, cx + art / 2 + 4, top + art + 4, 10];
  return `M ${cx} ${y0} H ${x1 - r} A ${r} ${r} 0 0 1 ${x1} ${y0 + r} V ${y1 - r} A ${r} ${r} 0 0 1 ${x1 - r} ${y1} H ${x0 + r} A ${r} ${r} 0 0 1 ${x0} ${y1 - r} V ${y0 + r} A ${r} ${r} 0 0 1 ${x0 + r} ${y0} Z`;
}

function ProgressTrace({ show, scrubbing, volMode, preview }: { show: boolean; scrubbing: boolean; volMode: boolean; preview: number | null }) {
  const { shape, sw, sh, art, artTop } = useWatch();
  const track = useCurrentTrack();
  const hasCrown = useStore((s) => s.settings.hasCrown);
  const volume = useStore((s) => s.volume);
  const shownVolume = preview ?? volume;
  const prog = useRef<SVGPathElement>(null);
  const knob = useRef<SVGCircleElement>(null);
  const d = traceD(shape, sw, art, artTop);
  const volumeShown = shape === "round" && hasCrown === true && volMode;
  // 无表冠保留歌曲进度；有表冠采用既有音量模式反馈。
  const visible = show || scrubbing || volumeShown;

  useEffect(() => {
    if (!visible || volumeShown) return;
    let raf = 0;
    let len = 0;
    let last = -1;
    const loop = () => {
      raf = requestAnimationFrame(loop);
      const el = prog.current;
      if (!el) return;
      if (!len) len = el.getTotalLength();
      const p = clamp01(getPosition() / track.dur);
      if (Math.abs(p - last) < 0.0004) return;
      last = p;
      el.style.strokeDashoffset = (1 - p).toFixed(4);
      const pt = el.getPointAtLength(len * p);
      knob.current?.setAttribute("cx", pt.x.toFixed(2));
      knob.current?.setAttribute("cy", pt.y.toFixed(2));
    };
    loop();
    return () => cancelAnimationFrame(raf);
  }, [visible, track, d, volumeShown]);

  return (
    <svg className="mx-trace" data-show={visible} data-scrub={scrubbing} data-vol={volumeShown} viewBox={`0 0 ${sw} ${sh}`} aria-hidden="true">
      <path className="trk" d={d} />
      <path ref={prog} className="prg" d={d} pathLength={1} strokeDasharray="1" strokeDashoffset="1" />
      <circle ref={knob} className="knob" r="3.2" cx="-20" cy="-20" />
      {shape === "round" && <path className="vol" d={d} pathLength={1} strokeDasharray="1" strokeDashoffset={1 - shownVolume} />}
    </svg>
  );
}

/** 拖动进度 / 调节音量时，临时占用歌手那一行显示数值。 */
function StatusLine({ vol, preview }: { vol: boolean; preview: number | null }) {
  const track = useCurrentTrack();
  const volume = useStore((s) => s.volume);
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (vol) return;
    let raf = 0;
    let last = "";
    const loop = () => {
      raf = requestAnimationFrame(loop);
      const text = `${fmtTime(getPosition())} / ${fmtTime(track.dur)}`;
      if (text !== last && ref.current) {
        last = text;
        ref.current.textContent = text;
      }
    };
    loop();
    return () => cancelAnimationFrame(raf);
  }, [vol, track]);
  return vol ? (
    <div key="v" className="mx-pl-artist mx-pl-status" role="status">
      音量 {Math.round((preview ?? volume) * 100)}%
    </div>
  ) : (
    <div key="s" ref={ref} className="mx-pl-artist mx-pl-status" role="status" />
  );
}

/** Both shapes use one visible touch rail; playback geometry stays in NowPlayingPage. */
function VolumeControl({ volMode, active, preview, onPreview, inline = false, onFallback }: {
  volMode: boolean; active: boolean; preview: number | null; onPreview: (value: number | null) => void;
  inline?: boolean; onFallback?: (value: boolean) => void;
}) {
  const { shape, sw, sh, art, artTop, showVol, hideVol } = useWatch();
  const volume = useStore((s) => s.volume);
  const hasBtn = useStore((s) => s.settings.volButton);
  const rail = useRef<HTMLDivElement>(null);
  const lvl = useRef<HTMLDivElement>(null);
  const [limit, setLimit] = useState({ body: 118, measured: false });
  const railRound = shape === "round" && !inline;
  const fallbackRef = useRef(onFallback);
  fallbackRef.current = onFallback;
  const canSlide = limit.measured && limit.body >= (railRound ? 95 : 100);
  useLayoutEffect(() => {
    if (inline) { setLimit({ body: 118, measured: true }); return; }
    const bar = rail.current;
    const next = bar?.parentElement?.querySelector<HTMLElement>(".mx-pl-next");
    if (!bar || !next) { setLimit({ body: 0, measured: true }); fallbackRef.current?.(true); return; }
    const measure = () => {
      // Convert the visible disc back to the same 48px native target before reserving its gap.
      const touchTop = next.offsetTop - (shape === "round" ? 11 : 6);
      const body = Math.max(0, Math.min(118, touchTop - bar.offsetTop - 4));
      setLimit((old) => old.measured && old.body === body ? old : { body, measured: true });
      fallbackRef.current?.(body < (railRound ? 95 : 100));
    };
    measure();
    const observer = typeof ResizeObserver === "undefined" ? null : new ResizeObserver(measure);
    observer?.observe(bar.parentElement!); observer?.observe(next);
    window.addEventListener("resize", measure);
    return () => { observer?.disconnect(); window.removeEventListener("resize", measure); };
  }, [shape, sw, sh, art, artTop, inline, railRound]);
  const drag = useRef<{ pointer: number; initial: number; value: number; rect: DOMRect } | null>(null);
  const cancelledDown = useRef<{ pointer: number; time: number } | null>(null);
  const shown = preview ?? volume;
  const cancel = () => {
    const current = drag.current;
    drag.current = null;
    if (current && lvl.current?.hasPointerCapture(current.pointer)) lvl.current.releasePointerCapture(current.pointer);
    if (current && gesture.owner === "volume") gesture.owner = null;
    if (current) onPreview(null);
  };
  const cancelRef = useRef(cancel);
  cancelRef.current = cancel;
  useEffect(() => { if (!active || !volMode || !canSlide) cancelRef.current(); }, [active, volMode, canSlide]);
  useEffect(() => { if (drag.current && volume !== drag.current.initial) cancelRef.current(); }, [volume]);
  useEffect(() => {
    // A second pointer can land outside the rail; retire only this control's existing draft.
    const additionalPointer = (event: PointerEvent) => {
      cancelledDown.current = null;
      if (drag.current && drag.current.pointer !== event.pointerId) {
        cancelledDown.current = { pointer: event.pointerId, time: event.timeStamp };
        cancelRef.current();
      }
    };
    const hidden = () => { if (document.visibilityState !== "visible") cancelRef.current(); };
    const blurred = () => cancelRef.current();
    window.addEventListener("pointerdown", additionalPointer, true);
    document.addEventListener("visibilitychange", hidden);
    window.addEventListener("blur", blurred);
    return () => {
      window.removeEventListener("pointerdown", additionalPointer, true);
      document.removeEventListener("visibilitychange", hidden);
      window.removeEventListener("blur", blurred);
      cancelRef.current();
    };
  }, []);
  const fromPoint = (x: number, y: number, rect: DOMRect) => {
    if (![x, y, rect.left, rect.top, rect.width, rect.height].every(Number.isFinite) ||
      rect.width <= 0 || rect.height <= 8 || x < rect.left || x > rect.right || y < rect.top || y > rect.bottom) return null;
    // Six logical pixels cover the thumb's 5.5px outer radius at both endpoints.
    const scale = rect.width / 48;
    const inset = 6 * scale;
    const length = rect.height - inset * 2;
    return length > 0 ? clamp01(1 - (y - rect.top - inset) / length) : null;
  };
  const toggle = () => {
    if (!active) return;
    cancel();
    haptic("click");
    if (volMode) hideVol(); else showVol();
  };
  return (
    <>
    <div ref={rail} className="mx-glass mx-volrail" data-round={railRound} data-inline={inline} data-state={volMode ? "open" : hasBtn ? "btn" : "hidden"}
      style={{ height: volMode && canSlide ? limit.body : railRound ? 32 : 34 }}>
      <div ref={lvl} className="lvl" role="slider" tabIndex={active && volMode && canSlide ? 0 : -1}
        aria-label="音量" aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(shown * 100)}
        aria-disabled={!active || !volMode || !canSlide} aria-hidden={!volMode || !canSlide}
        style={!canSlide ? { opacity: 0, pointerEvents: "none" } : undefined}
        onPointerDown={(e) => {
          if (cancelledDown.current?.pointer === e.pointerId && cancelledDown.current.time === e.timeStamp) return;
          if (drag.current && drag.current.pointer !== e.pointerId) { cancel(); return; }
          if (!active || !volMode || !canSlide || !e.isPrimary || (e.pointerType === "mouse" && e.button !== 0) || drag.current || gesture.owner) return;
          const rect = e.currentTarget.getBoundingClientRect();
          const value = fromPoint(e.clientX, e.clientY, rect);
          if (value === null) return;
          e.stopPropagation(); e.preventDefault();
          drag.current = { pointer: e.pointerId, initial: volume, value, rect };
          gesture.owner = "volume";
          try { e.currentTarget.setPointerCapture(e.pointerId); } catch { cancel(); return; }
          onPreview(value); showVol();
        }}
        onPointerMove={(e) => {
          const current = drag.current;
          if (!current || current.pointer !== e.pointerId) return;
          e.stopPropagation(); e.preventDefault();
          const actual = e.currentTarget.getBoundingClientRect();
          const value = fromPoint(e.clientX, e.clientY, current.rect);
          if (!active || !volMode || !canSlide || value === null ||
            [actual.left - current.rect.left, actual.top - current.rect.top,
              actual.width - current.rect.width, actual.height - current.rect.height].some((delta) => Math.abs(delta) > 0.5)) return cancel();
          current.value = value;
          onPreview(value); showVol();
        }}
        onPointerUp={(e) => {
          const current = drag.current;
          if (!current || current.pointer !== e.pointerId) return;
          e.stopPropagation(); e.preventDefault();
          const actual = e.currentTarget.getBoundingClientRect();
          const changed = [actual.left - current.rect.left, actual.top - current.rect.top,
            actual.width - current.rect.width, actual.height - current.rect.height].some((delta) => Math.abs(delta) > 0.5);
          const value = active && volMode && canSlide && !changed ? fromPoint(e.clientX, e.clientY, current.rect) : null;
          cancel();
          if (value !== null) { player.setVolume(value); showVol(); }
        }}
        onPointerCancel={() => cancel()} onLostPointerCapture={() => { if (drag.current) cancel(); }}
        onKeyDown={(e) => {
          if (!active || !volMode || !canSlide || drag.current) return;
          const value = e.key === "Home" ? 0 : e.key === "End" ? 1 :
            e.key === "ArrowUp" || e.key === "ArrowRight" ? clamp01(volume + 0.05) :
              e.key === "ArrowDown" || e.key === "ArrowLeft" ? clamp01(volume - 0.05) : null;
          if (value === null) return;
          e.stopPropagation(); e.preventDefault(); player.setVolume(value); showVol();
        }}>
        <span className="track"><i style={{ height: `${shown * 100}%` }} /></span>
      </div>
      <button type="button" className="ic" disabled={!active} aria-label={volMode ? "收起音量条" : "音量"}
        aria-expanded={volMode} title="音量" onClick={toggle}><Icon name="speaker" size={16} /></button>
    </div>
    </>
  );
}

function NowPlayingPage({ active }: { active: boolean }) {
  const { turn, volMode, scrubbing, showVol, sh } = useWatch();
  const track = useCurrentTrack();
  const playing = useStore((s) => s.playing);
  const volume = useStore((s) => s.volume);
  const [volumePreview, setVolumePreview] = useState<number | null>(null);
  const [volumeScrollFallback, setVolumeScrollFallback] = useState(false);
  const shrink = useStore((s) => s.settings.shrinkPaused);
  const showArtist = useStore((s) => s.settings.showArtist);
  const showProgress = useStore((s) => s.settings.showProgress);
  const wrap = useRef<HTMLDivElement>(null);
  const turnRef = useRef(turn);
  turnRef.current = turn;
  const scrollFallbackRef = useRef(false);
  scrollFallbackRef.current = active && volMode && volumeScrollFallback;

  // 在屏幕上滚动滚轮等同于转动表冠
  useEffect(() => {
    const el = wrap.current;
    if (!el) return;
    const onWheel = (e: WheelEvent) => {
      if (Math.abs(e.deltaX) > Math.abs(e.deltaY)) return;
      if (scrollFallbackRef.current) { e.preventDefault(); el.scrollTop += e.deltaY; return; }
      e.preventDefault();
      turnRef.current(e.deltaY * 0.7, -e.deltaY * 0.0009);
    };
    el.addEventListener("wheel", onWheel, { passive: false });
    return () => el.removeEventListener("wheel", onWheel);
  }, []);

  // 音量被别处改变（键盘、另一块表）时也显示音量条
  const prevVol = useRef(volume);
  useEffect(() => {
    if (prevVol.current === volume) return;
    prevVol.current = volume;
    if (active) showVol();
  }, [volume, active, showVol]);

  const vol = active && volMode;
  const scrub = active && scrubbing;
  const status = vol || scrub;
  return (
    <ScrollView scrollRef={wrap} edge={false} className="mx-pl-scroll" style={{ position: "absolute", inset: 0, padding: 0 }}>
      <div style={{ position: "relative", height: sh }}>
      <ProgressTrace show={showProgress} scrubbing={scrub} volMode={vol} preview={volumePreview} />
      <img key={track.albumId} className="mx-pl-art" data-shrink={shrink && !playing} src={coverFor(track)} alt={`${track.albumTitle} 封面`} draggable={false} />
      <div className="mx-pl-title" data-solo={!showArtist}>
        {track.title}
      </div>
      {showArtist && (status ? <StatusLine vol={vol} preview={volumePreview} /> : <div className="mx-pl-artist">{track.artist}</div>)}
      <Glass className="mx-pl-btn mx-pl-prev" icon="backward" size={15} label="上一首" onClick={player.prev} />
      <button type="button" className="mx-glass mx-pl-btn mx-pl-play" aria-label={playing ? "暂停" : "播放"} title={playing ? "暂停" : "播放"} onClick={player.toggle}>
        <svg width="19.5" height="19.5" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true" data-play={!playing}>
          {playing ? (
            <>
              <rect x="5.5" y="4.5" width="5" height="15" rx="1.4" />
              <rect x="13.5" y="4.5" width="5" height="15" rx="1.4" />
            </>
          ) : (
            <path d="M8 5.3v13.4a1 1 0 0 0 1.52.85l10.9-6.7a1 1 0 0 0 0-1.7L9.52 4.45A1 1 0 0 0 8 5.3z" />
          )}
        </svg>
      </button>
      <Glass className="mx-pl-btn mx-pl-next" icon="forward" size={15} label="下一首" onClick={() => player.next()} />
      <VolumeControl volMode={vol} active={active} preview={volumePreview} onPreview={setVolumePreview} onFallback={setVolumeScrollFallback} />
      </div>
      {volumeScrollFallback && <div className="mx-volscroll-fallback">
        <VolumeControl volMode={vol} active={active} preview={volumePreview} onPreview={setVolumePreview} inline />
      </div>}
    </ScrollView>
  );
}

// ───────────────────────── 歌词（WatchLyricsView + WatchLyricTextRenderer） ─────────────────────────

interface TokGeo {
  el: HTMLElement;
  left: number;
  top: number;
  w: number;
}

function LyricsPage({ active }: { active: boolean }) {
  const { shape, sh, sw, nav } = useWatch();
  const track = useCurrentTrack();
  const offsetInfo = useLocal((s) => {
    const t = track.localKey ? s.state.tracks[track.localKey] : undefined;
    return t?.lyrics ? { kind: t.lyrics.kind, lineOnly: t.lyrics.lineOnly, offset: t.lyrics.offset } : null;
  });
  const rawSettings = useStore((s) => s.settings);
  const lowPower = useStore((s) => s.lowPower);
  // 省电模式：去掉模糊与辉光，逐字动画限制为 30 帧
  const st = useMemo(() => {
    const visual = rawSettings.dynamicBlurEnabled ? rawSettings : { ...rawSettings, blur: 0, distBlur: 0, glow: false };
    return lowPower ? { ...visual, blur: 0, glow: false, wordAnim: "eco" as const } : visual;
  }, [rawSettings, lowPower]);
  const lines = track.lyrics;
  const [hi, setHi] = useState(-1);
  const [vocal, setVocal] = useState(false);
  const [sel, setSel] = useState(-1);
  const scroller = useRef<HTMLDivElement>(null);
  const lineRefs = useRef<(HTMLElement | null)[]>([]);
  const browsing = useRef(false);
  const idleTimer = useRef(0);
  const idleDeadline = useRef<number | null>(null);
  const idleRemaining = useRef(2600);
  const activeNow = useRef(active);
  activeNow.current = active;
  const hiRef = useRef(-1);

  // 几何：与 WatchLyricsView 一致
  const H = sh;
  const fs = shape === "round" ? 17 : 18;
  const anchor = Math.min(H * Math.min(Math.max(st.focusPos, 0.12), 0.5) + Math.min(Math.max(fs * 1.8, 30), 36), H * 0.68);
  const a = anchor / H;
  const padTop = Math.max(anchor, 28);
  const padBottom = Math.max(H - anchor, 44);
  const stride = fs * 1.2 + 16 + (st.showRoma ? Math.max(fs * st.romaScale, 9) * 1.2 + 2 : 0) + (st.showTrans ? fs * 0.7 * 1.2 + 1 : 0);

  const targetTop = (i: number) => {
    const el = lineRefs.current[i];
    return el ? el.offsetTop + a * el.offsetHeight - anchor : 0;
  };

  const follow = (i: number, animated: boolean) => {
    const sc = scroller.current;
    if (!sc || !lines || browsing.current) return;
    if (i < 0) {
      if (!animated) sc.scrollTop = 0;
      return;
    }
    const gap = lines[i + 1] ? lines[i + 1].start - lines[i].start : lines[i].end - lines[i].start;
    smoothScroll(sc, targetTop(i), animated ? Math.min(Math.max(gap * 0.35, 0.05), 0.3) * 1000 : 0);
  };
  const followRef = useRef(follow);
  followRef.current = follow;

  // 浏览态保留 2.6 秒前台空闲时间；菜单或相邻隐藏页不消耗浏览期限。
  const pauseIdle = () => {
    if (idleDeadline.current !== null) idleRemaining.current = Math.max(0, idleDeadline.current - performance.now());
    idleDeadline.current = null;
    window.clearTimeout(idleTimer.current);
  };
  const armIdle = () => {
    window.clearTimeout(idleTimer.current);
    idleDeadline.current = performance.now() + idleRemaining.current;
    idleTimer.current = window.setTimeout(() => {
      idleDeadline.current = null;
      if (!activeNow.current) { idleRemaining.current = 0; return; }
      browsing.current = false;
      followRef.current(hiRef.current, true);
    }, idleRemaining.current);
  };
  const scheduleIdle = () => {
    if (!activeNow.current) return;
    idleRemaining.current = 2600;
    armIdle();
  };
  const onUser = () => {
    if (!activeNow.current) return;
    browsing.current = true;
    scheduleIdle();
  };
  useEffect(() => {
    window.clearTimeout(idleTimer.current);
    idleDeadline.current = null;
    idleRemaining.current = 2600;
    browsing.current = false;
    const sc = scroller.current;
    if (sc) { cancelScroll(sc); sc.scrollTop = 0; }
  }, [track.id, lines]);
  useEffect(() => {
    if (active && browsing.current) armIdle();
    return () => {
      pauseIdle();
      const sc = scroller.current;
      if (sc) cancelScroll(sc);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, track.id, lines]);
  useEffect(() => {
    const sc = scroller.current;
    if (!sc) return;
    const on = () => browsing.current && scheduleIdle();
    sc.addEventListener("scroll", on, { passive: true });
    return () => {
      sc.removeEventListener("scroll", on);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [lines]);

  useEffect(() => {
    if (!active || !lines) return;
    const sc = scroller.current;
    if (!sc) return;
    let raf = 0;
    let last = 0;
    let curHi = -2;
    let curVocal = false;
    let toks: TokGeo[] = [];
    let romas: TokGeo[] = [];
    let tokKey: string[] = [];
    let romaKey: number[] = [];
    const lineKey: string[] = [];
    const minDt = st.wordAnim === "eco" ? 1000 / 30 - 2 : 0;
    const geo = lines.map((_, i) => {
      const el = lineRefs.current[i];
      return el ? { top: el.offsetTop, h: el.offsetHeight } : { top: 0, h: 0 };
    });
    const rise = Math.min(Math.max(fs * 0.1, 1.5), 6);
    const glowR = fs * 0.2 * st.glowIntensity;
    const glowO = Math.min(Math.max(st.glowIntensity, 0), 1);

    const clearToks = () => {
      for (const g of [...toks, ...romas]) {
        g.el.style.removeProperty("--a");
        g.el.style.removeProperty("--f");
        g.el.style.transform = "";
        g.el.style.filter = "";
      }
      toks = [];
      romas = [];
      tokKey = [];
      romaKey = [];
    };
    const collect = (i: number) => {
      const el = lineRefs.current[i];
      if (!el) return;
      const grab = (sel: string) =>
        Array.from(el.querySelectorAll<HTMLElement>(sel)).map((n) => ({ el: n, left: n.offsetLeft, top: n.offsetTop, w: n.offsetWidth }));
      toks = grab(".mx-ly-main [data-tk]");
      romas = grab(".mx-ly-roma [data-tk]");
      const chars = lines[i].tokens.reduce((n, t) => n + Math.max(1, t.text.trim().length), 0);
      const avg = toks.reduce((n, g) => n + g.w, 0) / Math.max(1, chars);
      // highlightGradientWidth 0.7 × 平均字宽，最小 2
      el.style.setProperty("--f", `${Math.max(avg * 0.7, 2).toFixed(1)}px`);
    };

    const loop = (now: number) => {
      raf = requestAnimationFrame(loop);
      if (now - last < minDt) return;
      last = now;
      const t = getPosition() + st.advance;
      let i = -1;
      for (let k = 0; k < lines.length; k++) {
        if (lines[k].start <= t) i = k;
        else break;
      }
      const ln = lines[i];
      const isVocal = !!ln && t < ln.end + 0.35;
      if (i !== curHi || isVocal !== curVocal) {
        const changed = i !== curHi;
        const firstRun = curHi === -2;
        clearToks();
        curHi = i;
        curVocal = isVocal;
        hiRef.current = i;
        setHi(i);
        setVocal(isVocal);
        if (ln && isVocal && st.wordByWord) collect(i);
        if (changed) followRef.current(i, !firstRun);
      }

      // 行级：距离透明度 / 模糊（WatchLyricsFocusEffects）
      const sTop = sc.scrollTop;
      const uniform = browsing.current && st.uniformBrowse;
      for (let k = 0; k < lines.length; k++) {
        const el = lineRefs.current[k];
        if (!el) continue;
        const y = geo[k].top - sTop;
        if (y > H + 90 || y + geo[k].h < -90) continue;
        const dist = Math.abs(y - anchor) / stride;
        const primary = k === i && isVocal;
        const emph = primary ? 1 : 1 - 0.48 * st.dim;
        const base = dist <= 1 ? 1 - dist * 0.44 : dist <= 2 ? 0.56 - (dist - 1) * 0.22 : Math.max(0.12, 0.34 - (dist - 2) * 0.07);
        const op = emph * (uniform ? 1 : 1 - (1 - base) * st.dim);
        const rel = i >= 0 ? k - i : 0;
        const blur = uniform
          ? 0
          : Math.min(Math.max(dist - 1.35, 0) * 3.1, 10) * st.blur * st.distBlur + (primary ? 0 : (rel === -1 ? 2.4 : rel === 1 ? 0.7 : 0) * st.blur);
        const key = `${op.toFixed(2)}|${blur.toFixed(1)}`;
        if (lineKey[k] !== key) {
          lineKey[k] = key;
          el.style.opacity = op.toFixed(2);
          el.style.filter = blur > 0.05 ? `blur(${blur.toFixed(1)}px)` : "";
        }
      }

      // 逐字：羽化前沿 + 上浮 + 长音膨胀与辉光
      if (!ln || !isVocal || !toks.length) return;
      let act = -1;
      let done = -1;
      for (let j = 0; j < ln.tokens.length; j++) {
        const tk = ln.tokens[j];
        if (t >= tk.s && t < tk.e) act = j;
        if (t >= tk.e) done = j;
      }
      let frontX = 0;
      let row = -1e5;
      if (act >= 0 && toks[act]) {
        const tk = ln.tokens[act];
        const dur = tk.e - tk.s;
        const raw = clamp01((t - tk.s) / Math.max(0.01, dur));
        const reveal =
          dur >= st.longTone && dur > 0.46
            ? clamp01(0.82 * ss((t - tk.s) / 0.3) + 0.08 * raw + 0.1 * ss((t - (tk.e - 0.16)) / 0.16))
            : ss(raw);
        frontX = toks[act].left + toks[act].w * reveal;
        row = toks[act].top;
      } else if (done >= 0 && toks[done]) {
        frontX = toks[done].left + toks[done].w;
        row = toks[done].top;
      }
      for (let j = 0; j < toks.length; j++) {
        const g = toks[j];
        const tk = ln.tokens[j];
        if (!tk) continue;
        const av = g.top < row - 2 ? 9999 : g.top > row + 2 ? -9999 : Math.round((frontX - g.left) * 2) / 2;
        const dur = tk.e - tk.s;
        const lift = t > tk.s ? ss((t - tk.s) / (dur + 0.32)) : 0;
        let ty = -rise * lift;
        let scale = 1;
        let filter = "";
        if (dur >= st.longTone) {
          const prog = (t - tk.s) / Math.max(dur, 1);
          const env = prog <= 0 || prog >= 1 ? 0 : prog <= 0.5 ? ss(prog / 0.5) : 1 - ss((prog - 0.5) / 0.5);
          const amt = ss((dur - st.longTone) / Math.max(0.001, 2.8 - st.longTone));
          const exp = env * (0.7 + 0.3 * amt);
          scale = 1 + st.longExpand * exp;
          ty -= exp * 0.025 * fs * (st.longExpand > 0 ? 1 : 0);
          const gs = st.glow ? env * (0.32 + 0.38 * amt) * glowO : 0;
          if (gs > 0.02)
            filter = `drop-shadow(0 0 ${glowR.toFixed(1)}px rgba(255,255,255,${(gs * 0.55).toFixed(2)})) drop-shadow(0 0 ${(glowR * 0.35).toFixed(1)}px rgba(255,255,255,${gs.toFixed(2)}))`;
        }
        if (!filter && t < tk.s) {
          const r = st.blur * 0.55 * (0.12 + 0.88 * ss((tk.s - t) / 2.4));
          if (r > 0.1) filter = `blur(${r.toFixed(1)}px)`;
        }
        const key = `${av}|${ty.toFixed(2)}|${scale.toFixed(3)}|${filter}`;
        if (tokKey[j] !== key) {
          tokKey[j] = key;
          g.el.style.setProperty("--a", `${av}px`);
          g.el.style.transform = ty || scale !== 1 ? `translateY(${ty.toFixed(2)}px) scale(${scale.toFixed(3)})` : "";
          g.el.style.filter = filter;
        }
      }
      for (let j = 0; j < romas.length; j++) {
        const g = romas[j];
        const tk = ln.tokens[Number(g.el.dataset.tk)];
        if (!tk) continue;
        const p = Math.round(clamp01((t - tk.s) / Math.max(0.01, tk.e - tk.s)) * 50) / 50;
        if (romaKey[j] === p) continue;
        romaKey[j] = p;
        g.el.style.setProperty("--f", `${Math.max(g.w * 0.7, 2).toFixed(1)}px`);
        g.el.style.setProperty("--a", p <= 0 ? "-9999px" : p >= 1 ? "9999px" : `${(g.w * p).toFixed(1)}px`);
      }
    };
    raf = requestAnimationFrame(loop);
    return () => {
      cancelAnimationFrame(raf);
      clearToks();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, track.id, lines, shape, st, sh, sw]);

  if (!lines) {
    return (
      <div className="mx-ly-none">
        <Icon name="lyrics" size={30} />
        <b>暂无歌词</b>
        {track.localKey ? "这首本地曲目还没有关联歌词。" : "当前歌曲暂无滚动歌词。"}
        {track.localKey && (
          <button type="button" className="mx-glass mx-cap" style={{ marginTop: 10 }} onClick={() => nav.push({ name: "localLyric", trackKey: track.localKey! })}>
            关联歌词
          </button>
        )}
      </div>
    );
  }

  return (
    <>
    <ScrollView
      scrollRef={scroller}
      edge={false}
      className="mx-ly"
      onUser={onUser}
      style={
        {
          paddingTop: padTop,
          paddingBottom: padBottom,
          "--ly-fs": `${fs}px`,
          "--ly-scale": Math.max(st.lineScale, 1),
          "--roma-scale": st.romaScale,
          "--roma-op": st.romaOpacity,
        } as CSSProperties
      }
    >
      {lines.map((ln, i) => {
        const hasRoma = st.showRoma && ln.tokens.some((t) => t.roma);
        return (
          <button
            type="button"
            key={i}
            ref={(el) => {
              lineRefs.current[i] = el;
            }}
            className="mx-ly-line"
            data-on={i === hi && vocal}
            data-sel={sel === i || undefined}
            aria-label={`${ln.tokens.map((t) => t.text).join("")}，轻点跳转到这句歌词`}
            onClick={() => {
              browsing.current = false;
              window.clearTimeout(idleTimer.current);
              idleDeadline.current = null;
              setSel(i);
              window.setTimeout(() => setSel((s) => (s === i ? -1 : s)), 520);
              haptic("click");
              // 本地歌词已按 offset 修正过时间轴，这里直接跳到修正后的行首
              player.seek(ln.start);
            }}
          >
            <span className="mx-ly-in">
              <span className="mx-ly-main">
                {ln.tokens.map((t, j) => (
                  <span key={j} className="mx-tk" data-tk={j}>
                    {t.text}
                  </span>
                ))}
              </span>
              {hasRoma && (
                <span className="mx-ly-roma">
                  {ln.tokens.map((t, j) => (
                    <span key={j} className="mx-tk" data-tk={j}>
                      {t.roma}
                    </span>
                  ))}
                </span>
              )}
              {st.showTrans && ln.trans && <span className="mx-ly-trans">/ {ln.trans}</span>}
            </span>
          </button>
        );
      })}
    </ScrollView>
    {track.localKey && offsetInfo && (
        <div data-es className="lz-lyfoot">
          <span>
            {offsetInfo.kind === "lrc" ? "LRC" : offsetInfo.kind === "manual" ? "手选" : offsetInfo.kind === "embedded" ? "内嵌" : "在线"}
            {offsetInfo.lineOnly ? "·行" : "·字"}
            {offsetInfo.offset ? ` ${offsetInfo.offset > 0 ? "+" : ""}${offsetInfo.offset.toFixed(1)}s` : ""}
          </span>
          <div className="btns">
            <button type="button" aria-label="歌词提前 0.1 秒" onClick={() => {
              haptic("tick");
              const v = Math.round((offsetInfo.offset - 0.1) * 10) / 10;
              local.setLyricOffset(track.localKey!, v);
            }}>−0.1s</button>
            <button type="button" aria-label="歌词延后 0.1 秒" onClick={() => {
              haptic("tick");
              const v = Math.round((offsetInfo.offset + 0.1) * 10) / 10;
              local.setLyricOffset(track.localKey!, v);
            }}>+0.1s</button>
            <button type="button" aria-label="编辑歌词" onClick={() => nav.push({ name: "localLyric", trackKey: track.localKey! })}>来源</button>
          </div>
        </div>
    )}
    </>
  );
}

// ───────────────────────── 根视图（WatchRootView） ─────────────────────────

export function Player({ page, setPage, active }: { page: number; setPage: (p: number) => void; active: boolean }) {
  const { nav, volMode } = useWatch();
  const track = useCurrentTrack();
  const volBtn = useStore((s) => s.settings.volButton);
  const queueAfterLyrics = useStore((s) => s.settings.queueAfterLyrics);
  const pages = useMemo(() => queueAfterLyrics ? [1, 2, 0] : [0, 1, 2], [queueAfterLyrics]);
  const cover = coverFor(track);
  return (
    <>
      {/* 三页共用一层固定背景：翻页时只有内容移动，页面之间不再有接缝；歌词页仅略微压暗 */}
      <Background cover={cover} seed={track?.title ?? "melox"} />
      <div className="mx-lydim" data-on={page === 2} />
      <Pager page={pages.indexOf(page)} count={3} order={queueAfterLyrics} onPage={(index) => setPage(pages[index])}>
        {pages.map((route) => <section key={route} data-np-page={route} aria-label={route === 0 ? "播放队列" : route === 1 ? "正在播放" : "歌词"}>
          {route === 0 ? <QueuePage active={active && page === 0} />
            : route === 1 ? <NowPlayingPage active={active && page === 1} />
              : <LyricsPage active={active && page === 2} />}
        </section>)}
      </Pager>
      <Header
        center={page === 0 || (page === 1 && (volBtn || volMode))}
        left={<Glass icon="list" size={15.6} label="打开菜单" onClick={() => nav.push({ name: "menu" })} />}
        onTime={page === 0 ? undefined : () => {}}
      />
    </>
  );
}
