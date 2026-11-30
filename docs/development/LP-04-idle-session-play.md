# IDLE 会话播放与普通准备

根据 F-022、F-032/033、LP-04/05 的单会话与恢复暂停契约，标准 Play 的明确
意图不能被同一次请求先启动的 Prepare 消耗。固定 Media3 1.8.0 的
`MediaControllerImplBase.play` 发送 play 请求，`MediaSessionStub` 经命令准入
调用 `MediaSessionImpl.handleMediaControllerPlayRequest`；已有当前项时进入
`Util.handlePlayButtonAction`。IDLE 且 PREPARE 可用时先调用 Prepare，之后
再调用 Play。`PlayerWrapper` 只做线程校验并转发到原 QueueSessionPlayer。

此前普通 Prepare 启动 explicitPlay=false 的真实 action 后，紧接着的 Play
在 preparing 分支直接返回。这是源码确认的 Stop→一次标准 Play 窗口；没有
据此认定既有 FLAC 停滞、设备解码或云端失败的根因。

普通 Session Prepare 在原 action 已取得准入及 Job/token 后、第一份 Room
读取之前，绑定已加载窗口的 generation/queueRevision/currentEntry、完整
sameSource（含 location 的 contentRevision）及 backend generation。只有
同一仍活动 owner、同一 intent 和窗口上的明确 Play 可以加入这份记录，并
创建原 PlayPreparation 标准投影。记录不持久化、不另建播放器或 Job，也
不增加焦点许可或前台授权。

在读库期间到达的 Play 由原 prepare action 的显式安装路径执行；已进入实际
暂停 prepare 时到达的 Play，在原 READY/seek/资源核验完成后经原滚动流恢复
及 authorizePlay 执行。尾部重播仍选择同一实例并重置其合法一轮。在线暂停
参考仍先保持普通恢复，只有这份明确请求才能接入原在线解析与播放路径。

普通 Prepare 没有明确请求时始终暂停。初始化、后端/进程恢复、替换和其它
actions 不创建这份 Session Prepare 记录，不能因 preparing 状态而自动升级。
Pause/睡眠/切换/关闭仍通过原 intent 与 Job 撤销；资源未合作退出时不另开
操作槽。finally 只退休自己创建的记录和投影，不清理后来 owner 的意图。

新增两个真实 MediaSession/Controller、native Room 和 WAVE/PCM 回归定义：

- 实际播放后执行标准 Stop，再调用一次 Controller Play；在真实 open gate
  核对服务投影和物理暂停，出口后同一项从保存位置继续且只申请一次播放。
- 普通 Prepare 保持暂停；原 open 期间的明确 Play 可以加入原任务，普通
  Pause 在出口前撤销它。出口后普通 Prepare 仍暂停，再一次明确 Play 才恢复。

原队列身份、revision、唯一 Session、实际 sink 错误与 PCM 输入分别核对。
五秒 gate 只控制已有 DataSource.open 的时序；出口先释放 gate，再完成原
Media3 与协调器/Room 清理。AudioTrack 是受控输出，不授设备声音信用。
全部原测试定义、PCM helper、默认暂停及既有 ENDED 重播回归保留。

目前只有独立本地源码提案和回归定义，未构建或执行。原件及后像分别绑定，
仍待整体独立审阅、精确云端 APK 与设备验证。F-022/032/033/055 原 AC、全部
128 项/256 AC、候选及最终验收均不因此完成。布局、字体、触区与视觉定稿
不属于此项。
