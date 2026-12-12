export const choices = {
  screenShape: { title: "屏幕形状", options: [{ v: "auto", name: "自动" }, { v: "round", name: "圆形布局" }, { v: "rectangular", name: "矩形布局" }] },
  libraryLayout: { title: "资料库显示", options: [{ v: "list", name: "列表" }, { v: "grid", name: "网格" }] },
  songTapPolicy: { title: "点按歌曲", options: [{ v: "ask", name: "每次询问" }, { v: "insert", name: "插入并播放" }, { v: "replace", name: "替换完整列表并播放" }] },
  rotaryDirection: { title: "旋转方向", options: [{ v: "normal", name: "正常" }, { v: "reversed", name: "反向" }] },
  progressGesture: { title: "进度操作", options: [{ v: "drag", name: "拖动后提交" }, { v: "tap", name: "点按跳转" }] },
  language: { title: "应用语言", options: [{ v: "system", name: "跟随系统" }, { v: "zh", name: "简体中文" }, { v: "en", name: "English" }] },
  nativeBackend: { title: "播放后端", options: [{ v: "media3", name: "Media3 ExoPlayer" }, { v: "system", name: "系统 MediaPlayer" }] },
  processingPath: { title: "音频处理路径", options: [{ v: "chain", name: "受控处理链", sub: "增益、均衡器、声道与保护" }, { v: "direct", name: "直通", sub: "保留处理参数，当前不应用" }] },
  artworkReadPath: { title: "封面读取", options: [{ v: "system", name: "系统缩略图" }, { v: "local", name: "本地提取" }] },
  coverRefreshScope: { title: "刷新封面范围", options: [{ v: "current", name: "当前列表" }, { v: "all", name: "全部已授权曲库" }] },
} as const;

export type PickerKey = keyof typeof choices;
export interface NativeSettings {
  mediaButtons: boolean;
  audioFocus: boolean;
  rotaryEnabled: boolean;
  hasCrown: boolean | null;
  timerSummary: boolean;
  rotaryHaptics: boolean;
  screenShape: string;
  libraryLayout: string;
  songTapPolicy: string;
  rotaryDirection: string;
  progressGesture: string;
  language: string;
  nativeBackend: string;
  processingPath: string;
  artworkReadPath: string;
  coverRefreshScope: string;
  horizontalMargin: number;
  verticalMargin: number;
  scalePercent: number;
  edgeScalingEnabled: boolean;
  dynamicBlurEnabled: boolean;
  queueAfterLyrics: boolean;
}

export const DEFAULT_NATIVE_SETTINGS: NativeSettings = {
  mediaButtons: true, audioFocus: true, rotaryEnabled: true, hasCrown: null, timerSummary: false, rotaryHaptics: false,
  screenShape: "auto", libraryLayout: "list", songTapPolicy: "ask", rotaryDirection: "normal",
  progressGesture: "drag", language: "system", nativeBackend: "media3", processingPath: "chain",
  artworkReadPath: "system", coverRefreshScope: "current", horizontalMargin: 0, verticalMargin: 0, scalePercent: 100,
  edgeScalingEnabled: true,
  dynamicBlurEnabled: true,
  queueAfterLyrics: false,
};
