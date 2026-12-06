import type { TimedLine, Token } from "../data/lyrics";

/** 逐字增强 LRC：<mm:ss.xx> 标记真实字时间；纯时间行只有行时间（lineOnly）。 */
export interface ParsedLyrics {
  lines: TimedLine[];
  lineOnly: boolean;
  endTime: number;
  badTimes: number;
}

const RE_LINE = /^\[(\d{1,3}):(\d{1,2}(?:\.\d{1,3})?)\](.*)$/;
const RE_WORD = /<(\d{1,3}):(\d{1,2}(?:\.\d{1,3})?)>/g;

const toSec = (m: string, s: string) => Number(m) * 60 + Number(s);

/**
 * 解析 LRC：
 * - 支持一行多个时间标签（展开为多行，如重复副歌）
 * - 支持 <mm:ss.xx> 逐字增强时间
 * - 非法时间跳过并计数（不阻断音频）
 * - 空行忽略；`[ti:]` 等元数据忽略
 */
export function parseLrc(text: string): ParsedLyrics {
  const raw = text.replace(/\r\n?/g, "\n").split("\n");
  type Row = { start: number; body: string; order: number };
  const rows: Row[] = [];
  let bad = 0;
  let order = 0;
  for (const line of raw) {
    const t = line.trim();
    if (!t) continue;
    // 收集行首的所有时间标签
    const times: number[] = [];
    let rest = t;
    for (;;) {
      const m = RE_LINE.exec(rest);
      if (!m) break;
      const sec = toSec(m[1], m[2]);
      if (!Number.isFinite(sec) || sec < 0) bad++;
      else times.push(sec);
      rest = m[3] ?? "";
    }
    if (!times.length) continue; // [ti:] 等元数据或纯文本：忽略
    for (const s of times) rows.push({ start: s, body: rest.trim(), order: order++ });
  }
  rows.sort((a, b) => a.start - b.start || a.order - b.order);

  let anyWord = false;
  const parsed: { start: number; end: number; tokens: Token[]; trans?: string }[] = [];
  for (let i = 0; i < rows.length; i++) {
    const end = rows[i + 1] ? rows[i + 1].start : rows[i].start + 8;
    let body = rows[i].body;
    let trans: string | undefined;
    const slash = body.indexOf(" // ");
    if (slash >= 0) {
      trans = body.slice(slash + 4).trim() || undefined;
      body = body.slice(0, slash).trim();
    }
    const tokens: Token[] = [];
    if (body.includes("<")) {
      anyWord = true;
      RE_WORD.lastIndex = 0;
      const marks: { at: number; i: number }[] = [];
      let m: RegExpExecArray | null;
      while ((m = RE_WORD.exec(body))) marks.push({ at: toSec(m[1], m[2]), i: m.index });
      for (let k = 0; k < marks.length; k++) {
        const tagEnd = body.indexOf(">", marks[k].i) + 1;
        const nextStart = marks[k + 1] ? marks[k + 1].i : body.length;
        const chunk = body.slice(tagEnd, nextStart);
        if (!chunk) continue;
        const st = Math.max(rows[i].start, marks[k].at);
        const en = marks[k + 1] ? Math.max(st + 0.05, marks[k + 1].at) : Math.max(st + 0.05, end);
        tokens.push({ text: chunk, s: st, e: en });
      }
      if (!tokens.length) {
        tokens.push({ text: body.replace(RE_WORD, ""), s: rows[i].start, e: Math.max(rows[i].start + 0.3, end) });
        anyWord = false;
      }
    } else {
      // 纯时间行：按字符比例切分，仅用于排版（lineOnly 时只按整行进度高亮）
      const chars = Array.from(body.replace(/\s+/g, " ").trim());
      const dur = Math.max(0.4, end - rows[i].start);
      let acc = 0;
      const total = Math.max(1, chars.length);
      for (let j = 0; j < chars.length; j++) {
        const st = rows[i].start + (acc / total) * dur;
        acc += 1;
        tokens.push({ text: chars[j], s: st, e: rows[i].start + (acc / total) * dur });
      }
      if (!tokens.length) tokens.push({ text: "…", s: rows[i].start, e: rows[i].start + dur });
    }
    parsed.push({ start: rows[i].start, end, tokens, trans });
  }

  // 逐字容差：标记时间若在行时间之前，钳制到行首
  for (const ln of parsed) {
    for (const tk of ln.tokens) {
      if (tk.s < ln.start) tk.s = ln.start;
      if (tk.e <= tk.s) tk.e = tk.s + 0.05;
    }
  }
  const last = parsed.length ? parsed[parsed.length - 1] : null;
  const endTime = last ? last.start + Math.max(6, last.end - last.start) : 0;
  const lines: TimedLine[] = parsed.map((p) => ({ start: p.start, end: Math.min(p.end, last ? endTime : p.end), tokens: p.tokens, trans: p.trans }));
  return { lines, lineOnly: !anyWord, endTime, badTimes: bad };
}

