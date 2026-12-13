# F-074 封面刷新范围持久化

2026-12-13：补齐 F-074 与 F-091 的范围选择存储，并接入 F-068/069 的显式备份。实现状态与云端、设备验收分开；本批未执行本地 Gradle、Kotlin/Java 或 Android 编译测试。

`CoverRefreshScope.CURRENT/ALL` 使用现有 model 类型。`UserPreferences` 与草稿新增 `coverRefreshScope`，本机 schema 升至 10；schema 1–9 没有持久字段，读取回到 `CURRENT` 并保留原文件与 revision。明确保存才经现有 DataStore revision CAS 迁移。schema 9 的本机表冠声明继续保留；schema 10 缺项、错误类型和未知枚举仅恢复该字段为 `CURRENT`，并进入现有恢复提示。确认重置返回默认范围，取消与重复保存遵守原事务规则。

封面设置页通过既有偏好 owner 保存选择，单次保存完成前不接下一次范围修改或准备。可见页观察现有 StateFlow，离页取消观察与待完成范围任务；不新建存储实例或在进页时另读磁盘。新 ViewModel 和旧 SavedStateHandle 都以本机偏好为准。准备入口直接冻结已确认的偏好范围，避免冷启动投影尚未到达时错误使用默认 `CURRENT`。一般偏好编辑保存沿同一 revision 保留专属页面的范围，恢复草稿不会把 `ALL` 清回默认。

备份 `player` 记录的旧无版本字段形状继续表示 `CURRENT`，保留旧归档及 journal 的内容比较；`ALL` 使用 `playerVersion=2` 与 `coverRefreshScope`。缺少扩展字段、错误类型、未知范围或未知版本拒绝恢复；中性 `CURRENT` 的 v2 记录拒绝，确保规范编码仍使用旧形状。原备份 bridge 的 CAS、幂等恢复、回滚和本机表冠保留继续生效。准备视图、确认、进度、刷新任务及授权能力不进入偏好或备份；恢复选择不自动执行刷新、联网或播放。

后继云验 `49080354881/1` 在1063秒完成3795项原工程案例，唯一失败为schema7完整字段的无变化保存形状。schema7–9的规范键集合继续采用对应历史字段，重复保存保留原字节和revision；实际修改才写入schema10。schema7夹具移除尚未存在的范围字段，并在schema9真实文件回归中补无变化保存及原字节断言。原报告ZIP只收一次，SHA256为 `b2d1a100bf2f7e2af4ba53c2449b0083fbf3c87a65904d20302e5d5226bea364`；本轮未生成新APK，修复须由后继源码云验确认。

现有回归方法已扩展真实偏好文件重开、schema 9 迁移及表冠保留、重复写/冲突/取消重置、损坏范围字段、ALL 备份往返、旧 CURRENT 字节形状、扩展拒绝、真实 native owner 恢复/旧 journal 回滚，以及新 ViewModel 的范围读取和重置投影。未新增测试方法。静态检查与只读源码复查已完成；这些回归定义尚未取得本批云端执行结果，精确 APK 与物理设备验收未完成，不提高 F-074/F-091 或原 AC 的通过状态。
