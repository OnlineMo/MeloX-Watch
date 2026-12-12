import { useCallback, useEffect, useMemo, useRef, useState, type CSSProperties } from "react";
import { flushSync } from "react-dom";
import { haptic } from "../audio/haptics";
import { Icon } from "../components/Icon";
import { Foot, Header, ScrollView, WatchCtx, Waveform, clockText, gesture, smoothScroll, useNow, useWatch, type Nav, type Route, type Shape } from "../components/ui";
import { coverFor } from "../data/catalog";
import { getPosition, getState, player, useCurrentTrack, useStore } from "../store/store";
import { Player } from "./Player";
import { CrownQuestion } from "./CrownQuestion";
import { renderRoute } from "./pages";
import { useLocal } from "../local/store";

/** 本地音乐的系统提示（Toast）：显示在表盘上方，3 秒后消失。 */
function LocalToast() {
  const notice = useLocal((s) => s.state.notice);
  const [msg, setMsg] = useState<{ id: number; text: string } | null>(null);
  useEffect(() => {
    const onToast = (e: Event) => setMsg((e as CustomEvent<{ id: number; text: string }>).detail);
    window.addEventListener("mx-local-toast", onToast);
    return () => window.removeEventListener("mx-local-toast", onToast);
  }, []);
  useEffect(() => {
    if (notice) setMsg(notice);
  }, [notice]);
  if (!msg) return null;
  return (
    <div key={msg.id} className="lz-toast" role="status">
      {msg.text}
    </div>
  );
}

// 逻辑尺寸（pt）。方屏对应 46mm：208×248；圆屏直径 236，外圈是 16pt 宽的旋转表圈。
export interface Dp {
  w: number;
  h: number;
}
const bezelOf = (shape: Shape) => (shape === "round" ? 16 : 10);
const RIM = 5;
const BAND = 50;
const CROWN = 13;
const IDLE_MS = 120000; // 无操作 2 分钟后视为放下手腕
const IDLE_LP_MS = 45000; // 省电模式下更快熄屏
const EDGE = 30; // 侧滑返回的左侧起始区域（pt）
const UNLOCK = 280; // 解除防水锁需要转动表冠的量
const VOL_HOLD = 3000; // 音量条 / 表冠临时调音量的保持时间

export function watchBox(shape: Shape, dp: Dp) {
  const bz = bezelOf(shape);
  const cw = dp.w + 2 * (bz + RIM);
  const ch = dp.h + 2 * (bz + RIM);
  return { w: cw + CROWN, h: ch + 2 * BAND, cw, ch };
}

type Keyed = Route & { routeKey: number };
interface NavState {
  stack: Keyed[];
  leaving: Keyed | null;
  dir: "push" | "pop" | "none";
}
type Turn = (scrollPx: number, vol: number) => void;

// ───────────────────────── 表冠 ─────────────────────────

function Crown({ style, scale, onTurn, onPress }: { style: CSSProperties; scale: number; onTurn: Turn; onPress: () => void }) {
  const ref = useRef<HTMLButtonElement>(null);
  const rot = useRef(0);
  const cb = useRef(onTurn);
  cb.current = onTurn;
  const drag = useRef({ on: false, y: 0, total: 0, moved: false });

  const spin = (px: number) => {
    rot.current = (rot.current + px) % 2.8;
    ref.current?.style.setProperty("--rot", `${rot.current.toFixed(2)}px`);
  };

  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    const onWheel = (e: WheelEvent) => {
      e.preventDefault();
      spin(-e.deltaY * 0.12);
      cb.current(e.deltaY * 0.7, -e.deltaY * 0.0009);
    };
    el.addEventListener("wheel", onWheel, { passive: false });
    return () => el.removeEventListener("wheel", onWheel);
  }, []);

  return (
    <button
      ref={ref}
      type="button"
      className="mx-crown"
      style={style}
      aria-label="数码表冠：拖动或滚动以旋转；按下回到表盘"
      title="数码表冠：拖动或滚动；按下回到表盘"
      onPointerDown={(e) => {
        drag.current = { on: true, y: e.clientY, total: 0, moved: false };
        e.currentTarget.setPointerCapture(e.pointerId);
      }}
      onPointerMove={(e) => {
        const d = drag.current;
        if (!d.on) return;
        const dy = e.clientY - d.y;
        d.y = e.clientY;
        d.total += Math.abs(dy);
        if (d.total > 3) d.moved = true;
        if (!d.moved) return;
        spin(dy / scale);
        cb.current((-dy * 1.8) / scale, (-dy * 0.006) / scale);
      }}
      onPointerUp={() => (drag.current.on = false)}
      onPointerCancel={() => (drag.current.on = false)}
      onClick={() => {
        if (drag.current.moved) {
          drag.current.moved = false;
          return;
        }
        onPress();
      }}
      onKeyDown={(e) => {
        if (e.key === "ArrowUp" || e.key === "ArrowDown") {
          e.preventDefault();
          e.stopPropagation();
          const up = e.key === "ArrowUp";
          spin(up ? -1.4 : 1.4);
          cb.current(up ? -44 : 44, up ? 0.05 : -0.05);
        }
      }}
    />
  );
}

