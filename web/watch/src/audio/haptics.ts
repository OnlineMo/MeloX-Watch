import { getState } from "../store/store";
import { engine } from "./engine";

export type HapticKind = "tick" | "click" | "success";

/**
 * 模拟 Taptic Engine：支持的设备上触发振动，并播放一个很轻的“嗒”声。
 * 受“触感反馈”设置控制；静音 / 剧院模式下只振动不出声。
 */
export function haptic(kind: HapticKind = "click") {
  const s = getState().settings;
  if (!s.haptics) return;
  try {
    navigator.vibrate?.(kind === "tick" ? 2 : kind === "click" ? 7 : [8, 50, 12]);
  } catch {
    /* unsupported */
  }
  if (s.sound && !s.theater) engine.tap(kind === "tick" ? 0.45 : kind === "click" ? 0.8 : 1);
}
