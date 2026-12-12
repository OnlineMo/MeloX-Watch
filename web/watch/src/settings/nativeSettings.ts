import { player, useStore } from "../store/store";
import { useLocal } from "../local/store";
import { DEFAULT_NATIVE_SETTINGS, type NativeSettings } from "./nativeSettingsSpec";
export { choices, DEFAULT_NATIVE_SETTINGS } from "./nativeSettingsSpec";
export type { PickerKey, NativeSettings } from "./nativeSettingsSpec";

/** Existing production preferences remain authoritative, including explicit disabled choices. */
export function useNativeSettings() {
  const settings = useStore((state) => state.settings);
  const processingPath = useLocal((state) => state.state.settings.backend);
  return { ...settings, processingPath };
}
export function announce(text: string) {
  window.dispatchEvent(new CustomEvent("mx-local-toast", { detail: { id: Date.now(), text } }));
}
export function setNativeSetting<K extends keyof NativeSettings>(key: K, value: NativeSettings[K]) {
  if (key === "hasCrown") {
    if (!player.setCrownPresence(value as boolean | null)) announce("无法保存表冠设置，请重试。");
    return;
  }
  player.setSetting(key, value);
  if (key === "processingPath") player.setLocal("backend", value as "chain" | "direct");
}
export function resetNativeSettings() {
  for (const key of Object.keys(DEFAULT_NATIVE_SETTINGS) as (keyof NativeSettings)[])
    setNativeSetting(key, DEFAULT_NATIVE_SETTINGS[key]);
  player.setLocal("backend", "chain");
  player.setLocal("speed", 1);
}
