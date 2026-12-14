# TEST-PREVIEW-02：ARM Release 预览

根据2026-12-13的交付安排，下一份公开预览使用优化的 Release 构建，包名为 `io.github.onlinemo.meloxwatch`，关闭调试标记，采用固定 Release 证书。交付目标为2026-12-14，真实手表测试安排在预览交付后，修复反馈后再准备第一正式版本。

仅提供 `arm64-v8a` 与 `armeabi-v7a` 两种手表 APK，不提供 x86 或通用 Release APK。两包来自同一冻结源码、版本快照及证书，分别验证归档、清单、实际原生库、签名前后字节关系和签名。手机伴侣 APK 不公开。Debug 的 `.dev` 包、证书与虚拟机测试路径保持独立；安装说明区分包身份，签名不匹配不作为卸载或清数据的许可。

新预览采用递增标签 `preview-0.0.2`，保留 `preview-0.0.1` 的原 tag、固定 Debug 附件和历史来源。新预览公开 `MeloX-Watch-arm64-v8a.apk` 与 `MeloX-Watch-armeabi-v7a.apk`，发布正文提供清楚的架构选择、Web 预览、来源及校验信息；后继预览递增版本并保留既有字节。首次版本号为 `0.0.2`，快照代码沿既有完整计数及历史最高代码规则产生。

编译与单次完整 Debug 回归不持有签名秘密或仓库写权限。两 ARM 的优化构建复用同一份原始完整 Debug 证据；隔离新 runner 只验证和签名，不运行应用构建脚本。发布仅持短期 `GITHUB_TOKEN contents:write`，复核当前 main、所有者、精确原件、保护及新预览授权后发布相同 APK，写请求不自动重试。工作流增改继续通过 Actions Issue 由所有者维护，不进入 PR。

只读调用者的 REST tag ruleset 缺少 `bypass_actors` 时，仅可用固定 `OnlineMo/MeloX-Watch` 的 GraphQL `ruleset(databaseId: Int!)`、实际匹配的正整数 `databaseId` 和严格整数 `bypassActors.totalCount == 0` 证明空列表；布尔值不算整数。仓库或规则 ID 不匹配、字段缺失、错误或非零计数仍拒绝，已返回的完整列表继续原保护校验。查询只使用已选只读凭据，不提高 App 权限、不切换凭据、不请求 actor 节点；所有者本地查询与实际 App 云端读取分别记录。

Debug 原件的 `source_sha`、`build_sha`、run、attempt、artifact 和 TestResult/JUnit binding 始终保留原始生产身份；`release_source_sha` 单独绑定冻结的 Release main。仅当原始 Debug source 是 Release source 的祖先，且两者之间每个提交的每条父边只修改 `.ci/preview/release_debug_evidence.py`、`release_build.py`、`release_publish.py`、`release_workflow_policy.py`、`release_protection_client.py`、两个独立预览策略测试、工作流提案文本、本记录、`docs/13-仓库状态.md` 或下述独立 Release 工作流的精确路径时，才复用原件。完整历史、每条父边的原始 NUL 路径、提交清单和确定性 SHA256 形成可从 Git 对象重算的等价证明；最多256个提交、512条父边，超过范围须另取完整 Debug 证据。其他真实 workflows/actions、Android、版本、工具链、构建与签名工具、上游锁及许可证等任何其他路径的修改均拒绝，包括先改后恢复和合并旁支。严格输入哈希仍须等于原始 Debug 清单并对应原始与当前 Git 字节；四个成功 job、签名前后 APK、完整归档、证书、ABI 和许可证校验均保留。该复用仅适用于此预览，不改变正式候选链，也不将原始 Debug APK 描述为当前 main 的新构建。

唯一工作流例外是 `.github/workflows/release-preview.yml`，仍由既有 Actions Issue 路径维护。原始与当前 `source_input_hashes` 的完整键集必须一致，只有这一个实际键的值可以改变；原始、当前及当前提案对应的三份完整输入图均从 Git blobs 重算并封存计数及规范 SHA256。当前工作流必须逐字节等于当前 `.ci/preview/proposals/release-preview.yml.txt`，每个修改该工作流的历史提交也必须等于该提交的提案，并通过当前已审 `release_workflow_policy.py` 的严格校验。证明单列原始/当前工作流、提案和当前策略的 SHA256；消费端从同一 Git 对象重算，不依赖稀疏 checkout 中存在 Android 或真实工作流文件。Debug 生产者、setup actions、工具链、签名及其他应用输入继续保持原字节；该例外不授予 Release 编译、签名、App 读取或设备验收通过状态。

该预览无需提前取得真机验收，不能因此将完整128项、256项原案例、正式候选或正式发布 readiness 标为通过。最终第一版仍需后续实测、修复及独立正式发布批准。启动、页面响应、卡顿与包体以同设备、同条件记录；十倍流畅度为优化目标，不以构建参数或预览名称宣称已实现。

界面继续依据最终 Web UI：深色圆角卡片、对应红色图标、页头毛玻璃和既定过渡。移除偏离参考的常驻亮色描边，真实焦点与选中状态保留明确反馈。首屏右滑只在没有子页面返回目标时将应用任务移至后台，失败保留原页面；退出不停止前台播放服务。
