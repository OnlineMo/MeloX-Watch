# 0.1.0 三包候选数据核验

根据冻结候选与分层验收契约，本记录只确认候选准备及原件数据链；设备、完整功能与独立发布批准分别登记。候选尚未发布，不修改或替换既有预览附件。

## 冻结身份

| 项目 | 记录 |
| --- | --- |
| 版本 | `0.1.0` / `764`；prerelease |
| source | `9bfc08b694c90632e7d2ac5000afdc579900e861` |
| snapshot | `218d2bf5821a3384a7da7cdab20e7e3de71c1eed` |
| 候选 ID | `49481440386 / 1 / 16853811592` |
| 候选 artifact | `candidate-49481440386-1` |
| 候选 ZIP SHA256 | `7ad17f930881e93af8d3aad739c7f6d2814e2998d55886cac9d4e40f98a7cfba` |
| package-set SHA256 | `f26f9545e1cb63ddc40272fbf72340405afaa7af8aca4caceca4763b7e47fe90` |
| 数据核验记录 SHA256 | `5a2e2da43296ce78d934fb52bf531d035e6f09e79cbc663dd662ca948e6f4b86` |
| 工作流 SHA256 | `3dbbe91169c2d06b631679b1171148142395209d85045e2f50304d6f97239777` |
| 核验时间 | `2026-12-15T07:28:52.762554+00:00` |

