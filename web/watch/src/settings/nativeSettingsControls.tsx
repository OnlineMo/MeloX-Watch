import { useState } from "react";
import { haptic } from "../audio/haptics";
import { Foot, Page, Row, Sec, SliderRow, ToggleRow, useWatch } from "../components/ui";
import { useStore } from "../store/store";
import { announce, choices, resetNativeSettings, setNativeSetting, useNativeSettings, type PickerKey } from "./nativeSettings";

export function NativePickerRow({ id, disabled = false }: { id: PickerKey; disabled?: boolean }) {
  const { nav } = useWatch();
  const settings = useNativeSettings();
  const picker = choices[id];
  return <Row title={picker.title} sub={picker.options.find((o) => o.v === settings[id])?.name}
    chevron disabled={disabled} dim={disabled} onClick={() => nav.push({ name: "picker", id: "native:" + id })} />;
}

export function NativePickerPage({ id }: { id: string }) {
  const { nav } = useWatch();
  const settings = useNativeSettings();
  if (!(id in choices)) return <Page title="设置"><Foot>此选项暂不可用。</Foot></Page>;
  const key = id as PickerKey;
  const picker = choices[key];
  return <Page title={picker.title}>{picker.options.map((option) => <Row key={option.v} title={option.name}
    sub={"sub" in option ? option.sub : undefined} check={settings[key] === option.v} role="radio" checked={settings[key] === option.v}
    onClick={() => {
      haptic("click");
      setNativeSetting(key, option.v);
      window.setTimeout(nav.pop, 180);
    }} />)}</Page>;
}

export function PlaybackNativeSettings() {
  const settings = useNativeSettings();
  const sleepAt = useStore((s) => s.sleepAt);
  return <><Sec>系统播放控制</Sec>
    <ToggleRow title="响应媒体键" on={settings.mediaButtons} onChange={(v) => setNativeSetting("mediaButtons", v)} />
    <ToggleRow title="管理音频焦点" on={settings.audioFocus} onChange={(v) => setNativeSetting("audioFocus", v)} />
    <NativePickerRow id="songTapPolicy" />
    <ToggleRow title="显示定时摘要" on={settings.timerSummary} onChange={(v) => setNativeSetting("timerSummary", v)} />
    {settings.timerSummary && <Row title="定时器" value={sleepAt ? "已设置" : "未设置"} />}
  </>;
}

export function RotaryNativeSettings() {
  const settings = useNativeSettings();
  return <><ToggleRow title="手表有表冠" on={settings.hasCrown === true} onChange={(v) => setNativeSetting("hasCrown", v)} />
    <ToggleRow title="启用表冠控制" on={settings.rotaryEnabled} onChange={(v) => setNativeSetting("rotaryEnabled", v)} />
    <NativePickerRow id="rotaryDirection" disabled={!settings.rotaryEnabled} />
    <ToggleRow title="表冠触感" on={settings.rotaryHaptics} disabled={!settings.rotaryEnabled}
      onChange={(v) => setNativeSetting("rotaryHaptics", v)} />
  </>;
}

export function LayoutNativeSettings() {
  const settings = useNativeSettings();
  return <><Sec>应用界面</Sec>
    <NativePickerRow id="screenShape" />
    <SliderRow label="整个应用界面缩放" text={`${settings.scalePercent}%`} value={settings.scalePercent} min={85} max={120} step={5}
      onChange={(v) => setNativeSetting("scalePercent", v)} />
    <ToggleRow title="边缘缩小" on={settings.edgeScalingEnabled}
      onChange={(v) => setNativeSetting("edgeScalingEnabled", v)} />
    <SliderRow label="水平边距" text={`${settings.horizontalMargin} dp`} value={settings.horizontalMargin} min={0} max={24} step={2}
      onChange={(v) => setNativeSetting("horizontalMargin", v)} />
    <SliderRow label="垂直边距" text={`${settings.verticalMargin} dp`} value={settings.verticalMargin} min={0} max={24} step={2}
      onChange={(v) => setNativeSetting("verticalMargin", v)} />
    <NativePickerRow id="language" />
  </>;
}

export function LibraryNativeSettings() {
  const settings = useNativeSettings();
  const [confirm, setConfirm] = useState(false);
  return <><Sec>显示与封面</Sec>
    <NativePickerRow id="libraryLayout" />
    <NativePickerRow id="artworkReadPath" />
    <NativePickerRow id="coverRefreshScope" />
    <Row icon="album" title={confirm ? "确认刷新封面？" : "刷新封面"}
      sub={settings.coverRefreshScope === "all" ? "全部已授权曲库" : "当前列表"}
      onClick={() => { if (!confirm) return setConfirm(true); setConfirm(false); announce("刷新范围已确认"); }} />
    {confirm && <Row title="取消" onClick={() => setConfirm(false)} />}
  </>;
}

export function ResetNativeSettings() {
  const [confirm, setConfirm] = useState(false);
  return <><Sec>设置</Sec>
    <Row icon="gear" title={confirm ? "确认恢复设置默认值？" : "恢复设置默认值"}
      sub={confirm ? "仅恢复这次补全的设置，不清空音乐、歌单与队列" : undefined}
      accent={confirm} onClick={() => { if (!confirm) return setConfirm(true); resetNativeSettings(); setConfirm(false); announce("设置已恢复默认值"); }} />
    {confirm && <Row title="取消" onClick={() => setConfirm(false)} />}
  </>;
}
