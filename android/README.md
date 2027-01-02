# MovieDB Android

GitHub Releases 按架构分别提供 `arm64-v8a` 与 `x86_64` 正式 APK，均关闭调试、开启 R8 裁剪与压缩，并使用固定签名。升级时请下载对应架构的 APK 覆盖安装。早期云端临时签名包无法直接升级，若出现冲突请勿卸载，以免清除数据。原生界面与交互约定见 [docs/design/android.md](../docs/design/android.md)。

以下为本地开发构建，面向 Android 9 及以上设备，通过 `arm64`（`arm64-v8a`）与 `x86_64`（`x86_64`）两个 ABI flavor 分别产出独立架构 APK；正式版与测试版的数据互相独立。实际验证使用 Android 15 x86_64 模拟器。普通调试包仅适合受信任的测试设备。

| 构建 | 包名 | 启动行为 |
| --- | --- | --- |
| release | `io.moviedb.standalone` | 正式版，开启 R8 裁剪与资源压缩，复用普通调试版的包名，构建后需签名 |
| smoke | `io.moviedb.standalone.smoke` | 自动校验后显示两段可播放的测试片。不需要电脑服务、网盘账号或 TMDB 密钥 |
| debug | `io.moviedb.standalone` | 正常首次使用向导。自行添加网盘，未内置 TMDB 密钥时需自行填写 |
| libraryTest | `io.moviedb.standalone.librarytest` | MovieDB 测试。独立调试包，正常首次引导，不附带密钥、测试视频或个人片库 |

## 平板双版本

在 `android/` 下执行 `.\gradlew.bat :app:assembleArm64Debug :app:assembleArm64LibraryTest`。日用「MovieDB」用同签名的 debug 包覆盖安装，保留全部数据。开发验证、重置和片库副本测试均使用烧瓶图标的「MovieDB 测试」。两者各有独立的私有目录。不要把日用版的凭据或配置复制到测试版。连接同一云账号或网盘时，线上操作仍会影响同一账号或网盘。

要从首次配置重新开始，确认目标设备后，在仓库根目录运行 `uv run --no-project python scripts/reset_android_test.py --serial <序列号>`。脚本通过 `adb shell pm clear` 清除当前 Android 用户下「MovieDB 测试」的全部应用数据，包括登录状态、网盘配置、本地媒体库和缓存，然后重新启动测试版。保留已安装的 APK，不影响日用版或网盘上的文件。未设置 `ANDROID_HOME` 时使用仓库的 `.cache/android/sdk`。

日用版签名冲突时停止更新并检查签名，保留原安装。

## 授权回跳复测

测试包 `libraryTest` 只注册桌面入口。首次引导和设置的云服务登录会在应用内打开微信官方扫码页。用手机微信扫码确认，再在平板门户确认登录，检查测试版自动恢复并显示账号权益。验证取消、刷新二维码、切换其他登录方式和冷启动后保留登录状态。应用附带 [WorkBuddy SDK 副本](app/src/main/assets/workbuddy/README.md)，供内嵌门户离线加载脚本。登录仍需联网。

普通包 `io.moviedb.standalone` 的签名证书必须与域名 `/.well-known/assetlinks.json` 匹配。`smoke` 包名不同，不能验证正式域名的默认分发。安装后执行 `adb shell pm get-app-links io.moviedb.standalone`，确认 `cloud.yu2yu2.dpdns.org` 为 `verified`。使用 `adb shell am start -W -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d https://cloud.yu2yu2.dpdns.org/android/return` 验证系统默认打开 MovieDB，不指定包名。另测网页确认后手动切回、授权期间进程被回收，以及未确认时切回不应登录。若使用旧版门户，仍按原协议回跳。

## 原生界面

