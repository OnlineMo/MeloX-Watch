# MeloX Watch

**面向 Android 智能手表的本地与在线音乐应用。** 以 Apple Music 风格组织播放器、曲库与歌词界面，优先设计圆屏交互，同时兼顾方屏布局。独立的本地播放无需 Google 服务、账号、网络或手机伴侣。

[下载 ARM64 APK](https://github.com/OnlineMo/MeloX-Watch/releases/download/preview-0.0.3/MeloX-Watch-arm64-v8a.apk) · [下载 ARMv7 APK](https://github.com/OnlineMo/MeloX-Watch/releases/download/preview-0.0.3/MeloX-Watch-armeabi-v7a.apk) · [静态 UI 预览](https://onlinemo.github.io/MeloX-Watch/) · [网页伴侣预览](https://onlinemo.github.io/MeloX-Watch/companion/)

## 在手腕上听音乐

- **本地音乐**：围绕完整曲库、歌曲检索、歌单与播放队列，提供封面、歌词、播放进度和音量控制；本地音乐与在线账号独立管理。
- **在线音乐**：接入网易云音乐，在线功能按明确操作启用，保持本地播放独立可用。
- **自配置 Meting**：默认关闭，按需连接自行配置或自托管的解析服务，不内置公共解析端点。
- **手表交互**：播放器分页、侧滑返回、触摸控制与表冠设置；按实际屏幕和输入能力适配，无表冠设备保留触摸操作入口。
- **外观与性能选项**：统一的玻璃控件、页面过渡及歌词样式，提供模糊和曲线缩放开关，便于按设备性能选择显示效果。

## 下载与预览

当前下载为 `preview-0.0.3` ARM Release 预览，使用正式包名和签名，关闭调试。按设备实际支持的 ABI 选择 `arm64-v8a` 或 `armeabi-v7a`，安装对应 APK。

静态 UI 预览展示手表界面与网页伴侣的页面和交互设计，不提供在线音乐服务。实际音乐播放使用 APK；功能验收、设备测试及发行记录见[实际状态](docs/13-仓库状态.md)，预览不代表完整功能和所有设备均已通过验收。

## 独立播放与隐私

MeloX Watch 面向 Android 智能手表，不绑定厂商或型号，也不要求安装手机伴侣。适配依据实际 Android API、ABI、窗口形状、尺寸及输入能力，具体兼容性以对应设备测试为准。

本地播放保持离线独立。在线账号、联网辅助和自配置 Meting 分别启用；设备连接信息与诊断资料不自动上传。

## 文档与参与

- [产品范围](docs/02-产品需求与范围.md) · [完整本地功能](docs/21-本地播放器全量需求整合.md)
- [实际状态与发行证据](docs/13-仓库状态.md) · [测试验收](docs/06-测试验收与风险.md)
- [社区验收待办](docs/testing/社区验收待办.md)：认领案例，提交与实际 APK 绑定的测试报告。
- [贡献指南](CONTRIBUTING.md) · [技术架构](docs/03-技术架构与接口.md) · [构建与发布规范](docs/10-仓库治理与发布.md)

## 友链

MeloX 的其他平台项目：

- [MeloX-Android](https://github.com/MeloX-Third/MeloX-Android)：Android 版。
- [MeloX-Windows](https://github.com/MeloX-Third/MeloX-Windows)：Windows 版。
- [MeloX-Linux](https://github.com/MeloX-Third/MeloX-Linux)：Linux 版。

## 许可

本仓库采用 GNU GPL v3，完整条款见 [LICENSE](LICENSE)。
