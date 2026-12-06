/**
 * 演示音乐库：把原创曲目“写”进浏览器沙盒文件系统（OPFS）里的真实文件（WAV / LRC），
 * 再把生成的 FileSystemDirectoryHandle 交给正常的“文件夹授权扫描”流程。
 * 扫描、播放、歌词、删除、重新扫描全部走真实代码路径，不是内存假数据。
 *
 * 曲名、艺人与歌词均为演示用的原创虚构内容。
 */
import type { Track } from "../data/catalog";
import { writeWavTags } from "./tags";

const SR = 22050;
const MAJOR = [0, 2, 4, 5, 7, 9, 11];
const MINOR = [0, 2, 3, 5, 7, 8, 10];
const hz = (m: number) => 440 * Math.pow(2, (m - 69) / 12);

const mmss = (t: number) => {
  const m = Math.floor(t / 60);
  const s = t - m * 60;
  return `${String(m).padStart(2, "0")}:${s.toFixed(2).padStart(5, "0")}`;
};

/** 把歌词数据渲染成带逐字标记的增强 LRC（<mm:ss.xx> 真实字时间）。 */
export function lyricsToLrc(track: Track): string | null {
  if (!track.lyrics) return null;
  const head = [`[ti:${track.title}]`, `[ar:${track.artist}]`, `[al:${track.albumTitle}]`, "[by:MeloX 演示库]", "[offset:0]"].join("\n");
  const body = track.lyrics
    .map((ln) => {
      let row = `[${mmss(ln.start)}]`;
      for (const tk of ln.tokens) row += `<${mmss(tk.s)}>${tk.text}`;
      if (ln.trans) row += ` // ${ln.trans}`;
      return row;
    })
    .join("\n");
  return `${head}\n${body}\n`;
}

/** 合成 16-bit 单声道 WAV：与在线曲目同一套和弦/鼓组参数，短版用于快速加载。 */
export function renderWav(track: Track, targetSec?: number): Blob {
  const dur = targetSec ?? Math.min(track.dur, 30);
  const n = Math.floor(dur * SR);
  const out = new Float32Array(n);
  const step = 60 / track.bpm / 2; // 八分音符
  const scale = track.minor ? MINOR : MAJOR;
  const deg = (d: number) => track.root + scale[((d % 7) + 7) % 7] + 12 * Math.floor(d / 7);

  const addTone = (type: OscillatorType, freq: number, when: number, len: number, peak: number, attack = 0.008) => {
    const s = Math.floor(when * SR);
    const e = Math.min(out.length, s + Math.floor(len * SR));
    if (s >= out.length) return;
    const w = 2 * Math.PI * freq;
    for (let i = s; i < e; i++) {
      const t = (i - s) / SR;
      const env = t < attack ? t / attack : Math.exp(-(t - attack) * (2.2 / Math.max(0.08, len)));
      const ph = w * t;
      let v: number;
      if (type === "sine") v = Math.sin(ph);
      else if (type === "triangle") v = (2 / Math.PI) * Math.asin(Math.sin(ph));
      else v = Math.sin(ph) > 0 ? 1 : -1;
      out[i] += v * env * peak;
    }
  };
  const addNoise = (when: number, len: number, peak: number) => {
    const s = Math.floor(when * SR);
    const e = Math.min(out.length, s + Math.floor(len * SR));
    let y = 0;
    for (let i = s; i < e; i++) {
      const t = (i - s) / SR;
      y += 0.35 * (Math.random() * 2 - 1 - y);
      out[i] += y * Math.exp(-t / Math.max(0.01, len / 3)) * peak;
    }
  };
  const addKick = (when: number, peak: number) => {
    const s = Math.floor(when * SR);
    const e = Math.min(out.length, s + Math.floor(0.28 * SR));
    let ph = 0;
    for (let i = s; i < e; i++) {
      const t = (i - s) / SR;
      const f = 130 * Math.exp(-t * 22) + 44;
      ph += (2 * Math.PI * f) / SR;
      out[i] += Math.sin(ph) * Math.exp(-t / 0.09) * peak;
    }
  };

  const steps = Math.ceil(dur / step);
  for (let k = 0; k < steps; k++) {
    const when = k * step;
    const bar = Math.floor(k / 8);
    const s8 = k % 8;
    const d0 = track.prog[bar % Math.max(1, track.prog.length)] ?? 0;
    const chord = [deg(d0), deg(d0 + 2), deg(d0 + 4)];
    const intro = bar < 1;
    if (s8 === 0) {
      const type: OscillatorType = track.style === "ambient" ? "sine" : "triangle";
      for (const m of chord) addTone(type, hz(m + 12), when, step * 8, track.style === "ambient" ? 0.07 : 0.05, step * 2);
      let b = chord[0];
      while (b > 50) b -= 12;
      addTone("triangle", hz(b), when, step * 2, 0.16, 0.01);
    }
    if (!intro) {
      if (s8 === 0 || s8 === 4) addKick(when, 0.34);
      if (s8 === 2 || s8 === 6) addNoise(when, 0.12, 0.1);
    }
    if (track.style !== "ambient") {
      const pat = [0, 2, 1, 2, 0, 2, 1, 3];
      const idx = pat[s8] % chord.length;
      addTone(track.style === "city" ? "square" : "triangle", hz(chord[idx] + 12), when, step * 1.5, track.style === "city" ? 0.02 : 0.05);
    }
  }

  // 淡入淡出（避免首尾爆音），峰值归一
  const fade = Math.floor(SR * 0.12);
  let peak = 0;
  for (let i = 0; i < out.length; i++) {
    if (i < fade) out[i] *= i / fade;
    const fromEnd = out.length - i;
    if (fromEnd < fade) out[i] *= fromEnd / fade;
    peak = Math.max(peak, Math.abs(out[i]));
  }
  const g = peak > 0 ? 0.86 / peak : 1;
  const bytes = 44 + out.length * 2;
  const buf = new ArrayBuffer(bytes);
  const dv = new DataView(buf);
  const w = (o: number, s: string) => {
    for (let i = 0; i < s.length; i++) dv.setUint8(o + i, s.charCodeAt(i));
  };
  w(0, "RIFF");
  dv.setUint32(4, bytes - 8, true);
  w(8, "WAVE");
  w(12, "fmt ");
  dv.setUint32(16, 16, true);
  dv.setUint16(20, 1, true);
  dv.setUint16(22, 1, true);
  dv.setUint32(24, SR, true);
  dv.setUint32(28, SR * 2, true);
  dv.setUint16(32, 2, true);
  dv.setUint16(34, 16, true);
  w(36, "data");
  dv.setUint32(40, out.length * 2, true);
  for (let i = 0; i < out.length; i++) {
    const v = Math.max(-1, Math.min(1, out[i] * g));
    dv.setInt16(44 + i * 2, v * 0x7fff, true);
  }
  return new Blob([buf], { type: "audio/wav" });
}

