/**
 * 本地曲目的播放位置与聆听记账。
 * - 位置直接读真实音频元素（暂停/拖动都立即生效），不再假装按墙钟推进；
 * - 聆听秒数按实际前进量累计，暂停、准备、失败都不计；
 * - 达到保存间隔（默认 5 秒）或暂停 / seek / 切歌时写入 IndexedDB，供下次恢复（F-030）。
 */
import { localAudio } from "./audio";
import { local, localStore, noteListening, resetPlayAcc } from "./store";

let lastPos = 0;
let acc = 0;
let dirty = false;
let curKey: string | null = null;
let lastSaveAt = 0;

export const positionDirty = () => dirty;

export function getPosition(dur: number): number {
  const p = localAudio.el.currentTime;
  return Number.isFinite(p) ? Math.min(dur, Math.max(0, p)) : 0;
}

export function savePosition(key: string, pos: number) {
  local.savePlayback(key, pos);
  dirty = false;
}

/** 切换曲目时重置记账（不跨曲累计）。 */
export function resetFor(key: string | null) {
  if (curKey !== key) {
    lastPos = 0;
    acc = 0;
    curKey = key;
    if (key) resetPlayAcc(key);
  }
}

/** 暂停 / seek / 切歌时调用，立刻落盘（F-030 的触发点）。 */
export function flush(key: string | null) {
  if (!key) return;
  const pos = localAudio.el.currentTime || 0;
  savePosition(key, Number.isFinite(pos) ? pos : 0);
  lastSaveAt = Date.now();
}

export function onTimeUpdate(key: string) {
  resetFor(key);
  const p = localAudio.el.currentTime;
  if (!Number.isFinite(p)) return;
  const delta = p - lastPos;
  // 正常前进才累计；跳变（seek）不计入聆听时长
  if (delta > 0 && delta < 1.5) {
    acc += delta;
    if (acc >= 1) {
      noteListening(key, acc);
      acc = 0;
    }
  }
  lastPos = p;
  dirty = true;
  const every = (localStore.settings.saveInterval || 5) * 1000;
  if (Date.now() - lastSaveAt > every) {
    savePosition(key, p);
    lastSaveAt = Date.now();
  }
}
