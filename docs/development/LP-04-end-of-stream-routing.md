# 曲末排空与输出安全

根据 F-022/F-035、LP-04/05 与唯一播放服务契约，Media3 曲末排空和真实输出故障分别处理。固定 Media3 1.8.0 的 `DefaultAudioSink.playToEndOfStream()` 可在待播放数据尚未排空时调用 `AudioTrack.stop()`；此时 `Player.isPlaying` 可能仍为真。正常 STOPPED 状态不提供当前输出设备，不能将其直接当作正在播放时的路由丢失。

`RoutingAudioSink` 在委托 EOS 前标记当前已注册轨道票据。仅该票据仍属当前后端、播放/渲染门有效且原生查询重新确认 initialized/STOPPED 时，安全观察才标记排尾。排尾的实际设备身份和 actual-known 均为空；已持续核验的预期输出只保留警戒，不生成新的发声许可。恢复 PLAYING 后路由仍未知、原生查询或监听失败、设备表失效及 noisy 事件仍进入原暂停与确认路径。

新 buffer、play、pause、配置、flush/reset/release、来源替换及后端租约退役撤销 EOS 票据。服务在读取 Player 状态后消费同一份设备/故障/排尾观察。同票据查询稍后返回故障时，先保存未报告故障再处理查询代次；较新的成功读不能吞掉该故障，旧来源和旧租约的返回仍退役。

三项必要回归通过已有 sink、安全 owner 和公开原生查询测试夹具覆盖待排空数据、正常 STOPPED 后恢复 PLAYING/null、原生/设备故障，以及新来源和生命周期撤销；其中确定性重入查询覆盖成功排尾读后同票据旧查询抛错。不新增播放器、持久诊断或网络请求。

系统 MediaPlayer 另有回调窗口：AOSP `android-12.1.0_r1` 的 `NuPlayerDriver.cpp` 在发出完成事件前置为 PAUSED/atEOS，Java `MediaPlayer.java` 再把事件排到主线程；适配器此时仍可公开 READY/playWhenReady。API28 路由源在同一读取内两次成功确认当前原生实例未播放，才返回独立 inactive 事实；设备身份仍为空。该事实经原租约、来源、票据和查询代次围栏，仅过滤输出安全门的 playing，不改公开状态、发声意图或猜测自然结束。原生重新播放、未知路由、查询/监听故障、设备表失效及 noisy 不获此豁免。默认源不提供 inactive，Media3 EOS 路径不变。

inactive 期间保留既有输出警戒，actual-known 为假；普通暂停仍按原路径解除警戒。新增两项系统回归保留真实适配器的 READY/原生 inactive 窗口及随后完成回调，并检查 PLAYING/null、查询抛错、读取期间再活跃、inactive 后再活跃和来源替换不能借 inactive 通过安全门。受控回调不等于真实设备验收。

Media3 源码与独立静态审阅已完成；新增系统修正的独立审阅、完整双端云验及新精确 APK 的正常播放、普通 Pause、曲末与后继来源观察继续待执行。先前虚拟机的 29704/30000ms 暂停记录缺少原生 EOS 事件顺序，仍不作为已证根因；本改动不授予原始 AC、声音、长播、真机或发行验收。
