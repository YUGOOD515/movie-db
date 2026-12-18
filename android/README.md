# MovieDB Android 独立模式验证

两个 APK 均为开发签名，支持 Android 9 及以上的 arm64-v8a 和 x86_64 设备，包名和数据目录互相独立。实际运行验证使用 Android 15 x86_64 模拟器。尚未验证 ARM64 真机硬解、HDR 显示、扬声器输出、各网盘登录和长时间后台任务。

| 构建 | 包名 | 启动行为 |
| --- | --- | --- |
| smoke | `io.moviedb.standalone.smoke` | 自动校验后显示两段可播放的测试片。不需要电脑服务、网盘账号或 TMDB 密钥 |
| debug | `io.moviedb.standalone` | 正常首次使用向导。需要自行添加网盘并配置 TMDB 凭据 |

## 构建

使用 JDK 21、Android SDK Platform 37.0、Build Tools 36.0.0、NDK 28.2.13676358。设置 `ANDROID_HOME`，将 `python3.13` 和 Android platform-tools 放入 PATH。生成 smoke 还要有 ffmpeg（含 libx265、E-AC-3 编码器）和 ffprobe。首次构建需联网下载依赖及经 SHA-256 校验的 FFmpeg 头文件源码包。

在本目录运行（macOS 使用 `./gradlew`）。

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleSmoke
adb install -r app/build/outputs/apk/smoke/app-smoke.apk
adb shell am start -S -n io.moviedb.standalone.smoke/io.moviedb.standalone.MainActivity
adb logcat -s MovieDB python.stdout
```

只构建普通应用时选 `:app:assembleDebug`，安装文件为 `app/build/outputs/apk/debug/app-debug.apk`。不要用调试签名包公开发布。

## 复测

1. 验证版启动时在设备内运行带 Basic 认证的 WebDAV 测试服务与模拟 TMDB 接口。真实的网盘驱动、Flask 签名流、原生探测器、导入流程与 SQLite 依次处理两段合成 MKV。检查日志中有 `CHECK backend OK` 和两条 `WebDAV/probe/SQLite/Range OK`。每次冷启动都会重跑，保留已有播放进度。
2. 在“最近添加”点击 2160p，再点“播放”。观察画面和进度，日志应持续输出 `mpv 3840 px`、`audio=eac3`、位置、渲染掉帧和解码掉帧。片长 24 秒，24 fps，HEVC 10-bit，PQ 标记，5.1 声道。该测试只能确认元数据和播放路径，无法判断显示器是否正确呈现 HDR。
3. 选 1080p，播放约 10 秒后暂停并返回，重启应用再点播放，应从上次位置续播。项目把距片尾不足 2 分钟视为已看完，150 秒的测试片要在前 30 秒内退出才能验证续播。可在启动命令末尾加 `--ei sample 1080` 或 `--ei sample 2160` 直达详情页。

## 实现边界

- [Chaquopy](https://chaquo.com/chaquopy/doc/current/android.html) 嵌入 Python 3.13。Gradle 只打包列出的后端和前端资源，排除桌面密钥模块与本地数据。库和配置位于应用私有的 `files/library`。IMDb 大数据集默认手动更新。Android 的 Pillow 暂用 11.0.0，桌面依赖保持原样。
- WebView 只打开本进程的随机回环端口。页面请求需要进程内随机生成的 HttpOnly Cookie，播放器和探测器访问签名的 `/stream`。Kotlin 通过 Python 回调接收播放请求和报告进度。
- [libmpv Android](https://github.com/jarnedemeulemeester/libmpv-android/tree/v1.1.0) 提供 libmpv 和 FFmpeg 9.0.2。探测绑定由 NDK 构建，Python 用 ctypes 调用 libavformat，沿用桌面解析和写库逻辑。升级 AAR 时应同步检查头文件版本、下载校验值与运行时版本。发布前需核对第三方许可、对应源码和依赖版本。
- 当前只验证前台链路。Android 文件授权、后台恢复、外部授权页、完整播放器交互与发行打包仍待实现。
