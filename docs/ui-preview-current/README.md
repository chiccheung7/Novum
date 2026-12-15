# 当前界面预览

[播放控制交互预览](osd-interactive.html)支持方向键移动、回车选择和 Esc 逐层返回。可切换版本和音轨，查看对应的画质与音效标识。请在仓库内打开，以加载配图和标识。

[离线截图集](index.html)使用实际 Compose 页面和示例数据，可单独下载打开。在“子页与状态”中选择首页的“轮播焦点切换”或设置的“首页栏目排序”。播放器的五个工具按钮链接到对应的独立设置截图。实际播放时从按钮上方展开列表，逐层操作见交互预览。

在仓库根目录运行[页面测试](../development.md)后，用 Python 和 Pillow 重新生成单文件截图集。原图与来源清单留在构建目录。最后一步用 Playwright 和 Edge 检查图片与点击路径，安装位置可通过 `NOVUM_PLAYWRIGHT` 和 `NOVUM_BROWSER` 指定。

```powershell
python tools/ui-review/build-current-preview.py
node tools/ui-review/check-current-preview.cjs
```
