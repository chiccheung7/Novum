# 品牌资源

[SVG 母版](../tools/brand/novum_brand_banner.svg) 统一定义启动图标、电视横幅和应用内字标。放映机光束沿用灰蓝 `#AFBDC8`，机身和字标为纸白 `#F5F5F7`，背景为 `#111317`。NOVUM 使用矢量路径，无需安装字体。

## 重新生成

仅修改母版时需要 Node.js 与 Sharp 0.35.5。在项目根目录执行以下命令即可同步 Android 资源。

```powershell
npm install --prefix "$env:TEMP/novum-brand-tools" --no-save --package-lock=false sharp@0.35.5
$env:NODE_PATH = "$env:TEMP/novum-brand-tools/node_modules"
node tools/brand/generate.cjs
```

查看 `build/brand-preview/suite.png`，确认圆形图标没有裁切，卷盘、播放符号和字标在小尺寸下仍清晰。窄布局仅使用放映机图形。提交母版和生成的资源即可，预览图留在本地。

## 服务标识

登录页使用三个服务的矢量标识。[Jellyfin 图标](https://github.com/jellyfin/jellyfin-ux/blob/69a2b7b1237732a134dd501ff55b9404cf2d1601/branding/SVG/icon-transparent.svg) 由 Jellyfin 贡献者创作，按 [CC BY-SA 4.0](licenses/CC-BY-SA-4.0.txt) 分发，保留原始 SVG 路径与渐变。Emby 参考 [Emby 官网图标](https://emby.media/android-chrome-192x192.png) 重绘几何轮廓，UHDNow 参考 [UHDNow 官网图标](https://uhdnow.com/pwa/v1/icon-512.png) 重绘 U 字与播放符号，省略小尺寸下难以辨认的纹理和细高光。后两者为项目内的矢量重绘。母版存放在 `app/src/main/assets/*_service_icon.svg`，运行 `python tools/brand/generate-service-logos.py` 生成 Android VectorDrawable，直接用于登录页并随界面比例缩放。这些商标只用于说明连接目标，不属于 Novum 许可，也不表示服务方背书。
