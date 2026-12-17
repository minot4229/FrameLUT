# FrameLUT iOS 0.1.0 预览版

支持 iOS 17 及以上。打开「照片」，选择「中式公园·早八」内置色表或随机试色，拖动强度滑杆，按住画面对比原图。「保存」只申请添加照片权限，写入一份长边最多 2560 像素的 JPEG。换照片时恢复原图。

「导入 LUT」从文件中选择单个标准 0–1 域的 2–65 阶 .cube（最大 24 MiB），同名导入会替换旧文件。色表保存在应用内。此版仅支持本地照片，不包含 Android 的相机直连、实时监看、FTP、ZIP 导入及批量功能。

## 编译

在装有 Xcode 16 或更高版本、Python 3 和 XcodeGen 的 Mac 上，从完整仓库根目录运行

```sh
brew install xcodegen
bash ios/prepare.sh
open ios/FrameLUT.xcodeproj
```

选 iPhone 模拟器运行。真机需在 Signing & Capabilities 选择自己的 Team 和可用的 Bundle Identifier。重新生成工程会重置本地签名设置。模拟器构建不能直接安装到 iPhone。

[应用许可](../LICENSE) · [内置色表来源](../README.md#中式公园早八)。色表许可随应用存放于 Looks/说明。
