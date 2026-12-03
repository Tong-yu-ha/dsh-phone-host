<p align="center"><img src="assets/icon-256.png" width="128" alt="DSH Phone Host icon"></p>

# DSH Phone Host

把电脑上的 DeepSeek Harness 装进口袋。

不是官方客户端，也没有账号体系、云同步和后台服务器。它解决的是一个很具体的问题：**我在电脑上跑着 DSH，人不在电脑前的时候，想用手机接着用。**

于是有了这套东西：一个 Android WebView 壳，加一个跑在电脑上的反向代理桥接。手机连上电脑，看到的还是同一套 DSH——同样的侧栏、同样的会话、同样的插件。不是"手机特供版"，就是把桌面装进了口袋。

```
手机 App / 手机浏览器
        │  Tailscale 100.x 或局域网
        ▼
电脑 8788 桥接  ──HTTP/WS──>  127.0.0.1:<DSH 端口>
```

## 为什么是 WebView

因为试过别的路，都不如这条。

原生重写聊天界面，意味着 DSH 每次更新，手机端都要追一遍——追不动。WebView 套壳则完全反过来：**桌面端长什么样，手机端就长什么样**。DSH 升级，手机跟着升级，零维护。

壳子只负责原生该负责的事：连接、窗口、输入法、文件、下载、生命周期。页面本身一点不改。

## 几个真正花过心思的地方

**页面与电脑同构。** viewport 在桥接的 HTML 层注入，不等页面加载完。所以不会出现"先按手机宽度渲染，再跳成桌面版"那种闪一下的尴尬。默认 `auto`：竖屏用手机宽度（DSH 自带响应式），横屏直接上 1024 桌面布局——手机横过来就是一台小电脑。

**lite 插件白名单。** 手机内存金贵。手机 UA 进来时，只加载聊天必需的插件和壁纸插件，桌面专用的那一堆先不下载。白名单对不上（比如 DSH 升级换了插件名）会自动回退完整模式，不会白屏。`?full=1` 随时切回完整版。

**横屏和壁纸。** 旋转不重建 Activity、不重载 WebView。壁纸只动 `#dsh-wallpaper-engine-layer`：图片/视频 `object-fit: cover`，live 壁纸 iframe 拉满，视频壁纸复用插件原来的 `<video>`——不新建第二个解码器。

**同 Wi-Fi 直接扫码，出门在外用 Tailscale（可选）。** 默认监听局域网（PIN 必填），手机和电脑同一 Wi-Fi 扫码即连，零注册零配置。电脑上装了 Tailscale 的话，二维码会自动多带一个 `100.x` 备用地址——手机在外网也能连，用户不用做任何选择，App 扫码后会自动挨个试。

**PIN 有脾气。** 10 分钟内错 5 次，锁 10 分钟；锁定期内正确 PIN 也进不来。PIN cookie 12 小时，DSH 认证 cookie 由桥接每 5 分钟重签一次——常驻不会过期。

**WebView 崩了会自己爬起来。** `onRenderProcessGone` 销毁旧 WebView、按原地址重建；60 秒内连崩 3 次才认输报错。下载走 DownloadManager，`blob:`/`data:` 由 JS 桥交给原生落盘。

## 手机 App 怎么装（小白版）

1. 手机浏览器打开：**https://github.com/Tong-yu-ha/dsh-phone-host/releases/latest**
2. 点 **DSH-Phone.apk** 下载。
3. 下载完点开安装。如果提示「禁止安装未知应用」：点「设置」→ 允许这个来源 → 返回 → 点「安装」。
4. 桌面出现「DSH Phone」图标，装好了。

> iPhone / iPad 不用装 APK——Safari 打开 `http://<电脑地址>:8788/` 就能用，功能完整。

## 用起来（三步）

1. **电脑**：打开 DeepSeek Harness。装了插件的话桥接自动运行；没装插件就双击 `bin\start-bridge.cmd`。
2. **手机**：打开 DSH Phone，点「扫一扫」，扫电脑上的二维码。二维码在：DSH 对话里问一句「手机怎么连」，或看桥接窗口里打印的二维码。
3. 扫完自动连接。之后每次打开 App 都会自动连，不用重复扫。

