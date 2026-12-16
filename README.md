<div align="center">

# Magnet Viewer · 磁力预览器

**先看文件清单，再决定要下载什么。**

粘贴磁力链接或打开种子文件，展开目录查看大小，选中视频边下边播，点开图片浏览画廊。

[![最新版本](https://img.shields.io/github/v/release/MomoDaviluke/magnet-viewer?label=Release&color=2563eb)](https://github.com/MomoDaviluke/magnet-viewer/releases/latest)
[![桌面回归](https://github.com/MomoDaviluke/magnet-viewer/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/MomoDaviluke/magnet-viewer/actions/workflows/ci.yml)
[![安卓构建](https://github.com/MomoDaviluke/magnet-viewer/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/MomoDaviluke/magnet-viewer/actions/workflows/android.yml)

**[下载安装包](https://github.com/MomoDaviluke/magnet-viewer/releases/latest)　·　[安卓指南](android/README.md)　·　[更新记录](CHANGELOG.md)　·　[技术手册](TECHNICAL.md)**

</div>

| 深色模式 · 文件清单 | 浅色模式 · 图片画廊 |
| :---: | :---: |
| [![展开目录，对比文件大小和占比](docs/screenshots/files.png)](docs/screenshots/files.png) | [![查看缩略图、翻页和缩放](docs/screenshots/gallery.png)](docs/screenshots/gallery.png) |

<p align="center"><sub>Windows 桌面端界面截图，使用离线演示数据。点击图片可查看原图。</sub></p>

## 下载与安装

在 [最新发布页](https://github.com/MomoDaviluke/magnet-viewer/releases/latest) 展开 **Assets（附件）**，按设备选择文件。

| 设备 | 文件 | 使用方式 |
| --- | --- | --- |
| Windows 64 位 | [单文件 EXE](https://github.com/MomoDaviluke/magnet-viewer/releases/download/v1.2.0/MagnetViewer-v1.2.0-win64.exe) | 双击启动，无需安装 Python |
| Windows 64 位 | [便携 ZIP](https://github.com/MomoDaviluke/magnet-viewer/releases/download/v1.2.0/MagnetViewer-win64-portable.zip) | 完整解压，运行目录内的 MagnetViewer.exe |
| Android 9+ · ARM64 | [安卓 APK](https://github.com/MomoDaviluke/magnet-viewer/releases/download/v1.2.0/MagnetViewer-v1.2.0-android-arm64.apk) | 下载到手机后打开安装 |

**[v1.2.0 更新说明](https://github.com/MomoDaviluke/magnet-viewer/releases/tag/v1.2.0)**　安卓版新增续播、外挂字幕、选轨和画中画。Windows 版改进了文件被占用时的任务清理。

## 第一次使用

1. **打开资源**　粘贴磁力链接，点击「解析」。桌面端也可以把 `.torrent` 文件直接拖进窗口。
2. **查看清单**　展开目录，对比文件大小和占比。本地种子可离线读取，磁力链接需要联网获取元数据。仅查看清单无需下载文件内容。
3. **选择预览**　桌面端双击视频开始缓冲，拖动进度条可跳转。双击图片进入画廊，用 **Ctrl + 滚轮** 缩放。
4. **决定是否保留**　需要保存时点「转为下载」。如果只想临时查看，可在桌面设置中将预览缓存模式设为 `hold`，关闭预览后暂停任务。

> [!IMPORTANT]
> 预览会下载并缓存所需分块。桌面端使用 `convert` 模式时，关闭预览后任务会继续下载。BT 直连会向其他节点暴露 IP，请仅访问有权使用的内容。

## 常见问题

<details>
<summary><b>磁力链接一直在解析，怎么办？</b></summary>

获取清单需要有在线节点提供元数据。可以先用本地种子文件查看目录，或稍后重试。当前支持 v1 和 v1 + v2 混合种子，暂不支持纯 v2 种子。

</details>

<details>
<summary><b>为什么有些视频要等一会儿才能播放？</b></summary>

首帧需要足够的连续数据。部分 MP4 把索引放在文件尾部，播放器会先补齐尾部数据。节点速度、分块大小和设备解码能力都会影响播放体验。

</details>

## 从源码运行

桌面端使用 Python、PySide6 和 libtorrent。安装 Python 3.13 后，在 Windows 项目根目录双击 `start.bat`，或在 PowerShell 中运行以下命令。

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe main.py
```

安卓端使用 Kotlin、Jetpack Compose 和 libtorrent4j。构建步骤见 [安卓开发指南](android/README.md)。

| 深入了解 | 文档 |
| --- | --- |
| 打包、缓存策略与播放限制 | [技术手册与历史验证记录](TECHNICAL.md) |
| 代码结构与双端行为 | [架构说明](docs/ARCHITECTURE.md) · [知识库索引](docs/kb/00-index.md) · [跨端契约](docs/contract_spec.md) |
| 测试与贡献 | [贡献指南](CONTRIBUTING.md) · [安卓端到端测试](android/tools/testrig/README.md) |
