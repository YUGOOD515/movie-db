# 后端设计

本文记录后端分层、数据和外部服务方面的约定，以及这些约定的原因。目录结构见[开发 · 项目结构](../zh-CN/development.md#项目结构)，HTTP 接口见 [api.md](api.md)。

## 分层

一次页面请求：`app.py` 路由 → `queries/` 读库 → `viewmodels/` 整理成页面数据 → Jinja 渲染。

| 层 | 放什么 | 不放什么 |
|---|---|---|
| `app.py` | 参数解析、调用、选择模板或 JSON、错误转状态码 | SQL、页面数据拼装、业务流程 |
| `queries/` | 只读 SQL，返回原始行 | 写操作、展示文案 |
| `models/` | 写操作和本机状态表 | 页面逻辑 |
| `viewmodels/` | 卡片、徽章、进度、文案等展示形状 | 数据库访问 |
| `services/` | 业务流程：录入、关联任务、识别、播放、设置 | 直接拼 HTTP 响应 |
| `connectors/` | 对外部系统的一次调用：TMDB、评分、网盘、ffprobe、播放器、LLM | 业务判断 |

这样分的原因：只读快照只需要 `queries/` + `viewmodels/` + 模板，不能牵连写操作和外部调用。

## 数据库

| 库 | 内容 | 管理位置 | 进入云端快照 |
|---|---|---|---|
| `library.db` | 媒体展示数据：作品、季集关系、图片、演员、文件、播放进度、收藏 | 结构 `migrations/library_schema.sql`，写入 `models/library.py` | 是 |
| `local.db` | 本机状态：扫描、识别缓存、关联任务、网盘配置与凭据、云账号会话、API 用量、评分缓存 | `models/local_store.py`、`drive_store.py`、`import_store.py`、`api_usage.py` | 否 |
| `imdb/index.sqlite3` | 可重建的 IMDb 本地库：官方单集表（四整数列、复合主键）与评分表，均 WITHOUT ROWID，附来源版本 | `models/imdb_episodes.py` | 否 |

- 凭据、令牌和只对本机有意义的状态放 `local.db`，因为 `library.db` 会被同步到云端。
- 改 `library.db` 结构时同时改两处：`library_schema.sql`（新库）和 `models/library.py` 的 `upgrade_library`（老库补列）。只读快照不执行升级，所以新列在模板里要能处理缺失。
- 单集直接保存季号和集号（`title_relation`），没有 season 实体；`title_id` 主键优先使用 IMDb ID（`tt*`），在无 IMDb 映射时自动降级为 TMDB 兜底主键（`tmdb-m-<id>` / `tmdb-tv-<id>` / `tmdb-ep-<show>-s<S>e<E>`）或本地兜底主键（`local-<hash>` / `local-ep-<hash>-s<S>e<E>`），统一由 `models/identifiers.py` 校验，老库通过 `upgrade_library` 的 `_relax_title_id_constraint` 自动原子迁移 `title_basic` 约束。
- 单集 ID 按库内已有关系 → TMDB 外链 → 本地 IMDb 单集表 → `tmdb-ep-*` 兜底顺序解析；通过 AI 导入助手或补录传入 `custom_title.extra_episodes` 时，可为外站缺失单集/单季的剧集自动补齐分集目录并直接入库，不再因缺失 IMDb ID 阻断。
- AI 导入顾问（`services/ai_import_advisor.py`）将待处理/未识别记录与失败任务统一诊断为面向用户的自然人话说明（不含数据库或技术术语），为每项异常固定生成 3 套可执行方案（外站补齐、本地独立入库、跳过样片/保留多版本、忽略或暂缓），并支持自然语言触发网盘扫描更新、异常体检与单卡补充线索重算。
- 云端 AI 按匿名、普通和 Plus 分层限速，不再扣减体验或月度次数。仅 Plus 能调用云端自动纠错，使用个人密钥时直接调用个人服务。普通账号最多新增绑定至 2 台，Plus 为 10 台，降级不主动解绑。图片挑选须在本机接口、Android 原生保存和在线图库入口分别校验 Plus，自动配图与原图导出不受影响。
- `media_file.alist_path` 是历史命名，实际存的是 MovieDB 内部媒体路径（第一级目录是挂载名），与 AList 无关；接口里的 `alist_url` 等字段也一样。

### SQL 书写

按 [SQL 样式指南](https://www.sqlstyle.guide/zh/)：

- 关键字大写；表名、列名用小写加下划线；表别名用有意义的词（`title`、`file`、`relation`），不用 `t1`、`a`。
- `SELECT` / `FROM` / `JOIN` / `WHERE` / `ORDER BY` 右对齐成一条“河道”，列表每行一项，参考 `queries/home.py`。
- 值一律用参数（`?` 或 `:name`）传入。f-string 只用于拼接代码里的固定 SQL 片段（如 `CARD_ARTWORK_SQL`），不拼接任何外部输入。
- 多步写入放在同一个事务里，失败时整体回滚。

## 录入规则

- 影视资料以 TMDB 为准。中文名按 zh-CN → zh-TW → zh-HK 回退；分类按 `tmdb.GENRE_NAMES` 转成 IMDb 英文分类。
- 重新录入时，库内已有的名称、分类和季集关系保持不变；新数据缺失的字段保留旧值（写入用 `COALESCE(excluded.x, 原值)`）。原因：用户可能手动改过，外部数据也可能临时缺失。
- 识别（规则、AI）只产出建议，入库统一走 `services/media_association.complete_association`。AI 结果必须再经 TMDB 校验，因为 AI 可能编造 ID。
- 桌面和网页端按 `local.db` 的 `scan_root.auto_import` 决定是否自动入库。旧目录默认关闭，自动发现的回退目录也需手动确认。只有全部文件都属于同一个已授权根目录的分组才能自动导入。Android 独立端沿用自动入库。启用时，在每个完整目录识别、命中有效缓存或单项重新识别后，由 `import_jobs.submit_ready` 将无冲突的 `ready` 结果提交到现有关联队列。同一轮扫描短暂合并相邻结果，重叠目录和重复记录留到结束时统一核对。跳过已关联、已忽略、路径重复或正在处理的文件。已取消、失败或解除关联的同一文件版本留给用户处理。只有人工确认才学习目录别名。
- 多层目录先由 `services/media_grouping.py` 按作品/季/画质与文件片名分组（同一目录里年份相差超过一年的同名电影分开；紧贴中文的四位数如“请回答1988”既按片名也按年份去搜）；完整读取后，AI 可在快照内提出调整。`recognition_harness.py` 只允许快照取证、TMDB 搜索、候选详情和季集查询，模型返回的编号必须覆盖全部文件且每个只出现一次，失败保留规则分组。AI 标为不确定（review）的分组需要人工核对；但剧集的每个文件都对上该作品的单集、片名一致且没有其他问题时，分组视为已被季集核对证实（同一季按命名拆成几个画质目录只是多个版本），可以进入“可确认”；电影没有季集佐证，仍需核对。
- 识别输入保留相对路径并分层采样，附上 TMDB 候选。高规则分数不能绕过文件片名/年份/季集检查；业务校验冲突会触发有限 AI 补查。每个分组/纠错阶段最多 3 次模型调用、8 次只读工具调用，90 秒后不再启动新步骤，输入限 48000 字符；额度耗尽或证据不足保留待核对，不自动入库。取证及校验轨迹随本机识别缓存保存。
- 识别与分组缓存包括模型端点、模型名、思考参数、提示词/流程版本和文件内容签名；不保存密钥、直链或令牌。评测脚本 `scripts/evaluate_recognition.py` 可离线核对文件归属，`--live` 在独立数据库中调用现有 AI/TMDB，人工标签用于检测误合并/误拆分，不能用模型自评替代身份准确率。
- 关联任务（`services/import_jobs.py`）按根 Title ID 调度并持久化，恢复时复用已完成的探测结果。任务里只存路径、映射和探测结果；签名链接和令牌会过期，用到时再获取，不写入任务或数据库。
- 关联任务的探测失败按文件保留原因，不取消其他文件；成功文件分别提交，每个文件的多步写入仍在一个事务中。`result.rows` 保存逐文件错误与写入结果，重试先核对库内实际映射，跳过已关联文件，探测成功但写入失败的文件复用检查点；可只重试指定文件。手动 JSON 批量导入不启用部分成功，仍整批原子。
- 各端自动入库时，已入队的发现记录随任务原子写入 `local.db` 的 `scan_delta`，完成扫描后用完整快照替代。各端的持久关联任务都将核心关联、主海报、图库与评分分开调度（默认 4、4、6 个名额），沿用同一任务 ID、租约和文件预留。同一作品串行。后两阶段先核实库内映射，再补资料，恢复时无需重新探测。Android 主海报阶段把竖图交给独立的海报线程池，横图与片名标志使用图片线程池，每张下载成功后单独检查关联并发布，通知首页刷新。
- 各端云端图片下载从 6 路逐步增加至 12 路，每秒最多发起 10 个请求。连接失败、超时和限流时降低并发。直连和自配图片来源仍以 6 路为限。缩略图和色调处理默认桌面与网页 4 路、Android 2 路，保留用户设置。
- 豆瓣评分走独立队列。Wikidata 单条映射查询使用 4 秒连接、8 秒读取超时，批量查询保留 6 秒连接、60 秒读取超时。连续两次连接失败或超时后暂停该服务 5 分钟，期间使用已有豆瓣 ID 或备用查询。

## 外部服务

Android 使用单进程和系统 JobScheduler。启动时先绑定随机回环端口，再恢复工作。关联任务沿用 `import_job` 的文件版本、探测检查点和预留记录，进程重建时才归还中断的执行权。等待核心关联完成后即可恢复扫描，避免新扫描覆盖导入校验需要的发现快照。扫描、全库评分、IMDb 更新的恢复标记与分服务评分检查点由 `models/recovery_store.py` 写入 `local.db`。取消的扫描不再恢复，IMDb 临时索引从头重建。桌面端保留原来的启动和租约逻辑。

- 所有外部请求经 `connectors/throttle.py` 的 `throttle.call(服务名, ...)`：令牌桶限速、自适应并发，遇到 429/503 自动退避或熔断。调用方不另加 sleep 或重试，否则会和 throttle 的退避叠加。
- 熔断时抛出 `RateLimitError`，调用方负责降级（例如 AI 识别退回规则识别）。
- ffprobe 的 HTTP 5XX（含 `/stream` 的 502）视为网盘暂时不可用，标记可重试并沿用关联任务的退避和三轮尝试上限，不另加重试循环。
- MDBList 有每日请求预算（`models/api_usage.py`），重试同样计入预算。
- 首次引导通过 `tmdb.resolve_token_source` 判断影视资料来源。保留用户自备密钥，否则优先可用的云端通道，再尝试内置密钥。自配代理时走直连配置。状态只表示存在候选通道，连通性由检测接口确认。
- TMDB 密钥只发给 TMDB；图片可能经第三方 CDN 下载，下载图片的请求不带密钥。
- MovieDB 云网关的短请求用 `connectors/cloud_http.py` 跨请求复用 HTTPS 连接池。每次会话单独设置登录凭据，不跨请求共享 Cookie 或身份。自配代理和直连第三方接口沿用各自的会话。
- Android 浏览器授权仅在 `local.db` 留存最新一次请求的随机验证值，10 分钟有效。门户只收到其 SHA-256 摘要作为 `pair_state`，用户显式确认后网关将摘要与原有 5 分钟配对授权关联。回到前台时凭本机验证值向网关查询，未确认或暂时断网时保留请求。手动配对和自动恢复共用一次性授权，成功或退出时清除本机待处理记录。桌面回调使用进程内一次性标识。
- IMDb 单集编号与评分共用一次更新、一个本地库和一个状态，保证两者同步。`connectors/imdb_episodes.py` 经统一限速器流式下载官方 `title.episode.tsv.gz` 与 `title.ratings.tsv.gz`，各自用 ETag 条件检查；只要有一个变化就两个都重新下载，因为要一起建库。`services/imdb_identity.py` 后台建立临时 SQLite，检查格式、完整性和数据量后原子发布，失败保留旧库；临时下载不长期保留。新库发布后用 `rating_sync.refresh_imdb_ratings` 同步库内评分。索引只保存编号与评分，不替代 TMDB 资料；按 IMDb 非商业数据集条款使用。
- Windows 上，IMDb 临时目录继承 `imdb/` 的访问权限。同卷替换会保留临时文件的权限，使用仅创建者可访问的临时目录可能导致其他运行账户无法读取或替换索引。其他系统的临时目录仍使用 `0700`。
- IMDb 数据默认每周检查，可在设置改成每天或仅手动；调度只在 MovieDB 运行时执行，启动后补查，失败一小时后再自动尝试。手动更新与定时任务共用单飞任务。新索引发布后通过版本签名使识别缓存失效并触发重新扫描，按各端与目录的授权规则关联入库；304 只更新检查时间。当前桌面单进程共享读写锁，多进程部署需单一更新进程。

## 媒体来源与播放

Android 独立模式的验证工程位于 [android/](../../android/README.md)。它在应用进程里运行 Python，沿用本机签名流、数据库和进度回调。下文关于外部播放器进程与 ffprobe 可执行文件的约定适用于桌面端。Android 通过原生 Surface 播放 libmpv 画面，媒体探测与播放器共用同一份 FFmpeg 动态库。为给解码帧留出内存，Android 上的网盘预读按每路最多 32 MiB、每块最多 2 MiB 设置，探测仍单独使用小分块。

- Android 播放器在媒体加载完成后添加外挂字幕，音轨和字幕均使用 libmpv 的轨道编号。亮度手势只调整当前窗口，音量手势只调整播放器。画中画继续播放，离开播放窗口时暂停并保存进度。
- 播放器和 ffprobe 只访问 MovieDB 自己的 `/stream` 地址，由 `services/media_stream.py` 转发；不把网盘直链交给外部程序，因为直链会过期且可能带令牌。同目录及 `Subs`/`字幕` 等子目录下的外挂字幕在启动播放器前由 MovieDB 缓存到本机临时目录（本机挂载直接用原路径），再以本地文件路径传给播放器（避免 MPC-HC、IINA、VLC 对远程 HTTP 字幕地址的兼容问题），查找或下载失败不阻塞视频播放。
- 播放器默认用安装包自带的官方 mpv（`paths.BUNDLED_MPV`），作为独立进程启动，通过 JSON IPC 读取进度：macOS / Linux 用 Unix 套接字，Windows 用命名管道。不嵌入 libmpv，因为界面是系统 WebView，嵌入画面要另做原生窗口，浏览器模式也用不了。只有内置 mpv 加 `--config-dir` 使用 `packaging/mpv/mpv.conf`，用户自己的播放器不改动配置。官方 macOS 包要求 macOS 15，更低版本不使用内置 mpv（`player.BUNDLED_MPV_MIN_MACOS`）。
- `/stream` 的 502 与上游 5XX 记录失败阶段、异常类型及已知上游 HTTP 状态（不可得时为 unknown）。驱动可随 `DriveError` 保留状态码；不记录异常原文、堆栈、Cookie、直链或本机播放签名。
- 由哪个网盘提供路径由 `services/media_source.route` 决定：第一级目录由同名网盘提供；网盘停用后路径不可用，只有用户在网盘页选择“改由透传提供”时才交给透传（`*`）。改变路由的操作会触发重新扫描。
- 网盘驱动实现 `connectors/drives/base.py` 的 `Drive` 接口（`root` / `check` / `list` / `link` / `keepalive`）。
- 凭据保活由 `services/drive_keepalive.py` 调度：启动后执行一次，之后按驱动的 `keepalive_interval` 执行，使用 `media_source.drive_for` 里与播放共用的实例，续期结果直接对播放生效。新驱动有会过期的会话或令牌时，要实现 `keepalive()` 并设置间隔；没有凭据的驱动把间隔设为 0。夸克只在请求不带 `__puus` 时下发新值，续期见 `QuarkDrive.keepalive`。
- 从 AList 导入：`connectors/drives/alist_config.py` 只读解析 `data.db` / 备份 JSON，`services/alist_import.py` 把 AList 驱动名和字段映射到内置驱动（字段名以 AList 源码 `drivers/<驱动>/meta.go` 的 json 标签为准）。新增内置驱动时，在 `MAPPERS` 里补上对应关系。
- 登录方式由驱动声明：扫码实现 `start_login()`（返回二维码、内部状态和可选提示）/ `finish_login(state)` 并设置 `qr_app`；网页授权设置 `oauth_txt`（OpenList 授权页的驱动标识）和 `oauth_embedded`（桌面版能否在内嵌窗口完成，Google 不能）。有这类登录方式时，令牌字段标 `manual=True`，收进“手动填写凭据”。登录会话保存在 `services/drives.py` 的服务端字典里（5 分钟有效），令牌不经过页面。
- Android 扫码登录可由用户主动保存二维码至相册，返回应用后继续轮询。网页授权仅向系统浏览器移交 OpenList 授权页，由用户粘贴结果，不自动读取剪贴板。
- 一次性的 refresh_token（如 115）：续期后立即写回，并发请求只续期一次（比较发起时的 access_token），否则会把刚换到的新令牌作废。驱动返回的时间统一转为 UTC（`base.utc_iso`），比较版本时用 `same_instant` 按时刻比较，因为不同网盘的时区和格式不同。
- `/stream` 地址跟随实际监听端口（`media_source.remember_local_port`），不要写死端口。

## 配置与路径

- 设置页上的项以 `services/settings.py` 的 `SECTIONS` 为唯一来源：设置页按它渲染，保存时按它校验并写入 `.env`。要在设置页显示的新变量登记到 `SECTIONS`；不常改的变量（网盘速率、扫描、代理等）只在 `.env` 配置，不登记。两类都要补进 `.env.example` 和 configuration.md（测试会核对 `SECTIONS` 与 `.env.example`）。只有标记 `restart` 的项需要重启。
- 文件路径从 `services/paths.py` 取：程序文件在 `APP_DIR`，用户数据（数据库、`.env`、图片、日志）在 `DATA_DIR`。源码运行时两者相同，安装版分开，所以用 `Path(__file__)` 拼数据路径在安装版里会出错。
- 代码要在 Windows 和 macOS 上都能运行，平台差异集中在 `desktop.py`、`desktop_window.py`、`connectors/player.py`。

## 云端只读快照

`cloud/` 下是 Cloudflare Worker，本机离线时提供只读页面，复用同一套模板。`MOVIEDB_READ_ONLY=1` 时只放行 `app.py` 中 `READ_ONLY_ENDPOINTS` 列出的 GET 端点，其余请求返回 503。新增可以只读浏览的页面时要加入这个集合；写接口不需要额外处理。

## 发现页个性化推荐

开启推荐后，本机服务合并电影周榜、剧集热度与分类榜、获奖档案和本地媒体库，按媒体类型区分同号作品，优先显示与片库常见类型相符的库外作品。电影榜请求只传语言和页码。榜单不可用时使用缓存和内置档案。网页和安卓各自在设备上根据喜欢与不喜欢重排，保留已露出的两张，每四张提供一个探索位置。不开启云端推理，不上传推荐偏好。

## 剧集热度与权威获奖档案

- 权威获奖名单（艾美、金球、BAFTA、白玉兰、百想，国外三大奖优先）以年度静态结构档案保存在 `data/tv_awards.json`（schema v2，按 `flagship` / `leading` / `supporting` / `craft` 分组，附官方剧集 Logo 与获奖演员/主创 TMDB 人像路径），不写入 `library.db`，在只读快照和离线模式下均可零延迟展示。
- 剧集热度的每日和每周榜使用 TMDB Trending，按上游顺序跨页去重至 100 部。保留完整 `genre_ids` 和 `origin_country`，按类型和地区交集本地过滤，保留原排名。缓存与预览等内部查询仍使用完整百强；网页、JSON 和 Android 浏览在过滤后再按每页 20 部切片。打开第一页时在进程内记住该库该周期的完整榜，后续页凭 `next_url` 中的版本继续用同一版，避免后台刷新造成混榜或漏项；重新打开第一页读取新榜。进程内按库和周期隔离，最多保存 16 版，闲置 30 分钟后失效。版本失效或进程重启后回退到当前榜单。日榜缓存 6 小时、周榜 24 小时，先返回 `local.db` 缓存或内置快照，再异步刷新。v3 缓存与旧 18 条榜单隔离，不用残缺的新榜覆盖百强。
- 人气、高分、在播使用 TMDB Discover，按类型和制片地区请求，每次一页。人气按热度降序，高分按评分降序且至少 200 票，在播限定本机今天起七天内有播出并按热度降序。按榜单、类型、地区、页码缓存 6 小时，在播另按日期隔离。断网仅回退同条件缓存，未筛选的第一页也可使用内置快照。
- `scripts/fetch_tv_charts.py` 生成内置快照 `data/tv_charts.json`（两份百强和三个分类榜首页），可通过 `TV_CHARTS_PUSH_URL` 推送共享包。配置 `TV_CHARTS_URL` 后优先从共享包刷新日周榜，只采用具有完整类型 ID 字段和 100 个不同 TMDB ID 的榜单。云端通道未放行时回退官方直连。豆瓣评分和资料链接独立保留。
- 榜单脚本和本机后台刷新按 TMDB ID 补齐前三名透明片名图，优先中文，其次英文和无语言标记图片。旧缓存缺图时按同一 ID 复用内置榜单的片名图，页面渲染时不额外请求 TMDB。奖项简介和对应的官方出处随 `data/tv_awards.json` 保存。
- 与个人片库的双向打通通过 `queries/recommendations.py` 一次只读查询按 `title_id` / `tmdb_id` / `douban_id` 索引完成。
