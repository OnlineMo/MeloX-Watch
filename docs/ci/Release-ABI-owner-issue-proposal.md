# Release 与 ABI 独立 APK 的 Actions 维护提案

2026-12-13 的构建后继接入 `meloxReleaseAbi`。Watch Release 构建可传入 `-PmeloxReleaseAbi=arm64-v8a` 或 `-PmeloxReleaseAbi=armeabi-v7a`，非法值在配置阶段拒绝；默认值为 `arm64-v8a`。Release 仅保留所选 ARM ABI 的 native 库，生成一个可独立安装的 APK；Diagnostic 继承该选择。Debug 保持既有未筛选 native 库，继续用于 x86 VM 验证。公开 Release 预览及正式 Watch 附件只包含这两种 ARM ABI，不发行 x86 或通用 Watch APK。每个 ABI 使用相同冻结源码、版本和证书，不按 ABI 修改 versionCode。设备能力和实际 APK 中的 native ABI 清单仍须核验，允许的参数不是设备支持声明。

Watch 与 Phone 的 Release 已启用 `isMinifyEnabled=true`、`isShrinkResources=true` 和 `proguard-android-optimize.txt`；Diagnostic 继承 Release。现有 proguard、AGP Manifest/JNI 规则和依赖 consumer 规则保持，主源码未发现按类名加载应用实现的反射入口。Room、Media3 及 SQLite native 桥接仍须在优化云包中核验；不得以全包 keep、`-dontshrink` 或 `-dontoptimize` 替代实际规则审查。Phone 保留既有独立包，不配置本次 Watch ABI 筛选，实际清单以云端原件为准。

当前受控流程仍按每角色一个 APK 设计：`package_build.py` 与 `build.py` 要求目录中恰好一个 APK，`package_contract.py` 固定 Watch/Phone 文件和数量；`sign.py` 的签名循环可以逐包处理，但准备步骤继承这个 manifest 契约。直接开启一次产生多个 APK 的 AGP splits 会被封存拒绝。单 ABI 一次构建保留单包目录结构；现有 CI 尚未向 Gradle 传递目标 ABI 或绑定该选择，不能据本次源码变更声明 ABI 产物已交付。

最小 Actions Issue 应维护以下接线，脚本契约更改仍通过所有者 PR：

1. 在无签名秘密、无写 token 的独立构建阶段接入仅含 `arm64-v8a`、`armeabi-v7a` 的矩阵，向每次 Watch Release 构建传入 `meloxReleaseAbi`。受控 build session、来源输入、producing job 与归档名绑定所选 ABI；逐包核验实际 native ABI 仅含所选值。Phone APK 独立保留，不复制为多个公开 ABI 附件。
2. 每个原 APK 在新 runner 独立签名；只解析原件，不运行应用构建脚本。延续 16KiB 对齐、包名/版本、签名前后哈希及证书检查。Release 使用既有 Release 证书 pin；`.dev` Debug 的证书和数据升级关系不能直接套用。签名输入、验证报告和归档名须绑定同一 ABI。
3. 为 Release 预览扩展独立的来源、模式、证书和 ABI 资产选择。当前 `.ci/preview/publish.py` 只接收 Cloud build 的稳定 Debug、一个 Watch APK及 Debug 证书，不能直接处理新 Release 预览。公开附件采用 `MeloX-Watch-arm64-v8a.apk` 和 `MeloX-Watch-armeabi-v7a.apk`，正文披露每包 source/run/attempt/hash/ABI；出版 runner 仅获得短期 `GITHUB_TOKEN contents:write`，上传已验同字节，不重建、不重新签名、失败不自动重写。
4. 正式候选/正式发布继续绑定冻结 snapshot、版本历史、完整 Watch/Phone 集合、真实门禁、最终批准和保护。现有 candidate/release 固定双包集合不能宣称兼容全部 ABI；在聚合多个 ABI 前扩展集合、白名单、验收与同字节恢复契约。预览的交付要求和交付后设备测试独立记录，不将它们登记为正式 1 版通过。

同一冻结 main 的完整 3795 项 Debug 验证只执行一次。新 `release_debug_evidence.py` 只读核对 OnlineMo/id143324986、main source、精确 run/attempt 的四个成功 job，并通过现有 ArtifactIO 与预览验证函数取得原 signed/unsigned Debug 归档；核原双端 TestResult/JUnit ZIP、包名/版本/ABI/签名、来源和严格输入/许可，输出有界 `debug-evidence.json`。原 Debug 报告继续绑定冻结 main，不改绑成优化 snapshot；Release snapshot 仅修改 `version.properties`，由独立准备模块核验。报告保留原归档及输入摘要，不把旧 APK/ZIP 装入 snapshot，也不重跑 3795 项。

两 ARM 构建 job 复核同一冻结 source 和新 snapshot 的关系，再分别执行优化构建与 ABI 原件检查。不同 main source、过期/缺失归档、身份/哈希变化均拒绝；复用不能将旧 candidate stage 标为成功或仅复制未验证 JSON。正式 candidate 和旧 Debug preview 保持原流程；新 Release preview 的构建/签名/出版接线经 Actions Issue 维护，真实云端执行仍待验证。这份原 Debug 证据不证明优化 Release 的 R8、启动、声音、性能、真机或完整 128/256 验收通过。

本批新增独立 `release_build.py`、`release_debug_evidence.py`、`release_publish.py` 和工作流边界检查，保留正式候选、旧 Debug 预览、版本文件与证书 pin。工作流草案仅在 `.ci/preview/proposals/`，真实安装继续通过 Actions Issue；PR 不修改工作流。未执行本地 Android 编译。两 ARM 优化云包、R8 mapping、实际体积、ABI、签名、预览发布和完整正式链仍待验证；真机交付后的测量另行登记。

首轮云验 `49077427662/1` 在530秒因一项 `ChromeOsAbiSupport` 失败，未运行完整单测或生成新稳定 APK。该检查要求 ChromeOS 的 x86_64，与仅两 ARM 的手表发行范围不同；`app/lint.xml` 仅对 `build.gradle.kts` 排除此项，Debug ABI、其余 lint、warningsAsErrors 与原回归保持。原报告只收一次，新来源须完整云验，不修改 baseline 或补记通过。
