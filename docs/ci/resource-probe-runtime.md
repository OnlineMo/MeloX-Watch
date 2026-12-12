# 完整 Debug 测试的资源试探

普通 PR 与 main/contribution push 在同一无秘密 compile runner 内执行完整
`package-test-debug`；两种入口采用相同的三秒 CPU、内存和 cgroup 试探。
试探依据 Actions、事件、精确稳定分支和测试阶段启动，不依据 `CI_UNSIGNED_APK`。
普通 PR 使用临时 Debug 签名；稳定分支编译未签名 APK，稳定证书只在后续独立 runner 使用。
其它事件、候选准备、依赖采集、lint/build 与本地调用不启动试探。

三秒进程期限、完整命名空间及祖先检查、CPU/内存门槛、最多两份 512 MiB Watch heap
和未知条件单 fork 的规则保持。Phone 保持单 fork，原 C1 参数与全部测试范围不变。
只有完整测得有效 CPU 至少 2、有效总内存至少 6 GiB、可用内存至少 3 GiB，
且 worker limit 至少 2，才允许 Watch 使用最多两个 fork；实际未知或不完整时仍为一个。

[run46080624321](https://github.com/OnlineMo/MeloX-Watch/actions/runs/46080624321)/attempt 1
实际启动了试探，结果为 `incomplete/read_unavailable`，因此保持单 fork。
该轮未取得完整有效 CPU、内存和 cgroup 限制，不能从物理内存或逻辑 CPU 数推断
已经满足并行条件。

固定 Linux 源码
[mm/memcontrol.c](https://github.com/torvalds/linux/blob/f4585067150b85e33f60876149a6e742928da75e/mm/memcontrol.c)
中，`memory.current` 与 `memory.max` 均带 `CFTYPE_NOT_ON_ROOT`。
旧试探错误要求根节点的 current 计数，正常 v2 根节点缺少该接口时会报告
`read_unavailable`；本轮日志没有输出原内核路径，不认定已经定位其实际失败节点。

后继仅允许完整可见层级的根节点省略这两个接口；子节点、祖先限制、CPU 集合、
命名空间及迁移检查保持。测试环境同步真实接口形状，补根节点自身、隐藏命名空间、
父级低内存/子级低 CPU 与子节点计数缺失的回归，28 项 Python 测试通过。
这些均为合成环境政策检查，没有采集本地硬件或编译 Android。

真实并行准入、进程用量、完整测试耗时和总预算效果须由后继云端运行证明。
默认阶段 1200 秒、单测试 240 秒、静默 300 秒及签名隔离保持。普通双端 Debug
六任务同图的会话和阶段使用固定 1500 秒上限，见下方冷缓存记录。完整 Android、精确双 APK、设备、性能
与原始 AC 验收独立记录。

main 的 [run46154313125](https://github.com/OnlineMo/MeloX-Watch/actions/runs/46154313125)/attempt 2
记录 Watch 试探为 `not-requested`、单 fork、512 MiB heap，CPU、有效内存及 cgroup
命名空间字段均未测得。本轮两个已启动 C1 worker 分别属于 Phone 和 Watch。
372 份正式 JUnit 的 3277 项 Watch 与 134 项 Phone 测试全部通过，3411 个身份、结果及
完整 start/end 对一致。测试进程自然 exit 0，用时 973.862 秒；lint/build 开始时总预算
仅剩 218.133 秒，随后由 process 原件的 `overall build deadline` 终止。

后继仅扩展同一试探的稳定 push 准入；这些历史时长与单点线程栈不构成提速或完整性能归因。
是否实际准入两个 Watch fork、进程用量、OOM、完整测试与总预算效果仍须后继云端运行验证。
lint/assemble、精确双 APK、设备、原始 AC 与发布验收均未因此通过。

## 六任务同图的冷缓存预算（2026-12-10）

PR #155 的 `48490471302/1` 绑定来源 `329031a0be36236de022e8647ece5b2069feef3b`，
实际 checkout 为 `b48db949bd066e6feb119758e479ecfd144ed517`。日志中 3604 个 Watch
与 157 个 Phone 测试全部结束并成功；随后仍执行 lint 和冷 DEX 转换，1200 秒会话
上限在打包完成前终止进程。该运行整体失败，不能据测试成功合并或输出 APK。

普通无采集、非 lint-first 的 Debug 同图包含两端测试、lint 和 assemble 六根任务。
这条路径使用 1500 秒固定会话及阶段预算，后续输出核验与封存继续消耗原截止时间；
单测试、静默、清理与心跳限制保留。lint-first 仍为 1200 秒，Candidate 与采集仍为
1800 秒，其它阶段继续默认限制。compile job 的 35 分钟外限保持。

边界回归模拟测试结束后的输出核验：超过旧 1200 秒仍可在原预算内继续；达到
1500 秒就拒绝封存，不启动第二个 Gradle 进程。预算修复不作为提速证据，新的完整
云端构建及实际冷缓存耗时继续独立核验。

7 项相关 Python 策略回归通过，包括原图、lint-first、Candidate、采集、默认监控
及两种时限边界。模拟监控在 1201 秒可完成，在原 1500 秒截止处停止并核对所属
进程退休回执；没有运行本地 Android 构建或测试。

## 普通 Debug 同图的 lint 失败前驱

普通六根任务和同一 Gradle 进程保持，依赖图在原闭包上分为 lint、完整 Test 和 APK 组装。
添加边之前取得两端 lint/Test/assemble 的实际闭包 L/T/A；T−L 等待两端 lint roots，
A−(L∪T) 等待两端完整 Test roots，共享输入继续只由原依赖决定。
lint 闭包包含任何 Test 或应用 APK package/assemble 时直接拒绝，不通过排序或第二个进程绕开。
原 lint 闭包不能到达 T−L，原 Test 闭包不能到达 A−(L∪T)，因此这些分层依赖不引入反向环。

lint 失败时两端 Test-only 与 APK 组装均不启动；lint 成功后仍要求两端完整、无过滤、
非缓存的 JUnit4 Test 与本 run 原 TestResult。两端测试间保持独立，原 --continue 收集独立失败，
任一 Test 失败阻止 APK 组装；原六根存在/启用、阶段回执、输出哈希及签名隔离不变。
1500 秒同图期限、300 秒静默、240 秒单测试、2 秒清理和30 秒心跳保持；
Candidate、显式 lint-first、采集及其它模式不接入该分层。

既有 Python stage 回归扩展早期 lint 失败无 Test 证明/无 APK 的边界及 Candidate flag 排除，
本批相关 50 项 Python 政策检查已通过，它们只模拟 Gradle 边界，不能验证真实 Groovy 调度。
未新增镜像闭包测试，未运行本地 Android 测试或构建；
真实 AGP 图、失败阻断与节省时间须由后继精确云端运行单独证明。
