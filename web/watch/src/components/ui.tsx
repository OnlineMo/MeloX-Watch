import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type CSSProperties,
  type ReactNode,
} from "react";
import { haptic } from "../audio/haptics";
import { useStore } from "../store/store";
import { Icon } from "./Icon";

export type Shape = "square" | "round";

export type Route =
  | { name: "player" }
  | { name: "menu" | "listen" | "library" | "playlists" | "albums" | "artists" | "songs" | "downloaded" | "radio" | "search" }
  | { name: "settings" | "setAudio" | "setPlayback" | "setAppearance" | "setLyrics" | "setWatch" | "setControls" | "setBattery" | "setLibrary" | "setStorage" | "output" | "about" }
  | { name: "album" | "playlist" | "artist" | "picker"; id: string }
  // ── 本地音乐（实现计划里可在网页真实复现的部分） ──
  | { name: "local" | "localAdd" | "localEdit" | "localImport" | "localFiles" | "localScan" | "localTransfer" | "localHelp" | "localStats" }
  /** 这些页只在「设置」里出现，曲库页不再重复入口 */
  | { name: "localSources" | "localRules" | "localEq" | "localThemes" }
  | { name: "localBatch"; by: "add" | "remove" | "delete" }
  | { name: "localTrack"; trackKey: string }
  | { name: "localPlaylist"; id: string }
  | { name: "localBrowse"; by: "tracks" | "albums" | "artists" | "folders" | "recent" | "composer" }
  | { name: "localAlbum"; album: string }
  | { name: "localArtist"; artist: string }
  | { name: "localFolder"; path: string }
  | { name: "localSource"; id: string }
  | { name: "localTag"; trackKey: string }
  | { name: "localLyric"; trackKey: string };

export interface Nav {
  push: (r: Route) => void;
  pop: () => void;
  /** 回到根部的播放器（队列 0 / 播放 1 / 歌词 2） */
  toPlayer: (page?: number) => void;
}

export interface WatchCtxValue {
  shape: Shape;
  scale: number;
  nav: Nav;
  /** 旋转输入（表冠 / 表圈 / 屏幕上的滚轮）统一入口 */
  turn: (scrollPx: number, vol: number) => void;
  /** 音量条是否展开（此时表冠临时用于调节音量） */
  volMode: boolean;
  /** 正在用表冠拖动进度 */
  scrubbing: boolean;
  showVol: () => void;
  hideVol: () => void;
  /** 屏幕逻辑尺寸（dp）与封面边长 */
  sw: number;
  sh: number;
  art: number;
  artTop: number;
}

export const WatchCtx = createContext<WatchCtxValue>({
  shape: "square",
  scale: 1,
  nav: { push: () => {}, pop: () => {}, toPlayer: () => {} },
  turn: () => {},
  volMode: false,
  scrubbing: false,
  showVol: () => {},
  hideVol: () => {},
  sw: 208,
  sh: 248,
  art: 96,
  artTop: 44,
});
export const useWatch = () => useContext(WatchCtx);

/** 音量拖动、纵向滚动、横向翻页与侧滑返回分别占用同一手势归属。 */
export const gesture = { owner: null as null | "scroll" | "pager" | "back" | "volume" };

export function useNow(interval = 1000) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const t = window.setInterval(() => setNow(Date.now()), interval);
    return () => window.clearInterval(t);
  }, [interval]);
  return now;
}

export const clockText = (ms: number) => {
  const d = new Date(ms);
  return `${d.getHours()}:${String(d.getMinutes()).padStart(2, "0")}`;
};

