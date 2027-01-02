# 配置

[English](../en/configuration.md) | **简体中文**

- [设置页](#设置页)
- [清除数据](#清除数据)
- [数据目录](#数据目录)
- [环境变量](#环境变量)
- [播放器](#播放器)
- [外部接口限速](#外部接口限速)

## 设置页

![设置页](../images/settings.webp)

媒体库建好后，侧栏“管理 → 设置”（`/settings`）分为六栏：

| 分栏 | 内容 |
|---|---|
| 云服务 | 账号与订阅（微信/手机登录、配对码、兑换码、设备与 Plus 权益）、隐私与诊断（匿名统计开关、脱敏诊断上报） |
| 片源与网盘 | 网盘连接、影视目录与自动导入、已忽略目录、手动关联 |
| 连接 | 播放器、ffprobe、云端只读快照、本机端口 |
| 数据提供商 | TMDB、MDBList、IMDb 数据 |
| AI | 识别平台、模型、接口地址与并发等 |
| 清除数据 | 按项清除本机数据，回到首次使用引导 |

每组标题下一行显示状态：正常时统一显示“正常”，需要补充的信息写在后面（如“正常 · 内置密钥”）；未配置或已关闭为灰色，并说明这一组的用途，异常时写明原因。可单独“检测”，结果显示在同一行；不常用的项收在“高级”里；修改后在底部状态栏“保存”或“放弃”。

网盘请求速率、待关联扫描、TMDB 代理、豆瓣评分开关和 `local.db` 位置不在设置页显示，需要时直接在 `.env` 中配置，见下方[环境变量](#环境变量)；挂载与网盘凭据在“设置 → 片源与网盘”中维护。

- 已保存的密码和密钥不会回显，留空即保持不变；可选的密钥可以单独清除。关闭 AI 识别会一并清除其接口地址、模型与 API Key。
- 配置写入数据目录的 `.env`（保留原有注释与其他变量），除端口（`MOVIEDB_PORT`）与界面打开方式（`MOVIEDB_UI`）外都立即生效。修改这两项后桌面版可在设置页或托盘菜单“重启 MovieDB”一键重启，其他启动方式需要手动重启。
- 设置只能在运行 MovieDB 的电脑上修改：经 Cloudflare Tunnel 访问时只读，云端快照不提供该页面。
- 首次使用（还没有 `library.db`）时 `/setup` 显示全屏引导；媒体库建好后 `/setup` 跳转到设置页。

“数据提供商 → IMDb 数据”提供“检查更新”和“仅手动 / 每天 / 每周（默认）”。官方评分表与单集表一起下载，建成同一个本地库 `imdb/index.sqlite3`（约 200 MiB），状态行显示数据更新日期；压缩原文件只在更新期间临时保留。更新进度显示在状态行和后台任务中，失败原因也显示在状态行，失败仍使用旧库。两个文件都未变化时通过 ETag 检查，不重新下载或建库。新库发布后，库内全部作品与单集的 IMDb 评分立即同步。定时检查需要 MovieDB 正在运行；停机错过的检查会在下次启动后补上。更新后自动重新识别，按目录的自动导入设置关联影片；仍无法确定身份或集号的文件保留待核对。数据只存本机，不上传云快照。

## 清除数据

“设置 → 清除数据”可以彻底删除本机数据并回到首次使用引导，可选择的内容：

- 媒体库（`library.db`，含关联、观看进度与收藏）
- 识别缓存与扫描记录（`local.db`）
- 海报与缩略图（`static/images`、`static/thumbnails`）
- 连接与密钥（`.env`）

各项的占用排成一条存储条，下面每项一行显示大小，默认都不勾选。勾选后点“清除所选…”，在确认弹窗里输入“清除”后执行，**不做备份**。开启了云端只读快照时，清除媒体库会先发布一份空快照，云端同步清空。正在扫描时不能清除；Windows 上文件被占用时会提示重启后再试。

## 数据目录

媒体库、配置、海报缓存与日志（`library.db`、`local.db`、`.env`、`static/images`、`static/thumbnails`、`imdb/`、`logs/`）都保存在数据目录：

| 运行方式 | 数据目录 |
|---|---|
| Windows 安装版 | `%LOCALAPPDATA%\MovieDB` |
| macOS | `~/Library/Application Support/MovieDB` |
| Windows 免安装版（zip） | 解压目录的 `app\`（有 `portable` 标记文件） |
| 从源码运行 | 仓库根目录 |

- 设置环境变量 `MOVIEDB_DATA_DIR` 可以指定其他位置（例如让源码运行与安装版共用一份数据）。
- 程序与数据分开，升级只替换程序文件。0.2 及更早的安装版把数据放在安装目录的 `app\` 下，新版首次启动时自动搬到 `%LOCALAPPDATA%\MovieDB`；旧版仍在运行、文件被占用时，这次继续用旧位置，下次启动再搬。
- 卸载时默认只删除程序文件，可选择一并删除数据。

## 环境变量

设置页覆盖了绝大多数变量，也可以直接编辑数据目录的 `.env`（变量名参考仓库中的 [`.env.example`](../../.env.example)），或在启动 MovieDB 的进程中设置环境变量。源码运行时 `.env` 由 python-dotenv 自动读取。

**基本**

| 变量 | 说明 |
|---|---|
| `MOVIEDB_PORT` | 本机端口，默认 `5000`，修改后需重启。未设置且 5000 被其他程序占用时（macOS 上通常是“隔空播放接收器”），桌面版自动改用 5050–5059 中第一个空闲端口并保存到这里 |
| `MOVIEDB_UI` | 桌面版界面打开方式：留空为独立窗口，`browser` 为系统浏览器；修改后需重启 |
| `MOVIEDB_ALLOWED_HOSTS` | 允许访问的主机名（如 Cloudflare Tunnel 域名），多个用逗号分隔。填写后其他主机名的请求一律拒绝（防 DNS 重绑定）；本机地址（`127.0.0.1` / `localhost`）始终可用。设置页只接受本机地址或这里登记的主机名 |
| `MOVIEDB_DATA_DIR` | 数据目录，默认见[上表](#数据目录) |
| `MOVIEDB_LOCAL_DATABASE` | `local.db` 的位置，默认与 `library.db` 同目录 |
| `FLASK_SECRET_KEY` | 会话密钥，首次引导时自动生成 |
| `FLASK_PROFILING` | 设为 `1` 开启性能剖析 |

**网盘**

挂载与凭据在“设置 → 片源与网盘”中维护，保存在 `local.db`，不再使用 `ALIST_*` 环境变量。旧版 AList 配置仅用于首次启动时自动创建透传挂载，原 `.env` 不改动。

| 变量 | 说明 |
|---|---|
| `DRIVE_RATE`、`DRIVE_CONCURRENCY` | 网盘接口每秒请求数（默认 20）与同时在途请求数（默认 4），风控严格时调低；阿里和 123 的专用接口另有更低的上游限速 |
| `MEDIA_IMPORT_ROOT` | 只允许导入这个目录下的文件；也是没有选择扫描目录时的默认目录。留空时自动查找“来自：分享”；旧名 `ALIST_IMPORT_ROOT` 仍可读取 |

**元数据**

| 变量 | 说明 |
|---|---|
| `TMDB_TOKEN` | 自己的 TMDB 密钥：API 读访问令牌或 32 位 API Key 均可。留空使用安装包内置的密钥；源码运行没有内置密钥，需要填写 |
| `TMDB_PROXY` | 访问 TMDB 用的 HTTP 代理（只对 TMDB 生效），如 `http://127.0.0.1:7890` |
| `TMDB_API_ORIGIN`、`TMDB_IMAGE_ORIGIN` | 反向代理或镜像地址，默认 `https://api.themoviedb.org/3`、`https://image.tmdb.org/t/p`。接口地址留空时，主域名连不上会自动改用官方备用域名 `api.tmdb.org`；海报加载不出来可把图片地址设为公共图片加速 `https://wsrv.nl/?url=https://image.tmdb.org/t/p`（第三方服务） |
| `MDBLIST_APIKEY` | MDBList API Key，补充烂番茄、Metacritic 等评分 |
| `DOUBAN_ENABLED` | 录入和刷新评分时获取豆瓣评分（默认开启，设为 `0` 关闭）。使用豆瓣 App 的非官方接口，可能随时失效；豆瓣拒绝访问时自动暂停 30 分钟 |
| `IMDB_EPISODES_UPDATE` | IMDb 数据（评分与单集编号）更新方式：留空每周，`daily` 每天，`manual` 仅手动；设置保存后立即生效 |

**AI 识别**（OpenAI 兼容接口，详见[添加媒体 · AI 识别](adding-media.md#ai-识别)）

| 变量 | 说明 |
|---|---|
| `LLM_BASE_URL`、`LLM_API_KEY`、`LLM_MODEL` | 接口地址、密钥与模型；推荐 `https://api.deepseek.com` + `deepseek-flash` |
| `LLM_API` | `responses` 或 `chat`；默认 DeepSeek 用 `responses`，其他平台用 `chat` |
| `LLM_THINKING` | 思考模式 `none`（默认）/ `low` / `high` / `max`，仅 DeepSeek 生效 |
| `LLM_BATCH_SIZE` | 每次请求最多带几条（1–50），DeepSeek 默认 8，其他平台 20 |
| `LLM_CONCURRENCY` | 同时在途请求数（1–500），DeepSeek 默认 64，其他平台 2 |
| `LLM_RPM` | 每分钟请求上限，默认 10（DeepSeek 忽略） |

**扫描、媒体信息与播放**

| 变量 | 说明 |
|---|---|
| `MOVIEDB_AUTOSCAN` | 启动时后台扫描所选目录，默认 `1`，设为 `0` 关闭 |
| `FFPROBE_PATH` | ffprobe 路径；安装包自带精简版，需要时可换成完整版 |
| `FFPROBE_TIMEOUT` | 单个文件的超时（秒），默认 60 |
| `IMPORT_TITLE_CONCURRENCY` | 同时准备核心关联的作品数，默认 4，范围 1–16；资料补齐使用独立资源池 |
| `FFPROBE_CONCURRENCY` | 所有导入任务合计的 ffprobe 进程数，默认 3，范围 1–8 |
| `FFPROBE_PER_SOURCE` | 每个挂载第一级目录的探测并发，默认跟随总上限 |
| `IMAGE_CONCURRENCY` | 缩略图与色调处理的共享并发数，桌面和网页端默认 4，Android 默认 2 |
| `PLAYER` | `mpc-hc` / `iina` / `mpv` / `vlc` / `system`，留空自动选择（安装包自带的 mpv 优先） |
| `PLAYER_PATH` | 非 MPC-HC 播放器的程序路径，填写后不再使用内置 mpv；macOS 可以填 `.app` |
| `MPC_PATH`、`MPC_WEB_URL` | MPC-HC 程序路径与 Web 接口地址（默认 `http://127.0.0.1:13579`） |
| `MOVIEDB_TONES_DISABLED` | 设为 `1` 时启动不补算海报环境色与 BlurHash |
| `MOVIEDB_KEEPALIVE_DISABLED` | 设为 `1` 时不自动续期网盘凭据（测试用） |

**云端只读快照**（见[远程访问](remote-access.md)）

| 变量 | 说明 |
|---|---|
| `MOVIEDB_SYNC_TOKEN` | 同步令牌，设置后自动同步 |
| `MOVIEDB_SYNC_URL` | 入口 Worker 地址 |
| `MOVIEDB_SYNC_DISABLED` | 设为 `1` 临时关闭自动同步 |

**云服务与隐私诊断**（可选，自备密钥始终优先）

| 变量 | 说明 |
|---|---|
| `MOVIEDB_CLOUD_GATEWAY_URL` | MovieDB 云服务边缘网关地址，默认 `https://cloud.yu2yu2.dpdns.org` |
| `MOVIEDB_CLOUD_PORTAL_URL` | 账号与订阅门户地址（WorkBuddy 托管） |
| `MOVIEDB_CLOUD_DISABLED` | 设为 `1` 彻底禁用云账号与云端加速通道 |
| `MOVIEDB_CLOUD_TMDB_DISABLED` | 设为 `1` 停用云端 TMDB 通道，改走本机直连或代理 |
| `MOVIEDB_CLOUD_AI_DISABLED` | 设为 `1` 停用云端托管 AI 识别 |
| `MOVIEDB_TELEMETRY` | 匿名运行统计开关，默认 `1`（仅采集版本、错误码与耗时，绝不含文件名、路径或凭据）；设为 `0` 关闭 |

更新代码后可运行 `uv run python scripts/check_env.py` 核对 `.env` 与 `.env.example`：只比较变量名、不输出值，列出缺少、未登记、重复以及可选未设置的变量。

> TMDB 与网盘凭据不要写入源码或提交到 Git。曾经进入 Git 历史的凭据应在对应服务中轮换。MovieDB 不再代为启动 AList；使用 AList / OpenList 透传时需自行运行原服务。

## 播放器

点“播放”时由本机播放器打开 MovieDB 的 `/stream` 地址，再由 MovieDB 跳转或转发网盘内容。安装包自带官方 mpv（Windows 与 macOS 15 及以上），留空时优先使用它，装好即可播放并记录进度；也可以在“设置 → 连接 → 播放器”中改用其他播放器。没有内置 mpv 时（源码运行、安装时取消了该组件，或 macOS 15 以下）按已安装的自动选择（Windows：MPC-HC → mpv → VLC；macOS：IINA → mpv → VLC）。

| 播放器 | 平台 | 观看进度 |
|---|---|---|
| 内置 mpv | Windows、macOS 15 及以上（默认） | 记录并续播（mpv 的 JSON IPC，Windows 走命名管道） |
| MPC-HC | Windows | 记录并续播，需要在 MPC-HC“选项 → Web 界面”中开启 Web 接口 |
| IINA | macOS | 记录并续播（mpv 的 JSON IPC） |
| 自己安装的 mpv | 全部 | 记录并续播 |
| VLC、系统默认程序 | 全部 | 只打开，不记录 |

内置 mpv 使用 MovieDB 自带的配置（`runtime/mpv/config/mpv.conf`：`gpu-next` 渲染、硬件解码、优先中文字幕），HDR10 与杜比视界由 libplacebo 做色彩映射，显示器开了 HDR 时直接输出 HDR。自己安装的 mpv 仍使用你自己的配置。

没有找到播放器时，页面会提示去设置页选择，不会报错。

AList / OpenList、内置夸克与 UC 挂载默认经 MovieDB 后台预读：每段 4 MiB，最多 3 条下载连接，每个视频最多缓存 128 MiB，下载完成后立即补齐后续内容，不必等播放器继续读取。缓存可在同一视频的多个 Range 请求之间复用；拖动进度会切换预读位置，并保留附近的少量已读数据。最多同时缓存两个视频（合计 256 MiB 缓存，另有在途下载和响应开销），最后一个请求结束 60 秒后回收，全程不写磁盘。首次读取会等待首段下载完成；缓存填满后网速下降、播放消耗缓存后再次下载属于正常现象。

在“设置 → 片源与网盘 → AList / OpenList 连接详情 → 高级 → 播放读取”可切换为“直连”，交回播放器缓冲。修改后重新打开影片生效。媒体信息探测不启用预读，避免批量扫描占满缓存；但仍分段向网盘请求（每段 512 KiB、最多 4 条连接），因为夸克等网盘会把不限长度的读取限速到几乎停住，而且按连接限速，多开几条连接读文件末尾的索引更快。上游不支持 Range 时退回单连接透传。

可运行 `uv run python scripts/benchmark_stream_buffer.py` 复现本地 HTTP 对照测试：默认传输 24 MiB，每条上游连接限速 4 MiB/s，消费者读取速度为 8 MiB/s，并校验完整文件的 SHA-256。脚本不使用媒体库或网盘凭据；该模拟仅验证单连接受限时的传输与等待表现，实际效果仍需在真实网盘和播放器中验证。

## 外部接口限速

各平台的免费额度都有限，所有外部请求统一经 `connectors/throttle.py` 调度：每个服务一个令牌桶（平均速率）加自适应并发上限（429/503 时减半，连续成功后逐步恢复到配置值）。遇到 429/503 时按服务端给出的 `Retry-After`、`X-RateLimit-Reset` 或 Gemini 的 `retryDelay` 暂停整个服务后重试，没有给出时指数退避加抖动。需要等待的时间超过上限（多半是每日额度用尽）时不再排队，而是暂停该服务到恢复时间，期间请求直接降级。

| 服务 | 已知限制 | 默认策略 | 调整 |
| --- | --- | --- | --- |
| TMDB API | 上限随服务状态变化，保留余量 | 默认 25 次/秒，16 并发，无突发积攒。图片另计，云端加速从 6 路逐步升至 12 路，每秒最多 10 次，直连和自配图片来源最多 6 路 | `TMDB_RATE`（最高 30） |
| 网盘与 AList 透传 | 各网盘有各自风控，过快会提示“请求太频繁” | 默认 20 次/秒、4 并发；识别“频繁”类错误后退避重试。阿里和 123 按上游要求使用更低的专用速率 | `DRIVE_RATE`、`DRIVE_CONCURRENCY` |
| AI（DeepSeek） | 不限每分钟次数，按账号并发限制（flash 2500、v4-pro 500），超出返回 429 | 64 并发（429 时自动减半），每批最多 8 条 | `LLM_CONCURRENCY`、`LLM_BATCH_SIZE` |
| AI（其他 OpenAI 兼容） | 免费档通常每分钟十几到几十次、每日几十到上千次 | 每分钟 10 次，2 并发，每批最多 20 条 | `LLM_RPM`、`LLM_CONCURRENCY`、`LLM_BATCH_SIZE` |
| MDBList | 免费档每日 1000 次，每 5 分钟最多 1000 次读取 | 2 次/秒，2 并发；连续 24 小时预算 900 次，成功评分缓存 6 小时；重试也计数 | `MDBLIST_DAILY_BUDGET`、`MDBLIST_RATE`（最高 2） |
| ffprobe | 每个进程都读取网盘文件头 | 所有作品共用 3 个进程，可额外限制每个来源 | `FFPROBE_CONCURRENCY`、`FFPROBE_PER_SOURCE` |

MDBList 的请求计数与缓存持久化到数据目录的 `local.db`，可用 `MOVIEDB_LOCAL_DATABASE` 指定位置。预算按账号凭据的哈希区分，不保存密钥。请按套餐设置预算，并为其他使用同一账号的客户端留出余量。排队请求会重新检查冷却状态，流式下载占用槽位直到读取结束；更改设置不会忘记正在进行的请求或服务冷却时间。

云端 AI 按使用频率限速，不扣次数。触发限流或自备密钥额度用尽时，识别自动退回规则结果并在扫描提示中说明；这些结果的缓存签名记为“未用 AI”，额度恢复后重新扫描会自动补识别，不会把降级结果当成最终结论。