各版本共用原生界面。手机和平板共用悬浮底栏，依次为媒体库、发现、收藏、个性化和设置。左上角为同材质毛玻璃灵动岛：首页常驻「浏览」，其他主标签页收成标题左侧的圆形图标，详情等二级页面平时隐藏、有后台任务时浮现在返回按钮右侧。最近添加和未观看只在首页横排展示。点开灵动岛可打开 AI 导入助手，并在同面板内查看任务中心进度（关联四步、逐集小格、等待倒计时、停止与重试）。宽屏右下角提供同材质毛玻璃搜索按钮，窄屏首页右上角提供搜索入口，点击后弹出原位全局搜索浮层。设置页顶部新增「外观」分组，支持跟随系统（默认）、浅色和深色切换。首页按桌面端顺序展示顶部轮播、继续观看、收藏夹、最近添加、剧集热度、权威获奖剧集、分类（类型、IMDb 评分、发行年代）与未观看；点击库外剧集弹出居中预览弹窗，点击库内作品进入原生详情页（剧集评分行末尾内联展示代表奖）。点一组分类海报查看对应片单，在右上角可排序、筛选或切换列表视图。点个性化页面的作品卡片或详情页右上角的「更换海报和背景」，可在弹窗内更换背景、标志和海报。详情页支持选择季集、切换媒体版本、收藏和续播。阅览已关联文件时可以打开对应作品，返回后继续查看文件。

构建真实片库测试包使用 `:app:assembleArm64LibraryTest`（或 `:app:assembleX86_64LibraryTest`），产物位于 `app/build/outputs/apk/<flavor>/libraryTest/app-<flavor>-libraryTest.apk`。仅在独立测试包中使用一致性快照 `files/library/library.db` 和对应的 `files/library/static/images/`。不要复制 `local.db`、`.env`、登录凭据和流签名密钥。片库快照支持离线浏览，播放原文件仍需在设备中连接相应网盘。后续用相同签名的 APK 覆盖安装即可保留测试库。

## 网盘登录

在首次引导或「设置 → 片源与网盘」中添加网盘。支持扫码、网页授权和手动填写凭据。在「添加网盘」中也可通过系统文件选择器打开 AList / OpenList 的 data.db 或 JSON 备份，预览后勾选挂载再确认导入。文件仅暂存在应用私有缓存。Android 10 及以上可以主动将登录码保存至相册，Android 9 请截图。在网盘 App 的扫一扫中选取图片并确认，再切回 MovieDB。部分服务只接受摄像头扫码，这时可用另一台设备或选择其他登录方式。二维码会保存在相册中，请勿分享，用完及时删除。过期或应用进程被回收后须重新获取。

OneDrive 和 Google Drive 会打开系统浏览器里的 OpenList 授权页，完成后将回调网址或 Refresh Token 粘贴回 MovieDB。授权结果仅在点击“完成登录”时提交。验证时已检查浏览器跳转和返回、夸克二维码生成与保存、WebDAV 登录及密码错误处理。第三方账号的最终确认和续期仍需实测。

## 原生播放器

轻触显示或隐藏控制栏，双击两侧后退或前进 10 秒，双击中央暂停或继续。长按画面临时以 2× 播放，原速已为 2× 时临时以 3× 播放，松开恢复。横滑定位，左侧竖滑调窗口亮度，右侧竖滑调播放器音量。横屏显示控件时仍保持沉浸模式，屏幕宽度足够时提供前后跳转 10 秒的按钮。顶部提供返回、画中画和旋转，底部可拖动进度、切换倍速、音轨和字幕。画中画按钮仅在系统支持时出现。验证片含两条音轨和外挂中文字幕。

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

与 Windows 和 macOS 一样，在构建环境中设置 `TMDB_BUILTIN_TOKEN` 可为 debug 和 release 提供内置 TMDB 密钥。手动填写的 TMDB 密钥优先。未提供内置值时，向导会提示用户填写。smoke 使用测试凭据，不包含分发密钥。

若本地已有桌面安装包，可在未纳入 Git 的 `android/local.properties` 中设置 `moviedb.tmdbBuiltinModule`，值为安装目录里 `app/connectors/tmdb_builtin.py` 的绝对路径。Windows 示例为 `moviedb.tmdbBuiltinModule=C\:/MovieDB/app/connectors/tmdb_builtin.py`。仅在构建环境未设置分发密钥时读取该文件中的 TOKEN 字符串。请勿把密钥写到属性文件里，也不要用个人 .env 作为构建输入。内置密钥随 APK 分发，可被持有安装包的人读取。