/** 带缓动的滚动（歌词跟随、回到顶部、互点两下翻页共用）。 */
export function smoothScroll(el: HTMLElement, top: number, dur = 300) {
  const from = el.scrollTop;
  const to = Math.max(0, Math.min(top, el.scrollHeight - el.clientHeight));
  const token = (Number(el.dataset.anim) || 0) + 1;
  el.dataset.anim = String(token);
  if (dur <= 0 || Math.abs(to - from) < 0.5 || window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
    el.scrollTop = to;
    return;
  }
  const t0 = performance.now();
  const step = (now: number) => {
    if (el.dataset.anim !== String(token)) return;
    const p = Math.min(1, (now - t0) / dur);
    const e = p * p * p * (p * (p * 6 - 15) + 10);
    el.scrollTop = from + (to - from) * e;
    if (p < 1) requestAnimationFrame(step);
  };
  requestAnimationFrame(step);
}
export const cancelScroll = (el: HTMLElement) => (el.dataset.anim = String((Number(el.dataset.anim) || 0) + 1));

export function Glass({
  icon,
  size = 16,
  onClick,
  label,
  className,
  on,
  disabled = false,
  children,
}: {
  icon?: string;
  size?: number;
  onClick?: () => void;
  label: string;
  className?: string;
  on?: boolean;
  disabled?: boolean;
  children?: ReactNode;
}) {
  return (
    <button type="button" className={`mx-glass ${className ?? ""}`} data-on={on || undefined} aria-label={label} title={label} disabled={disabled} onClick={onClick}>
      {icon && <Icon name={icon} size={size} />}
      {children}
    </button>
  );
}

/** SF Symbols “waveform”：播放时律动。 */
export function Waveform({ on }: { on: boolean }) {
  return (
    <span className="mx-wave" data-on={on} aria-hidden="true">
      <i />
      <i />
      <i />
      <i />
      <i />
    </span>
  );
}

export function Toggle({ on }: { on: boolean }) {
  return <span className="mx-toggle" data-on={on} />;
}

export interface RowProps {
  icon?: string;
  art?: string;
  artRound?: boolean;
  lead?: ReactNode;
  title: string;
  sub?: string;
  value?: string;
  right?: ReactNode;
  chevron?: boolean;
  check?: boolean;
  plain?: boolean;
  dim?: boolean;
  accent?: boolean;
  current?: boolean;
  onClick?: () => void;
  role?: string;
  checked?: boolean;
  disabled?: boolean;
}

export function Row(p: RowProps) {
  const inner = (
    <>
      {p.lead}
      {p.icon && (
        <span className="mx-row-ic">
          <Icon name={p.icon} size={20} />
        </span>
      )}
      {p.art && <img className="mx-thumb" data-round={p.artRound || undefined} src={p.art} alt="" draggable={false} />}
      <span className="mx-row-tx">
        <span className={`t ${p.accent ? "acc" : ""}`}>{p.title}</span>
        {p.sub && <span className="s">{p.sub}</span>}
      </span>
      {p.value && <span className="mx-row-val">{p.value}</span>}
      {p.right}
      {p.check && <Icon name="check" size={16} className="acc" />}
      {p.chevron && <Icon name="chevronRight" size={12} className="chev" />}
    </>
  );
  const cls = `mx-row${p.plain ? " plain" : ""}${p.dim ? " dim" : ""}`;
  return p.onClick ? (
    <button type="button" data-es className={cls} data-cur={p.current || undefined} disabled={p.disabled} onClick={p.onClick} role={p.role} aria-checked={p.checked}>
      {inner}
    </button>
  ) : (
    <div data-es className={cls} data-cur={p.current || undefined}>
      {inner}
    </div>
  );
}

export function ToggleRow({ title, sub, on, onChange, disabled = false }: { title: string; sub?: string; on: boolean; disabled?: boolean; onChange: (v: boolean) => void }) {
  return (
    <Row
      title={title}
      sub={sub}
      role="switch"
      checked={on}
      disabled={disabled}
      dim={disabled}
      right={<Toggle on={on} />}
      onClick={() => {
        haptic("click");
        onChange(!on);
      }}
    />
  );
}