/** 写文件；同名先删再写（保证“重新生成演示库”幂等）。 */
export async function writeFile(dir: FileSystemDirectoryHandle, name: string, data: Blob) {
  try {
    await dir.removeEntry(name);
  } catch {
    /* 不存在 */
  }
  const fh = await dir.getFileHandle(name, { create: true });
  const ws = await fh.createWritable();
  await ws.write(data);
  await ws.close();
}

const ensureDir = (parent: FileSystemDirectoryHandle, name: string) => parent.getDirectoryHandle(name, { create: true });

export interface DemoProgress {
  step: string;
  done: number;
  total: number;
}

export const DEMO_ROOT = "MeloX演示音乐";

export interface DemoAlbum {
  id: string;
  title: string;
}

/**
 * 生成演示库：每张专辑一个文件夹（曲目 + 同名 LRC），外加
 * 「提示音」(短音频)、「未整理的下载」(损坏文件)、「Android/data/cache」(默认排除)。
 */
export async function buildDemoLibrary(
  tracks: Track[],
  albums: DemoAlbum[],
  onProgress?: (p: DemoProgress) => void,
): Promise<FileSystemDirectoryHandle> {
  if (!navigator.storage?.getDirectory) throw new Error("当前浏览器不支持沙盒文件系统（需要 Chromium / Safari 的 File System Access）");
  const root = await navigator.storage.getDirectory();
  const base = await ensureDir(root, DEMO_ROOT);

  let done = 0;
  const total = tracks.length + 4;
  const report = (step: string) => onProgress?.({ step, done, total });

  for (const al of albums) {
    const dir = await ensureDir(base, al.title);
    for (const t of tracks.filter((x) => x.albumId === al.id)) {
      report(`${al.title} / ${t.title}.wav`);
      // 先把标签写进 WAV 的 LIST/INFO，再由扫描器用真实解析器读回来
      const tagged = await writeWavTags(renderWav(t, 26), {
        title: t.title,
        artist: t.artist,
        album: t.albumTitle,
        track: String(t.no),
        year: "2025",
        genre: t.style,
      });
      await writeFile(dir, `${String(t.no).padStart(2, "0")} ${t.title}.wav`, tagged);
      const lrc = lyricsToLrc(t);
      if (lrc) await writeFile(dir, `${String(t.no).padStart(2, "0")} ${t.title}.lrc`, new Blob([lrc], { type: "text/plain" }));
      done++;
      report(`${al.title} / ${t.title}.wav`);
    }
  }

  const shortDir = await ensureDir(base, "提示音");
  const seed = tracks[0];
  await writeFile(shortDir, "通知音 01.wav", renderWav({ ...seed, bpm: 120 }, 6));
  await writeFile(shortDir, "通知音 02.wav", renderWav({ ...seed, bpm: 92, no: 2 }, 9));
  done++;

  const badDir = await ensureDir(base, "未整理的下载");
  await writeFile(badDir, "损坏的下载.wav", new Blob(["this is not really an audio file"], { type: "audio/wav" }));
  done++;

  const cacheDir = await ensureDir(await ensureDir(await ensureDir(base, "Android"), "data"), "cache");
  await writeFile(cacheDir, "临时缓存.wav", renderWav({ ...seed, bpm: 110 }, 5));
  done++;

  done++;
  report("完成");
  return base;
}
