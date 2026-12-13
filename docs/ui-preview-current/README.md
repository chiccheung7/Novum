# 当前页面预览

这套预览来自当前生产 Compose 组件的离线渲染，包括 12 个主路由和团队管理子页，共 13 组、55 个页面状态。它与 `docs/ui-review/` 中的旧 A/B 方案审查独立。

- `gallery-template.html`：交互预览源模板。
- `index.html`：可直接打开的完整预览，截图已嵌入，无需服务器。
- `assets/`：逐张保留原始 PNG，未经重新绘制。
- `sources.json`：生产截图路径、尺寸及 SHA-256，便于核对。

页面内的热点来自 Compose 的真实控件坐标，只连接已有截图状态。可切页、返回、放大和逐页记录意见。更换服务器后点击“保存并继续”会回到原登录方式。播放、登录、表单提交及服务端修改不会执行。

使用工具栏中的“查看测速结果”“查看团队操作”等按钮切换同一页的不同滚动位置。“子页与状态”下拉框可以访问全部截图。

截图采用离线虚构作品、成员及账户数据。缺少图片的海报与演职员卡保留生产组件的真实占位；播放器没有视频背景。这些截图用于检查布局、品牌及控件位置，不能代表实机播放或性能。各服务可用功能不同，因此部分示例导航显示日历、同播、团队等原生服务功能。

## 更新

用本机 JDK 17 运行相关截图测试。Gradle 项目支持通过 `--tests` 挑选类：

```text
app: BrowsePagesPreviewTest, WatchPartyCurrentPreviewTest, LoginScreenLayoutTest, SearchScreenLayoutTest, SettingsScreenLayoutTest, SettingsCurrentPreviewTest
feature:home: HomeHostedNavigationTest
feature:detail: DetailScreenFocusTest, DetailSectionsTest, DetailCastReturnTest
feature:player: PlayerCurrentPreviewTest, PlayerOsdLayoutTest, PlayerExitAlertTest
core:designsystem: NovumBrandLayoutTest, NovumModalNavigationTest
```

安装 Pillow 后，从仓库根目录生成内联内容（位置由 `--inline` 指定）：

```powershell
python tools/ui-review/build-current-preview.py --inline <绝对路径>/novum-current-pages.html
```

使用 visualize 技能提供的 `scripts/render.py` 将该 fragment 包装到 `docs/ui-preview-current/index.html`（重新生成需 `--force`）。`build-current-preview.py` 只压缩内联图片，保留原始 PNG 和像素坐标。全部内联内容小于 1 MB。

`tools/ui-review/check-current-preview.cjs` 使用 Playwright 验证全部截图及主要交互；在 Windows 上默认使用已安装的 Edge，可用 `NOVUM_BROWSER` 指定其他浏览器，用 `NOVUM_PLAYWRIGHT` 指定 Playwright 模块位置。验证结果写入 `build/verification-current-gallery.json`。

2026-12-13：登录表单和更换服务器预览可按原登录方式往返；设置测速结果、团队操作和成员列表的不同滚动位置均可从工具栏切换。