/** watchOS 风格滑杆：标题 + 数值一行，下方是「− 进度条 ＋」。 */
export function SliderRow({
  label,
  text,
  value,
  min,
  max,
  step,
  bump,
  disabled,
  onChange,
}: {
  label: string;
  text: string;
  value: number;
  min: number;
  max: number;
  step?: number;
  /** ± 按钮每次的增量（默认等于 step 或量程的 1/10） */
  bump?: number;
  disabled?: boolean;
  onChange: (v: number) => void;
}) {
  const st = bump ?? step ?? (max - min) / 10;
  const commit = (v: number) => {
    if (disabled) return;
    const snapped = step ? Math.round((v - min) / step) * step + min : v;
    const c = Math.round(Math.min(max, Math.max(min, snapped)) * 1000) / 1000;
    if (c !== value) {
      haptic("tick");
      onChange(c);
    }
  };
  const drag = useRef(false);
  const fromX = (el: HTMLElement, x: number) => {
    const r = el.getBoundingClientRect();
    if (r.width > 0) commit(min + ((x - r.left) / r.width) * (max - min));
  };
  return (
    <>
      <Row title={label} value={text} dim={disabled} />
      <div data-es className="mx-slider" data-disabled={disabled || undefined}>
        <button type="button" aria-label={`减小${label}`} disabled={disabled} onClick={() => commit(value - st)}>
          <Icon name="minus" size={15} />
        </button>
        <div
          className="trk"
          role="slider"
          tabIndex={disabled ? -1 : 0}
          aria-label={label}
          aria-valuemin={min}
          aria-valuemax={max}
          aria-valuenow={value}
          aria-valuetext={text}
          aria-disabled={disabled || undefined}
          onPointerDown={(e) => {
            if (disabled) return;
            e.stopPropagation();
            drag.current = true;
            e.currentTarget.setPointerCapture(e.pointerId);
            fromX(e.currentTarget, e.clientX);
          }}
          onPointerMove={(e) => drag.current && fromX(e.currentTarget, e.clientX)}
          onPointerUp={() => (drag.current = false)}
          onPointerCancel={() => (drag.current = false)}
          onKeyDown={(e) => {
            if (disabled) return;
            if (e.key === "ArrowLeft" || e.key === "ArrowRight") {
              e.preventDefault();
              e.stopPropagation();
              commit(value + (e.key === "ArrowRight" ? st : -st));
            }
          }}
        >
          <i style={{ width: `${((value - min) / (max - min)) * 100}%` }} />
        </div>
        <button type="button" aria-label={`增大${label}`} disabled={disabled} onClick={() => commit(value + st)}>
          <Icon name="plus" size={15} />
        </button>
      </div>
    </>
  );
}

export const Sec = ({ children }: { children: ReactNode }) => (
  <div data-es className="mx-sec">
    {children}
  </div>
);
export const Foot = ({ children }: { children: ReactNode }) => (
  <div data-es className="mx-foot">
    {children}
  </div>
);

// ───────────────────────── ScrollView ─────────────────────────

interface ScrollProps {
  children: ReactNode;
  className?: string;
  style?: CSSProperties;
  edge?: boolean;
  onUser?: () => void;
  scrollRef?: React.RefObject<HTMLDivElement | null>;
  attrs?: Record<string, string | boolean | undefined>;
}

/**
 * 滚动容器：
 * - 表冠 / 滚轮 / 触摸滚动，鼠标可按住拖拽并带惯性
 * - 边缘缩放：圆屏按弦长、方屏按圆角收窄 [data-es] 行，让内容贴合屏幕形状
 * - 滚动时在表冠一侧显示滚动指示条
 */
