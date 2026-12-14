import { useEffect, useRef, useState } from "react";
import { engine } from "./audio/engine";
import { Icon } from "./components/Icon";
import type { Shape } from "./components/ui";
import { tintFor } from "./data/catalog";
import { getState, player, useCurrentTrack, useStore } from "./store/store";
import { Watch, watchBox, type Dp } from "./watch/Watch";

type Mode = "both" | Shape;

const MODES: { id: Mode; name: string }[] = [
  { id: "both", name: "双屏" },
  { id: "square", name: "方屏" },
  { id: "round", name: "圆屏" },
];
const NAME: Record<Shape, string> = { square: "方屏", round: "圆屏" };
const SHAPES: Shape[] = ["square", "round"];

/** 设备参数：分辨率（px）与像素密度（PPI）。Android 的布局单位 dp = px × 160 ÷ PPI。 */
interface Spec {
  w: number;
  h: number;
  ppi: number;
}
const DEFAULT_SPEC: Record<Shape, Spec> = {
  square: { w: 416, h: 496, ppi: 320 }, // 208 × 248 dp
  round: { w: 466, h: 466, ppi: 326 }, // 1.43″ 圆屏 → 229 dp
};
const SPEC_KEY = "mx-device-v1";
const PX = [240, 640] as const;
const PPI = [180, 460] as const;
const clamp = (v: number, a: number, b: number) => Math.min(b, Math.max(a, v));
const rawDp = (px: number, ppi: number) => Math.round((px * 160) / ppi);

function loadSpec(): Record<Shape, Spec> {
  try {
    const p = JSON.parse(localStorage.getItem(SPEC_KEY) || "null");
    const norm = (s: Partial<Spec> | undefined, d: Spec): Spec => ({
      w: clamp(Math.round(Number(s?.w) || d.w), PX[0], PX[1]),
      h: clamp(Math.round(Number(s?.h) || d.h), PX[0], PX[1]),
      ppi: clamp(Math.round(Number(s?.ppi) || d.ppi), PPI[0], PPI[1]),
    });
    if (p) return { square: norm(p.square, DEFAULT_SPEC.square), round: norm(p.round, DEFAULT_SPEC.round) };
  } catch {
    /* 存储不可用时使用默认值 */
  }
  return DEFAULT_SPEC;
}

/** 由设备参数推导：物理尺寸、dp，以及预览实际使用的 dp（超出可排版范围时会被限制）。 */
function info(shape: Shape, s: Spec) {
  const round = shape === "round";
  const raw: Dp = { w: rawDp(s.w, s.ppi), h: rawDp(round ? s.w : s.h, s.ppi) };
  const dp: Dp = round
    ? { w: clamp(raw.w, 204, 320), h: clamp(raw.w, 204, 320) }
    : { w: clamp(raw.w, 176, 280), h: clamp(raw.h, 204, 330) };
  const fmt = (d: Dp) => (round ? `${d.w}` : `${d.w} × ${d.h}`);
  return {
    dp,
    px: round ? `${s.w} × ${s.w}` : `${s.w} × ${s.h}`,
    inch: ((round ? s.w : Math.hypot(s.w, s.h)) / s.ppi).toFixed(2),
    dpText: fmt(raw),
    limited: raw.w !== dp.w || raw.h !== dp.h ? fmt(dp) : null,
  };
}

/** 设备参数里的单个数值：滑轨 + 可编辑数值胶囊，和手表内的滑块同一套观感 */
function Field({ label, value, range, onChange }: { label: string; value: number; range: readonly [number, number]; onChange: (v: number) => void }) {
  const [draft, setDraft] = useState<string | null>(null);
  const [min, max] = range;
  const pct = ((value - min) / (max - min)) * 100;
  return (
    <label className="spec-field">
      <span className="lab">{label}</span>
      <span className="track">
        <span className="fill" style={{ width: `${pct}%` }} />
        <span className="knob" style={{ left: `${pct}%` }} />
        <input type="range" min={min} max={max} step={1} value={value} onChange={(e) => onChange(Number(e.target.value))} aria-label={label} />
      </span>
      <span className="num">
        <input
          type="number"
          inputMode="numeric"
          aria-label={`${label}（数值）`}
          min={min}
          max={max}
          value={draft ?? value}
          onChange={(e) => {
            setDraft(e.target.value);
            const v = Math.round(Number(e.target.value));
            if (e.target.value !== "" && v >= min && v <= max) onChange(v);
          }}
          onBlur={() => setDraft(null)}
        />
      </span>
    </label>
  );
}