// ───────────────────────── 旋转表圈（圆屏独有） ─────────────────────────

/** 沿表圈拖动（或在表圈上滚动滚轮）即可旋转；顺时针 = 向下滚动 / 音量加 / 快进。 */
function RotatingBezel({ size, band, onTurn }: { size: number; band: number; onTurn: Turn }) {
  const hit = useRef<HTMLDivElement>(null);
  const ticks = useRef<SVGGElement>(null);
  const ang = useRef(0);
  const drag = useRef({ on: false, a: 0 });
  const cb = useRef(onTurn);
  cb.current = onTurn;
  const c = size / 2;
  const mid = c - band / 2;
  const circ = 2 * Math.PI * mid;

  const rotate = (deg: number) => {
    ang.current = (ang.current + deg) % 360;
    ticks.current?.setAttribute("transform", `rotate(${ang.current.toFixed(2)} ${c} ${c})`);
    cb.current(deg * 1.6, deg * 0.0022);
  };
  const angleOf = (x: number, y: number) => {
    const r = hit.current!.getBoundingClientRect();
    return (Math.atan2(y - (r.top + r.height / 2), x - (r.left + r.width / 2)) * 180) / Math.PI;
  };

  useEffect(() => {
    const el = hit.current;
    if (!el) return;
    const onWheel = (e: WheelEvent) => {
      e.preventDefault();
      rotate(e.deltaY * 0.22);
    };
    el.addEventListener("wheel", onWheel, { passive: false });
    return () => el.removeEventListener("wheel", onWheel);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  return (
    <>
      {/* 触控区域是垫在屏幕下层的整圆，屏幕盖住中间后只露出环形部分 */}
      <div
        ref={hit}
        className="mx-bezelhit"
        role="img"
        aria-label="旋转表圈：沿表圈拖动以旋转"
        title="旋转表圈：沿表圈拖动"
        onPointerDown={(e) => {
          drag.current = { on: true, a: angleOf(e.clientX, e.clientY) };
          e.currentTarget.setPointerCapture(e.pointerId);
        }}
        onPointerMove={(e) => {
          const d = drag.current;
          if (!d.on) return;
          const a = angleOf(e.clientX, e.clientY);
          let delta = a - d.a;
          if (delta > 180) delta -= 360;
          if (delta < -180) delta += 360;
          if (Math.abs(delta) < 0.4) return;
          d.a = a;
          rotate(delta);
        }}
        onPointerUp={() => (drag.current.on = false)}
        onPointerCancel={() => (drag.current.on = false)}
      />
      <svg className="mx-bezelring" width={size} height={size} viewBox={`0 0 ${size} ${size}`} aria-hidden="true">
        <g ref={ticks}>
          <circle cx={c} cy={c} r={mid} className="minor" strokeDasharray={`0.9 ${circ / 60 - 0.9}`} strokeDashoffset={0.45} />
          <circle cx={c} cy={c} r={mid} className="major" strokeDasharray={`1.7 ${circ / 12 - 1.7}`} strokeDashoffset={0.85} />
          <path className="mark" d={`M ${c - 3.6} ${c - mid - 3.6} H ${c + 3.6} L ${c} ${c - mid + 3.4} Z`} />
        </g>
      </svg>
    </>
  );
}

// ───────────────────────── 表盘（按下表冠） ─────────────────────────

const WEEK = "日一二三四五六";
const battColor = (b: number, lp: boolean) => (lp ? "#ffd60a" : b <= 10 ? "#ff453a" : "#5ee06c");

function ClockFace({ open, onOpenApp }: { open: boolean; onOpenApp: () => void }) {
  const { shape } = useWatch();
  const now = useNow(5000);
  const track = useCurrentTrack();
  const playing = useStore((s) => s.playing);
  const battery = useStore((s) => s.battery);
  const lp = useStore((s) => s.lowPower);
  const d = new Date(now);
  const [h, m] = clockText(now).split(":");
  const color = battColor(battery, lp);
  const C = 2 * Math.PI * 11;
  return (
    <div className="mx-clock" data-open={open} aria-hidden={!open}>
      {shape === "round" ? (
        // 圆屏独有：秒针点沿实体表圈的刻度走（省电模式下隐藏）
        !lp && open && <div className="sec" style={{ animationDelay: `-${new Date().getSeconds()}s` }} />
      ) : (
        // 方屏独有：左上角的电量角标
        <div className="mx-comp" style={{ color }} aria-label={`电量 ${battery}%`}>
          <svg width="30" height="30" viewBox="0 0 30 30" aria-hidden="true">
            <circle cx="15" cy="15" r="11" fill="none" stroke="rgba(255,255,255,.18)" strokeWidth="3" />
            <circle cx="15" cy="15" r="11" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" strokeDasharray={C} strokeDashoffset={C * (1 - battery / 100)} transform="rotate(-90 15 15)" />
          </svg>
          <b>{battery}</b>
        </div>
      )}
      <div className="date">
        <b>周{WEEK[d.getDay()]}</b> {d.getMonth() + 1}月{d.getDate()}日
      </div>
      <div className="big" aria-label={`${h}:${m}`}>
        {h}
        <i>:</i>
        {m}
      </div>
      <button type="button" className="mx-glass mx-live" onClick={onOpenApp} aria-label={`正在播放：${track.title}，打开音乐`}>
        <img src={coverFor(track)} alt="" draggable={false} />
        <span className="tx">
          <b>{track.title}</b>
          <span>{playing ? track.artist : "已暂停"}</span>
        </span>
        <Waveform on={playing} />
      </button>
      {shape === "round" && (
        <div className="batt" style={{ color }}>
          <Icon name={lp ? "bolt" : "battery"} size={lp ? 12 : 15} />
          {battery}%
        </div>
      )}
    </div>
  );
}

// ───────────────────────── 控制中心（侧边按钮） ─────────────────────────

function ControlCenter({
  open,
  onTorch,
  onLock,
  onOutput,
  onBattery,
}: {
  open: boolean;
  onTorch: () => void;
  onLock: () => void;
  onOutput: () => void;
  onBattery: () => void;
}) {
  const sound = useStore((s) => s.settings.sound);
  const theater = useStore((s) => s.settings.theater);
  const battery = useStore((s) => s.battery);
  const lp = useStore((s) => s.lowPower);
  const tap = (fn: () => void) => () => {
    haptic("click");
    fn();
  };
  return (
    <div className="mx-cc" data-open={open} aria-hidden={!open}>
      <ScrollView>
        <div data-es className="mx-ccrow">
          <button type="button" className="mx-ccb stat" style={{ color: battColor(battery, lp) }} aria-label={`电量 ${battery}%，打开电池与省电`} onClick={tap(onBattery)}>
            <Icon name="battery" size={20} />
            {battery}%
          </button>
          <button
            type="button"
            className="mx-ccb"
            data-on={lp}
            aria-pressed={lp}
            style={{ "--c": "#ffd60a", "--ct": "#1d1d1f" } as CSSProperties}
            onClick={tap(() => player.setLowPower(!lp))}
          >
            <Icon name="bolt" size={19} />
            省电模式
          </button>
        </div>
        <div data-es className="mx-ccrow">
          <button
            type="button"
            className="mx-ccb"
            data-on={!sound}
            aria-pressed={!sound}
            style={{ "--c": "#ff453a" } as CSSProperties}
            onClick={tap(() => player.setSetting("sound", !sound))}
          >
            <Icon name={sound ? "bell" : "bellSlash"} size={19} />
            静音模式
          </button>
          <button
            type="button"
            className="mx-ccb"
            data-on={theater}
            aria-pressed={theater}
            style={{ "--c": "#ff9f0a" } as CSSProperties}
            onClick={tap(() => player.setSetting("theater", !theater))}
          >
            <Icon name="theater" size={19} />
            剧院模式
          </button>
        </div>
        <div data-es className="mx-ccrow">
          <button type="button" className="mx-ccb" onClick={tap(onTorch)}>
            <Icon name="flashlight" size={19} />
            手电筒
          </button>
          <button type="button" className="mx-ccb" onClick={tap(onLock)}>
            <Icon name="drop" size={19} />
            防水锁
          </button>
        </div>
        <div data-es className="mx-ccrow">
          <button type="button" className="mx-ccb" onClick={tap(onOutput)}>
            <Icon name="output" size={19} />
            音频输出
          </button>
          <div className="mx-ccb" style={{ visibility: "hidden" }} />
        </div>
        <Foot>剧院模式会静音，并在放下手腕后熄屏。再按一次侧边按钮关闭控制中心。</Foot>
      </ScrollView>
      <div className="mx-topfade" />
      <Header />
    </div>
  );
}

// ───────────────────────── 手表 ─────────────────────────

export function Watch({ shape, scale, dp }: { shape: Shape; scale: number; dp: Dp }) {
  const g = { sw: dp.w, sh: dp.h, bezel: bezelOf(shape) };
  const box = watchBox(shape, dp);
  // 封面边长随屏幕 dp 自适应（基准：方屏 208×248 → 96，圆屏 236 → 88）
  let art: number;
  let artTop: number;
  if (shape === "round") {
    // 宽度上不碰到两侧按钮（0.729d − 84），高度上不压到底部控件（d − 148）；有富余时垂直居中
    art = Math.round(Math.max(56, Math.min(140, 0.729 * dp.w - 84, dp.w - 148)));
    artTop = Math.round(46 + Math.max(0, (dp.w - 148 - art) / 2));
  } else {
    const compact = Math.min(dp.w * 0.4615, dp.h - 152); // 封面夹在顶部两个按钮之间
    const tall = Math.min(dp.w - 40, dp.h - 166); // 屏幕较高：封面移到按钮下方并放大
    art = Math.round(Math.max(56, Math.min(150, Math.max(compact, tall))));
    const top = art > dp.w - 111 ? 58 : 44;
    artTop = Math.round(top + Math.max(0, (dp.h - 60 - top - (art + 47.5)) / 2));
  }
  // 圆屏底部两侧按钮：小直径时上移，避免碰到边缘的进度环
  const rr = dp.w / 2;
  const sideB = Math.max(28, Math.ceil(rr - 17 - Math.sqrt(Math.max(0, (rr - 27.2) ** 2 - 2809))));
  const round = shape === "round";
  const keyRef = useRef(0);
  const screen = useRef<HTMLDivElement>(null);
  const appRef = useRef<HTMLDivElement>(null);
  const dial = useRef<SVGCircleElement>(null);

  const [navState, setNavState] = useState<NavState>({ stack: [{ name: "player", routeKey: 0 }], leaving: null, dir: "none" });
  const [npPage, setNpPage] = useState(1);
  const [face, setFace] = useState(false);
  const [cc, setCc] = useState(false);
  const [torch, setTorch] = useState(false);
  const [locked, setLocked] = useState(false);
  const [sleep, setSleep] = useState(false);
  const [dtap, setDtap] = useState(0);
  const [shake, setShake] = useState(0);
  const [volMode, setVolMode] = useState(false);
  const [scrubbing, setScrubbing] = useState(false);
  const [banner, setBanner] = useState<string | null>(null);
  const aod = useStore((s) => s.settings.aod);
  const theater = useStore((s) => s.settings.theater);
  const lowPower = useStore((s) => s.lowPower);
  const dynamicBlurEnabled = useStore((s) => s.settings.dynamicBlurEnabled);
  const hasCrown = useStore((s) => s.settings.hasCrown);
  const notice = useStore((s) => s.notice);

  const live = useRef({ navState, npPage, face, cc, torch, locked, sleep, volMode });
  live.current = { navState, npPage, face, cc, torch, locked, sleep, volMode };

  // ── 导航 ──
  const nav = useMemo<Nav>(
    () => ({
      push: (r) => setNavState((n) => ({ stack: [...n.stack, { ...r, routeKey: ++keyRef.current }], leaving: null, dir: "push" })),
      pop: () =>
        setNavState((n) => (n.stack.length <= 1 ? n : { stack: n.stack.slice(0, -1), leaving: n.stack[n.stack.length - 1], dir: "pop" })),
      toPlayer: (page = 1) => {
        setNpPage(page);
        setNavState((n) => (n.stack.length <= 1 ? n : { stack: [n.stack[0]], leaving: n.stack[n.stack.length - 1], dir: "pop" }));
      },
    }),
    [],
  );

  useEffect(() => {
    if (!navState.leaving) return;
    const t = window.setTimeout(() => setNavState((n) => ({ ...n, leaving: null })), 380);
    return () => window.clearTimeout(t);
  }, [navState.leaving]);

  // ── 音量条 / 进度拖动的临时状态 ──
  const volTimer = useRef(0);
  const scrubTimer = useRef(0);
  const showVol = useCallback(() => {
    setVolMode(true);
    window.clearTimeout(volTimer.current);
    volTimer.current = window.setTimeout(() => setVolMode(false), VOL_HOLD);
  }, []);
  const hideVol = useCallback(() => {
    window.clearTimeout(volTimer.current);
    setVolMode(false);
  }, []);
  const markScrub = () => {
    setScrubbing(true);
    window.clearTimeout(scrubTimer.current);
    scrubTimer.current = window.setTimeout(() => setScrubbing(false), 1500);
  };
  useEffect(
    () => () => {
      window.clearTimeout(volTimer.current);
      window.clearTimeout(scrubTimer.current);
    },
    [],
  );

  // ── 省电模式等系统横幅 ──
  useEffect(() => {
    if (!notice) return;
    setBanner(notice.text);
    const t = window.setTimeout(() => setBanner(null), 2800);
    return () => window.clearTimeout(t);
  }, [notice]);

  // ── 抬腕 / 放下手腕（常亮显示） ──
  const idle = useRef(0);
  const arm = useCallback(() => {
    window.clearTimeout(idle.current);
    if (getState().settings.hasCrown === null) return;
    idle.current = window.setTimeout(() => setSleep(true), getState().lowPower ? IDLE_LP_MS : IDLE_MS);
  }, []);
  const wake = useCallback(() => {
    if (live.current.sleep) window.dispatchEvent(new Event("mx-woke"));
    setSleep(false);
    arm();
  }, [arm]);
  useEffect(() => {
    arm();
    return () => window.clearTimeout(idle.current);
  }, [arm, lowPower, hasCrown]);

  const activeScroll = () => {
    const root = screen.current;
    const L = live.current;
    if (!root) return null;
    if (L.cc) return root.querySelector<HTMLElement>(".mx-cc [data-scroll]");
    if (L.navState.stack.length === 1)
      return root.querySelector<HTMLElement>(`.mx-page[data-state="active"] [data-np-page="${L.npPage}"] [data-scroll]`);
    return root.querySelector<HTMLElement>('.mx-page[data-state="active"] [data-scroll]');
  };

  // ── 防水锁 ──
  const lockProg = useRef(0);
  const DIAL = 2 * Math.PI * 26;
  const setDial = () => dial.current?.setAttribute("stroke-dashoffset", (DIAL * (1 - Math.min(1, lockProg.current / UNLOCK))).toFixed(1));

  // ── 旋转输入：表冠、圆屏表圈、屏幕滚轮共用 ──
  const detent = useRef(0);
  const trackAcc = useRef(0);
  const onTurn: Turn = (scrollPx, vol) => {
    if (getState().settings.hasCrown === null) return;
    const L = live.current;
    if (L.sleep) return wake();
    arm();
    detent.current += Math.abs(scrollPx);
    const tick = detent.current >= 24;
    if (tick) detent.current = 0;
    if (L.locked) {
      lockProg.current += Math.abs(scrollPx);
      setDial();
      if (tick) haptic("tick");
      if (lockProg.current >= UNLOCK) {
        lockProg.current = 0;
        setLocked(false);
        haptic("success");
      }
      return;
    }
    if (L.torch || L.face) return;
    if (!L.cc && L.navState.stack.length === 1 && L.npPage === 1) {
      // 正在播放页：按设置分派；音量条展开时临时改为调节音量
      const action = L.volMode ? "volume" : getState().settings.crownAction;
      if (action === "volume") {
        const before = getState().volume;
        player.setVolume(before + vol);
        showVol();
        if (tick && getState().volume !== before) haptic("tick");
      } else if (action === "seek") {
        player.seek(getPosition() + scrollPx * 0.07);
        markScrub();
        if (tick) haptic("tick");
      } else {
        trackAcc.current += scrollPx;
        if (Math.abs(trackAcc.current) >= 70) {
          if (trackAcc.current > 0) player.next();
          else player.prev();
          trackAcc.current = 0;
          haptic("click");
        }
      }
      return;
    }
    const el = activeScroll();
    if (el) {
      const before = el.scrollTop;
      el.dispatchEvent(new Event("mx-user"));
      el.scrollTop += scrollPx;
      if (tick && el.scrollTop !== before) haptic("tick");
    }
  };
  const turnRef = useRef(onTurn);
  turnRef.current = onTurn;
  const turn = useCallback<Turn>((a, b) => turnRef.current(a, b), []);

  const ctx = useMemo(
    () => ({ shape, scale, nav, turn, volMode, scrubbing, showVol, hideVol, sw: dp.w, sh: dp.h, art, artTop }),
    [shape, scale, nav, turn, volMode, scrubbing, showVol, hideVol, dp.w, dp.h, art, artTop],
  );

  const onCrownPress = () => {
    if (getState().settings.hasCrown === null) return;
    if (sleep) return wake();
    arm();
    haptic("click");
    if (locked) return setShake((n) => n + 1);
    if (torch) return setTorch(false);
    if (cc) return setCc(false);
    setFace((f) => !f);
  };

  const onSidePress = () => {
    if (getState().settings.hasCrown === null) return;
    if (sleep) wake();
    arm();
    haptic("click");
    if (locked) return setShake((n) => n + 1);
    setTorch(false);
    setCc((c) => !c);
  };

  // ── 互点两下：执行当前界面的主要操作 ──
  const doubleTap = () => {
    if (getState().settings.hasCrown === null) return;
    const L = live.current;
    wake();
    setDtap((n) => n + 1);
    haptic("click");
    if (L.locked) return;
    if (L.torch) return setTorch(false);
    if (L.cc) return setCc(false);
    if (L.face) return setFace(false);
    if (L.navState.stack.length === 1) return player.toggle();
    const el = activeScroll();
    if (el) smoothScroll(el, el.scrollTop + el.clientHeight * 0.62, 380);
  };
  const doubleTapRef = useRef(doubleTap);
  doubleTapRef.current = doubleTap;

  useEffect(() => {
    const onWrist = (e: Event) => {
      if ((e as CustomEvent<boolean>).detail) {
        window.clearTimeout(idle.current);
        setSleep(true);
      } else wake();
    };
    const onDt = () => doubleTapRef.current();
    window.addEventListener("mx-wrist", onWrist);
    window.addEventListener("mx-doubletap", onDt);
    return () => {
      window.removeEventListener("mx-wrist", onWrist);
      window.removeEventListener("mx-doubletap", onDt);
    };
  }, [wake]);

  // ── 侧滑返回（从屏幕左缘向右拖，页面跟手） ──
  const sw = useRef({ on: false, decided: false, busy: false, x: 0, y: 0, p: 0, t: 0, top: null as HTMLElement | null, under: null as HTMLElement | null });
  const suppressClick = useRef(false);
  const applySwipe = (p: number) => {
    const { top, under } = sw.current;
    if (!top || !under) return;
    top.style.transform = `translateX(${(p * 100).toFixed(2)}%)`;
    top.style.boxShadow = "-10px 0 26px rgba(0,0,0,.55)";
    under.style.visibility = "visible";
    under.style.opacity = (0.35 + 0.65 * p).toFixed(3);
    under.style.transform = `translateX(${(-26 * (1 - p)).toFixed(2)}%) scale(${(0.94 + 0.06 * p).toFixed(4)})`;
  };
  const endSwipe = () => {
    const s = sw.current;
    if (!s.on) return;
    s.on = false;
    if (!s.decided) return;
    const { top, under } = s;
    const vel = s.p / Math.max(1, performance.now() - s.t);
    const complete = s.p > 0.38 || (s.p > 0.08 && vel > 0.0016);
    suppressClick.current = true;
    window.setTimeout(() => (suppressClick.current = false), 0);
    if (!top || !under) return;
    s.busy = true;
    const tr = "transform .3s cubic-bezier(.2,.9,.25,1), opacity .3s";
    top.style.transition = tr;
    under.style.transition = tr;
    applySwipe(complete ? 1 : 0);
    if (complete) haptic("click");
    window.setTimeout(() => {
      if (complete) {
        flushSync(() => setNavState((n) => (n.stack.length <= 1 ? n : { stack: n.stack.slice(0, -1), leaving: null, dir: "none" })));
      }
      for (const el of [top, under]) {
        el.style.transition = "";
        el.style.boxShadow = "";
        el.style.transform = "";
        el.style.opacity = "";
        el.style.visibility = "";
      }
      s.busy = false;
      if (gesture.owner === "back") gesture.owner = null;
    }, 300);
  };

  const pages: Keyed[] = navState.leaving ? [...navState.stack, navState.leaving] : navState.stack;
  const topIdx = navState.stack.length - 1;
  const bandW = Math.round(box.cw * (round ? 0.56 : 0.72));
  const bandH = BAND + (round ? 46 : 24);
  const faceSize = g.sw + 2 * g.bezel;
  // 方屏侧键：表壳变矮时收紧与表冠的间距（必要时缩短），始终落在右侧直边内
  const sideAvail = box.ch - 120;
  const sideGap = Math.max(12, Math.min(46, sideAvail - 102));
  const sideH = Math.max(26, Math.min(60, sideAvail - 42 - sideGap));

  return (
    <div style={{ width: box.w * scale, height: box.h * scale, flex: "none" }}>
      <div
        className="mx-watch"
        style={{ width: box.w, height: box.h, transform: `scale(${scale})` }}
        role="group"
        aria-label={round ? "圆屏手表" : "方屏手表"}
        onPointerDownCapture={arm}
        onKeyDownCapture={() => (live.current.sleep ? wake() : arm())}
      >
        <div className="mx-band" data-pos="top" style={{ left: (box.cw - bandW) / 2, width: bandW, height: bandH }} />
        <div className="mx-band" data-pos="bottom" style={{ left: (box.cw - bandW) / 2, width: bandW, height: bandH }} />

        {hasCrown === true && <Crown
          scale={scale}
          onTurn={turn}
          onPress={onCrownPress}
          style={round ? { left: box.cw - 3, top: BAND + box.ch / 2 - 21 } : { left: box.cw - 2, top: BAND + 60 }}
        />}
        {round ? (
          <div style={{ position: "absolute", left: 0, top: BAND, width: box.cw, height: box.ch, transform: "rotate(38deg)", pointerEvents: "none" }}>
            <button
              type="button"
              className="mx-sidebtn"
              style={{ left: box.cw - 1.5, top: box.ch / 2 - 15, height: 30, pointerEvents: "auto" }}
              aria-label="侧边按钮：控制中心"
              title="侧边按钮：控制中心"
              onClick={onSidePress}
            />
          </div>
        ) : (
          <button
            type="button"
            className="mx-sidebtn"
            style={{ left: box.cw - 1, top: BAND + 102 + sideGap, height: sideH }}
            aria-label="侧边按钮：控制中心"
            title="侧边按钮：控制中心"
            onClick={onSidePress}
          />
        )}

        <div className="mx-case" style={{ top: BAND, width: box.cw, height: box.ch, borderRadius: round ? "50%" : 65 }}>
          <div className="mx-bezel" style={{ borderRadius: round ? "50%" : 60 }}>
            {round && <RotatingBezel size={faceSize} band={g.bezel} onTurn={turn} />}
            <div
              ref={screen}
              className="mx-screen"
              data-shape={shape}
              data-lp={lowPower || undefined}
              data-blur-off={!dynamicBlurEnabled || undefined}
              data-sleep={sleep ? (aod && !theater && !lowPower ? "aod" : "off") : undefined}
              style={{ left: g.bezel, top: g.bezel, width: g.sw, height: g.sh, "--art": `${art}px`, "--art-top": `${artTop}px`, "--sw": `${g.sw}px`, "--side-b": `${sideB}px` } as CSSProperties}
            >
              <WatchCtx.Provider value={ctx}>
                {hasCrown === null ? <CrownQuestion /> : <>
                <div className="mx-layers">
                  <div
                    ref={appRef}
                    className="mx-app"
                    data-hidden={face}
                    aria-hidden={face || cc}
                    onPointerDown={(e) => {
                      const s = sw.current;
                      if (s.busy || navState.stack.length < 2 || navState.leaving) return;
                      if (e.pointerType === "mouse" && e.button !== 0) return;
                      const r = e.currentTarget.getBoundingClientRect();
                      if ((e.clientX - r.left) / scale > EDGE) return;
                      sw.current = { ...s, on: true, decided: false, x: e.clientX, y: e.clientY, p: 0, t: performance.now(), top: null, under: null };
                    }}
                    onPointerMove={(e) => {
                      const s = sw.current;
                      if (!s.on) return;
                      const dx = e.clientX - s.x;
                      const dy = e.clientY - s.y;
                      if (!s.decided) {
                        if (gesture.owner && gesture.owner !== "back") {
                          s.on = false;
                          return;
                        }
                        if (dx > 8 && dx > Math.abs(dy) * 1.2) {
                          const el = appRef.current;
                          const top = el?.querySelector<HTMLElement>('.mx-page[data-state="active"]') ?? null;
                          const unders = el?.querySelectorAll<HTMLElement>('.mx-page[data-state="under"]');
                          const under = unders && unders.length ? unders[unders.length - 1] : null;
                          if (!top || !under) {
                            s.on = false;
                            return;
                          }
                          s.decided = true;
                          s.top = top;
                          s.under = under;
                          s.t = performance.now();
                          gesture.owner = "back";
                          top.style.transition = "none";
                          under.style.transition = "none";
                          try {
                            e.currentTarget.setPointerCapture(e.pointerId);
                          } catch {
                            /* noop */
                          }
                        } else {
                          if (Math.abs(dy) > 12 || dx < -8) s.on = false;
                          return;
                        }
                      }
                      s.p = Math.min(1, Math.max(0, dx / scale / g.sw));
                      applySwipe(s.p);
                    }}
                    onPointerUp={endSwipe}
                    onPointerCancel={endSwipe}
                    onClickCapture={(e) => {
                      if (suppressClick.current) {
                        e.stopPropagation();
                        e.preventDefault();
                      }
                    }}
                  >
                    {pages.map((r, i) => {
                      const leaving = navState.leaving !== null && i === pages.length - 1;
                      const state = leaving ? "leaving" : i === topIdx ? "active" : "under";
                      return (
                        <div key={r.routeKey} className="mx-page" data-state={state} data-enter={state === "active" ? navState.dir : undefined}>
                          {r.name === "player" ? <Player page={npPage} setPage={setNpPage} active={topIdx === 0 && !face} /> : renderRoute(r)}
                        </div>
                      );
                    })}
                    <LocalToast />
                  </div>

                  <ClockFace open={face} onOpenApp={() => setFace(false)} />
                  <ControlCenter
                    open={cc}
                    onTorch={() => {
                      setCc(false);
                      setTorch(true);
                    }}
                    onLock={() => {
                      lockProg.current = 0;
                      setCc(false);
                      setLocked(true);
                    }}
                    onOutput={() => {
                      setCc(false);
                      setFace(false);
                      nav.push({ name: "output" });
                    }}
                    onBattery={() => {
                      setCc(false);
                      setFace(false);
                      nav.push({ name: "setBattery" });
                    }}
                  />
                  {torch && (
                    <button type="button" className="mx-torch" onClick={() => setTorch(false)}>
                      轻点关闭手电筒
                    </button>
                  )}
                  {locked && (
                    <div className="mx-lock" data-shake={shake > 0} key={`lock-${shake}`} onPointerDown={() => setShake((n) => n + 1)} role="status">
                      <div className="dial">
                        <svg className="r" width="58" height="58" viewBox="0 0 58 58" aria-hidden="true">
                          <circle cx="29" cy="29" r="26" fill="none" stroke="rgba(255,255,255,.18)" strokeWidth="3" />
                          <circle ref={dial} cx="29" cy="29" r="26" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" strokeDasharray={DIAL} strokeDashoffset={DIAL * (1 - Math.min(1, lockProg.current / UNLOCK))} />
                        </svg>
                        <Icon name="drop" size={24} />
                      </div>
                      <b>防水锁已开启</b>
                      转动{round ? "表冠或表圈" : "数码表冠"}以解锁
                    </div>
                  )}
                  {banner && (
                    <div className="mx-glass mx-banner" role="status">
                      <Icon name="bolt" size={14} />
                      <span>{banner}</span>
                    </div>
                  )}
                  {dtap > 0 && (
                    <div key={dtap} className="mx-glass mx-dtap" aria-hidden="true">
                      <Icon name="tap" size={17} />
                    </div>
                  )}
                </div>
                <div className="mx-dim" />
                {sleep && (
                  <button
                    type="button"
                    className="mx-wake"
                    aria-label="屏幕已变暗，轻点唤醒"
                    onPointerDown={(e) => {
                      e.stopPropagation();
                      wake();
                    }}
                    onClick={wake}
                  />
                )}
                </>}
              </WatchCtx.Provider>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