export function ScrollView({ children, className, style, edge = true, onUser, scrollRef, attrs }: ScrollProps) {
  const { shape, scale } = useWatch();
  const edgeScalingEnabled = useStore((state) => state.settings.edgeScalingEnabled);
  const applyEdges = edge && edgeScalingEnabled;
  // A queued scroll frame checks the current switch before measuring its rows.
  const edgeActive = useRef(applyEdges);
  edgeActive.current = applyEdges;
  const own = useRef<HTMLDivElement>(null);
  const ref = scrollRef ?? own;
  const bar = useRef<HTMLDivElement>(null);
  const suppress = useRef(false);
  const userRef = useRef(onUser);
  userRef.current = onUser;
  const scaleRef = useRef(scale);
  scaleRef.current = scale;

  const update = useCallback(() => {
    const el = ref.current;
    if (!el || !edgeActive.current) return;
    const H = el.clientHeight;
    const W = el.clientWidth;
    const st = el.scrollTop;
    const round = shape === "round";
    const widthAt = (y: number) => {
      if (round) {
        const R = H / 2;
        const d = Math.abs(y - R);
        return d >= R ? 0 : 2 * Math.sqrt(R * R - d * d);
      }
      const r = 50;
      const d = y < r ? r - y : y > H - r ? y - (H - r) : 0;
      if (d <= 0) return W;
      if (d >= r) return W - 2 * r;
      return W - 2 * (r - Math.sqrt(r * r - d * d));
    };
    const margin = round ? 16 : 4;
    el.querySelectorAll<HTMLElement>("[data-es]").forEach((n) => {
      let top = 0;
      let p: HTMLElement | null = n;
      while (p && p !== el) {
        top += p.offsetTop;
        p = p.offsetParent as HTMLElement | null;
      }
      top -= st;
      const h = n.offsetHeight;
      if (top > H + 60 || top + h < -60) return;
      const yc = top + h / 2;
      const k = Math.min(h / 2, 15);
      const avail = Math.min(widthAt(yc - k), widthAt(yc + k)) - margin;
      let s = Math.min(1, Math.max(0.5, avail / Math.max(1, n.offsetWidth)));
      if (s > 0.985) s = 1;
      n.style.transform = s === 1 ? "" : `scale(${s.toFixed(3)})`;
      n.style.opacity = s < 0.74 ? String(Math.max(0, (s - 0.5) / 0.24).toFixed(2)) : "";
    });
  }, [applyEdges, shape, ref]);

  useLayoutEffect(() => {
    if (applyEdges) update();
  });

  useLayoutEffect(() => {
    if (applyEdges) return;
    ref.current?.querySelectorAll<HTMLElement>("[data-es]").forEach((node) => {
      node.style.removeProperty("transform");
      node.style.removeProperty("opacity");
    });
  }, [applyEdges, ref]);

  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    let raf = 0;
    let hide = 0;
    const onScroll = () => {
      if (!raf)
        raf = requestAnimationFrame(() => {
          raf = 0;
          if (edgeActive.current) update();
          const b = bar.current;
          const max = el.scrollHeight - el.clientHeight;
          if (b && max > 6) {
            const ratio = Math.max(0.28, el.clientHeight / el.scrollHeight);
            const thumb = b.firstElementChild as HTMLElement;
            thumb.style.height = `${ratio * 100}%`;
            thumb.style.top = `${Math.min(1, Math.max(0, el.scrollTop / max)) * (1 - ratio) * 100}%`;
            b.dataset.show = "true";
            window.clearTimeout(hide);
            hide = window.setTimeout(() => (b.dataset.show = "false"), 900);
          }
        });
    };
    const user = () => {
      cancelScroll(el);
      userRef.current?.();
    };
    el.addEventListener("scroll", onScroll, { passive: true });
    el.addEventListener("wheel", user, { passive: true });
    el.addEventListener("touchstart", user, { passive: true });
    el.addEventListener("mx-user", user);
    return () => {
      cancelAnimationFrame(raf);
      window.clearTimeout(hide);
      el.removeEventListener("scroll", onScroll);
      el.removeEventListener("wheel", user);
      el.removeEventListener("touchstart", user);
      el.removeEventListener("mx-user", user);
    };
  }, [update, ref]);

  // 鼠标拖拽滚动 + 惯性
  const onPointerDown = (e: React.PointerEvent) => {
    if (e.pointerType !== "mouse" || e.button !== 0) return;
    const el = ref.current;
    if (!el) return;
    if ((e.target as HTMLElement).tagName === "INPUT") return;
    const y0 = e.clientY;
    const x0 = e.clientX;
    const st0 = el.scrollTop;
    let moved = false;
    let lastY = y0;
    let lastT = performance.now();
    let v = 0;
    let inertia = 0;
    const move = (ev: PointerEvent) => {
      const dy = ev.clientY - y0;
      const dx = ev.clientX - x0;
      if (!moved) {
        if (gesture.owner && gesture.owner !== "scroll") return;
        if (Math.abs(dy) > 5 && Math.abs(dy) > Math.abs(dx)) {
          moved = true;
          gesture.owner = "scroll";
          cancelScroll(el);
          userRef.current?.();
        } else return;
      }
      el.scrollTop = st0 - dy / scaleRef.current;
      const now = performance.now();
      const dt = Math.max(1, now - lastT);
      v = 0.7 * v + 0.3 * ((ev.clientY - lastY) / dt);
      lastY = ev.clientY;
      lastT = now;
    };
    const up = () => {
      window.removeEventListener("pointermove", move);
      window.removeEventListener("pointerup", up);
      window.removeEventListener("pointercancel", up);
      if (!moved) return;
      suppress.current = true;
      window.setTimeout(() => {
        suppress.current = false;
        if (gesture.owner === "scroll") gesture.owner = null;
      }, 0);
      if (performance.now() - lastT > 80) return;
      let vel = (-v / scaleRef.current) * 16;
      const glide = () => {
        if (Math.abs(vel) < 0.3) return;
        el.scrollTop += vel;
        vel *= 0.94;
        inertia = requestAnimationFrame(glide);
      };
      inertia = requestAnimationFrame(glide);
      const stop = () => {
        cancelAnimationFrame(inertia);
        el.removeEventListener("pointerdown", stop);
        el.removeEventListener("wheel", stop);
      };
      el.addEventListener("pointerdown", stop);
      el.addEventListener("wheel", stop, { passive: true });
    };
    window.addEventListener("pointermove", move);
    window.addEventListener("pointerup", up);
    window.addEventListener("pointercancel", up);
  };

  return (
    <>
      <div
        ref={ref}
        data-scroll
        className={`mx-content ${className ?? ""}`}
        style={style}
        onPointerDown={onPointerDown}
        onClickCapture={(e) => {
          if (suppress.current) {
            e.stopPropagation();
            e.preventDefault();
          }
        }}
        {...attrs}
      >
        {children}
      </div>
      <div ref={bar} className="mx-sbar" aria-hidden="true">
        <i />
      </div>
    </>
  );
}

