import type { Track } from "../data/catalog";

// 轻量 WebAudio 合成器：根据曲目的速度 / 调式 / 和弦进行实时合成伴奏，
// 与播放进度（以及歌词时间轴）按小节对齐。没有任何外部音频文件。

const MAJOR = [0, 2, 4, 5, 7, 9, 11];
const MINOR = [0, 2, 3, 5, 7, 8, 10];
const hz = (m: number) => 440 * Math.pow(2, (m - 69) / 12);

class Engine {
  private ctx: AudioContext | null = null;
  private master!: GainNode;
  private bus: GainNode | null = null;
  private noise!: AudioBuffer;
  private nextStep = 0;
  private trackId = "";
  private lastPos = 0;

  /** 必须在用户手势中调用一次以解锁音频。 */
  unlock() {
    try {
      if (!this.ctx) {
        const AC: typeof AudioContext | undefined =
          window.AudioContext || (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
        if (!AC) return false;
        const ctx = new AC();
        const comp = ctx.createDynamicsCompressor();
        comp.threshold.value = -16;
        comp.ratio.value = 4;
        this.master = ctx.createGain();
        this.master.gain.value = 0;
        this.master.connect(comp);
        comp.connect(ctx.destination);
        const len = Math.floor(ctx.sampleRate * 0.4);
        this.noise = ctx.createBuffer(1, len, ctx.sampleRate);
        const data = this.noise.getChannelData(0);
        for (let i = 0; i < len; i++) data[i] = Math.random() * 2 - 1;
        this.ctx = ctx;
      }
      if (this.ctx.state === "suspended") void this.ctx.resume();
      return true;
    } catch {
      return false;
    }
  }

  /** 触感反馈的“嗒”声：不经过音乐总线，音量固定且很轻。 */
  tap(strength = 1) {
    const ctx = this.ctx;
    if (!ctx || ctx.state !== "running") return;
    try {
      const t = ctx.currentTime;
      const o = ctx.createOscillator();
      const g = ctx.createGain();
      o.type = "triangle";
      o.frequency.setValueAtTime(1500, t);
      o.frequency.exponentialRampToValueAtTime(520, t + 0.018);
      g.gain.setValueAtTime(0.05 * strength, t);
      g.gain.exponentialRampToValueAtTime(0.0001, t + 0.03);
      o.connect(g);
      g.connect(ctx.destination);
      o.start(t);
      o.stop(t + 0.04);
    } catch {
      /* noop */
    }
  }

  private flush() {
    const ctx = this.ctx;
    const b = this.bus;
    if (ctx && b) {
      const t = ctx.currentTime;
      b.gain.cancelScheduledValues(t);
      b.gain.setTargetAtTime(0, t, 0.035);
      window.setTimeout(() => {
        try {
          b.disconnect();
        } catch {
          /* noop */
        }
      }, 500);
    }
    this.bus = null;
  }

  tick(track: Track, pos: number, playing: boolean, enabled: boolean, volume: number) {
    const ctx = this.ctx;
    if (!ctx) return;
    if (!playing || !enabled || ctx.state !== "running") {
      if (this.bus) this.flush();
      this.lastPos = pos;
      return;
    }
    this.master.gain.setTargetAtTime(volume * volume * 0.85, ctx.currentTime, 0.04);

    const step = 60 / track.bpm / 2; // 八分音符
    const jumped = pos < this.lastPos - 0.05 || pos > this.lastPos + 0.6;
    if (!this.bus || this.trackId !== track.id || jumped) {
      this.flush();
      const bus = ctx.createGain();
      bus.gain.value = 0;
      bus.gain.setTargetAtTime(1, ctx.currentTime, 0.05);
      const lp = ctx.createBiquadFilter();
      lp.type = "lowpass";
      lp.frequency.value = track.style === "lofi" ? 2300 : track.style === "ambient" ? 3600 : 7500;
      bus.connect(lp);
      lp.connect(this.master);
      this.bus = bus;
      this.trackId = track.id;
      this.nextStep = Math.ceil(pos / step - 1e-4);
    }
    this.lastPos = pos;

    while (this.nextStep * step < pos + 0.22) {
      const when = ctx.currentTime + (this.nextStep * step - pos);
      const fadeOut = track.dur - this.nextStep * step;
      if (when > ctx.currentTime - 0.02 && fadeOut > 0.2) {
        this.schedule(track, this.nextStep, Math.max(when, ctx.currentTime + 0.005), step, Math.min(1, fadeOut / 5));
      }
      this.nextStep++;
    }
  }

  private tone(type: OscillatorType, freq: number, when: number, dur: number, peak: number, attack = 0.008) {
    const ctx = this.ctx!;
    const o = ctx.createOscillator();
    const g = ctx.createGain();
    o.type = type;
    o.frequency.value = freq;
    g.gain.setValueAtTime(0.0001, when);
    g.gain.linearRampToValueAtTime(peak, when + attack);
    g.gain.exponentialRampToValueAtTime(0.0001, when + dur);
    o.connect(g);
    g.connect(this.bus!);
    o.start(when);
    o.stop(when + dur + 0.05);
  }

  private hit(when: number, dur: number, peak: number, type: BiquadFilterType, freq: number) {
    const ctx = this.ctx!;
    const s = ctx.createBufferSource();
    s.buffer = this.noise;
    const f = ctx.createBiquadFilter();
    f.type = type;
    f.frequency.value = freq;
    const g = ctx.createGain();
    g.gain.setValueAtTime(peak, when);
    g.gain.exponentialRampToValueAtTime(0.0001, when + dur);
    s.connect(f);
    f.connect(g);
    g.connect(this.bus!);
    s.start(when);
    s.stop(when + dur + 0.02);
  }

  private kick(when: number, peak: number) {
    const ctx = this.ctx!;
    const o = ctx.createOscillator();
    const g = ctx.createGain();
    o.frequency.setValueAtTime(130, when);
    o.frequency.exponentialRampToValueAtTime(44, when + 0.12);
    g.gain.setValueAtTime(peak, when);
    g.gain.exponentialRampToValueAtTime(0.0001, when + 0.24);
    o.connect(g);
    g.connect(this.bus!);
    o.start(when);
    o.stop(when + 0.3);
  }

  private schedule(tr: Track, n: number, when: number, step: number, k: number) {
    const bar = Math.floor(n / 8);
    const s = n % 8;
    const scale = tr.minor ? MINOR : MAJOR;
    const deg = tr.prog[bar % tr.prog.length];
    const note = (d: number) => tr.root + scale[((d % 7) + 7) % 7] + 12 * Math.floor(d / 7);
    const chord = [note(deg), note(deg + 2), note(deg + 4)];
    if (tr.style === "city" || tr.style === "lofi") chord.push(note(deg + 6));
    const barLen = step * 8;
    const intro = bar < 2;
    const seed = (tr.root * 7 + tr.bpm + tr.no * 13) % 5;

    // pad
    if (s === 0) {
      const type: OscillatorType = tr.style === "ambient" ? "sine" : "triangle";
      for (const m of chord) this.tone(type, hz(m + 12), when, barLen * 1.05, 0.045 * k, barLen * 0.25);
    }
    // bass
    const bassOn = tr.style === "city" ? s === 0 || s === 3 || s === 6 : tr.style === "ambient" ? s === 0 : s === 0 || s === 4;
    if (bassOn) {
      let b = chord[0];
      while (b > 50) b -= 12;
      this.tone("triangle", hz(b), when, step * (tr.style === "ambient" ? 7 : 1.8), 0.17 * k, 0.012);
    }
    // arp / keys
    if (tr.style === "ambient") {
      if (s % 2 === 0) {
        const m = chord[(s / 2 + bar + seed) % chord.length] + 24 + (s === 6 ? 12 : 0);
        this.tone("sine", hz(m), when, step * 5, 0.07 * k, 0.01);
      }
    } else if (tr.style === "lofi") {
      if (s === 0 || s === 5) for (const m of chord) this.tone("sine", hz(m + 12), when, step * 3.2, 0.055 * k, 0.006);
      if (s === 3 || s === 7) this.tone("sine", hz(chord[(bar + s + seed) % chord.length] + 24), when, step * 2.5, 0.05 * k);
    } else {
      const pat = [0, 2, 1, 2, 0, 2, 1, 3];
      const idx = pat[(s + seed) % 8] % chord.length;
      const oct = (s + seed) % 8 === 7 ? 24 : 12;
      if (!(tr.style === "band" && s % 2 === 1 && intro)) {
        this.tone(tr.style === "city" ? "square" : "triangle", hz(chord[idx] + oct), when, step * 1.6, (tr.style === "city" ? 0.022 : 0.05) * k);
      }
    }
    // drums
    if (tr.style !== "ambient") {
      const lofi = tr.style === "lofi";
      if (!intro) {
        if (s === 0 || (lofi ? s === 5 : s === 4) || (tr.style === "city" && s === 7)) this.kick(when, 0.36 * k);
        if (s === 2 || s === 6) this.hit(when, lofi ? 0.09 : 0.13, (lofi ? 0.09 : 0.13) * k, "bandpass", lofi ? 1500 : 1900);
      }
      this.hit(when, 0.035, (s % 2 ? 0.04 : 0.025) * k, "highpass", 7000);
    }
  }
}

export const engine = new Engine();
