# TEST-PREVIEW-01：首个公开测试预览

2026-12-06 已确认首个公开手表测试预览和浏览器界面预览的独立范围。可直接选用已经核验的稳定 Debug Watch APK，不等待完整首版、正式候选或手机 APK。128项需求、256个原AC、真实设备、完整首版的手表＋手机正式候选及独立批准继续按10/12/21验收，readiness不因测试预览改变。

本记录保留2026-12-06首稿的提案快照；该首稿中“尚未执行”不转作后续实际状态。工作流文件没有通过普通主题PR修改。实际维护、云端执行、公开下载和浏览器/设备观察分别在[仓库状态](../13-仓库状态.md)补证。

## 已核验输入与当前设置

首个预览固定初始来源 `6d82c51e3e537e4d5626104bc0bf8c68c1b2d271`，Cloud build `47643885658/1`，signed artifact `15985832764`。Watch SHA256为 `e546f8291e3b51b13a02bd70239ecb7c5764987f4615c3c67c762c42eb4193c3`，31002837 B，包名 `io.github.onlinemo.meloxwatch.dev`，APK版本 `0.0.1 / 1`，固定Debug证书 `ebc8227eb1ed5f7a1cda29d28bbd44a6b03d11aa46b9af9e607ef200166597ef`。独立核验摘要SHA256为 `16b2888352a5a755ebaa7dd16e087437ad1b2ff1dec10df1b08b163f15d1977d`；原始材料保持ignored本地。

2026-12-06首稿的认证读回记录为repository immutable-releases `enabled=false`、Release清单为空。此前`enforced_by=null`是读取未存在字段造成的误记，不能证明owner enforcement状态；实际字段为`enforced_by_owner:boolean`。2026-12-07完整设置读回核得`enabled=false`与`enforced_by_owner=false`，回执SHA256为`edf3f7e261519a54fd9907fcf9faf9b8864b6edc8233e4097bfeda6dd0af3035`。这些读回只证明各自当时状态，不把失败、缺失、null或403当false；发布前证据按下述有界所有者观察契约重新取得。未关闭或放宽仓库immutability设置。

源构建已经含两端APK，用它核对云端隔离不表示手机端完成；本测试预览只选择Watch角色，Release和latest链接都不发布手机APK。Debug签名不是正式Release证书，API/ABI打包信息不是实测兼容声明。

## 唯一一次滚动首预览

- 首个tag为 `preview-0.0.1`，第一次创建时指向上述初始source，后续永不移动或删除。版本文件和开发分支不因预览改写。
- 验证job仍封存包含完整source、run、attempt和SHA256文件名的精确Watch APK与脱敏manifest。首个公开Release只保留最新Watch APK，下载名固定为 `MeloX-Watch-preview.apk`；manifest不作为JSON附件公开，完整来源与核验信息放在正文的折叠区。正文直接披露最新source、run/attempt、APK SHA256、原tag source和实际APK版本。
- `preview-0.0.1`在同一GitHub prerelease覆盖更新，最新来源必须沿既有来源向前。覆盖先上传带原producing tuple/hash及本次publication run/attempt的临时APK，再按GitHub元数据和重新下载的原字节核验；重新核对同一有效观察、当前main和原tag后，才删除旧固定名APK、将已核验临时APK重命名为固定下载名，并再次下载核验。
- 新固定APK核验通过后，只清理严格识别的旧source/run/hash预览APK、JSON及临时预览资产；未知附件不在清理集合。每次写请求只执行一次。删除固定名与重命名是独立API操作，固定下载入口可能短暂不可用；失败时保留已核验临时或固定APK，由下一次精确同输入继续重命名、清理或正文发布。恢复查找所有publication run/attempt留下的同producing source/run/attempt/hash暂存APK，核对每份的元数据和实际原字节；多份全部一致时复用最早资产，任何部分上传或差异副本均阻断，不以重新上传绕过。已完成的相同输入只核对固定字节并补齐缺失步骤，不重新上传或改tag。
- 只有 `preview-0.0.1`获得这一滚动权限。其后预览使用严格递增的 `preview-x.y.z`，各自新建Release；已有后续预览必须保留原source、producing run/attempt/artifact、完整manifest及APK hash。草稿先上传完整manifest再上传APK，恢复只补同输入缺项；已有APK却缺原manifest、不同资产集合或原字节差异均阻断。完整已发布的同输入核验后无写返回，不再次上传或修改Release正文。
- 预览版本与APK内开发版本分别记录。首预览中的新source不借重新签名或修改APK版本制造更新；需要新的开发版本时仍走所有者版本提案与云端构建。
- 每次均为 `prerelease=true`、`make_latest=false`；项目稳定版本入口和正式 `vX.Y.Z`历史不被测试预览替代。现有政策拒绝非规范 `v*` tag，因此另用 `preview-*`，并为该范围新增禁更新/删除且无永久bypass的tag保护。

