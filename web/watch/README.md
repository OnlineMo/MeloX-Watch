# MeloX Watch 界面参考

本目录保存最终手表界面的浏览器参考。圆屏与方屏共用播放、队列、歌词、资料库及设置；原始 TypeScript、TSX、CSS 和八张演示封面保持最终参考字节。演示曲目、艺人及歌词为虚构内容，音频在浏览器中合成。浏览器操作与 Android 应用验收分别记录。

构建环境固定为 Node.js 24.11.0、npm 11.6.1，依赖沿原 `package-lock.json` 固定。源码与参考资源沿仓库 GPL-3.0 许可；依赖和字体的原许可见 `THIRD_PARTY_NOTICES.md` 与 `licenses/`。

```sh
cd web/watch
npm ci --ignore-scripts --no-audit --no-fund
npm run build
```

构建输出为 `web/watch/dist/`，Pages 路径固定为 `/MeloX-Watch/watch/`。部署时仅把 `dist/` 内容复制到静态站点的 `watch/`；`web/index.html` 和 `web/companion/` 由同一静态包提供。部署不携带 `node_modules/`、源码审查材料或本地配置。

Inter 与 Nunito 作为固定本地字体提供，保留原字体栈及系统中文回退。页面不启用分析、遥测或外部请求。本地文件、背景、歌词和索引仅在当前浏览器保存；文件写入及删除沿界面中的明确动作处理。

打开预览后可切换双屏、圆屏、方屏及设备参数；菜单、运输控件和方向键继续使用原交互。浏览器的 APE/DSD、系统音频后端及真实 LAN 接收能力与 Android 实现分别处理，页面保留原有能力说明。
