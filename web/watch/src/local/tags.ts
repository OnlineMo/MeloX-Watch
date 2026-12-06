/**
 * 真实标签读写（不猜、不写错）：
 * - MP3：ID3v2.3 / 2.4 的 TIT2 / TPE1 / TALB / TPE2 / TRCK / TDRC / TCON（UTF-8 / UTF-16 / Latin-1）
 * - WAV：RIFF 的 LIST/INFO（INAM / IART / IPRD / ITRK / ICRD / IGNR），并可写回
 * - 其它格式：不解析，UI 显示“未读取标签”，绝不伪造
 */

export interface Tags {
  title?: string;
  artist?: string;
  album?: string;
  albumArtist?: string;
  track?: string;
  year?: string;
  genre?: string;
}

const dec = (buf: Uint8Array, enc: number) => {
  try {
    if (enc === 0) return new TextDecoder("latin1").decode(buf);
    if (enc === 1) return new TextDecoder("utf-16").decode(buf);
    if (enc === 2) return new TextDecoder("utf-16be").decode(buf);
    return new TextDecoder("utf-8").decode(buf);
  } catch {
    return "";
  }
};

const clean = (s: string) => s.replace(/\u0000+$/g, "").replace(/^\uFEFF/, "").trim();

/** ID3v2：逐个 frame 读文本帧。限制读取范围，超大标签不影响音频。 */
async function readId3(file: Blob): Promise<Tags | null> {
  const head = new Uint8Array(await file.slice(0, 10).arrayBuffer());
  if (head.length < 10 || head[0] !== 0x49 || head[1] !== 0x44 || head[2] !== 0x33) return null;
  const ver = head[3];
  const flags = head[5];
  const size = ((head[6] & 0x7f) << 21) | ((head[7] & 0x7f) << 14) | ((head[8] & 0x7f) << 7) | (head[9] & 0x7f);
  const take = Math.min(size, 512 * 1024);
  const body = new Uint8Array(await file.slice(10, 10 + take).arrayBuffer());
  let p = 0;
  if (flags & 0x40) {
    // extended header
    const ext = ((body[0] & 0x7f) << 21) | ((body[1] & 0x7f) << 14) | ((body[2] & 0x7f) << 7) | (body[3] & 0x7f);
    p += 4 + ext;
  }
  const out: Tags = {};
  const map: Record<string, keyof Tags> = { TIT2: "title", TPE1: "artist", TALB: "album", TPE2: "albumArtist", TRCK: "track", TYER: "year", TDRC: "year", TCON: "genre", TT2: "title", TP1: "artist", TAL: "album" };
  while (p + 10 <= body.length) {
    const id = String.fromCharCode(body[p], body[p + 1], body[p + 2], body[p + 3]).replace(/\u0000/g, "");
    if (!/^[A-Z0-9]{4}$/.test(id)) break;
    const fsz = ver >= 4 ? ((body[p + 4] & 0x7f) << 21) | ((body[p + 5] & 0x7f) << 14) | ((body[p + 6] & 0x7f) << 7) | (body[p + 7] & 0x7f) : (body[p + 4] << 24) | (body[p + 5] << 16) | (body[p + 6] << 8) | body[p + 7];
    if (fsz <= 0 || p + 10 + fsz > body.length + 1) break;
    const frame = body.slice(p + 10, p + 10 + fsz);
    const key = map[id];
    if (key && frame.length > 1) {
      const enc = frame[0];
      const txt = clean(dec(frame.slice(1), enc));
      if (txt) out[key] = key === "year" ? txt.slice(0, 4) : txt;
    }
    p += 10 + fsz;
  }
  return out;
}

const INFO_MAP: Record<string, keyof Tags> = { INAM: "title", IART: "artist", IPRD: "album", ITRK: "track", ICRD: "year", IGNR: "genre" };

/** WAV：遍历 RIFF chunk，读 LIST/INFO。 */
async function readWavInfo(file: Blob): Promise<Tags | null> {
  const buf = new Uint8Array(await file.slice(0, Math.min(file.size, 2 * 1024 * 1024)).arrayBuffer());
  if (buf.length < 12 || String.fromCharCode(buf[0], buf[1], buf[2], buf[3]) !== "RIFF" || String.fromCharCode(buf[8], buf[9], buf[10], buf[11]) !== "WAVE") return null;
  const out: Tags = {};
  let p = 12;
  const dv = new DataView(buf.buffer);
  while (p + 8 <= buf.length) {
    const id = String.fromCharCode(buf[p], buf[p + 1], buf[p + 2], buf[p + 3]);
    const sz = dv.getUint32(p + 4, true);
    if (id === "LIST" && p + 12 <= buf.length) {
      let q = p + 12;
      while (q + 8 <= Math.min(buf.length, p + 8 + sz)) {
        const sid = String.fromCharCode(buf[q], buf[q + 1], buf[q + 2], buf[q + 3]);
        const ssz = dv.getUint32(q + 4, true);
        const raw = buf.slice(q + 8, Math.min(buf.length, q + 8 + ssz));
        const key = INFO_MAP[sid];
        if (key) {
          const txt = clean(new TextDecoder("utf-8").decode(raw)) || clean(new TextDecoder("gbk").decode(raw));
          if (txt) out[key] = txt;
        }
        q += 8 + ssz + (ssz % 2);
      }
    }
    p += 8 + sz + (sz % 2);
  }
  return out;
}