const PRESETS: Record<Shape, { id: string; name: string; spec: Spec }[]> = {
  square: [
    { id: "s-46", name: "46mm", spec: { w: 416, h: 496, ppi: 320 } },
    { id: "s-42", name: "42mm", spec: { w: 374, h: 446, ppi: 322 } },
    { id: "s-hi", name: "高密度", spec: { w: 480, h: 576, ppi: 380 } },
  ],
  round: [
    { id: "r-143", name: "1.43″", spec: { w: 466, h: 466, ppi: 326 } },
    { id: "r-130", name: "1.30″", spec: { w: 416, h: 416, ppi: 320 } },
    { id: "r-149", name: "1.49″", spec: { w: 480, h: 480, ppi: 322 } },
  ],
};

function useViewport() {
  const [vp, setVp] = useState(() => ({ w: window.innerWidth, h: window.innerHeight }));
  useEffect(() => {
    const on = () => setVp({ w: window.innerWidth, h: window.innerHeight });
    window.addEventListener("resize", on);
    return () => window.removeEventListener("resize", on);
  }, []);
  return vp;
}

export default function App() {
  const vp = useViewport();
  const narrow = vp.w < 780;
  const [mode, setMode] = useState<Mode>(() => (window.innerWidth < 780 ? "square" : "both"));
  const [panel, setPanel] = useState(false);
  const [spec, setSpec] = useState(loadSpec);
  const sound = useStore((s) => s.settings.sound);
  const [down, setDown] = useState(false);
  const track = useCurrentTrack();
  const tint = tintFor(track);

  const setOne = (sh: Shape, patch: Partial<Spec>) => setSpec((p) => ({ ...p, [sh]: { ...p[sh], ...patch } }));
  useEffect(() => {
    try {
      localStorage.setItem(SPEC_KEY, JSON.stringify(spec));
    } catch {
      /* 存储不可用 */
    }
  }, [spec]);
  const inf = { square: info("square", spec.square), round: info("round", spec.round) };

  const wrist = (v: boolean) => {
    setDown(v);
    window.dispatchEvent(new CustomEvent("mx-wrist", { detail: v }));
  };
  const wristRef = useRef(wrist);
  wristRef.current = wrist;
  const downRef = useRef(down);
  downRef.current = down;
  const doubleTap = () => window.dispatchEvent(new Event("mx-doubletap"));

  useEffect(() => {
    const woke = () => setDown(false);
    window.addEventListener("mx-woke", woke);
    return () => window.removeEventListener("mx-woke", woke);
  }, []);

  // 键盘快捷键
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      const tag = t?.tagName;
      if (tag === "INPUT" || tag === "TEXTAREA" || e.metaKey || e.ctrlKey || e.altKey) return;
      if (getState().settings.hasCrown === null) return;
      if (e.key === " " && tag !== "BUTTON") {
        e.preventDefault();
        player.toggle();
      } else if (e.key === "d" || e.key === "D") window.dispatchEvent(new Event("mx-doubletap"));
      else if (e.key === "w" || e.key === "W") wristRef.current(!downRef.current);
      else if (e.key === "ArrowRight") player.next();
      else if (e.key === "ArrowLeft") player.prev();
      else if (e.key === "ArrowUp") {
        e.preventDefault();
        player.setVolume(getState().volume + 0.05);
      } else if (e.key === "ArrowDown") {
        e.preventDefault();
        player.setVolume(getState().volume - 0.05);
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const sq = watchBox("square", inf.square.dp);
  const rd = watchBox("round", inf.round.dp);
  const chrome = (narrow ? 286 : 214) + (panel ? (narrow ? 210 : 116) : 0);
  let scale: number;
  if (mode === "both" && !narrow) scale = Math.min((vp.h - chrome) / Math.max(sq.h, rd.h), (vp.w - 150) / (sq.w + rd.w));
  else if (mode === "both") scale = (vp.w - 36) / Math.max(sq.w, rd.w);
  else {
    const b = mode === "round" ? rd : sq;
    scale = Math.min((vp.h - chrome) / b.h, (vp.w - 32) / b.w);
  }
  scale = Math.round(Math.min(2.3, Math.max(0.85, scale)) * 100) / 100;

  const shapes: Shape[] = mode === "both" ? SHAPES : [mode];

  return (
    <div className="stage flex flex-col">
      <header className="flex flex-wrap items-center justify-between gap-x-4 gap-y-3 px-5 pt-4 sm:px-8 sm:pt-5">
        <div className="flex items-center gap-2.5">
          <span className="grid h-8 w-8 place-items-center rounded-[9px] text-white" style={{ background: "linear-gradient(145deg,#ff6274,#f0243e)" }}>
            <Icon name="note" size={18} />
          </span>
          <h1 className="text-[15px] leading-tight font-semibold tracking-tight text-[var(--ink)]">
            Music
            <span className="ml-1.5 font-normal text-[var(--ink2)]">手表版 UI 预览</span>
          </h1>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <a className="stage-btn min-h-11 no-underline" href="https://github.com/OnlineMo/MeloX-Watch/releases/download/preview-0.0.2/MeloX-Watch-arm64-v8a.apk"
            target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer" aria-label="下载ARM64手表 APK">
            <Icon name="download" size={16} />
            <span>ARM64 APK</span>
          </a>
          <a className="stage-btn min-h-11 no-underline" href="https://github.com/OnlineMo/MeloX-Watch/releases/download/preview-0.0.2/MeloX-Watch-armeabi-v7a.apk"
            target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer" aria-label="下载ARMv7手表 APK">
            <Icon name="download" size={16} />
            <span>ARMv7 APK</span>
          </a>
          <a className="stage-btn no-underline" href="https://github.com/OnlineMo/MeloX-Watch" target="_blank"
            rel="noopener noreferrer" referrerPolicy="no-referrer" aria-label="GitHub 仓库">GitHub</a>
          <div className="seg" role="group" aria-label="显示的屏幕形状">
            {MODES.map((m) => (
              <button type="button" key={m.id} aria-pressed={mode === m.id} onClick={() => setMode(m.id)}>
                {m.name}
              </button>
            ))}
          </div>
          <button type="button" className="stage-btn" aria-pressed={panel} aria-label="设备参数" onClick={() => setPanel(!panel)} title="调整分辨率与 PPI，预览自适应效果">
            <Icon name="gear" size={16} />
            <span className="hidden md:inline">设备参数</span>
          </button>
          <button type="button" className="stage-btn" onClick={doubleTap} aria-label="互点两下" title="互点两下：执行当前界面的主要操作（快捷键 D）">
            <Icon name="tap" size={16} />
            <span className="hidden lg:inline">互点两下</span>
          </button>
          <button type="button" className="stage-btn" aria-pressed={down} aria-label={down ? "抬起手腕" : "放下手腕"} onClick={() => wrist(!down)} title="放下 / 抬起手腕（快捷键 W）">
            <Icon name="watch" size={16} />
            <span className="hidden lg:inline">{down ? "抬起手腕" : "放下手腕"}</span>
          </button>
          <button
            type="button"
            className="stage-btn"
            aria-label={sound ? "静音" : "取消静音"}
            onClick={() => {
              if (!sound) engine.unlock();
              player.setSetting("sound", !sound);
            }}
          >
            <Icon name={sound ? "speaker" : "speakerOff"} size={16} />
            <span className="hidden lg:inline">{sound ? "声音开" : "已静音"}</span>
          </button>
        </div>
      </header>

      {panel && (
        <section aria-label="设备参数" className="spec-panel mx-auto mt-3 w-[min(100%-24px,940px)]">
          <div className="spec-head">
            <div>
              <b>设备参数</b>
              <span>分辨率与像素密度决定预览的 dp；数字可直接改，也可以选预设。</span>
            </div>
            <button
              type="button"
              className="spec-reset"
              onClick={() => {
                setSpec(DEFAULT_SPEC);
                try {
                  localStorage.removeItem(SPEC_KEY);
                } catch {
                  /* 忽略 */
                }
              }}
            >
              全部重置
            </button>
          </div>
          <div className="spec-grid">
            {SHAPES.map((sh) => {
              const sp = spec[sh];
              const i = inf[sh];
              const preset = PRESETS[sh].find((p) => p.spec.w === sp.w && p.spec.h === sp.h && p.spec.ppi === sp.ppi);
              return (
                <div key={sh} className="spec-card">
                  <div className="spec-card-head">
                    <b>{NAME[sh]}</b>
                    <span>
                      {i.px} px · {i.inch}″ · {i.dpText} dp
                      {i.limited && <em> · 按 {i.limited} dp 预览</em>}
                    </span>
                  </div>
                  <div className="spec-presets" role="group" aria-label={`${NAME[sh]}预设`}>
                    {PRESETS[sh].map((p) => (
                      <button key={p.id} type="button" aria-pressed={preset?.id === p.id} onClick={() => setOne(sh, p.spec)}>
                        {p.name}
                      </button>
                    ))}
                  </div>
                  <div className="spec-fields">
                    <Field label={sh === "round" ? "直径" : "宽"} value={sp.w} range={PX} onChange={(v) => setOne(sh, sh === "round" ? { w: v, h: v } : { w: v })} />
                    {sh === "square" && <Field label="高" value={sp.h} range={PX} onChange={(v) => setOne(sh, { h: v })} />}
                    <Field label="PPI" value={sp.ppi} range={PPI} onChange={(v) => setOne(sh, { ppi: v })} />
                  </div>
                  <div className="spec-foot">
                    <span>密度 {(sp.ppi / 160).toFixed(2)}×</span>
                    <button type="button" onClick={() => setOne(sh, DEFAULT_SPEC[sh])}>
                      重置
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
          <p className="spec-note">
            Android 布局单位：dp = px × 160 ÷ PPI。控件与文字尺寸以 dp 固定，所以改分辨率 / PPI 时，封面、进度环、歌词焦点和底部控件会一起按比例自适应。
          </p>
        </section>
      )}

      <main className={`flex flex-1 items-center justify-center px-4 py-5 ${narrow ? "flex-col gap-8" : "gap-[clamp(40px,7vw,120px)]"}`}>
        {shapes.map((shape) => (
          <figure key={shape} className="relative m-0 flex flex-col items-center">
            <div
              aria-hidden="true"
              className="pointer-events-none absolute"
              style={{ left: "12%", right: "16%", top: "38%", bottom: "14%", background: tint, filter: "blur(54px)", opacity: 0.42, transition: "background 1.2s ease" }}
            />
            <Watch shape={shape} scale={scale} dp={inf[shape].dp} />
            <figcaption className="relative mt-1 text-center">
              <div className="text-[13px] font-semibold text-[var(--ink)]">
                {NAME[shape]}
                {shape === "round" && <span className="font-normal text-[var(--ink2)]"> · 旋转表圈</span>}
              </div>
              <div className="text-[12px] text-[var(--ink2)]">
                {inf[shape].px} px · {spec[shape].ppi} PPI · {inf[shape].inch}″ · {inf[shape].limited ?? inf[shape].dpText} dp
              </div>
            </figcaption>
          </figure>
        ))}
      </main>

      <footer className="px-5 pb-5 text-center text-[12px] leading-[22px] text-[var(--ink2)] sm:px-8">
        <p className="m-0">
          播放器左右滑动：队列 / 播放 / 歌词 · 从屏幕<b className="font-semibold text-[var(--ink)]">左缘右滑</b>返回 ·{" "}
          <b className="font-semibold text-[var(--ink)]">表冠</b>旋转（圆屏还可沿<b className="font-semibold text-[var(--ink)]">表圈</b>拖动），按下回表盘 ·{" "}
          <b className="font-semibold text-[var(--ink)]">侧键</b>打开控制中心
        </p>
        <p className="m-0 hidden sm:block">
          <kbd>空格</kbd> 播放 / 暂停　<kbd>←</kbd> <kbd>→</kbd> 切歌　<kbd>↑</kbd> <kbd>↓</kbd> 音量　<kbd>D</kbd> 互点两下　<kbd>W</kbd> 放下 / 抬起手腕　· 所有尺寸单位为 dp
        </p>
      </footer>
    </div>
  );
}
