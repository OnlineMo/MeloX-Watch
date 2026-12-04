# LP-10 同父目录 LRC 可选删除源码记录

2026-12-05。本轮从 `db146373c100ab5019d70de01bef0b81928febd4` 后继实现单曲原件删除中的可选旁置 LRC 删除。范围与原 F-053/F-075 及 AC 仍以 21、17、05 为准；匿名来源报告和冻结需求不变。本记录不完成 LP-10、设备或发布门槛。

| 状态 | 本轮证据 |
| --- | --- |
| 实现 | 旁置候选、独立日志阶段、真实 SAF 删除、More 内确认及结果源码已写；等待组合与云端验证 |
| 源码复核 | 独立只读复核发现的实际读取预算、改 DocID 恢复及成功响应误报边界均已修复并终读；没有剩余静态阻断 |
| 回归定义 | 四项真实当前 `MeloXDatabase`、native SQLite journal、Files-backed provider/FD 定义已写，NOT_RUN |
| 文本检查 | 126 XML、15双语键及格式、资源引用、重复 import、UTF-8/LF 和空白检查通过；不作为 Android 验证 |
| 云端编译、测试、lint、APK | NOT_RUN；没有本地替代构建或 APK |
| 设备、权限、性能、圆/方视觉 | NOT_RUN；需绑定精确云 APK、source/build SHA、run/attempt/artifact/hash 与匿名实际能力 |
| 候选、签名、发布批准 | 未推进 |

LRC 默认保留。单曲删除预览只有在外部原件的实际授权 TREE 父目录完成唯一枚举和证明时提供勾选；复用现有歌词查找的 4096 条加 EOF 探测预算，名称采用 NFC 与 ROOT 小写匹配，歧义或不完整目录不选附属项。DOCUMENT、MediaStore 和应用副本不从音频 URI 推导父目录权限。候选自身无法完整证明可删时，重新证明音频原身份与 TREE 授权后继续仅音频预览；TREE 撤权或音频变化仍拒绝。

候选冻结 source spec、grant、grant ID、auth epoch、父对象、提供方 DocID/URI、实际名称、regular/seekable FD、native dev/inode/ctime、完整字节数与 SHA-256。冻结与执行前完整复核同父目录唯一名称；预览后新增大小写/NFC 歧义也拒绝，不能继承旧确认。LRC 字节上限沿现有 1 MiB 输入预算，逐次读取最多预算加一个 EOF 探测字节；打开后增长不能绕过上限。托管歌词 provider、其他原件或副本不进入附属删除范围。

新 offer 命令与附属 artifacts 独立使用 schema 3。默认旧命令及无附属 artifacts 保留 schema 1/2 编码；原预览 hash 路径不变。新预览 hash 绑定确切候选，首次勾选与 CONFIRMED 在同一 journal 事务提交。候选与保存的选择此后不可替换；重试必须再次接受原选择，未勾选的 LRC 后续变动不会阻断确切音频删除。

音频仍沿既有实体阶段执行与库/完整持久队列协调。只有 `INDEX_RECONCILED` 且音频 `originalDeleted=true` 后才处理附属项；附属 `PENDING/DELETE_STARTED/DELETED/FAILED/NEEDS_OBSERVATION` 单独持久化并统计。附属失败保留音频完成结果和原候选，操作显示部分完成或待观察；重试跳过音频检查、影响重冻与音频删除，只验证和删除保存的 LRC。

恢复只观察已保存 DELETE_STARTED 的附属操作，不执行未开始的 LRC。原 DocID 缺失后，还在同父目录内有界观察冻结 native 身份；同 inode 被改名/改 ID 时保持待观察，不把新 URI 授予删除。原父目录仍有冻结 DocID 时完整重证，替换对象或撤权保持错误结果，不能按新同名文件补删。

确认与结果保留在原 More 表面，沿用曲目、导航和 More 的保存/滚动状态。行内预览显示实际音频及 LRC 名称、大小、默认关闭的勾选、完整影响与停播确认，执行中禁止无关曲目动作；结果分别显示音频与歌词状态和对应错误。音频已删除后的确认显示仅重试冻结 LRC 的实际名称、一个待删 LRC 及音频完成说明。独立文件管理与批量流程仍保留各自入口。

`FileRelatedLyricsDeletionTest` 只有以下四项回归定义，均尚未执行：

1. 唯一候选明确勾选后实际删除音频与冻结 LRC，外部调用时验证持久选择及 DELETE_STARTED，分别核结果并保留其他副本。
2. 默认保留遇到预览后 LRC 变化仍仅删除音频，同时核旧 command/artifacts schema 1/2 编码字节。
3. NFC/大小写歧义不提供候选；预览后新增歧义、撤权或相同 DocID、相同字节但新 inode 均拒绝勾选删除。
4. 音频成功后的未开始/已开始附属失败，真实 journal 重开后恢复只观察，明确重试只删原冻结 LRC，音频删除计数不增加。

云端和设备后续需额外覆盖大目录/增长文件、provider 改名后的观察、父目录权限变化、托管歌词保留、圆/方及大字确认交互。源码有界性和定义不是测量值或正常路径通过证据。未新增 Room 表、构建依赖、workflow/actions 或发布准备状态。
