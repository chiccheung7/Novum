# Android TV 原生组件复用

本轮对照 Android TV 设计指南、JetStreamCompose（c2987fd91dc64e4e9249bf421bef1860840f3898）及 Jet Fit 设计样例。保留项目的黑白视觉主题，交互交由 AndroidX 官方组件负责。

| 项目用途 | 官方能力 | 项目定制 |
| --- | --- | --- |
| 全局顶部导航 | TV Material TabRow、Tab、PillIndicator | onFocus 选择类型安全导航目的地；NavHost 按标签顺序横向滑动；共享栏随页面滚动收起 |
| 主操作 / 图标操作 | TV Material Button、IconButton | 品牌颜色、圆角、尺寸和禁用时跳过焦点 |
| 海报 / 服务选择 / 设置分类 | TV Material Card | 海报比例、元信息、品牌素材与焦点边距 |
| 筛选条件 | TV Material FilterChip | 胶囊外观与当前条件 |
| 音轨、字幕、选集和普通设置项 | TV Material ListItem | 行尾数值、已看标记和当前选中标记 |
| 浏览行、网格、滚动页 | Compose Foundation LazyRow、LazyColumn、LazyVerticalGrid | 唯一稳定 key、图片预取及电视安全区 |
| Hero 精选区 | TV Button、CarouselDefaults.IndicatorRow；Foundation 布局 / 焦点系统 | 等待背景加载后计时、焦点确认期延长、静默刷新时保留操作目标 |
| 沉浸式内容展示 | 官方样例的焦点联动背景与 LazyRow 组合 | 首页既有全屏背景和作品信息联动 |

官方 NavigationDrawer / ModalNavigationDrawer 用于左侧全局目的地导航。本项目已明确采用顶部标签导航，因此不增加重复的左侧主导航。播放器右侧的设置面板包含数值调节、轨道切换和播放状态，并非全局目的地抽屉，保留该面板并复用其中的 ListItem / FilterChip / Button。

TV Material 1.1.0 的 Carousel 会在获得焦点时暂停自动轮播，且自行重建活动页。项目现有精选区要求在确认期延长后继续轮播、图片加载完成后再计时、数据刷新期间保留 CTA，因此保留这部分业务协调逻辑；分页显示使用官方 IndicatorRow。官方沉浸式列表指南未提供同名可直接调用的原生组件，其样例也是基础列表与背景联动的组合。

参考：

- [Android TV 设计](https://developer.android.com/design/ui/tv?hl=zh-cn)
- [官方样例概览](https://developer.android.com/design/ui/tv/samples/overview?hl=zh-cn)
- [JetStreamCompose 源码](https://github.com/android/tv-samples/tree/main/JetStreamCompose)
- [标签页](https://developer.android.com/design/ui/tv/guides/components/tabs?hl=zh-cn)
- [精选轮播](https://developer.android.com/design/ui/tv/guides/components/featured-carousel?hl=zh-cn)
- [沉浸式列表](https://developer.android.com/design/ui/tv/guides/components/immersive-list?hl=zh-cn)
- [抽屉式导航](https://developer.android.com/design/ui/tv/guides/components/navigation-drawer?hl=zh-cn)