### 更省事：交给 DSH 插件管理

如果不想每次手动开 `start-bridge.cmd`，可以把它装成 DSH 插件：

```sh
dsh plugin --profile <your-profile> add github:Tong-yu-ha/dsh-phone-host
```

重启 DSH 后，桥接会跟着 DSH 一起启动、一起关闭。**打开 DSH 设置 → 插件 → 随身终端**，就能看到二维码。不需要注册任何账号——手机和电脑在同一个 Wi-Fi 下，扫码即用。装了 Tailscale 的话会多一个备用地址，在外面也能连（可选，不是必需）。

对话里还能直接问：

- `phone_host_status` — 桥接在不在跑、什么模式、最近输出
- `phone_host_config` — 改端口 / 局域网 / PIN 策略

### 出门在外怎么用（可选）

默认同 Wi-Fi 使用。如果想让手机在 4G / 外面也能连电脑，需要 Tailscale（免费，注册一个账号即可）：

1. **手机装 Tailscale**：
   - Android：应用商店搜 **Tailscale**，或 [Google Play 下载](https://play.google.com/store/apps/details?id=com.tailscale.ipn)
   - Android 没有 Google Play？下载**官方 APK**：[Tailscale 官方 APK（pkgs.tailscale.com）](https://pkgs.tailscale.com/stable/#android) — 约 100 MB，官方签名，装完不会自动更新
   - iPhone：App Store 搜 **Tailscale**，或 [App Store 下载](https://apps.apple.com/app/tailscale/id1470499037)
2. **电脑装 Tailscale**：[官网下载](https://tailscale.com/download)（Windows 版）
3. 电脑和手机登录**同一个 Tailscale 账号**（免费个人版够用）
4. 手机打开 Tailscale VPN，回到 DSH Phone 重新扫一次二维码——二维码会自动带上 Tailscale 地址

不需要公网 IP、不需要路由器端口映射。装好之后，手机在外面也能像在家一样连回电脑。

## 构建 APK

```powershell
powershell -ExecutionPolicy Bypass -File android\build-apk.ps1
```

需要本机有 JDK 17 和 Android SDK（build-tools 34.0.0 + android-34）。脚本不依赖 Gradle，直接用 aapt2/d8/apksigner 拼 APK；构建在 ASCII 临时目录进行，产物复制到 `dist\DSH-Phone.apk`。路径在脚本顶部，按自己机器改。

## 排查

| 现象 | 处理 |
|---|---|
| App 连不上 | 电脑 DSH 开着；DSH 设置 → 插件 → 随身终端 能看到二维码；手机和电脑在同一 Wi-Fi（或都开着 Tailscale） |
| 二维码显示桥接未运行 | 插件没启用，或手动运行 `bin\start-bridge.cmd` |
| 页面是手机窄布局 | 控制面板「页面宽度」选 1024/1280，或把手机横过来 |
| 横屏壁纸缺一块 | 控制面板刷新；桥接/App 需 2.1 以上 |
| 下载没反应 | 普通 http 看系统下载通知；blob/data 保存后看 Toast 路径 |

## 已知问题

- iOS 只有 Safari/PWA 体验，没有原生壳。想要的话得用 macOS + Xcode 编译，我没法在本机打包。
- 只支持 Windows 电脑端（桥接用了 PowerShell 探测端口）。Linux/macOS 的适配欢迎 PR。

## 最后

这东西最开始只是我想在床上继续用 DSH 写东西。后来发现网络配置对不少人来说是个门槛，就把能自动的都自动了：插件自己找地址、自己出二维码，手机扫一下就能用。不需要注册账号，不需要公网 IP，不需要懂什么叫内网穿透。

如果你也是"电脑上跑着 DSH，人却不在电脑前"的人，希望它省你点事。

MIT License，随便用。