[原候选运行](https://github.com/OnlineMo/MeloX-Watch/actions/runs/49481440386)实际耗时1767秒（29分27秒）。六个准备相关作业成功，`publish-accepted-candidate`为skipped；没有执行发布。

三包迁移与候选准备已完成，[Actions Issue #240](https://github.com/OnlineMo/MeloX-Watch/issues/240)已按迁移条件标记completed并实际读回。此状态不代表正式发布、升级恢复或完整首版门槛通过。

| 作业 | 结果 |
| --- | --- |
| `verify-request` | `success` |
| `prepare-snapshot` | `success` |
| `compile-candidate` | `success` |
| `sign-release` | `success` |
| `sign-diagnostic` | `success` |
| `seal-candidate` | `success` |
| `publish-accepted-candidate` | `skipped` |

## Release 包集合

三个APK共享冻结版本和Release证书；两个Watch APK各含唯一指定ARM ABI，Phone保留真实依赖ABI。实际包名、版本、调试标志、许可证、签名和原件哈希已核验。

| APK | 包名 | ABI | SHA256 |
| --- | --- | --- | --- |
| `watch-release-arm64-v8a.apk` | `io.github.onlinemo.meloxwatch` | `arm64-v8a` | `686e40e348640147acf4d4a92e5b2eeea46425ef73bcc18fa6d24321308532a2` |
| `watch-release-armeabi-v7a.apk` | `io.github.onlinemo.meloxwatch` | `armeabi-v7a` | `e081357daa80516071050b14d886d2c56a9bf2dcf058cfd4ffebc083ea25b62e` |
| `phone-release.apk` | `io.github.onlinemo.meloxwatch.companion` | `arm64-v8a, armeabi-v7a, x86, x86_64` | `74781ca3e87b67c4fba8e88f5bfa9b25662156e8cb7cba2f39337f371a814f8e` |

Release证书SHA256：`71efe629047abc6a3149a22ddb305d0dce0d2d1012b9e8a054921a121981d188`。

## 原件与回归绑定

保留并交叉核对原snapshot Git对象、signed/unsigned Release和Diagnostic集合，以及同一完整Debug ZIP。Snapshot只改变冻结版本；来源输入、严格依赖输入、签名前后原件和完整Debug证据没有重绑定或重建。Diagnostic的Watch维持ARM64 singleton，未声明ARMv7 Diagnostic支持。

| 原始 artifact | ID | ZIP SHA256 |
| --- | --- | --- |
| `snapshot-49481440386-1` | `16851723720` | `503a4c68676933627b3e5a331ea05ef75830c5b9b3c9ef71a225bb7e12264853` |
| `signed-release-49481440386-1` | `16852579167` | `e027d2968665dbae2df72c4ed3be33f78092bf9166dd8d5f0138cb15fff92ddd` |
| `unsigned-release-49481440386-1` | `16853146983` | `dc10f0e8e56487c50896a7f030ae22504e434809eb51054c7ccc3b0a2861560d` |
| `signed-diagnostic-49481440386-1` | `16853207587` | `7680007c886e5892c2d073cf4edb4970b6c2dae38ba3a9db93a739c381f0a59f` |
| `unsigned-diagnostic-49481440386-1` | `16853376822` | `cde72bab40df4a4fdb859324fd8c2ef1bed4bb2d3e661e1c972726b58896e0d3` |

完整Debug ZIP SHA256：`03c1cc76e02019c1ebec6da6d14d8fc8dc7b7a97775dfd79de5a24099c95b63d`。
来源输入清单SHA256：`2109749c248486bee55fb3dcdcaabed5f6cfd5706465c277b8a841039df45d5a`。
严格输入清单SHA256：`870df0198d3a286de756a338157d23f9af97e686a9f995b75000559d7e634af1`。

四个播放确认回归与一个Meting真实回环用例均有当前候选的成功原JUnit XML；不将工程回归计入完整功能验收。

| 原用例 | JUnit XML SHA256 |
| --- | --- |
| `io.github.onlinemo.meloxwatch.data.meting.MetingSocketIntegrationTest.defaultOffThenExplicitOriginStreamsExactWavRangesAndCancelsPendingMetadata` | `f6a62a6b2fdf92f1b409bd8528f28fd40d9985acf0fd3ea72662b7086b43088d` |
| `io.github.onlinemo.meloxwatch.playback.route.ServicePlaybackOutputSafetyTest.refreshingOnlyAgingPendingTicketsDoesNotGrantOutputPermission` | `6cee821c68bcab78eb0fe1978b6a1e5468db7fae991290c752a672a28c96ad49` |
| `io.github.onlinemo.meloxwatch.playback.route.ServicePlaybackOutputSafetyTest.refreshKeepsExpiryInventoryAndBackendBoundToTheNewExplicitConfirmation` | `6cee821c68bcab78eb0fe1978b6a1e5468db7fae991290c752a672a28c96ad49` |
| `io.github.onlinemo.meloxwatch.ui.playback.ServiceOutputConfirmationClientTest.retirementCancelsReadsAndAnUnsettledOriginalCannotBeOvertakenOnReturn` | `66d753ce052b3ae62f77cd4934c6c582ce74589dd170dc5ba3f9bdaace630410` |
| `io.github.onlinemo.meloxwatch.ui.playback.ServiceOutputConfirmationClientTest.onlyPresentedPendingPromptsReadAtABoundedCadenceWithoutPlaybackCommands` | `66d753ce052b3ae62f77cd4934c6c582ce74589dd170dc5ba3f9bdaace630410` |

协议schema为`3`，原共享传输源码哈希随package-set绑定：

| 源码 | SHA256 |
| --- | --- |
| `android/shared-transfer/src/main/kotlin/io/github/onlinemo/meloxwatch/data/transfer/TransferContracts.kt` | `2544d7b52e1d5edc2e55a87de8362f9d7c370ee78c2c490222deea454d37db79` |
| `android/shared-transfer/src/main/kotlin/io/github/onlinemo/meloxwatch/data/transfer/TransferProtocolCodec.kt` | `275b61d31ad1484c827a595f221a9ff0e52137fd03eb960a31c934c95e8f9293` |
| `android/shared-transfer/src/main/kotlin/io/github/onlinemo/meloxwatch/data/transfer/TransferTls.kt` | `a4c5bc10f47784869d4c1179102520b09fec4eb8e74078234e524faa014606ed` |

## 验收边界

- 当前候选的Watch ARM64 APK已在API32、primary x86_64原生桥接VM保留数据覆盖安装，安装后读回SHA256为`686e40e348640147acf4d4a92e5b2eeea46425ef73bcc18fa6d24321308532a2`，与原件一致。Activity启动TotalTime为4445ms，WaitTime为4472ms；未测可操作内容或首声终点，不据此声明发行性能或十倍流畅度通过。
- 跨35秒旧票据TTL观察后，没有唯一可见的Confirm play/确认播放或Pause/暂停节点，两种操作均未派发。媒体状态最终为paused（state 2）、position 0；这次观察没有验证实际播放或自动下一首。
- 8曲实播、声音、音量、进度、逐曲封面/歌词、圆屏、物理手表和真实手机仍未验。VM检查没有改变系统设置，也没有操作物理手表。
- 完整原案例仍为8/256，完整功能验收0/128；未测和缺证据不标通过。
- 真实手表、真实Android手机及双端互操作、网易云与自配置Meting的实际使用路径仍未验。
- 逐页固定Web UI对照、实际播放/封面/歌词复验及Release性能仍待完成；十倍流畅度未经实测确认。
- 升级恢复、完整首版门槛、readiness与独立最终发布批准尚未通过。

本次报告不修改应用、CI、工作流、版本、证书、readiness或固定Web设计，不重建候选。后续批准性报告继续绑定上述source/snapshot/candidate及原APK；已发布0.0.3和历史字节保持。

剩余逐项测试见[社区验收待办](../../testing/社区验收待办.md)，提交实际APK绑定的脱敏证据后再审查登记。
