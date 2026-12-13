# Android TV 官方布局与组件复用

界面按 Android TV 官方布局模板组织，保留 Novum 黑白主题、加粗后的矢量字标和现有业务。JetStreamCompose 参考版本为 `c2987fd91dc64e4e9249bf421bef1860840f3898`；示例的页面结构与遥控器焦点模式适配到 Novum，示例占位业务不替代实际播放、账户和媒体库功能。

| 页面或区域 | 对应官方模板 / 示例 | 实现 |
| --- | --- | --- |
| 一级导航 | 左侧叠加层；模态抽屉式导航栏 | TV Material `ModalNavigationDrawer`、`NavigationDrawerItem`；取代全局上栏 |
| 首页 | Browse；精选内容 + 媒体行 | Hero 后接纵向内容簇；左右浏览同行，上下浏览各行 |
| 影片与剧集详情 | Content details | 左侧标题、元信息、短简介和动作；右侧主视觉；Hero、选集、演职员在同一纵向列表 |
| 演职员 | JetStream `CastAndCrewList.kt` | `ClassicCard` 竖卡、图下左对齐姓名/角色、3dp焦点框、不放大；保留人物作品入口 |
| 设置 | JetStream `ProfileScreen.kt` | 32% 左侧分类 + 右侧选项；分类获焦预览，确认/右键进入，返回先回分类 |
| 播放 OSD | JetStream `VideoPlayerMainFrame.kt`、`VideoPlayerSeeker.kt` | 底部两层：标题/操作；播放键/时间/进度/剩余时间 |
| 播放退出确认 | Alert | 全屏中性底、居中作品图、标题、说明和动作；默认聚焦取消 |
| 媒体库、搜索结果、收藏 | Grid | `LazyVerticalGrid` / 海报网格；工具栏、筛选与排序位于内容之上 |
| 日历 | 左列表 + Grid 主从布局 | 左侧星期、右侧当天内容网格 |
| 同播 | Actions | 左侧说明/邀请码，右侧输入/房间动作；窄视口纵向排列 |
| 登录和通用选项 | 居中表单、卡片选择、Center overlay | TV Material 输入/卡片/单选列表；保留登录与服务切换流程 |

模态导航收起时保留图标轨；展开时覆盖内容并绘制遮罩，不推移页面。搜索位于顶部，主要目的地居中，设置位于底部。移动焦点不会切换目的地，确认才导航；内容左边界进入抽屉，右键或返回收起并恢复内容焦点。详情、人物、网格子页、登录和播放器使用完整画布。安全区、图片预取、稳定列表 key 和大字体处理沿用共享组件。

设置行使用官方 `ListItem` 与 `Switch`，整行承接遥控焦点，禁用项跳过；开关左关右开，档位左右调整。账户、界面、播放、字幕与弹幕、网络、团队和关于中的原有选项、持久化和对话框继续使用现有实现。右侧页面独立滚动，标题固定。

演职员标准槽宽144dp，包含124dp卡与20dp间距，卡比例1:1.8，标准图片区占72.5%，图下10dp留白，文本左右12dp。系统字号放大时为姓名和角色保留完整行高并压缩图片区。无照片使用灰底人形，有人物编号时可打开作品页。

播放 OSD 的控制节点保持常驻，显隐不重建焦点树。日常 OSD 聚焦作品与控制，不显示实时网速或缓冲秒数；实时网速、缓冲量与内核诊断在信息页按需查看并持续更新。Novum 的缓冲状态圆弧、进度缓冲段、快进/快退、倍速、画幅、ClearLogo 和所有设置能力继续保留。JetStream 未提供同等功能的播放设置面板，Novum 保留右侧紧凑面板：屏宽42%、最大420dp、视口高度90%、右侧24dp安全边距；内部继续使用官方 TV 行与芯片。字幕、轨道、版本、选集及数值微调可通过遥控器操作。

播放退出提醒独立使用全屏 Alert，不改变其他业务确认框。作品横图来自当前内容；剧集优先使用剧级主视觉。没有作品图时回落 ClearLogo，极小视口叠加大字号时先保证标题、说明和两个操作完整可见。返回或取消继续播放，确认才退出。

参考：

- [Android TV 布局模板](https://developer.android.com/design/ui/tv/guides/styles/layouts?hl=zh-cn#layout-templates)
- [内容详情](https://developer.android.com/design/ui/tv/guides/styles/layouts?hl=zh-cn#content-details)
- [模态抽屉式导航栏](https://developer.android.com/design/ui/tv/guides/components/navigation-drawer?hl=zh-cn#modal-navigation-drawer)
- [JetStreamCompose 源码](https://github.com/android/tv-samples/tree/main/JetStreamCompose)
- [JetStream Figma 设计文件](https://www.figma.com/community/file/1236080717929618236/jetstream-streaming-app)
- [JetFit Figma 设计文件](https://www.figma.com/community/file/1237433831695839696/jetfit-fitness-app)

JetStreamCompose 源码采用 Apache 2.0 许可；Figma 社区设计作为视觉参考，未导入示例影视图或健身素材。
