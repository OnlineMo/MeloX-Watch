# CI-SCREENSHOT-01：手表界面对照

根据逐页面比对与少量定点复验流程，采用已有稳定 Debug 原件、临时云端模拟器和一个离线对照归档。场景清单驱动实际点击与滑动，不用说明页代替页面跳转。

截图工具独立编写，不增加应用运行时依赖。场景清单与原件绑定用于复现同一页面，界面图像只保留在有期限的 Actions 归档中。

## 执行与输出

1. `request.py` 校验两份 producing source/run/attempt 与场景选择，最多三个布局。
2. `fetch.py` 从成功的 main/contribution Cloud build 取得原始 Watch APK，检查归档、manifest、APK 哈希和稳定 Debug 证书。不编译应用，不重新签名。
3. `boot.py` 新建云端 AVD，配置圆屏、圆屏大字或方屏。`capture.py` 只接受 Actions 和本机 emulator 序列；安装前再次核对布局、包名与原件哈希。
4. 两个版本按同一清单执行；每个场景保留时间、结果与图像哈希。失败不会冒充成功截图，两个版本均尝试采集。
5. `gallery.py` 输出 `index.html` 和来源 manifest。点击场景或布局直接切换，支持更新前、更新后及并排；来源信息折叠显示。结果在当前运行的 `ui-compare` 归档和 Actions 摘要中打开。

支持 `core`、`settings` 或具体场景 ID，例如：

```text
python scripts/screenshots/capture.py plan --config scripts/screenshots/scenes.json --only settings
```

首批包含菜单、本地音乐、设置、音频、播放器外观、关于及本地帮助。原生关于入口固定进入总览；本地帮助直接进入正文，返回原调用页。旧版本到达旧总览时可保留其实际对照画面，不把截图状态换算为功能验收。

## 隔离与预算

工具不读取本地连接记录、真实设备、原音乐或私人参考资料；云端 AVD 没有账户和私有库。子进程只获得必要工具环境，不继承 GitHub 凭据。配置使用闭合 schema、有限精确文本行匹配和整数坐标，不能执行场景中的命令或正则。

三组布局共用相同原件；每组复用一个 AVD，两个版本各有六分钟采集预算。SDK 启动十分钟、矩阵 job 三十分钟，异常保留已有产物；不取消其它运行或自动重跑。传递产物只保留一天，最终对照归档十四天；不向 Git 历史写入截图。

每次只收当前 workflow run/attempt 的中间产物，拒绝旧 attempt 回放。归档路径、大小、重复成员、链接及 PNG 尺寸/CRC/哈希均校验。界面对照最多96张、最终50 MiB。圆形 CSS 遮罩属于浏览效果，窗口形状由新 AVD 的实际配置核对；不据此授予真实手表、触区、性能或原256项验收通过。

## 工作流维护

工作流草案位于 `.ci/screenshots/proposals/screenshots.yml.txt`。根据 AGENTS 的工作流路径约束，普通 PR 不修改 `.github/workflows/` 或 `.github/actions/`；工作流通过独立 Actions Issue 和所有者维护路径安装。

独立 `actions/screenshots` 维护分支用于 push 试运行，数据位于 `.ci/screenshots/request.json`。首轮选择菜单和本地音乐，共十二张；安装准备失败，没有成功截图。包查询改为精确匹配包列表，缺包按空列表处理，查询、卸载和安装分别使用固定错误码。后继请求覆盖七个场景，共四十二张，实际结果另记。

工作流尚未安装到默认分支时，`workflow_dispatch` 入口不可用。试运行后按 `docs/10` 的 Actions Issue 路径，将同字节工作流落实到 main/contribution、分别验证并读回保护；维护分支不能替代该正式安装步骤。

新请求只选择明确原件，不重写长期分支或 tag。工作流和工具从已审所有者来源取得，不执行待比较应用仓库中的构建脚本。运行只需要只读 contents/actions，结果通过标准 artifact action 上传；不授予签名秘密或长期写凭据。

代码检查、云端首次采集、逐页视觉审查和真实设备验收分开记录。当前本批脚本及离线浏览已完成检查，首次实际云端采集仍待取得。
