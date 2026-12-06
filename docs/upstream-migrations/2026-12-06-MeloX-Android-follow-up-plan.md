# 2026-12-06 MeloX-Android 后继迁移规划

本次根据[固定来源与独立升级流程](../11-上游复用实施指南.md)及[当前LP-14 UI复用合同](LP-14-MeloX-Android-UI.md)，只记录公开源码核验和后继迁移顺序。现用上游锁、已准入源码、字体和资产保持原版本；迁移实现、云端检查与设备验收分别记录。

## 核验与历史边界

2026-12-06 07:24:59 Asia/Shanghai（2026-12-05 23:24:59 UTC）读取GitHub公开commit、compare及Git tree元数据，并在结束前再次核对main。两次HEAD一致；下表完整提交是本次观察的固定来源，不作为浮动实现输入。

| 来源 | 现用锁 | 本次公共main |
| --- | --- | --- |
| MeloX / MeloXWatch | `09713edb847a0f0a3515a34f779cc630d4fe5985` | [`8dc1142308582a4e26e11598bd0d26e6418365a9`](https://github.com/youshen2/MeloX/commit/8dc1142308582a4e26e11598bd0d26e6418365a9)，提交时间2026-12-05 12:25:00 UTC，版本字段更新 |
| MeloX-Third / MeloX-Android | `83632b17e1ee857bc428134528e0fd86c5fd4d01` | [`70f690749bc4e75e8d57f221e4a171c5f139ddc0`](https://github.com/MeloX-Third/MeloX-Android/commit/70f690749bc4e75e8d57f221e4a171c5f139ddc0)，提交时间2026-12-05 10:14:49 UTC，歌词译文和重叠cue修正 |

[Android两完整SHA的比较](https://github.com/MeloX-Third/MeloX-Android/compare/83632b17e1ee857bc428134528e0fd86c5fd4d01...70f690749bc4e75e8d57f221e4a171c5f139ddc0)返回ahead、347个后继提交、behind为0，merge-base就是现用锁。两个版本的根LICENSE Git blob均为`f288702d2fa16d3cdf0035b15a9fcbc552cd88e7`；这只核对根许可文本，不准入新增依赖、字体或其他资产。

[2026-11-26旧跟踪记录](../development/upstream-tracking-2026-11-26.md)针对原lladlam仓库的`eea407db480b8436ede6a1bb80801a1a1036add2`记载无共同祖先及未发现根许可文件；[11](../11-上游复用实施指南.md)另列`edc829eaffa716b69d08681817414f9633abefc7`为当时只读候选。这些不同SHA及各自历史核验保持原文，不合并为同一候选。旧候选的祖先与许可结论不适用于本次迁移后仓库的`70f690749bc4e75e8d57f221e4a171c5f139ddc0`。2026-12-02的地址迁移继续只定位同一已锁提交，未升级源码。

compare文件表最多返回300项，本次不将它宣称为完整变化清单。指定目录、截图和四份已复用文件另用未截断的Git tree响应核验；下面只说明实际读取的范围，未构建或运行上游。

## Watch范围与最终视觉依据

[Watch两完整SHA的比较](https://github.com/youshen2/MeloX/compare/09713edb847a0f0a3515a34f779cc630d4fe5985...8dc1142308582a4e26e11598bd0d26e6418365a9)对应92个后继提交。以下Git对象在现用锁和本次HEAD均相同：

| 范围 | 相同的Git对象 |
| --- | --- |
| `MeloXWatch`完整tree | `0becbb29ee31796028476052b35f84397e7a182c` |
| `MeloXWatchShared`完整tree | `fc7bab5a040d78dc66a37d13d6549008afa4a68d` |
| `vendor/QRCode`完整tree | `1ba6e3c9a7ed1777580c18dedd54af371794ee4e` |
| 手表截图15、16、17、18 | 四个blob分别为`a9d10adfdd4e2106c90447f54ed2d1f90cabd681`、`ff0a96884c80462e4a620c2e972b4c4127a8c51e`、`e34208abd9275561f151ed4793036f8dec3e8408`、`b19d3a846ae1cf59065fe3101bc17c77aba709ce` |

整个vendor已经变化：AudioStreaming修改，MeloXLyricsRenderer新增，QRCode子树保持相同。[完整项目配置差异](https://github.com/youshen2/MeloX/compare/09713edb847a0f0a3515a34f779cc630d4fe5985...8dc1142308582a4e26e11598bd0d26e6418365a9)将ZIPFoundation、MQTTNIO和新歌词renderer接入手机/桌面目标，Watch源组及二维码依赖未改；Watch发行计数由9110401变为9110600。旧报告中vendor整体相同的结论不能扩展到本次HEAD。

共享本地化的`AppLanguage.swift`和`L10n.swift`blob相同，中英文资源tree变化。本轮未重新核对所有新增键及动态资源关联，因此只声明上述Watch源码和指定资源相同，不声明两个平台产物或运行行为等价。当前没有新的Watch源码升级需求。

最终手表视觉依据[15的2026-12-02最终Web UI设计基线](../15-界面设计与视觉验收.md)，其公开摘要为`0c5fb449934f10784fcc4c22ff31f45e0c05f280b6b689144904d60dc30aa961`。按最终CSS覆盖规则、导航层次、材质和实际窗口比例适配原生页面；上游后继UI不会自动覆盖此基线。圆屏优先、矩形兼容、完整大字滚动路径和48dp独立热区继续成立。

## Android三项候选与验证边界

当前LP-14复用来源中的`MeloXTheme.kt`、`LibraryScreen.kt`和`MeloXApp.kt`在锁至本次HEAD的blob不同，`MeloXGlassTokens.kt`blob仍为`217b8802dd6057ffb40f4c831c06ecd29b6e4d3a`。文件变化不代表已采用的静态源段全部改变；后继必须逐段比较现有Style、Controls和Navigation实际采用的位置。

### 1. 播放操作层与手机标题、摘要

候选[`76478386f03f2d10e863f5c7abb9bf66ea9ddaa2`](https://github.com/MeloX-Third/MeloX-Android/commit/76478386f03f2d10e863f5c7abb9bf66ea9ddaa2)提交于2026-12-04 06:32:19 UTC。新增`MeloXGlassActionOverlay.kt`在播放页记录操作按钮锚点，按矩形容器的上/下空间放置紧凑弹层，子页采用居中容器；进入和退出使用弹簧缩放、透明度及玻璃材质。新增`MeloXHomeGreeting.kt`按时段、语言与保存的随机种子选择标题；`MeloXAccountListeningSummary.kt`对播放记录排序并聚合曲目、歌手与专辑摘要。

LP-14只比较需要的页面层级、导航和状态呈现，实际功能仍由现有ViewModel与授权、revision、operationId、取消/退休及草稿合同裁决。矩形锚点、固定宽度、整输入排序、玻璃运行库和动画预算不能直接套入手表。独立迁移需复核返回/关闭、窄窗与IME、大字及焦点、完整输入、隐藏页停工和实际资源；账号摘要不扩展当前来源或跨端权威。

### 2. 可选字体来源与历史设置键

候选[`8b122cdafe11f6f3ddb23a2df7238f002c030e1a`](https://github.com/MeloX-Third/MeloX-Android/commit/8b122cdafe11f6f3ddb23a2df7238f002c030e1a)提交于2026-12-04 06:32:40 UTC。`MeloXFontPolicy.kt`将可选MiSans换为PingFang SC，保留历史持久键`off`，新安装默认仍为系统字体；新增下载器用固定来源提交及逐文件SHA-256核验三个TTF字重。旧自定义字体设置与新资源的对应关系因此需要独立迁移决定。

新增[PingFangSC-NOTICE](https://github.com/MeloX-Third/MeloX-Android/blob/8b122cdafe11f6f3ddb23a2df7238f002c030e1a/docs/PingFangSC-NOTICE.md)记录来源提交`ec0d24064c7573bea6416b00d719d4ba5342a452`，三个文件总量32,789,332字节，并说明该来源的MIT声明不独立证明底层Apple字体数据的再分发权。每份约10.9MB，也超过[14](../14-性能优先与资源预算.md)现有8MiB/份初值。

本候选只进入来源与NOTICE授权评估，不复制、下载或采用未经独立准入的字体资产；根GPL文本相同和摘要校验均不能完成资产授权。现有手机系统字体及F-115/116合法TTF/OTF导入、实际字重与缺字回退范围保持。后继若选择可交付资源，另审来源权限、尺寸/解析/缓存边界、历史设置映射及取消回退，再取得对应云端和设备证据。

### 3. 译文关联与重叠cue时间边界

候选[`70f690749bc4e75e8d57f221e4a171c5f139ddc0`](https://github.com/MeloX-Third/MeloX-Android/commit/70f690749bc4e75e8d57f221e4a171c5f139ddc0)提交于2026-12-05 10:14:49 UTC。`LyricModels.kt`增加译文语言字段，先按普通LRC自身时间关联普通译文，再关联YRC主轨，并优先共同时间网格；`LyricTranslationPolicy.kt`可按声明语言过滤。`LyricTimelineProcessor.kt`将主声有效边界与伴随声部区分；新增跟随时长及间奏过渡计算，歌词面板接入这些边界。

这些源段仍包含近邻/偏移推断和按时间键聚合，不能直接作为本地稳定行身份与重复时间消歧的实现。LP-07只独立比较确有依据的修正，按[17](../17-本地音乐功能与实施计划.md)保留真实字时间、行ID与译文关联、不近似串配、重复/倒序时间稳定、手动浏览与显式回当前、F-128确认及旧曲动作隔离。适用回归覆盖缺译文、空白行、重复时间、源offset与曲目偏移、seek/切歌、隐藏/熄屏停视觉工作；跟随和间奏效果另测资源，不能由上游测试声明充作本项目验收。

## 独立迁移顺序与当前状态

1. 为确需采用的修正建立独立迁移Issue，固定现用SHA、具体候选SHA、目的及实际采用文件；保留当前锁和已准入快照。先核来源、根许可及新增依赖/通知，字体只推进授权评估。
2. 优先比较影响正确性的LP-07译文和时间边界，并用当前真实行为合同确定可采用部分；随后按最终视觉基线比较LP-14页面层级。字体资源与设置迁移单独裁决，不附带采用候选下载资产。
3. 在独立迁移工作区同时提交实际实现、锁、来源/许可记录和对应候选快照核验；日常建设继续旧基线。没有需要采用的源段时维持锁，不为主线提交数量机械升级。
4. 按影响运行云端编译、适用回归和lint，绑定source/build SHA、run/attempt/artifact及逐包APK/证书摘要。下载并核验原云端双包，再验证相关手机与手表路径、离线零隐式请求、可见性生命周期及14/15资源和视觉条件；虚拟机只测试APK，不改变系统显示设置。
5. 合并后按11同步对应快照；迁移失败保留现有基线。Watch X2、真实手机、128项完整范围、256个原AC与最终冻结双端候选分别验收，发布仍依10/12的独立门槛。

本次只完成固定公开源码的有界静态核验和文档规划，没有迁移候选实现、构建、测试、lint、APK核验或设备验收。现有上游锁、资产、原历史记录和readiness不变；后继按上述具体目的取得独立审查与证据后再实施。
