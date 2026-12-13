# Android 手表根页面侧滑退出

状态：根页面使用通用任务后台请求、HOME 回退和单 Visit 接线；2026-12-13 补齐任务后台优先路径。Main 接线、云端编译、系统桌面恢复和设备验收分别记录，当前不授予通过结论。

产品导航根为 `PLAYBACK`。左边缘向右拖动严格超过当前屏幕宽度的一半，并正常抬起后，子层返回现有上级；根页面请求离开当前 UI。非边缘横滑继续交给队列／播放／歌词 pager，纵向浏览、进度和音量输入保留各自所有者。

## 通用 Android 请求

`requestAndroidWatchHome(Activity, eligible)` 只在调用前读取一次明确资格，先调用 `moveTaskToBack(true)` 请求将当前应用任务移到后台。返回 `true` 后不再启动另一个 Activity；任务移动返回 `false` 或被 `SecurityException` 拒绝时，才提交以下通用 Intent：

```kotlin
Intent(Intent.ACTION_MAIN).apply {
    addCategory(Intent.CATEGORY_HOME)
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
```

回退请求交给系统 HOME 角色，不指定桌面包名或组件，不调用 `finish()`、清空任务栈或停止播放服务。HOME 的 `ActivityNotFoundException` 和 `SecurityException` 返回拒绝；其它异常交回原 Visit 的清理路径。该顺序避免根退出只依赖固件的 HOME Intent 解析能力，Activity、队列及播放服务仍由原所有者持有。

返回 `true` 只表示任务后台或 `startActivity` 已接纳请求，不能证明桌面已经显示。返回 `false` 表示没有取得请求资格或两条通用路径均未接纳。辅助函数不保留待退出状态、不创建第二份手势 busy，也不自行触发暂停或修改队列。

`Activity.isTaskRoot` 描述 Android 任务位置，不能代替产品导航根。`moveTaskToBack(boolean)` 只请求改变任务前后次序，不保证恢复某个桌面；`finish()` 结束当前 Activity，其后显示的界面仍取决于任务栈。这些 API 与 OPPO FAQ 的专用组件路径分别评估。

通用 Android `Window.FEATURE_SWIPE_TO_DISMISS` **在 API 30 被废弃，且不再发挥作用**。不据此为当前单 Activity Compose 页面启用另一套系统滑动所有者。相关主题属性和厂商扩展需要独立设备证据，不能从名称推断可用。

官方 Android API：

