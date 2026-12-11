# Wear 设计参考与界面收尾

依据 [官方 Wear 设计入口](https://developer.android.google.cn/design/ui/wear?hl=zh-cn)，补充小屏、响应式布局、旋转输入和可访问性的检查。视觉与交互基线继续采用正式 `web/watch`；具体预算与验收条件统一读取 [14](../14-性能优先与资源预算.md) 和 [15](../15-界面设计与视觉验收.md)。

| 检查对象 | 落地要求 |
| --- | --- |
| 圆屏与窗口 | 首帧使用已读形状；列表按当前绘制位置保持固定可见间距，中央完整操作可达。分别检查真实圆形裁切、方形窗口和系统大字。 |
| 信息与触控 | 主要动作容易发现；图标、文字与状态统一。核验独立热区及相邻边界，避免可见按钮落入输入死区。 |
| 播放器与表冠 | 音量模式保持播放器几何；旋转输入按当前焦点、页面和设置分派。列表滚动不能代替音量、进度或切歌验证。 |
| 页面与动画 | 滑动期间连续呈现前后页面；取消返回原状态，完成返回保留列表位置。隐藏页面只保留必要绘制，不继续业务或接收输入。 |
| 背景与模糊 | 播放页、歌词、队列和菜单分别对照 Web；动态模糊关闭后停止对应工作，静态背景参数保持独立。 |
| 收尾顺序 | 逐页面、状态和交互列出差异，定点修复，再复查；图片、静态关系或源码审阅不能代替实际操作与帧耗时证据。 |

官方入口包含 Material 3 Expressive、应用及功能块的设计资料。本项目采用其中适合小屏的布局和交互原则，现有控件继续复用自己的视觉实现；没有增加 Wear OS、GMS 或功能块前置条件。

参考入口：

- [响应式与自适应布局](https://developer.android.google.cn/design/ui/wear/guides/foundations/adaptive-design?hl=zh-cn)
- [旋转输入](https://developer.android.google.cn/training/wearables/compose/rotary-input?hl=zh-cn)
- [可访问性](https://developer.android.google.cn/training/wearables/accessibility?hl=zh-cn)
- [媒体控制](https://developer.android.google.cn/design/ui/wear/guides/patterns/media/controls?hl=zh-cn)

本记录新增收尾依据，不宣布逐页比较、性能或真实手表验收通过。
