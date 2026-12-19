# 落屏（Luoping）

面向安卓大屏 / 闺蜜机 / 平板 / 电视盒子的**局域网极简接收端**。纯本地运行，无需账号、不经云端、无广告，同一 Wi-Fi 下手机即可把文件、网页或视频投送到大屏查看。

## 核心能力

- **扫码直传文件**：大屏展示局域网二维码（NanoHTTPD），手机用系统相机或浏览器扫码即可上传 **PDF / 单文件 HTML / 图片 / APK**。
  - **PDF 阅读**：基于 `PdfRenderer` 连续竖滚，自动白底渲染、双指捏合缩放、左右边界锁定。
  - **图片查看**：支持缩放与拖拽限位。
  - **单 HTML 与网页**：内置 WebView 打开本地单文件 HTML 或手机粘贴发送的网址。
  - **APK 安装**：传入 APK 自动调起系统安装流程（需开启「安装未知应用」权限）。
  - 单文件传入自动打开，多文件批量传入仅进入「已收到」列表，支持单条删除与一键清空。
- **DLNA 投屏接收端（DMR-1.50）**：
  - 内置轻量级 **SSDP 发现服务**（UDP `239.255.255.250:1900`）与独立 **UPnP HTTP/SOAP 控制服务**（`AVTransport:1`、`RenderingControl:1`、`ConnectionManager:1` 与 GENA `SUBSCRIBE`）。
  - 手机端打开**微信视频号、B 站、腾讯视频、爱奇艺**等支持 DLNA 的 App，点击「投屏」选择 **「落屏」** 即可直接播放。
  - 播放器基于 **AndroidX Media3 ExoPlayer**（含 HLS `.m3u8` 与跨协议重定向支持），支持手机端遥控暂停 / 拖进度 / 调音量 / 退出，以及大屏触控和横竖屏自适应旋转不中断播放。

## 安装与使用

> **仅需装在大屏端（安卓 8.0+ / API 26+）**，手机端无需安装 App。

1. 在大屏设备安装 APK 并打开「落屏」（前台服务保活，防系统后台清理）。
2. 确保手机与大屏处于同一局域网 Wi-Fi（未开启 AP 隔离 / 访客网络）。
   - **传文件 / 网址**：用手机相机或系统浏览器扫大屏二维码（不要用微信扫，微信内嵌浏览器会拦截局域网地址）。
   - **视频投屏**：在手机视频 App 中点击「投屏」并选择 **「落屏」**。
   - **提示**：若手机开启了 VPN / 代理软件，请确保代理路由已排除局域网网段与组播段 `224.0.0.0/4`，否则 SSDP 发现包会被 TUN 拦截导致搜不到设备。

## 从源码构建

环境要求：JDK 17、Android SDK（API 34）、Gradle 8.7+。

```bash
export ANDROID_HOME=/path/to/android-sdk
gradle testDebugUnitTest assembleDebug
```

产物位于 `app/build/outputs/apk/debug/app-debug.apk`。

## 模块概览

| 模块 | 职责 |
|---|---|
| `ReceiverService` | 前台保活服务，统一托管文件 HTTP 服务与 DLNA 接收服务 |
| `FileServer` / `FileStore` | NanoHTTPD 局域网文件与网址上传、本地索引持久化 |
| `SsdpServer` | UDP `239.255.255.250:1900` 多播发现（`M-SEARCH` 响应 + `ssdp:alive`/`byebye`） |
| `DlnaHttpServer` / `DlnaXml` | 独立 UPnP/SOAP HTTP 服务与 XML 编解码（支持 chunked 与 GENA 订阅） |
| `CastController` / `VideoPlayerActivity` | DLNA 播放状态同步与 Media3 ExoPlayer 播放器 |
| `PdfViewerActivity` / `ImageViewerActivity` / `HtmlViewerActivity` | PDF、图片、HTML / 网页查看器 |

## License

[MIT](LICENSE)