// ───────────────────────── Page scaffold ─────────────────────────

export function Header({
  left,
  right,
  title,
  center,
  onTime,
}: {
  left?: ReactNode;
  right?: ReactNode;
  title?: string;
  center?: boolean;
  onTime?: () => void;
}) {
  const now = useNow(5000);
  const lp = useStore((s) => s.lowPower);
  return (
    <div className="mx-hdr" data-center={center ?? !!right}>
      {left && <div className="mx-hl">{left}</div>}
      {right && <div className="mx-hr">{right}</div>}
      <button
        type="button"
        className="mx-time"
        aria-label={`${clockText(now)}，轻点回到顶部`}
        onClick={(e) => {
          if (onTime) return onTime();
          const sc = e.currentTarget.closest(".mx-page, .mx-cc")?.querySelector<HTMLElement>("[data-scroll]");
          if (sc) smoothScroll(sc, 0, 320);
        }}
      >
        {lp && <i className="mx-lpdot" title="省电模式" />}
        {clockText(now)}
      </button>
      {title && <div className="mx-title">{title}</div>}
    </div>
  );
}

export function Page({ title, back = true, children }: { title: string; back?: boolean; children: ReactNode }) {
  const { nav } = useWatch();
  return (
    <>
      <ScrollView>{children}</ScrollView>
      <div className="mx-topfade" />
      <Header title={title} left={back ? <Glass icon="chevronLeft" size={16} label="返回" onClick={nav.pop} /> : undefined} />
    </>
  );
}
