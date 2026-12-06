# [Actions] TEST-PREVIEW-01 Watch测试预览与Web Pages

本文件是可审阅Issue正文提案，尚未创建Issue、维护workflow、修改保护/Pages设置或发布。独立测试范围为首个Watch预览和Web伴侣/Watch界面预览，原生手机APK明确排除。

## 原因与范围

原Owner release只能发布正式已验candidate，不能为尚未完成128项/256AC的稳定Debug提供独立测试预览；该正式门槛保持。另建测试预览入口，选用原稳定Watch字节。首个 `preview-0.0.1`允许追加来源/运行/hash命名资产并更新latest body；tag及已有资产不改。后续预览需更高预览版本。

新工作流仅有两个目标路径：`.github/workflows/test-preview.yml`、`.github/workflows/web-preview.yml`。不修改现有Actions或正式release工作流。所有PR仍不得新增/修改/删除/重命名workflow/action；本主题PR只提供下列草稿和受控脚本。

## 精确附件

- [test-preview.yml完整草稿](../../.ci/preview/proposals/test-preview.yml.txt)，维护时原字节写到目标test-preview.yml。
- [web-preview.yml完整草稿](../../.ci/preview/proposals/web-preview.yml.txt)，维护时原字节写到目标web-preview.yml。
- [独立工作流守卫](../../.ci/preview/guards.py)与[Watch原字节发布](../../.ci/preview/publish.py)。
- [普通Git源码暂存/锁定前端构建/静态输出封存](../../.ci/preview/site.py)、[固定Web工具链](../../.ci/preview/web-toolchain.json)与[测试预览政策](../governance/TEST-PREVIEW-01.md)。

当前完整LF草稿摘要如下，普通主题提交后须再逐份对Git blob重核；不得以内容类似替代逐字节维护。

| 维护目标 | 完整草稿SHA256 |
| --- | --- |
| `.github/workflows/test-preview.yml` | `cea77684353f1d72ad33d69017bc1348465526c0f423241c3ac722aa326df5e6` |
| `.github/workflows/web-preview.yml` | `1a3fad37e9e22ad2526d33da83164d7f33b040af9df9205f1d0f9d0ba999e029` |

维护前分别核验两长期分支的已合并脚本和原工作流SHA，不把草稿未部署写成完成。18项本地合成政策检查以及PyYAML6.0.3的两份实际完整草稿解析/边界检查已通过，均为文本/模拟HTTP验证，不是Pages云端或正式APK发布成绩。

## 权限与不可变性

| job | 权限 | 输入与执行 |
| --- | --- | --- |
| verify-preview-input | contents/read、actions/read | 原stable Cloud build，固定工具解析APK和测试/许可数据；无签名秘密/编译 |
| publish-watch-preview | contents/write、actions/read | 仅当前run只读verify封存的Watch集合；短期GITHUB_TOKEN写tag/Release，不执行构建/签名 |
| prepare-web-preview | contents/read、pages/read | 当前main普通Git blob；固定Node/npm、原lock在无秘密/写token的独立暂存目录构建Web；无Android编译 |
| deploy-web-preview | pages/write、id-token/write | 独立新runner，仅固定Pages部署action，无contents-write/checkout/应用代码 |

repository默认令牌只读；签名秘密不进入任何新job，PAT不进入发布或Pages。`owner-release`锁同时覆盖正式发布与测试预览，`owner-pages`独立，均不取消既有任务。

新增active tag ruleset精确覆盖`refs/tags/preview-*`，禁止update/deletion，bypass为空，不禁止正常授权创建；原`v*`及main/contribution规则保持。使用现有所有者维护认证读回；新发布token不增加administration权限。

2026-12-06只读结果：immutable-releases.enabled=false/enforced_by=null，Release=[]。执行前重读；未知或immutable=true阻断滚动首预览。不得在此Issue中默默关闭Release immutability。

## Pages维护

确认Pages采用GitHub Actions部署源及默认项目域名，`github-pages`环境仅允许main部署。configure-pages保持`enablement:false`；若Pages未配置，由所有者执行已审明确设置并读回，不向新工作流传入admin/PAT。

Action allowlist需只加入必要的已审固定来源（如果当前设置已允许则无需改变）：

- configure-pages `983d7736d9b0ae728b81ab479565c72886d7745b`（官方v5所指commit）。
- upload-pages-artifact `7b1f4a764d45c48632c6b24a0339c27f5614fb0b`（官方v4所指commit；内部upload-artifact继续既有固定SHA）。
- deploy-pages `d6db90164ac5ed86f2b6aed7e0febac5b3c0c03e`（官方v4所指commit）。
- setup-node `249970729cb0ef3589644e2896645e5dc5ba9c38`（官方v6所指commit），固定Node24.11.0，关闭浮动版本与包管理器自动cache。

2026-12-06通过GitHub官方仓库的tag对象GET解引用为上述commit，四个精确commit的action.yml已读回；setup-node明确支持固定node-version、check-latest和package-manager-cache=false。不要改用浮动v5/v4/v6或deploy-pages尚未公开的`preview:true`。对应官方原件可按`actions/<name>`仓库与完整SHA复核。

Watch前端合同为`web/watch`原package-lock SHA256 `f2b1a61a23c185c3e949a550976c00032e8abd9402d8cb9f47ecf9ec3384038c`，Node24.11.0/npm11.6.1，原lock安装时关闭生命周期，显式build产出`web/watch/dist`，base=`/MeloX-Watch/watch/`。仅该输出进入站点watch/；顶层与companion静态源码另外封存。构建前后核对冻结输入，输出普通文件和hash再检查；不上传npm源码/node_modules，不提交minified dist。现有本地前端真实build/smoke不代替Pages云验。

## 维护步骤与回读

1. 脚本/策略经过正常Owner PR与main提升，Web三入口和许可/隐私检查完成；现有正式readiness仍false。
2. Owner记录审阅附件SHA，按10的Actions Issue route将同样附件分别落实main/contribution。只有维护被当前保护拒绝时，使用已审最小维护窗口，finally立即恢复；不留永久bypass，不通过PR携带workflow差异。
3. 读回两长期分支全部Actions路径一致；main/contribution严格App绑定policy/gate、零批准数、会话解决、无force/delete/admin bypass及原v*和新preview-*完整规则；另读Pages源/环境与Action allowlist。
4. 正常回同步和状态提升产生可追溯promotion，不能将owner维护commit冒认为正式promotion。新发布脚本要求publication main具有真实promotion和policy/gate证据。
5. 首个Watch预览可先独立发布，web_url留空；Pages三个入口正常可用后，再经同一workflow补充已核公开根URL。首次Watch确认值为 `47643885658/1/15985832764:e546f8291e3b51b13a02bd70239ecb7c5764987f4615c3c67c762c42eb4193c3`。
6. 新workflow运行完整记录source/run/attempt，verify产物id/hash，Release id/tag初始source、上传文件hash和原字节下载；Pages记录其自身source/run和静态文件清单。初次发布、重试同字节、首预览更新新source以及后续版本拒绝滚动分别保留实证。

## 失败与回退

不自动cancel/rerun/dispatch。写请求失败后停止；已创建tag指向不匹配或同名资产hash不匹配时停止，不删除/覆盖。只有缺失的相同来源资产可补传，body latest只在完整本次上传与下载hash核验后更新。

Pages失败保留既有已部署站点与失败证据，不修改tag/APK或设备。workflow需修正时再次走Owner Issue逐字节维护，不回退旧单阶段正式发布，不将政策通过或网页成功记成Android设备/全量AC通过。