export async function readTags(file: Blob, ext: string): Promise<Tags | null> {
  try {
    if (ext === "wav") {
      const wav = await readWavInfo(file);
      return wav && Object.keys(wav).length ? wav : null;
    }
    if (ext === "mp3") return await readId3(file);
  } catch {
    /* 坏标签：返回 null，由 UI 说明“标签读取失败”，不影响音频 */
  }
  return null;
}

export const canWriteTags = (ext: string) => ext === "wav";

/** WAV 标签写回：重建 RIFF，追加/替换 LIST/INFO。先完整生成新 Blob，再交给调用方做安全替换。 */
export async function writeWavTags(file: Blob, tags: Tags): Promise<Blob> {
  const buf = new Uint8Array(await file.arrayBuffer());
  if (buf.length < 12) throw new Error("文件过短");
  const dv = new DataView(buf.buffer);
  // 收集除旧 LIST/INFO 之外的 chunk
  const chunks: { id: string; data: Uint8Array }[] = [];
  let p = 12;
  while (p + 8 <= buf.length) {
    const id = String.fromCharCode(buf[p], buf[p + 1], buf[p + 2], buf[p + 3]);
    const sz = dv.getUint32(p + 4, true);
    const data = buf.slice(p + 8, Math.min(buf.length, p + 8 + sz));
    const isInfo = id === "LIST" && String.fromCharCode(data[0] ?? 0, data[1] ?? 0, data[2] ?? 0, data[3] ?? 0) === "INFO";
    if (!isInfo) chunks.push({ id, data });
    p += 8 + sz + (sz % 2);
  }
  // 生成新的 LIST/INFO
  const enc = new TextEncoder();
  const items: { id: string; text: string }[] = [];
  if (tags.title) items.push({ id: "INAM", text: tags.title });
  if (tags.artist) items.push({ id: "IART", text: tags.artist });
  if (tags.album) items.push({ id: "IPRD", text: tags.album });
  if (tags.track) items.push({ id: "ITRK", text: tags.track });
  if (tags.year) items.push({ id: "ICRD", text: tags.year });
  if (tags.genre) items.push({ id: "IGNR", text: tags.genre });
  let infoSize = 4;
  const parts = items.map((it) => {
    const raw = enc.encode(it.text);
    const pad = raw.length % 2;
    infoSize += 8 + raw.length + pad;
    return { id: it.id, raw, pad };
  });
  const list = new Uint8Array(8 + infoSize);
  const ldv = new DataView(list.buffer);
  const wid = (o: number, s: string) => {
    for (let i = 0; i < 4; i++) list[o + i] = s.charCodeAt(i);
  };
  wid(0, "LIST");
  ldv.setUint32(4, infoSize, true);
  wid(8, "INFO");
  let q = 12;
  for (const it of parts) {
    wid(q, it.id);
    ldv.setUint32(q + 4, it.raw.length, true);
    list.set(it.raw, q + 8);
    q += 8 + it.raw.length + it.pad;
  }
  const total = 12 + chunks.reduce((n, c) => n + 8 + c.data.length + (c.data.length % 2), 0) + list.length;
  const out = new Uint8Array(total);
  const odv = new DataView(out.buffer);
  out.set(buf.subarray(0, 12));
  odv.setUint32(4, total - 8, true);
  let o = 12;
  for (const c of chunks) {
    for (let i = 0; i < 4; i++) out[o + i] = c.id.charCodeAt(i);
    odv.setUint32(o + 4, c.data.length, true);
    out.set(c.data, o + 8);
    o += 8 + c.data.length + (c.data.length % 2);
  }
  out.set(list, o);
  return new Blob([out], { type: "audio/wav" });
}

/** 把标签写回来源里的原文件（仅 WAV）；先校验音频可解码，再替换。 */
export async function writeTagsTo(file: Blob, ext: string, tags: Tags): Promise<Blob> {
  if (ext !== "wav") throw new Error("当前版本只对 WAV 支持写回标签；其它格式只读");
  const next = await writeWavTags(file, tags);
  // 校验：新文件仍需能解码
  const ok = await new Promise<boolean>((resolve) => {
    const a = document.createElement("audio");
    const url = URL.createObjectURL(next);
    const done = (v: boolean) => {
      a.removeEventListener("loadedmetadata", yes);
      a.removeEventListener("error", no);
      URL.revokeObjectURL(url);
      resolve(v);
    };
    const yes = () => done(true);
    const no = () => done(false);
    a.addEventListener("loadedmetadata", yes, { once: true });
    a.addEventListener("error", no, { once: true });
    a.preload = "metadata";
    a.src = url;
    window.setTimeout(() => done(false), 5000);
  });
  if (!ok) throw new Error("写入后音频无法解码，已放弃替换");
  return next;
}