仓库Release immutability与tag保护不同。启用前者后会限制已公开Release的资产变更，与首个滚动预览的覆盖更新契约冲突。若发布前读回已启用或目标Release为immutable，脚本停止并记录实际阻断，不自动关闭设置。保持不可变Release的替代只能另行明确决定资产托管/新版本策略；不能宣称已满足“同一Release覆盖更新”。

## 首预览的有界所有者完整保护观察

首轮Watch预览`47685039754/1`的verify在`GET /immutable-releases`取得HTTP403，publish跳过，没有tag或Release写入。该端点需要Administration read；短期`GITHUB_TOKEN`没有此权限。repository普通元数据没有这个字段，`Release.immutable`仅描述具体Release；draft的`immutable=false`不能证明仓库设置已关闭。

v1设置观察修复后，新运行`47695097071/1`的verify成功，publish在完整GraphQL保护查询报错，仍没有tag或Release写入。同一完整查询用既有owner本地认证成功；通用云端错误没有标明具体拒绝字段，不能猜测。公开ruleset读可能隐藏`bypass_actors`，缺失字段或当前调用者不能绕过不能证明所有主体无绕过。因此不改仓库设置、不增branch ruleset，而将仅首预览的观察显式迁移到v2完整保护证据；v1声明不能授权新实现。Issue #110原body SHA256 `6013d63cee7db99a30442b0e2f465167cb7e309ad934242f2da61168f433495c`保持，它原已规定完整main/contribution/tag保护与发布不取admin权限。

仅对可滚动首预览`preview-0.0.1`，所有者在新正常main提升及门禁后，用既有本地admin认证实际读取immutability、main/contribution完整REST与有效GraphQL保护、完整ruleset清单及每个detail。共享collection函数连续读取两套完整状态；所有detail均读两次并严格比较验证后的完整canonical状态，不能只比ID/name。`observed_at`取第一次管理读取前的UTC整秒；不从较晚的最终读回重新计时。缺数据、未知shape、不同状态、额外ruleset或读失败均阻断。实际原响应只留ignored本地；通过严格核验后才提取公开字段，无actor/私人信息或原始响应上传。管理员令牌不进入工作流，不新增PAT、secret、workflow权限或Action。

REST保留实际存在的签名、linear-history、creation、fork-sync及lock字段，以及管理员强制、PR、stale-dismiss、会话解决、strict、无force/delete及两项真实Actions检查；不补造不存在的PR-bypass数组或restrictions。若数组实存，必须完整且为空。有效GraphQL必须精确匹配分支，三组allowance/conflict的`totalCount`均为真正整数0；PR批准数亦为整数0，不设code-owner/last-push自审死锁。两项检查必须恰为`cloud-gate`和`pr-policy`，App的整数ID/slug必须匹配当前真实云端Actions App（已核15368/github-actions），不能只让声明内部自洽。两个既有tag规则均为Repository来源、active、仅ref_name条件、update/deletion限制，且`bypass_actors`字段实际存在、类型list且为空；清单、detail、来源、条件及全部限制精确固定，额外限制不被忽略。

所有者在公开Issue #110追加带`TEST-PREVIEW-01-PROTECTION-OBSERVATION-V2` marker的结构化声明。v2运行`47702620056/1`的verify通过，publish首次复读Issue时取得`HTTP403: rate limit exceeded`，63秒内结束，tag/Release清单仍为空；这是匿名读取限流，不是新的保护查询错误。后继实现让固定GitHub HTTPS Issue端点使用两job已传入的`GH_TOKEN`（短期`GITHUB_TOKEN`），不新增长期凭据或权限；token只放Authorization header、不记录、不跟随redirect，云端缺token即阻断，本地tokenless只读仍可匿名执行。GitHub官方REST Get an issue明确允许公开资源在未授予Issues权限时读取；不因此扩大现有job权限，实际新云端读取仍须另验。

