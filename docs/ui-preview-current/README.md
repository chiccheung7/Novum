# 当前界面预览

`index.html` 收录从生产 Compose 页面生成的离线预览，覆盖首页、浏览、详情、播放器、设置和登录。无需构建或联网即可打开。截图使用测试内容，无法呈现实际播放画面、设备性能或所有服务能力。

在仓库根目录运行[页面测试](../development.md)后，用 Python 和 Pillow 重新生成单文件截图集。原图与来源清单留在构建目录。最后一步用 Playwright 和 Edge 检查图片与点击路径，安装位置可通过 `NOVUM_PLAYWRIGHT` 和 `NOVUM_BROWSER` 指定。

```powershell
python tools/ui-review/build-current-preview.py
node tools/ui-review/check-current-preview.cjs
```
