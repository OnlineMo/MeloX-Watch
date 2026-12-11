# Debug 与发布构建的性能取向

Debug 优先缩短开发反馈周期，双端保留 `.dev`、可调试且不运行代码混淆。完整必需检查、严格输入、签名隔离和运行时长监控继续生效。

本地 Debug 诊断只记录 Activity 初始化阶段和播放器滚动输入。输入诊断最多每秒一条，先检查构建模式与限频，再构造记录；Release 不进入诊断路径。初始化记录仅表示对应阶段到达，不作为可操作首帧或真实启动性能证据。

Release 优先运行性能，双端当前已启用 R8、资源收缩和 `proguard-android-optimize.txt`。Diagnostic 继承这份优化配置，用于独立性能测量；其包与正式发行包分别绑定。较长的发布构建可以用于优化和测量，所有者维护流程仍保留固定期限、阶段监控及失败原件，不通过关闭检查缩短构建。

手表与 Android 手机的 `profileable android:shell=true` 仅放在各自 Diagnostic 源集，包标识使用 `.diagnostic`，实际 APK 身份核验保持一致。API29 及以上提供 shell 采样入口；API26～28仍可运行诊断包，但不宣称支持此工具路径。Debug 与正式 Release 均保持 `profileable=false`，正式包同时保持 `debuggable=false`。诊断包与正式包各自记录源码、构建、签名与哈希；诊断开销单列，发行包可测指标仍按 [14](../14-性能优先与资源预算.md) 在实际发行 APK 复核。

新增声明及对应身份合同只提供手机诊断取证入口，尚待同一冻结源码的双端优化构建、独立签名与实际 APK flags 核验。没有生成应用 profile、取得真机测量或证明运行提速；旧产物和旧证据不按新合同追认。

下一步在真实热点证据上补充 Baseline Profile 与 Startup Profile：覆盖首帧、服务连接、本地播放、资料库、歌词和返回路径。采集只保留公开代码描述符，设备身份、目录和音乐内容留在本地。生成与使用须走固定云端工具链，并检查优化后双后端、反射入口、Room、媒体会话及资源可达性；没有实际 profile 或设备测量时不声称提速。

运行性能按 [14](../14-性能优先与资源预算.md) 的同条件目标测量。Debug 预览可用于定位功能问题；正式性能与交付证据绑定同一优化候选，不能把两个构建模式的结果混用。候选流程或期限的变更走原 Actions Issue 维护路径。

依据：

- [启用应用优化](https://developer.android.google.cn/build/enable-app-optimization?hl=zh-cn)
- [提高构建速度](https://developer.android.google.cn/build/optimize-your-build?hl=zh-cn)
- [Baseline Profile](https://developer.android.google.cn/topic/performance/baselineprofiles/overview?hl=zh-cn)
- [Startup Profile](https://developer.android.google.cn/topic/performance/baselineprofiles/dex-layout-optimizations?hl=zh-cn)

本批源码补齐独立诊断声明及其包身份合同，新增内容仍待云验；未修改依赖、工作流或 Debug/Release 构建配置，未生成 profile 或优化发行候选。
