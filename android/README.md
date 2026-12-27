# MovieDB Android 独立模式验证

GitHub Releases 同时提供普通版和原生预览版，两者均关闭调试并使用固定签名。升级时请覆盖安装对应的 APK。早期云端临时签名包无法直接升级，若出现冲突请勿卸载，以免清除数据。

以下为本地开发构建，面向 Android 9 及以上的 arm64-v8a 和 x86_64 设备，普通版、原生预览版和测试版的数据互相独立。实际验证使用 Android 15 x86_64 模拟器。普通调试包仅适合受信任的测试设备。

| 构建 | 包名 | 启动行为 |
| --- | --- | --- |
| release | `io.moviedb.standalone` | 正式普通版，复用普通调试版的包名，构建后需签名 |
| smoke | `io.moviedb.standalone.smoke` | 自动校验后显示两段可播放的测试片。不需要电脑服务、网盘账号或 TMDB 密钥 |
| debug | `io.moviedb.standalone` | 正常首次使用向导。自行添加网盘，未内置 TMDB 密钥时需自行填写 |
| nativePreview | `io.moviedb.standalone.preview` | MovieDB 原生。首次启动为空库，点「添加片源」进入向导。与 debug 可以并存，两个版本不共享登录信息、媒体库和播放进度 |

## 原生界面预览

在 `android/` 下用 `./gradlew :app:assembleNativePreview` 构建，安装 `app/build/outputs/apk/nativePreview/app-nativePreview.apk`。此版本关闭调试，仍使用本地开发签名。更新时用同一签名和包名覆盖安装。

普通版、原生预览版和测试版复用原生首页、导航和播放器。首页通过 Chaquopy 在后台调用 `native_library.py`，与网页共用查询、展示数据和续播选择规则。源数据、个性化、分类、收藏和详情仍由应用内的 WebView 显示。常用栏目在首次访问后保留页面状态，进程退出后重新加载。平板侧栏可收起为顶部标签栏，手机使用底部标签栏和侧栏抽屉。首次进入空库时点「添加片源」进入向导。

## 网盘登录

在首次引导或“源数据”中添加网盘。账号密码和手动凭据沿用已有表单。Android 10 及以上可以主动将登录码保存至相册，Android 9 请截图。在网盘 App 的扫一扫中选取图片并确认，再切回 MovieDB。部分服务只接受摄像头扫码，这时可用另一台设备或选择其他登录方式。二维码会保存在相册中，请勿分享，用完及时删除。过期或应用进程被回收后须重新获取。

OneDrive 和 Google Drive 会打开系统浏览器里的 OpenList 授权页，完成后将回调网址或 Refresh Token 粘贴回 MovieDB。授权结果仅在点击“完成登录”时提交。验证时已检查浏览器跳转和返回、夸克二维码生成与保存、WebDAV 登录及密码错误处理。第三方账号的最终确认和续期仍需实测。

## 原生播放器

轻触显示或隐藏控制栏，双击两侧后退或前进 10 秒，双击中央暂停或继续。横滑定位，左侧竖滑调窗口亮度，右侧竖滑调播放器音量。横屏显示控件时仍保持沉浸模式，屏幕宽度足够时提供前后跳转 10 秒的按钮。顶部提供返回、画中画和旋转，底部可拖动进度、切换倍速、音轨和字幕。画中画按钮仅在系统支持时出现。验证片含两条音轨和外挂中文字幕。

## 任务恢复

任务状态在应用私有的 `local.db` 中。进程重建后，关联任务沿用探测检查点，扫描会从目录重新开始并复用已有识别缓存，评分任务跳过已处理的条目。IMDb 更新重新下载和建库，发布完成前保留原索引。网络恢复后由 [JobScheduler](https://developer.android.com/reference/android/app/job/JobService) 安排执行，具体时间取决于系统调度和省电策略。手动强行停止后请重新打开应用。

在新的验证库中，以下命令可以模拟进程回收。看到 `MovieDB HOLD scan` 和 `MovieDB HOLD probe` 后及时退到后台并执行 `am kill`。不要使用 `am force-stop` 来模拟正常回收。测试将写入两个测试文件的关联记录。

```powershell
adb shell am start -S -n io.moviedb.standalone.smoke/io.moviedb.standalone.MainActivity --ez testRecovery true
adb logcat -d -s python.stdout MovieDB
adb shell input keyevent 3
Start-Sleep -Milliseconds 700
adb shell am kill io.moviedb.standalone.smoke
adb logcat -s MovieDB python.stdout python.stderr
```

确认新进程打印“后台任务开始检查”和“后台任务已完成”，且只补读 `/resume/B.mkv`。两份视频应各入库一次。冷启动的测试请求均访问本机临时服务，无需真实账号。

## 构建

与 Windows 和 macOS 一样，在构建环境中设置 `TMDB_BUILTIN_TOKEN` 可为 debug、nativePreview 和 release 提供内置 TMDB 密钥。手动填写的 TMDB 密钥优先。未提供内置值时，向导会提示用户填写。smoke 使用测试凭据，不包含分发密钥。

若本地已有桌面安装包，可在未纳入 Git 的 `android/local.properties` 中设置 `moviedb.tmdbBuiltinModule`，值为安装目录里 `app/connectors/tmdb_builtin.py` 的绝对路径。仅在构建环境未设置分发密钥时读取该文件中的 TOKEN 字符串。请勿把密钥写到属性文件里，也不要用个人 .env 作为构建输入。内置密钥随 APK 分发，可被持有安装包的人读取。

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

- [Chaquopy](https://chaquo.com/chaquopy/doc/current/android.html) 嵌入 Python 3.13。Gradle 只打包列出的后端和前端资源以及构建时生成的 TMDB 模块，排除本地数据。库和配置位于应用私有的 `files/library`。IMDb 大数据集默认手动更新。Android 的 Pillow 暂用 11.0.0，桌面依赖保持原样。
- WebView 只打开本进程的随机回环端口。页面请求需要进程内随机生成的 HttpOnly Cookie，播放器和探测器访问签名的 `/stream`。Kotlin 通过 Python 回调接收播放请求和报告进度。
- [libmpv Android](https://github.com/jarnedemeulemeester/libmpv-android/tree/v1.1.0) 提供 libmpv 和 FFmpeg 9.0.2。探测绑定由 NDK 构建，Python 用 ctypes 调用 libavformat，沿用桌面解析和写库逻辑。升级 AAR 时应同步检查头文件版本、下载校验值与运行时版本。发布前需核对第三方许可、对应源码和依赖版本。
- 未测试 ARM64 真机硬解、HDR 显示、扬声器输出及厂商长期省电限制。Android 本机目录授权和发行签名仍待实现。
