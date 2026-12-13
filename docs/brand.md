# 品牌资源生成

[`tools/brand/novum_brand_banner.svg`](../tools/brand/novum_brand_banner.svg) 是唯一编辑母版：深色背景、`novum-mark` 放映机标识和
路径化的 `NOVUM` 字标。它不引用字体、外部图片或网络资源。更新标识时修改
`novum-mark` 与 `novum-wordmark`；应用图标、TV banner、应用内独立图形和横向图标字标组合都从它输出，避免版本走样。

[`tools/brand/generate.cjs`](../tools/brand/generate.cjs) 是可选的美术资源生成工具，不参与 APK 日常构建。需要 Node.js 和
`sharp` 0.35.5；可以在仓库外安装 Sharp，再通过 `NODE_PATH` 指定它的
`node_modules` 目录。在仓库根目录运行，例如 PowerShell：

```powershell
npm install --prefix "$env:TEMP/novum-brand-tools" --no-save --package-lock=false sharp@0.35.5
$env:NODE_PATH = "$env:TEMP/novum-brand-tools/node_modules"
node tools/brand/generate.cjs
```

脚本重建以下已提交资源：

- `app/src/main/res/drawable/ic_launcher_foreground.xml`：108dp 自适应图标前景，
  透明片孔和播放三角也适用于主题单色图标。
- `core/designsystem/src/main/res/drawable/novum_brand_lockup.xml`：透明背景的应用内横向品牌组合，沿用母版放映机和路径字标，视口比例为 489:130。
- `core/designsystem/src/main/res/drawable/novum_brand_mark.xml`：不含文字的独立放映机图形，保留母版的四条原始路径，仅将 x=27..81、y=28..79 的边界平移到 54×51 视口；不重画、不变形。旧上下堆叠版本已移除，不再生成。
- `app/src/main/res/drawable/ic_launcher_background.xml`：纯色自适应图标背景。
- `mipmap-anydpi-v26/ic_launcher.xml` 和 `ic_launcher_round.xml`：普通与圆形
  自适应图标入口，共用同一前景、背景和单色层。
- `mipmap-mdpi` 至 `mipmap-xxxhdpi` 中的 `ic_launcher.png` 和
  `ic_launcher_round.png`：普通／圆形桌面使用同一标识，保留项目既有
  80/120/160/240/320px 口径，兼容 API 24–25 与旧桌面。
- 同目录中的 `app_banner.png`：保持 16:9，以及项目既有
  160×90 / 240×135 / 320×180 / 480×270 / 640×360px 五档尺寸。

`build/brand-preview/icon.png`、`icon-round.png`、`banner.png` 和 `suite.png`
是一套本地检查预览，不加入 Git。`suite.png` 同时展示普通图标、圆形图标和 TV banner。
生成后检查最小图标的可辨识性、TV banner 的字标、透明边缘，以及 Android
自适应图标的圆形/圆角裁切。PNG 是旧桌面和 TV launcher 的直接兼容资源，
不依赖系统能否读取 SVG；应用打包也不包含编辑母版。

字标路径描边为 9 个母版单位（原为 6.5），提升电视与小尺寸 banner 的清晰度；横向组合、独立图形和 launcher banner 同源生成。

## 应用内布局规则

`NovumBrandLockup` 默认高 28dp，按母版比例需要约 105.3dp 宽。组件通过 `BoxWithConstraints` 检查可用宽度：足够时保持原比例和预期高度；宽度不足时只保留 `NovumBrandMark`，不压缩字标。更窄的槽位只允许图形等比缩小，边界始终留在可用区域内。两个形态都只提供一个品牌无障碍描述。

`NovumBrandMark` 默认高 32dp、宽约 33.9dp，供窄导航栏等图标区域使用。应用内不再使用图形在上、字标在下的堆叠布局；空间不足时删掉文字，保持图形清楚。

导航抽屉收起时宽 80dp，32dp 高的独立图形水平居中，与导航按钮轴线对齐。展开时宽 256dp，头部沿用 52dp 高区域，横向组合高 28dp，左侧留白与按钮图形协调。品牌布局不改变导航项目、选择或焦点交接行为。桌面图标与 TV banner 保持各自既有尺寸和裁切规则。

设置页的分类栏顶部使用“设置”栏目标题，避免与全局导航栏重复展示应用图标和字标。“关于”中的应用名称使用普通文本。登录页保留高 28dp 的横向标识，左右留白均为 58dp；标识在实际剩余宽度内判断是否省略文字。

## 登录服务标识

登录页使用服务官网提供的原始品牌资源，保留原色，不做统一着色。资源放在
`drawable-nodpi`，由登录卡片按布局尺寸显示，避免 Android 按密度重复放大。

| 服务 | 应用资源 | 官方来源 | 原始尺寸 | SHA-256 |
| --- | --- | --- | --- | --- |
| Emby | `app/src/main/res/drawable-nodpi/emby_service_logo.png` | [Emby 官网图标](https://emby.media/android-chrome-192x192.png) | 192 × 192 | `7c83066c7032c373bc036337bc98f72bb234a89962182b021bd73c64979623c1` |
| UHDNow | `app/src/main/res/drawable-nodpi/uhdnow_service_logo.png` | [UHDNow 官方 PWA 图标](https://uhdnow.com/pwa/v1/icon-512.png) | 512 × 512 | `ab39d665557be3a7e59e5e929ac104b75eeac420b846eecb093a4da7c4aaba3f` |

于 2026-12-10 下载并原样保留。Emby 资源替换早期手绘的简化标识；UHDNow 资源
替换官网旧的 300px 灰底 favicon。以上标识仅用于说明登录服务，商标和品牌资产
归各服务权利人所有，不属于 Novum 的 Apache-2.0 授权范围，也不表示服务方背书。
