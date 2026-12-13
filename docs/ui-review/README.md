# Novum 界面逐页审查稿

打开 [index.html](index.html) 即可浏览；无需构建、安装依赖或连接网络。

包含首页、详情与演职员、设置、播放 OSD、退出提醒、搜索六页。A 是界面改造前的审查基线，B 是按用户选择完成后的界面；详情、OSD、搜索采用 B，其余保留 A。每页附选择依据、收益与代价、官方参考链接。截图来自离线 Compose fixture，使用虚构或空白媒体素材，不代表真实电视或实际播放画面。

每页可选“保留当前 A / 采用备选 B / 待定”。选择仅存于本机 `localStorage`，不会更改应用或发送数据。点击“查看选择摘要”后可复制；无法使用剪贴板时会选中摘要供手动复制。本地存储不可用时，当前打开期间仍可选择和复制。

键盘：Tab 访问控件；在页面目录中用方向键切换，Home / End 跳到首尾。图片可点击放大，Esc 关闭对话框。小屏幕改为上下对照，尊重系统减少动态效果设置。

`assets/` 保存截图的独立副本，不依赖 `build/` 缓存。重新生成预览后，在仓库根目录运行同步脚本：

```powershell
.\tools\ui-review\sync-assets.ps1
```

脚本先确认全部 11 张源截图存在，再同步资源，并用 SHA-256 校验。仅检查资源是否齐全且与源一致时运行：

```powershell
.\tools\ui-review\sync-assets.ps1 -Check
```

`-Check` 不写文件，会逐项报告缺失或过期资源并以失败退出；源截图缺失时也会失败。脚本依据自身位置定位仓库，不依赖当前工作目录。

| 审查稿资源 | 预览源文件 |
| --- | --- |
| `home-modal-collapsed.png` / `home-modal-expanded.png` | `feature/home/build/reports/ui-preview/` |
| `detail-content-template.png` / `detail-cast-template.png` / `detail-cast-restored.png` | `feature/detail/build/reports/ui-preview/` |
| `settings-playback.png` / `search-history.png` / `search-voice.png` | `app/build/reports/ui-preview/` |
| `player-osd-960.png` / `player-osd-selected.png` / `player-exit-alert.png` | `feature/player/build/reports/ui-preview/` |

本稿仅记录界面选项。实体电视上的遥控器连按、大字号、超扫安全区和播放行为仍需设备验证。
