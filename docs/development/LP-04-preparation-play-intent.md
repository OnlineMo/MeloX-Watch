# 准备中的播放意图与取消

根据 F-022、LP-04 和04的状态与取消契约，播放意图与实际发声分别读取。明确
Play、替换、选曲、插入后播和明确 seek-and-play 在原 action 已取得准入并绑定
实际 currentOperation/intentRevision 后，用一份有界记录表达当前受理意图。
该记录先于队列暂存和资源预检建立，不等到后端安装才提供普通 Pause。普通
Prepare、初始化、暂停恢复、后台或重连的默认入口不提供这份意图，也不增加
焦点申请、播放器、协议命令或持久状态。

原 SessionFacade 的标准 playWhenReady 读取真实后端值或仍有效的受理准备意图。
URI 尚未解析的在线暂停参考同样使用这份标准投影，保持原元数据和位置；有
准备意图时呈现 BUFFERING，没有时仍为 IDLE/暂停。非空后端时间线在物理后端
尚未发声的准备窗口也呈现 BUFFERING，不能由旧 READY 推出正在发声。候选
暂存期间确实仍发声的旧源保留真实 isPlaying，原提交/交接暂停规则不变。
实际输出仍由原资源核验、睡眠门、前台与焦点许可控制。

Controller 标准事件进入 ProbePlaybackState，主按钮在实际意图存在时保留普通
Pause。原 action 的 finally 覆盖完整暂存、预检和安装；嵌套窗口只借用已有记录，
不能退休创建者的投影。晚到 finally 只清理自己创建的那份记录，不能清掉后来
受理的 Job。Pause、睡眠暂停和 detach 仍先废原 intent、取消原 Job，再由原
物理退休路径收尾；不合作 provider 没有退出时不释放其操作槽。原恢复、权限、
完整队列、三项窗口和异常规则保持。尺寸、布局、触区、间距与图标系统不改。

新增两个真实 Media3、MediaSession/Controller、native Room 和原 WAVE/PCM 链
回归定义。首次明确 Play 在原 resolveEntry 资源预检入口由单次五秒 gate 等待，
尚未发布队列、安装媒体或产生 PCM，原 Session player 与 Controller 同时表达
PWP；普通 Controller Pause 撤销该意图，原实际 action 在 gate 退出前仍占槽。
退出后核对未发布队列保留，再一次新明确 Play 经原 WAVE 链正常完成。该 gate
控制已有预检端口的时序，不声称完成系统 provider 的物理取消测试。

另一个回归在真实 DataSource.open 完成后控制五秒 gate，直接核对 Session 与
Controller PWP 为真、物理 ExoPlayer 暂停且 isPlaying 为假；Controller 本地预测
不能替代 Session 投影。普通 Pause 后两端意图撤去，source 退出、普通 Prepare
仍暂停，再一次明确 Play 正常推进。两种 gate 都先释放，未进入不等不存在的
exit；已进入经原 Main pump 等真实 callback 出口及 action 退休，完成 Media3
release、coordinator.close 后再关闭 Room。原 PCM 正文、断言/helper和既有 WAVE
尾停重播定义保持。AudioTrack 为受控输出，不能代替设备声音。

自有 FLAC 的正常验证仍绑定精确后继 APK：记录 source、run/attempt、artifact、
包/证书及文件哈希，在本地 Files 仅选择已生成的受控文件，保持临时授权范围。
正常 Play preview 应到自然尾停，再一次主 Play 重播同一项；实际准备/缓冲时
普通 Pause 后不应迟到发声，再一次明确 Play 应恢复。持续 BUFFERING 时分别
记录标准意图、实际状态和错误码，不能凭按钮或 buffered position 认定来源或
MediaCodec 失败阶段。原地址、URI、曲名和日志只留本地。

目前只有本地源码和回归定义，未构建或运行；旧提案与后继修改字节分别保留。
此项不追认为既有 FLAC 重播停滞的根因修复，不完成 F-022/055 原 AC、128项
范围、256项验收或候选批准，后继整体独审及实际云端/设备验证继续待验。
