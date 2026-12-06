# 显式读取播放服务状态

根据 F-072、17 的 LP-15 白名单及 03 的隐私与单后端契约，开发构建的运行中播放服务提供一次显式状态读取。既有帮助诊断只保存有限错误枚举，不能区分当前准备、物理读取槽和真实播放器；本入口不改其持久记录或导出格式。

Debug 和 Diagnostic 构建只接受 `--melox-playback-state` 这一完整参数；正式 Release 和其它参数不输出应用状态。Android 的 `Service.dump(FileDescriptor, PrintWriter, String[])` 由运行中服务的主线程处理，直接读取已有状态和后端标量，不启动服务、任务、来源核验或播放器，不调用父类的其它 dump 输出。

```shell
adb shell dumpsys activity service io.github.onlinemo.meloxwatch.dev/io.github.onlinemo.meloxwatch.playback.ProbePlaybackService --melox-playback-state
```

应用段以 `melox.playback.capture=BEGIN` 和 `COMPLETE` 包围；线程不符或读取异常只返回固定 `WRONG_THREAD` 或 `UNAVAILABLE`。字段值只有固定枚举、数值和布尔值。对象不存在或内核不宜读取时由对应 `available=false` 表达；未知时长保留 `durationKnown=false`、`durationMs=-1`，不当作零时长。字段是在本次读取中观察到的标量；物理 worker 可并行变化，不是事件历史或跨组件事务快照。

| 读取字段 | 直接区分的情况 |
| --- | --- |
| `facade.*` 与 `player.*` | 会话准备投影的 BUFFERING 与真实后端的 IDLE、BUFFERING、READY、错误及实际播放分开。 |
| `backend.actual/issue/usable/switching`、`player.errorCode` | 实际内核、已记录后端失败、切换或原生错误；不靠界面文字推断解码启动。 |
| `service.initializing/initialized/recoveryRequired`、`local.readBlocked`、`timer.initialized/active` | 服务恢复、文件围栏与定时条件分别可见，不把所有暂停归为路由错误。 |
| `queue.failure/storeIssue`、`local.providerBusy` | 队列错误与既有物理读取槽的当前占用分开；占用是一次只读观察，不等待或退休原动作。 |
| `service.command*`、`queue.actionsLocked/operation*/command*` | 活动操作、取消后仍占槽的收尾及待执行命令分开。 |
| `queue.sessionPreparation*/playPreparationActive/applyingWindow/preparedWindowCount` | 明确 Play 是否加入准备、是否已进入后端安装及是否持有已解析窗口。 |
| `output.issue/observationAvailable/actualKnown/expectedKnown/confirmationPending` | 真正输出错误、未知实际输出及待确认分开；确认令牌和设备身份不输出。 |
| `queue.entryCount/windowCount/windowMatchesQueue`、`player.itemCount/currentItemMatchesQueue/positionMs/duration*` | 完整队列、有界窗口、当前项一致性、真实位置与已知时长分开；身份仅作布尔比较。 |

不输出 mediaId、确认令牌、曲名、URI、路径、设备身份、凭据或异常消息；没有自动采集、文件写入、网络请求或新增页面。外层 `dumpsys activity` 是系统运行信息，完整原件仍只保留本地，不能把整个命令输出当作应用白名单数据上传。

平台依据为 [Android Service.dump 文档](https://developer.android.com/reference/android/app/Service#dump(java.io.FileDescriptor,%20java.io.PrintWriter,%20java.lang.String[])) 和 [AOSP android-16.0.0_r1 ActivityThread](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/app/ActivityThread.java)。`DUMP_SERVICE` 经主线程 Handler 调用服务 dump；PrintWriter 的刷新与关闭仍由框架负责。

当前仅准备源码和白名单审查，未执行本地 Android 构建、测试或 lint。后继完整云验和精确 APK 的显式状态读取、正常播放及隐私核验仍待完成；F-072 和其它原 AC 不因此通过。
