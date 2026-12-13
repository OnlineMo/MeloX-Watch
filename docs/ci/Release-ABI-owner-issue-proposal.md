# Release 与 ABI 独立 APK 的 Actions 维护提案

2026-12-13 的构建后继接入 `meloxReleaseAbi`。Watch Release 构建可传入 `-PmeloxReleaseAbi=arm64-v8a` 或 `-PmeloxReleaseAbi=armeabi-v7a`，非法值在配置阶段拒绝；默认值为 `arm64-v8a`。Release 仅保留所选 ARM ABI 的 native 库，生成一个可独立安装的 APK；Diagnostic 继承该选择。Debug 保持既有未筛选 native 库，继续用于 x86 VM 验证。公开 Release 预览及正式 Watch 附件只包含这两种 ARM ABI，不发行 x86 或通用 Watch APK。每个 ABI 使用相同冻结源码、版本和证书，不按 ABI 修改 versionCode。设备能力和实际 APK 中的 native ABI 清单仍须核验，允许的参数不是设备支持声明。

Watch 与 Phone 的 Release 已启用 `isMinifyEnabled=true`、`isShrinkResources=true` 和 `proguard-android-optimize.txt`；Diagnostic 继承 Release。现有 proguard、AGP Manifest/JNI 规则和依赖 consumer 规则保持，主源码未发现按类名加载应用实现的反射入口。Room、Media3 及 SQLite native 桥接仍须在优化云包中核验；不得以全包 keep、`-dontshrink` 或 `-dontoptimize` 替代实际规则审查。Phone 保留既有独立包，不配置本次 Watch ABI 筛选，实际清单以云端原件为准。

当前受控流程仍按每角色一个 APK 设计：`package_build.py` 与 `build.py` 要求目录中恰好一个 APK，`package_contract.py` 固定 Watch/Phone 文件和数量；`sign.py` 的签名循环可以逐包处理，但准备步骤继承这个 manifest 契约。直接开启一次产生多个 APK 的 AGP splits 会被封存拒绝。单 ABI 一次构建保留单包目录结构；现有 CI 尚未向 Gradle 传递目标 ABI 或绑定该选择，不能据本次源码变更声明 ABI 产物已交付。

最小 Actions Issue 应维护以下接线，脚本契约更改仍通过所有者 PR：

1. 在无签名秘密、无写 token 的独立构建阶段接入仅含 `arm64-v8a`、`armeabi-v7a` 的矩阵，向每次 Watch Release 构建传入 `meloxReleaseAbi`。受控 build session、来源输入、producing job 与归档名绑定所选 ABI；逐包核验实际 native ABI 仅含所选值。Phone APK 独立保留，不复制为多个公开 ABI 附件。
2. 每个原 APK 在新 runner 独立签名；只解析原件，不运行应用构建脚本。延续 16KiB 对齐、包名/版本、签名前后哈希及证书检查。Release 使用既有 Release 证书 pin；`.dev` Debug 的证书和数据升级关系不能直接套用。签名输入、验证报告和归档名须绑定同一 ABI。
3. 为 Release 预览扩展独立的来源、模式、证书和 ABI 资产选择。当前 `.ci/preview/publish.py` 只接收 Cloud build 的稳定 Debug、一个 Watch APK及 Debug 证书，不能直接处理新 Release 预览。公开附件采用 `MeloX-Watch-arm64-v8a.apk` 和 `MeloX-Watch-armeabi-v7a.apk`，正文披露每包 source/run/attempt/hash/ABI；出版 runner 仅获得短期 `GITHUB_TOKEN contents:write`，上传已验同字节，不重建、不重新签名、失败不自动重写。
4. 正式候选/正式发布继续绑定冻结 snapshot、版本历史、完整 Watch/Phone 集合、真实门禁、最终批准和保护。现有 candidate/release 固定双包集合不能宣称兼容全部 ABI；在聚合多个 ABI 前扩展集合、白名单、验收与同字节恢复契约。预览的交付要求和交付后设备测试独立记录，不将它们登记为正式 1 版通过。

同一冻结 snapshot 的完整 3795 项 Debug 验证只执行一次。单一只读验证 job 封存原 Debug 测试归档、双端 lint、依赖/许可及来源输入清单；两 ARM 构建 job 下载并严格验证同一 `source_sha`、`build_sha`、run/attempt、完整测试身份、共享协议与工具链绑定，再分别执行优化构建和 ABI 原件检查。复用必须通过受控 build session 的明确入口，不能将某个 stage 标为成功或仅复制 JSON。不同 snapshot、过期/缺失归档、身份/哈希变化均拒绝；每个签名输入继续携带并复核同一原 Debug 证据。现有脚本尚无这个复用入口，直接把完整 candidate 构建放进两 ARM 矩阵会重复全部 Debug 验证，因此 Actions Issue 必须连同受控脚本入口一起维护。

本次未改工作流、版本、证书或发布脚本，未执行本地 Android 编译。目标 ABI 的优化云包、R8 规则和 mapping、实际体积、安装与数据库/播放启动、ABI 选择与升级、预览发布及正式候选均待验证；真机交付后的测量另行登记。