使用 JDK 21、Android SDK Platform 37.0、Build Tools 36.0.0、NDK 28.2.13676358。设置 `ANDROID_HOME`，将 `python3.13` 和 Android platform-tools 放入 PATH。生成 smoke 还要有 ffmpeg（含 libx265、E-AC-3 编码器）和 ffprobe。首次构建需联网下载依赖及经 SHA-256 校验的 FFmpeg 头文件源码包。

在本目录运行（macOS 使用 `./gradlew`），按目标设备选择 `Arm64`（真机）或 `X86_64`（模拟器）：

```powershell
.\gradlew.bat :app:assembleX86_64Debug :app:assembleX86_64Smoke
adb install -r app/build/outputs/apk/x86_64/smoke/app-x86_64-smoke.apk
adb shell am start -S -n io.moviedb.standalone.smoke/io.moviedb.standalone.MainActivity
adb logcat -s MovieDB python.stdout
```

只构建普通调试应用时选 `:app:assembleArm64Debug` 或 `:app:assembleX86_64Debug`，安装文件位于 `app/build/outputs/apk/<flavor>/debug/app-<flavor>-debug.apk`。不要用调试签名包公开发布。正式发布包用 `:app:assembleArm64Release` 和 `:app:assembleX86_64Release`。

## 复测

1. 验证版启动时在设备内运行带 Basic 认证的 WebDAV 测试服务与模拟 TMDB 接口。真实的网盘驱动、Flask 签名流、原生探测器、导入流程与 SQLite 依次处理两段合成 MKV。检查日志中有 `CHECK backend OK`、两条 `WebDAV/probe/SQLite/Range OK` 和 `CHECK native catalog/detail/sources OK`。每次冷启动都会重跑，保留已有播放进度。
2. 在“最近添加”点击 2160p，再点“播放”。观察画面和进度，日志应持续输出 `mpv 3840 px`、`audio=eac3`、位置、渲染掉帧和解码掉帧。片长 24 秒，24 fps，HEVC 10-bit，PQ 标记，5.1 声道。该测试只能确认元数据和播放路径，无法判断显示器是否正确呈现 HDR。
3. 选 1080p，播放约 10 秒后暂停并返回，重启应用再点播放，应从上次位置续播。项目把距片尾不足 2 分钟视为已看完，150 秒的测试片要在前 30 秒内退出才能验证续播。可在启动命令末尾加 `--ei sample 1080` 或 `--ei sample 2160` 直达详情页。

## 实现边界

- [Chaquopy](https://chaquo.com/chaquopy/doc/current/android.html) 嵌入 Python 3.13。Gradle 只打包列出的后端和前端资源以及构建时生成的 TMDB 模块，排除本地数据。库和配置位于应用私有的 `files/library`。IMDb 大数据集默认手动更新。Android 的 Pillow 暂用 11.0.0，桌面依赖保持原样。
- Compose 通过 Chaquopy 读取本机视图数据，管理操作使用带进程内认证 Cookie 的回环 JSON 接口。播放器和探测器访问签名的 `/stream`。Kotlin 通过 Python 回调接收播放请求和报告进度。
- [libmpv Android](https://github.com/jarnedemeulemeester/libmpv-android/tree/v1.1.0) 提供 libmpv 和 FFmpeg 9.0.2。探测绑定由 NDK 构建，Python 用 ctypes 调用 libavformat，沿用桌面解析和写库逻辑。升级 AAR 时应同步检查头文件版本、下载校验值与运行时版本。发布前需核对第三方许可、对应源码和依赖版本。
- 未测试 ARM64 真机硬解、HDR 显示、扬声器输出及厂商长期省电限制。尚不支持将 Android 本机目录直接作为片源。
