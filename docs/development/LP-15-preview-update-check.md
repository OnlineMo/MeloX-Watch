# LP-15：首预览更新检查

2026-12-10，根据F-118与TEST-PREVIEW-01独立实现首预览更新读取。实现、云端验证、设备验收和发布批准分别记录；本记录只覆盖源码与静态检查。

## 问题与行为

既有更新读取只接受正式`vX.Y.Z`记录及候选、publication JSON附件，并要求同快照Watch＋Phone和正式Release证书。`preview-0.0.1`采用稳定Debug `.dev` Watch包、固定`MeloX-Watch-preview.apk`及正文中的schema1 manifest；它不会满足正式双包协议。

`.dev`手表包显式检查时先读取首预览；普通包继续正式路径。首预览缺省时可继续完整正式校验，首预览存在但格式或资产绑定错误时返回失败。已知首预览从正式目录选择中排除，其余正式条目的原校验保持。当前只声明首预览格式，后续新预览版本需依其完整分发契约另行实现。

## 来源与比较

- 首预览固定tag、原tag source、公开页面和下载URL绑定本项目；正文中的details与LATEST marker各有且只有一份，source/build/run/attempt/hash与固定资产的size/state/digest一致。
- 正文限定Watch-only、stable-debug、`.dev`/debuggable身份和固定Debug证书；正式candidate、设备及全量验收标记分别保持未获准/待验。当前publisher不附`repository`字段；字段可缺省，存在时必须匹配固定项目。
- 预览版本和APK实际版本分别保存。实际版本及code增长可提示新版本，降级或只改变一项版本坐标拒绝。同version/code只按安装APK实际SHA-256判断：相同为当前构建，不同为“不同预览构建”；摘要不可得为“无法比较”，不把source SHA作时间顺序。
- 安装APK摘要复用既有16KiB流式读取及128MiB输入上界。读取在IO执行，由Mutex串行化；只有成功且前后stat一致的摘要进入内存缓存，path/length/mtime变化后重读。路径只留进程内，不进入记录、请求或报告。

更新仍只从明确按钮触发。首预览只获取最多五项的有界目录与正文，不取APK或JSON附件；正式路径仍取两份原manifest。完整操作预算16秒，取消传播到网络及安装摘要读取。结果保留时间和独立英文/中文提示，由明确点击打开可信Release页面。

## 验证边界

本地`git diff --check`、fixture外层/正文JSON解析、双语XML及资源名一致性检查通过。独立源码复核核对main `52274b3f769abddc8dff06b89af517858d5a22a2`的实际publisher正文和manifest字段，未执行或导入publisher。

新增回归覆盖首预览正常读取、可选repository、固定资产/marker/身份/证书/边界/取消、同版相同或不同APK、未知摘要、版本坐标和正式目录选择；受控interceptor覆盖显式请求、仅目录读取、错误时不回退、正式双manifest路径、取消及目录跳转拒绝。既有正式Reader回归保留。Android编译、测试及lint均待精确源码的云端执行，不能把新增测试定义计为通过。

设备上实际更新提示、缓存读取开销、快速取消/返回、最大字体和圆方布局待精确云端APK验证；真实Watch X2验收保持独立。新固定APK及新正文尚未完成核验时，legacy附件缺少固定资产返回失败属于预期保护，源码修复不构成发布完成或设备通过。

## 获取页面入口一致性

首预览解析与外部页面入口复用`ProjectChannels.FIRST_PREVIEW_PAGE`及同一允许页谓词，接受固定首预览、项目源页、发布目录和规范`vX.Y.Z`页面。HTTP、其它仓库、未知预览tag、查询参数和fragment仍被拒绝；外部应用缺失或拒绝打开时保留原失败处理，不发出安装Intent。

既有受控目录正常方法检查解析后的`releasePage`可以通过实际入口策略，并保留单次目录请求、零资产请求和原异常边界；正式目录方法检查其页面仍可打开。方法身份与期限保持，新增断言尚未云端执行或设备验收，不增加原AC通过数。