- [Activity](https://developer.android.com/reference/android/app/Activity)：`startActivity`、`isTaskRoot`、`moveTaskToBack`、`finish` 与生命周期。
- [Intent.ACTION_MAIN](https://developer.android.com/reference/android/content/Intent#ACTION_MAIN)、[CATEGORY_HOME](https://developer.android.com/reference/android/content/Intent#CATEGORY_HOME)、[FLAG_ACTIVITY_NEW_TASK](https://developer.android.com/reference/android/content/Intent#FLAG_ACTIVITY_NEW_TASK)。
- [Window.FEATURE_SWIPE_TO_DISMISS](https://developer.android.com/reference/android/view/Window#FEATURE_SWIPE_TO_DISMISS)。
- [android:windowSwipeToDismiss](https://developer.android.com/reference/android/R.attr#windowSwipeToDismiss)。

## 唯一 Visit 的资格与生命周期

根退出继续由 `ProbeEdgeBackAdmission` 的同一 `Visit` 持有几何、选择、绘制和退休资格。目的地分别表示页内返回与离开根页面，默认保持既有页内返回行为。

1. 认领前核对实际产品路由、Activity 身份、来源与窗口 epoch、显示 ACTIVE、窗口可见和焦点，以及编辑、保存、确认、长按和进度／音量等输入占用。暗屏后的首次输入只执行原唤醒处理。
2. 只接受同一物理可触左缘的向右水平意图。严格半屏条件同时核对按住期间的距离和正常 UP 的距离；恰好半屏、取消、多指或 UP 的位置跳变均不能补发退出。
3. 拖动和收尾只移动当前已绘制视口；同步退休页面工作和交互资格，不保留前页导航栈或另建播放器。
4. 根完成前再次核对同一 Visit。任务后台及 HOME 回退均被拒绝或抛错时，取消这一 Visit 并按原路径恢复；请求被接纳时，同一 Visit 标记离开中，重复完成不得再次提交，也不得立即执行原 `finally` 回位。
5. 实际失焦、PAUSE 或 STOP 撤销该窗口资格后，由原生命周期重查退休这一 Visit。失焦／生命周期证据表示旧界面资格结束，不能独自证明最终显示的是桌面。
6. 请求前的来源、窗口、路由或 Activity 换代只取消原票据，不转成完成。已接纳 HOME 后，来源变化撤销旧画面，但同一票据仍等待实际窗口离开；明确取消和销毁结清原票据。退出票据不进入 Bundle、ViewModel 或持久偏好；返回应用按新可见窗口恢复页面工作，新音频 Intent 保留既有入口契约。

pager 内的边缘处理位于当前页控件之上、祖先 pager 之下，沿 Main pass 让子级滑杆和滚动先处理，再领取尚未消费的边缘运动。普通单页保留已有仲裁。认领后，输入和缓存绘制 host 继续属于同一 Visit；不能因本票据令 external motion 为真而移除它或将其 `enabled` 置假。子控件工作与 pager 滚动仍退休，非边缘手势不消费、不改写。

## 已绘视口的资源交接

一个原生返回 frame 固定登记 header／Toast provider、播放视觉 provider，以及实际绘制的队列图片租约。队列图片登记只保存原 `ArtworkLease` 引用，最多沿现有 `ArtworkLimits.LIVE_LEASES=32`；不取得文件资格、不发读取、不为相邻页或预取启动任务。认领时才同步 retain 每个引用；租约已经退休、预算拒绝或部分持有失败均释放已取得的资源并拒绝本次认领，不借空占位图宣布正常图片路径完成。

播放视觉 provider 转交原背景、主封面、图标与字体持有，并封存原歌词子图层。页面隐藏继续清理正常资源和业务工作；已经转交的歌词图层不随正常 `clear()` 改写。返回绘制只重放原 native 指令，不重新解码图片、解析歌词、读取字体或重挂媒体采样。

header、播放视觉与队列图片由一个组合 hold 交给同一 Visit。取消或完成先替换原生父指令，再释放子图层和图片 pin；父清空失败保留整个组合对象，拒绝继续重放失效层。未认领成功且原画面仍有效时恢复正常资源；来源已经改变或恢复抛错时先清空父指令再释放，不让旧命令引用已释放资源。

## OPPO 公开正文的完整核对记录

## 来源与内容身份

检索日期：2026-12-08（UTC+08）。官方响应未提供正文更新时间，以下是该次检索的内容快照，不能据此宣称 SDK 的最新版本。

| 官方正文 | 来源 | 原始正文 HTML 的 SHA-256 |
| --- | --- | --- |
| OPPO Watch 应用合作介绍 | [11282](https://open.oppomobile.com/documentation/page/info?id=11282) | `294a19813df899f7f3943a59fb307dcbecf9355af9699a0e6f3382a5237497b1` |
| 手表应用审核规范 | [11284](https://open.oppomobile.com/documentation/page/info?id=11284) | `4cc013485d3145957dd7b4bbf40ee45f12cc26002fe8dc0e0639c43a8eb6c06f` |
| 常见问题 Q&A | [11285](https://open.oppomobile.com/documentation/page/info?id=11285) | `a1188cd5cb55c7cfcf8445286af9ee0e625f8cdc358e061db27ff94c6de7651a` |
| Indicator 规范及调用方法 | [11286](https://open.oppomobile.com/documentation/page/info?id=11286) | `d7199f08b6f262bfa5f1ccfbbcaabff7c5add160024b71628f7b021b12a4b331` |

页面入口是 SPA。正文通过官方页面实际使用的 `/oneoppoapi/doc/detail` 读取，请求内容仅为公开文档编号 `doc_id`；四份响应均为 `code=0`，`data.content` 为完整正文，`ad_list` 为空。以上摘要绑定 UTF-8 编码的原始 `content` 字符串，不绑定入口 HTML 或排版后的文本。11282 整份 JSON 响应摘要为 `a73ef7aadc109cb48026b365ee0092784b480765816ad9944ead631fe862fe09`。

11282 部分链接含编码后的换行标签。关联文档编号经正文链接与实际返回标题核对；原始正文保持原字节。研究只读取公开内容，未运行页面脚本、登录组件或统计脚本。

## 11282 全文要点

| 章节 | 内容与开发含义 |
| --- | --- |
| 基础介绍 | ColorOS Watch 基于 Android，按手表形态定制交互和显示；官方提供 UI 规范、公共组件与功耗资料。 |
| 开放机型 | 表格覆盖圆形、矩形及不同年代平台，列出 Android 8.1/11、内存、处理器、网络和传感器等公开规格。型号表是合作范围说明，不是应用的能力白名单。 |
| 应用设计 | 黑色背景、可读文字和适合小屏的布局；点击、长按、拖动、横向切页和纵向浏览分别承担明确操作。多指捏合不宜作为主要操作。 |
| 全局右滑 | 从屏幕左侧向右拖动，当前页随手指移动；超过半屏返回上层，没有上层则退出应用。非左边缘的左右滑用于应用内页面切换。 |
| 系统按键 | 导航键负责应用与系统界面切换；功能键承担系统功能，不能改作应用操作。 |
| 应用开发 | 公共控件包和 Demo 通过客服获取；网络能力包括蓝牙代理、WLAN、eSIM，权限和流量提示按实际网络状态处理。 |
| 前后台 | 退出 UI 后结束页面工作；持续音频等必要任务使用前台服务并考虑对应 Android 权限。音乐控制器或 Indicator 提供后台状态与回到应用的入口。 |
| 功耗 | 设计与验收均覆盖持锁、网络、传感器、内存、静态/动态显示和音频播放；需取得完整功耗指导资料。 |
| 权限及声明 | 敏感功能使用明确权限流程，协议和隐私文本可访问、可更新；本地播放器能力保持独立。 |
| 常见问题与验收 | 开发前后结合 FAQ、自测报告及审核规范；功能、性能、功耗分别验收。官方商店审核与本仓库的预览发布是独立链路。 |
| 宣传与咨询 | 宣传素材及品牌使用需要明确授权；技术材料通过官方客服渠道获取。宣传邮件渠道不能推定为 SDK 下载授权。 |

11282 的公开规格列出 Watch X2 为 Android 11、466×466，但这不是当前测试设备的实测结果。所有运行能力仍以实际 API、ABI、窗口形状、输入和系统行为核验。

## FAQ 的右滑、主题与 Manifest 证据

11285 开发 Q&A 给出两条右滑接入路径：平台主题属性，或公共组件。公共组件的右滑支持下限为 **5.0.1 以上**；这是组件版本，不是 Android 系统版本。正文没有给出组件包名称、最新版本、仓库坐标或公开二进制下载链接。

官方主题示例：

```xml
<item name="android:windowSwipeToDismiss">true</item>
```

FAQ 将滑动闪烁与底层 Activity 的生命周期联系起来，推荐 DeviceDefault 或 AppCompat 主题以避免不正确的停止/重绘状态。此建议需要在实际系统上核验，不能仅由主题名称宣布问题已经解决。

这条厂商 FAQ 独立于通用 Android `Window.FEATURE_SWIPE_TO_DISMISS` 在 API 30 废弃且不再生效的状态；不从公开主题示例推定所有 Android 手表可用，也不与应用侧的同一 Visit 同时领取输入。

FAQ 还展示 watch feature 声明，并在当时的 Android 8.1 口径下给出 `minSdkVersion=27`。11282 的更新机型表包含 Android 11，两个上下文不能混为一项所有设备统一要求。

```xml
<uses-feature android:name="android.hardware.type.watch" />
```

FAQ 为多次启动导致多个 MainActivity 的情况建议 `singleTask`。启动模式会影响外部音频 Intent、重复启动和页面恢复，应独立审查后迁移。

当前仓库的主题父类保留 `android:style/Theme.Material.NoActionBar`，明确使用上述 `windowSwipeToDismiss=true`；MainActivity 使用 `singleTop`，工具链最低 API 为 26。属性存在不证明固件手势通过，实际接管仍需与同一 Visit 及系统生命周期核验；不据此改高全项目最低 API。Compose 内容继续使用既定 Web UI；平台主题只涉及 Window/Activity 行为。

Manifest 显式声明 `android.hardware.type.watch` 和 `required=true`，按手腕 UI 形态发布；它不要求 GMS，也不证明厂商滑动可用。`com.google.android.wearable.standalone=true` 表示核心可独立使用。两个 Activity 显式使用 `${applicationId}` 亲和性，保留原应用默认任务选择，不改为空亲和性。HOME 与服务媒体入口保留原任务 flags，仅在这两个函数说明并抑制 Wear OS 最近任务视图的静态规则；完整 lint 继续执行。

Android R 的媒体读取仍走 `READ_EXTERNAL_STORAGE` 运行时授权，API 33 起改用 `READ_MEDIA_AUDIO`；SAF 目录使用持久 URI 授权，API 30 起原媒体删除通过系统 `createDeleteRequest` 确认。普通 Android ADB 测试与应用分发的 feature 过滤分别核验。

## 相关官方正文

11284 的安装运行条款再次要求边缘右滑能返回上级或退出；同时覆盖安装/卸载、版本与签名、权限及隐私、网络、耳机与音频焦点、手机联动、系统按键、稳定性和兼容性。其功耗章节禁止后台保活及不必要的持锁/定时/传感器行为，并给出显示电流、亮灭屏音频时长和稳定性准出标准。具体指标按该规范适用的设备与环境建立独立报告，不能用虚拟机或一般单元测试替代。

11285 还说明配对、开发者选项、网络认证/时间、蓝牙代理网络判断和日志查看。这些属于设备维护材料；设备初始化需要官方配对流程，不构成音乐播放器必须依赖伴侣的运行条件。

11286 的通用 Indicator 路径使用原生 ongoing Notification、相应 category 和 `show_heytap_indicator=true` extra。媒体播放路径则基于 Active MediaSession；11282 明确音乐控制器适配后无需单独接入 Indicator。当前单服务/MediaSession 的设备互操作仍需实际核验，不能因具备 Android 会话就声明 OPPO 音乐控制器通过。

## 待获取材料

| 材料 | 官方依据及获取方式 | 用途 | 可以独立继续的内容 |
| --- | --- | --- | --- |
| 公共控件包及匹配 Demo | 11282 应用开发章节要求通过官方客服取得；11285 给出右滑最低组件版本 5.0.1 以上 | 核对系统手势组件、真实接入接口及兼容条件 | 泛化根退出、页内返回和 pager 所有权、现有云端 APK 验证 |
| 组件和 Demo 的使用/分发许可、版本与来源证明 | 正文未给许可或公开下载坐标，获取组件时一并取得明确材料 | 决定是否可以引用二进制/源码、保留何种 notices、记录固定来源和摘要 | 官方公开主题属性及自行编写的手势/任务适配 |
| UI 规范与 UI Kit 的可交付材料 | 11282 应用设计章节推荐，现正文没有可核的下载附件 | 平台窗口、可达性和小屏交互核对 | 已批准 Web UI 与圆/方窗口的现有实现 |
| 完整功耗设计指导规范 | 11282 前后台与功耗章节要求阅读；当前已有 11284 的部分准出规则 | 建立适用设备及场景的功耗报告 | 页面隐藏零工作、单服务播放、取消结清与已有指标测量 |
| 音乐控制器三方播放器适配方案全文 | 11282 音乐控制器章节引用，当前没有公开附件链接 | 核对系统音乐控制器/MediaSession 的入口和操作 | 单服务与标准媒体会话、11286 的公开接口研究 |

11284、11285、11286 的此次正文没有额外 SDK 下载附件。材料获取属于后继维护动作，不主动联系外部人员。未取得组件和许可不会阻塞公开根手势规则的独立实现。

## 验证边界

既有辅助函数回归检查任务后台优先、`nonRoot=true`、一次资格读取、拒绝时的原 HOME Intent 和异常传播；保留原测试方法身份。这些测试不模拟桌面显示或替代原 Visit 的生命周期验证，本批未执行本地编译或测试。云端门禁继续覆盖完整 Debug 范围，不以合成测试补造设备结论。

同批共享样式沿最终 Web 与给定图参考保持黑底、深色圆角卡片和各控件原图标颜色；在线可用导航行使用主题红色 accent，禁用行继续表达真实不可操作状态。去除行、圆按钮、动作与音量胶囊的常驻亮边，焦点和选中提示独立保留；播放和返回图标不全局改红。已有有界毛玻璃页头继续使用原实现。截图只作本地视觉输入，不进入源码或产物。精确 Release 预览的 Watch X2 桌面恢复、圆屏输入及视觉验收仍未完成。

精确云端 APK 的虚拟机验证覆盖根／子层、严格半屏、取消、多指、纵向滚动、滑杆、非边缘 pager、首次唤醒、真实失焦／PAUSE／STOP和返回后的原队列状态。虚拟机不能证明厂商系统右滑、真实桌面、导航按键或硬件圆屏行为。

交付前使用同一 APK 在 Watch X2 验证桌面恢复、页内返回、圆屏触控、播放器横滑、音量／进度、重复启动、新 Intent 和后台服务状态。证据绑定源码、云 run／artifact、APK 与证书摘要；地址、设备标识和原始截图／日志只留本地。功能实现、云端结果、设备验收和具体候选发布批准继续独立记录。