Issue作者/原body hash、完整有界评论清单与GitHub服务端作者身份均核验。no-cache、严格唯一JSON key、最多四页/每页100条、每个响应不超过1 MiB/每次15秒、声明不超过32 KiB均保持；超界、缺页、redirect、读失败及歧义都阻断。不通过token切换、自动重试或旧source重发绕过失败。官方接口依据为[Get an issue](https://docs.github.com/en/rest/issues/issues#get-an-issue)。

声明必须绑定schema_version整数2、kind `watch-preview-complete-protection-observation`、repository、OnlineMo/id143324986、Issue #110、精确当前publication main SHA、预览版本、原稳定source/run/attempt/artifact/Watch SHA256、实际`enabled=false`及`enforced_by_owner=false`两项布尔值，以及完整canonical保护状态。数字字段严格区分int、float和bool。GitHub `created_at`必须在最早实际观察之后0–30秒内，且与`updated_at`相同；expiry固定为观察时间＋600秒。静态policy固定证据来源、边界及已审保护身份，不保存“实际设置已关闭/保护已通过”结论。

只接纳完整当前清单中的最新仍存在的owner声明；较新的owner声明即使格式无效也阻断旧证据回退。非owner评论不授予许可。REST不能证明首次读取前是否存在已删除的较新撤销记录，因此所有者同时承诺在有效窗内保持immutability、两个分支完整保护、全部ruleset及publication main source不变，不编辑/删除该声明或后继撤销记录；撤销只能追加并保留。四项hold必须为实际布尔true。该证据明确是最多10分钟的可信owner-admin观察，不冒称workflow实时重读admin保护，也不隐瞒比直接API读回更宽的观察至写入窗口。

verify在取APK前核观察与精确选择，并将comment ID/body SHA、publication SHA、producing tuple及完整canonical状态封入`verification.json`。公开实时repository visibility、当前main SHA、真实owner promotion、cloud-gate及trusted pr-policy来源校验继续执行；预览guards保留正式保护函数原有的有界metadata校验语义。该小段按独立测试预览范围保留，避免修改正式发布脚本或为CI分类器新增免构建规则。publish重新取得当前真实Actions App ID，在首次写请求前、固定资产替换前、历史附件清理前及body发布前重新读取最新声明，严格比较同一完整seal及其有效时间；写后再次核验。原声明消失、被编辑、被替换、latest变更、source/tuple不同、stale/future或未知保护均停止，不能用更新声明替换已封存的许可。目标Release的`immutable is False`、原tag、已识别资产摘要及选定APK原字节与签名核验仍独立执行。

后续不滚动的新预览不继承此例外，继续完整privileged保护路径；不借draft状态推定仓库设置，已有Release不可变时仍拒绝追加。正式`release_evidence`全文件和CI applicability分类器保持原字节；完整GraphQL/tag保护路径继续必需，没有skip/default/fallback。本修复不修复或验收正式链路的权限合同；正式实际publication/candidate链仍未验收。

此变更只修首个实验预览的证据取得方式，正式candidate/release、版本、证书及readiness契约保持原值。声明由所有者在新实际main来源上另行生成；旧失败run不因代码修复而重跑或补记通过。

## 云端分工

[策略和发布脚本](../../.ci/preview/publish.py)置于已经要求所有者PR的`.ci/`路径。现有适用性分类对这类预览/静态Web变更执行政策检查并跳过Android；它不会放宽任何Android输入检查。正式candidate/release脚本、版本文件、证书pin和readiness保持原契约。

`Owner test preview`仅OnlineMo/id143324986在main手动触发。只读verify job从成功的同仓库main/contribution Cloud build取原稳定Debug归档，复核run/attempt/actor数字ID、编译/签名/gate、GitHub归档摘要、签名前来源、完整测试归档、Watch包名/版本/证书/ABI/许可及选定hash。它只封存Watch APK和脱敏manifest；首预览manifest供隔离publisher核验和正文披露，手机包不进入待发布集合。

全新publish runner只checkout受控CI工具/配置/报告，不checkout应用或Web目录，不运行构建或签名脚本。只有这个job获得短期`GITHUB_TOKEN contents:write`；没有PAT、签名秘密或长期写凭据。它重新核验只读job的精确产物和当前main治理、实际保护、初始tag、已有资产摘要。首预览按临时上传→原字节核验→固定名替换→原字节复核→已识别历史附件清理的顺序完成，然后更新同一Release body；后续新版本保留既有独立发布路径。写请求不自动重试；失败由下一次精确来源恢复处理。

正式发布和测试预览共用`owner-release`并发锁，`cancel-in-progress=false`，不取消现有运行。发布脚本不会将测试预览转成正式candidate或补填完整产品验收。

## 浏览器预览

公开入口为 `web/index.html`、`web/watch/`、`web/companion/`。Web伴侣优先提供，本地HTML作为过渡预览；Apple界面方向、WristTune实现参考与Watch设计目标由对应界面任务保存明确来源。页面效果、浏览器实际功能与原生手机/手表互操作分别记录，手机APK发布不替代Web交付。

`Owner Web preview`是另一个main手动入口。prepare job仅contents/pages只读，复制该source的已提交普通Git blob，不收集ignored材料；拒绝符号链接、submodule、隐藏文件、已生成dist/node_modules输入、额外顶级目录和超预算内容。唯一普通源码例外为已审`web/watch/.gitignore`，仅暂存构建排除规则，不进入托管dist。在独立暂存目录使用固定Node24.11.0/npm11.6.1和原lock执行`npm ci --ignore-scripts --no-audit --no-fund --include=dev`与`npm --ignore-scripts run build`，不运行Android构建/签名。包管理器pre/post生命周期关闭，explicit build仍按已审代码执行；子进程不接收GitHub/npm秘密令牌，期限/日志预算或取消发生时回收进程组。

已核验的Watch前端合同为`web/watch/package.json`与`package-lock.json`，原lock SHA256 `f2b1a61a23c185c3e949a550976c00032e8abd9402d8cb9f47ecf9ec3384038c`、165条记录，base为`/MeloX-Watch/watch/`。实际对应构建产出12份static文件，inline index.html为2971506 B；该界面任务的本地构建/浏览器证据不冒称新Pages云端部署。CI仅将该source的`watch/dist`输出拷到站点`watch/`，另组装普通顶层入口和静态companion；watch src、npm输入、node_modules和输入dist不进入托管产物。来源/Node/npm及最终文件hash另留manifest，构建不得修改冻结源码。

Pages upload action会解引用链接，因此上传前再次拒绝输出links/hardlinks/隐藏及超预算文件。当前Vite singlefile内联script/style/font/image按原界面构建保持，不额外施加会阻断bundle的self-only CSP；原生真实浏览器连接与其CSP在相应功能合同另验。

前端安装预算300秒、显式build预算120秒，分别保留进程组清理；完整prepare job上限10分钟还覆盖checkout/固定Node和解析器准备。静态入口/companion与Watch输出合并后连同provenance总文件数不超过2048、总内容不超过50 MiB。

deploy job只运行固定SHA的GitHub Pages action，只有`pages:write`与`id-token:write`，没有contents写权限、checkout、npm或仓库程序。Pages Settings的GitHub Actions来源及`github-pages`环境由所有者在Actions Issue维护，工作流的configure-pages `enablement=false`，不自动增权限或传PAT。Pages成功后再核对公开URL、三个入口和source/run/文件摘要；未部署前Release body不加入可用性链接。首个Watch测试预览可先独立发布，Pages完成后再通过同一预览workflow补充body中的公开Web链接。

Pages正式服务使用普通部署，不能启用deploy-pages的尚未公开PR-preview参数。公开地址为项目Pages路径；若未来使用自定义域名，另行授权并评估。

## 实施与验收状态

1. 本主题只提交策略/脚本/政策回归及说明；工作流草稿保存在`.ci/preview/proposals/`，供Actions Issue逐字节审阅。
2. 通过Owner PR、contribution→main提升；通过新Actions Issue在两长期分支维护同样工作流，并读回预览tag保护、Pages配置和原保护。其后正常同步/状态提升使发布逻辑main有真实promotion和policy/gate证据。
3. 执行Pages与测试预览的独立云端入口，记录各自source/run/attempt/artifact/hash和公开读回；本次尚未执行。
4. Android安装、声音/长播、圆屏、性能、Watch X2/真实手机与全量原AC保持独立待验，不从公开下载成功反推产品通过。

正式首版门槛仍在[10](../10-仓库治理与发布.md)、[12](../12-首个公开版本与责任清单.md)、[21](../21-本地播放器全量需求整合.md)。
