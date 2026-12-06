import type { LocalSettings } from "./types";

/**
 * 真实音频播放：<audio>（支持的解码由浏览器决定）+ WebAudio 受控处理链。
 * 链顺序（与实现计划 LP-06 候选一致）：
 *   媒体元素 → ReplayGain/preamp → EQ(5 段) → 左右平衡 → 峰值限幅 → 主音量 → 输出
 * 「系统直通」后端跳过处理链，只保留主音量，并在界面如实标注。
 */
const EQ_FREQS = [60, 230, 910, 3600, 14000];

export interface ChainState {
  on: boolean;
  backend: "chain" | "direct";
  eq: boolean;
  gainDb: number;
  balance: number;
  limiter: boolean;
  rate: number;
}

export class LocalAudio {
  readonly el: HTMLAudioElement;
  private ctx: AudioContext | null = null;
  private src: MediaElementAudioSourceNode | null = null;
  private gain: GainNode | null = null;
  private eq: BiquadFilterNode[] = [];
  private pan: StereoPannerNode | null = null;
  private lim: DynamicsCompressorNode | null = null;
  private master: GainNode | null = null;
  private url: string | null = null;
  private chain = false;
  key: string | null = null;
  lastError: string | null = null;
  state: ChainState = { on: false, backend: "chain", eq: false, gainDb: 0, balance: 0, limiter: false, rate: 1 };

  constructor() {
    const el = new Audio();
    el.preload = "auto";
    el.crossOrigin = "anonymous";
    el.setAttribute("playsinline", "");
    this.el = el;
    el.addEventListener("error", () => {
      if (this.key) this.lastError = this.el.error?.message || "无法解码该文件";
    });
  }

  get active() {
    return !!this.key;
  }

  private ensureChain() {
    if (this.chain) return;
    try {
      const AC = window.AudioContext || (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
      if (!AC) return;
      if (!this.ctx) this.ctx = new AC();
      const ctx = this.ctx;
      this.src = ctx.createMediaElementSource(this.el);
      this.gain = ctx.createGain();
      this.eq = EQ_FREQS.map((f) => {
        const b = ctx.createBiquadFilter();
        b.type = "peaking";
        b.frequency.value = f;
        b.Q.value = 1.1;
        b.gain.value = 0;
        return b;
      });
      this.pan = ctx.createStereoPanner();
      this.lim = ctx.createDynamicsCompressor();
      this.lim.threshold.value = -6;
      this.lim.knee.value = 6;
      this.lim.ratio.value = 20;
      this.lim.attack.value = 0.003;
      this.lim.release.value = 0.25;
      this.master = ctx.createGain();
      let node: AudioNode = this.src;
      node = node.connect(this.gain);
      for (const b of this.eq) node = node.connect(b);
      node = node.connect(this.pan);
      node = node.connect(this.lim);
      node.connect(this.master);
      this.master.connect(ctx.destination);
      this.chain = true;
    } catch {
      this.chain = false;
    }
  }

  /** 应用设置：处理链开关、EQ、增益、平衡、限幅、速度、音量。 */
  apply(s: LocalSettings, volume: number) {
    const v = Math.min(1, Math.max(0, s.volLimitOn ? Math.min(volume, s.volLimit) : volume));
    // ReplayGain 模式在曲目上单独给出（见 applyTrack）
    const target = this.state.backend === "chain" ? v : v;
    if (this.ctx) void this.ctx.resume();
    if (this.state.backend === "chain") this.ensureChain();
    if (this.chain && this.ctx) {
      const t = this.ctx.currentTime;
      this.master?.gain.setTargetAtTime(target * target * 0.9, t, 0.03);
      this.gain?.gain.setTargetAtTime(this.state.gainDb ? Math.pow(10, this.state.gainDb / 20) : 1, t, 0.05);
      this.eq.forEach((b, i) => b.gain.setTargetAtTime(this.state.eq ? s.eq.bands[i] ?? 0 : 0, t, 0.05));
      this.pan?.pan.setTargetAtTime(this.state.balance, t, 0.05);
      this.lim?.threshold.setTargetAtTime(this.state.limiter ? -6 : 0, t, 0.05);
      this.lim?.ratio.setTargetAtTime(this.state.limiter ? 20 : 1, t, 0.05);
    } else {
      this.el.volume = target;
    }
    this.el.playbackRate = this.state.rate;
    const el = this.el as HTMLAudioElement & { mozPreservesPitch?: boolean; webkitPreservesPitch?: boolean };
    el.preservesPitch = s.preservePitch;
    el.mozPreservesPitch = s.preservePitch;
    el.webkitPreservesPitch = s.preservePitch;
  }

  /** 载入文件并等待元数据（拿到真实时长）；失败抛出，由调用方区分 missing/unsupported。 */
  async load(key: string, data: Blob): Promise<{ duration: number; mime: string }> {
    if (this.url) URL.revokeObjectURL(this.url);
    this.url = URL.createObjectURL(data);
    this.key = key;
    this.lastError = null;
    const el = this.el;
    el.src = this.url;
    el.load();
    const duration = await new Promise<number>((resolve, reject) => {
      const done = (ok: boolean) => {
        el.removeEventListener("loadedmetadata", ok2);
        el.removeEventListener("error", err);
        window.clearTimeout(timer);
        if (ok) resolve(Number.isFinite(el.duration) ? el.duration : 0);
        else reject(new Error(this.lastError || "无法解码该文件"));
      };
      const ok2 = () => done(true);
      const err = () => done(false);
      const timer = window.setTimeout(() => done(el.readyState >= 1), 12000);
      el.addEventListener("loadedmetadata", ok2, { once: true });
      el.addEventListener("error", err, { once: true });
    });
    if (this.chain && this.ctx) void this.ctx.resume();
    return { duration, mime: data.type || "" };
  }

  async play(): Promise<void> {
    if (!this.key) return;
    try {
      if (this.ctx?.state === "suspended") await this.ctx.resume();
      await this.el.play();
    } catch {
      this.lastError = "浏览器阻止了播放，请再点一次播放按钮";
    }
  }

  pause() {
    this.el.pause();
  }

  seek(t: number) {
    if (Number.isFinite(t)) this.el.currentTime = Math.max(0, t);
  }

  stop() {
    this.el.pause();
    if (this.url) URL.revokeObjectURL(this.url);
    this.url = null;
    this.key = null;
    this.el.removeAttribute("src");
  }

  get duration() {
    return Number.isFinite(this.el.duration) ? this.el.duration : 0;
  }
}

export const localAudio = new LocalAudio();

/** 快速探测：这个 Blob 能不能被当前浏览器解码（不加载整段，失败即返回）。 */
export async function canDecode(blob: Blob): Promise<boolean> {
  return new Promise((resolve) => {
    const a = document.createElement("audio");
    const url = URL.createObjectURL(blob);
    const done = (ok: boolean) => {
      a.removeEventListener("loadedmetadata", yes);
      a.removeEventListener("error", no);
      URL.revokeObjectURL(url);
      resolve(ok);
    };
    const yes = () => done(true);
    const no = () => done(false);
    a.addEventListener("loadedmetadata", yes, { once: true });
    a.addEventListener("error", no, { once: true });
    a.preload = "metadata";
    a.src = url;
    window.setTimeout(() => done(false), 8000);
  });
}
