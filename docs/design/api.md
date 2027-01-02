# HTTP 接口

所有路由都在 `app.py`。本文先说明各接口共同遵守的约定，再按功能列出路由；参数和返回字段以代码为准。

## 约定

Android 独立进程额外提供 `GET /android/portrait/<title_id>`，只接受带应用本机认证 Cookie 的请求。按片库内的电影或剧集记录查找 TMDB 无语言竖图，结果保存在应用缓存目录。缺图或网络异常返回 204，页面继续显示本地图片；无效作品返回 404。此接口不在桌面和云端快照注册。

### 页面与接口

- 页面（GET，返回 HTML）：查询 → viewmodel → `render_template`。
- 表单提交（POST，浏览器原生表单）：处理后用 `flash` 写提示，再重定向回 `return_to`（只接受站内相对路径，见 `_safe_return_url`）。
- 脚本调用（`fetch`，返回 JSON）：页面脚本发起，前端根据返回内容更新界面。

### JSON 错误格式

目前有两种格式，新接口沿用所在分组的格式：

| 分组 | 成功 | 失败 |
|---|---|---|
| 设置、首次引导、网盘（`/setup/*`、`/settings/*`、`/manager/drives/*`） | `{ok: true, ...}` | `{ok: false, message}`；设置校验失败另带 `errors` |
| 资源管理、作品（`/manager/*`、`/title/*`） | 直接返回数据 | `{error}` |

### 状态码

| 状态码 | 含义 |
|---|---|
| 400 | 请求参数或数据无效 |
| 403 | 请求来源不正确，或该操作只能在本机执行 |
| 404 | 对象不存在；或在只读快照、远程访问中不提供 |
| 409 | 状态已变化（例如删除确认后作品又被改动） |
| 413 | 请求数据过大（批量 JSON 上限 1 MiB） |
| 502 | 外部服务（TMDB、AI）暂时无法访问 |
| 503 | 外部服务未配置；或只读快照不支持该操作 |

### 安全

- 写请求必须来自本站页面（`guard_request_source` 检查 `Origin` / `Referer` / `Sec-Fetch-Site`），用来防止跨站请求伪造。
- 设置了 `MOVIEDB_ALLOWED_HOSTS` 时，其他 Host 一律拒绝（防 DNS 重绑定）。
- 会写 `.env` 或网盘凭据的接口先调用 `_setup_guard`：只读快照返回 404，经 Cloudflare Tunnel 的请求返回 403。新增这类接口也要先调用它。
- 只读快照模式只放行 `READ_ONLY_ENDPOINTS` 中的 GET 端点。

### 轮询

扫描状态、任务列表、任务详情等会被页面轮询的 GET 接口返回 ETag；内容没有变化时回 304，减少传输和整表重绘。新增轮询接口照此处理。

## 路由

### 浏览（只读快照可用）

| 方法 | 路径 | 返回 | 说明 |
|---|---|---|---|
| GET | `/` | HTML | 首页：精选轮播、全屏沉浸式海报墙入口与个人片库 |
| GET | `/api/showcase` | JSON | 全屏沉浸式海报墙片单：全库所有带横版背景图的电影与剧集及其 Logo、五星级与多平台评分（只读快照可用） |
| GET | `/static/images/…` · `/static/thumbnails/images/…` | 图片字节 | 从数据目录读取。缩略图因权限不可读时尝试对应原图，原图不可读时返回 404。 |
| GET | `/discover` | HTML | 发现页（合并入口）：`tab=charts\|awards`，默认展示剧集热度，可切换权威获奖。本机另有 `tab=picks`，只读快照隐藏此入口 |
| GET | `/api/discover/picks` | JSON | 本机开启推荐后读取候选 `items`，包含电影、剧集及预览所需字段。响应禁止缓存，只读快照不提供 |
| GET | `/tv/charts` | HTML | 发现 · 剧集热度。`period=day\|week\|popular\|rated\|airing`，可组合 `genre`（TMDB 剧集类型 ID）和 `country`（制片地区两位代码）。各榜均用 `page` 分页，默认第 1 页、每页 20 部。日周榜先过滤完整百强再分页，并保留全球排名；后续页的 `next_url` 带 `rev`，同一次浏览保持打开第一页时的榜单和筛选。只读快照的日周榜仍输出完整百强供本地筛选 |
| GET | `/tv/awards` | HTML | 发现 · 权威获奖剧集殿堂（单奖暗房画报）：`award=emmy\|golden_globe\|bafta\|magnolia\|baeksang`、`edition=2026\|2025\|classic` |
| GET | `/api/tv/charts` | JSON | 同榜单参数，保留 `source=global`、`period`、`chart`、`all_url`，`next_url` 指向下一页 HTML。无后续页时为空。日周榜的 `chart.total` 是筛选后的全榜总数，不是当前页条数；后续页 `next_url` 带 `rev` 以固定本次浏览的榜单版本。`chart.unavailable` 区分请求失败与确实无结果。只读模式忽略 `refresh=1`，日周榜返回完整百强 |
| GET | `/api/tv/preview` | JSON | 库外作品预览：`media_type=tv\|movie`，默认 `tv`，旧调用不变。电影与剧集 TMDB 编号分开查找、匹配片库和获奖；非法类型返回 400 `{error}`。本地模式可按需补全资料，只读快照不发外部请求 |
| GET | `/recommendations/person` | JSON | 发现页人物预览：`id` 为 TMDB 人物 ID。本地模式缓存 TMDB 资料 7 天；失败或只读快照回退获奖档案中的姓名、肖像与获奖记录 |
| GET | `/recommendations/image` | 图片字节 | 仅本机：代理 TMDB 剧集推荐封面（白名单校验防 SSRF） |
| GET | `/shelves/genre` | HTML | 类型网格，电影和剧集合并计数，点击后进入 `/catalog?genre=…` |
| GET | `/catalog` | HTML | 分类筛选，参数见 `parse_catalog_filters` |
| GET | `/favorites` · `/collection/<id>` | HTML | 收藏 |
| GET | `/title/<title_id>` | HTML | 详情页；`season`、`episode` 选集，`resume=1` 定位到续播集 |
| GET | `/title/<title_id>/episode-panel` | HTML 片段 | 单集面板 |
| GET | `/media` | HTML | 个性化，支持 `type`、`q`、`health=missing` |
| GET | `/media/sources` | HTML | 文件关联工作区（从「设置 → 片源与网盘」进入）；`source` 保存来源筛选，`add_root=1` 打开添加目录 |

### 播放与收藏

| 方法 | 路径 | 返回 | 说明 |
|---|---|---|---|
| POST | `/play/<file_id>` | 204 | 用本机播放器打开 `/stream` 地址，并回写播放进度 |
| POST | `/title/<title_id>/resume` | 307 → `/play/<file_id>` | 剧集续播 |
| GET/HEAD | `/stream/<token>/<name>` | 媒体流 | 播放器和 ffprobe 读取媒体，支持 Range |
| POST | `/collection/<id>/<title_id>/toggle` | 重定向 | 加入或取消收藏 |

### 关联与导入

| 方法 | 路径 | 返回 | 说明 |
|---|---|---|---|
| GET/POST | `/manager/discovery` | JSON | 扫描状态 / 开始扫描（`refresh=1` 全量，`action=cancel` 停止）。Android 扫描完成后自动提交匹配明确的文件，`pending_paths` 列出排队或处理中尚未入库的路径 |
| POST | `/manager/discovery/roots` | JSON | `action` 为 `add`、`remove` 或 `mode`。批量添加传 `paths` 数组，事务内合并被上级覆盖的已选子目录。单目录仍传 `path`。添加时 `auto_import` 默认为 false，切换模式时必填布尔值。返回 `roots` 和 `auto_import_roots` |
| GET | `/manager/discovery/browse` | JSON | 浏览网盘目录 |
| POST | `/manager/discovery/ignore` | JSON | 忽略或恢复某条扫描结果 |
| POST | `/manager/discovery/recognize` | JSON | 识别单条扫描结果（规则 + AI）。Android 的 `ready` 结果附带 `auto_submitted`，表示是否已自动提交 |
| GET | `/manager/titles/search` | JSON | 搜索 TMDB |
| GET | `/manager/titles/select` | JSON | 选定 TMDB 作品，优先取 IMDb ID，无 IMDb 映射时回退 `tmdb-m-*` / `tmdb-tv-*` 兜底主键 |
| GET | `/manager/titles/poster` | 重定向 | 搜索结果的中文海报 |
| GET | `/manager/titles/episodes` | JSON | 作品的季集资料（无 IMDb ID 的单集自动补齐 `tmdb-ep-*`） |
| GET | `/api/ai-import/overview` | JSON | AI 导入助手总览：扫描状态、AI 通道与全部待拍板异常卡片（每项附 3 套可执行方案） |
| POST | `/api/ai-import/advise` | JSON | 针对单条异常结合用户补充线索重新搜索并生成 3 套方案 |
| POST | `/api/ai-import/apply` | JSON | 执行所选方案（外站补齐入库、本地兜底入库、开启目录自动导入、重试、忽略或暂缓）。入队后返回 `task_id`，便于原位替换正在提交的任务 |
| POST | `/api/ai-import/chat` | JSON | 一句话指令入口：解析自然语言触发网盘更新、异常体检或针对当前异常重新给方案 |
| GET/POST | `/manager/association/jobs` | JSON（POST 返回 202） | 查询 / 提交 / 取消（`cancel`）/ 重试（`retry`）关联任务 |
| GET | `/manager/association/linked` | JSON | 实际入库文件按作品聚合的映射，保留多个来源和季集，支持 ETag；本机离线的只读快照不提供 |
| POST | `/manager/import/batch` | 重定向 | 表单或 JSON 文件批量录入，全部成功才写入。页面上已没有入口，只保留给开发测试（造数据、回归测试），不要删除 |
| GET | `/manager/tasks` · `/manager/tasks/detail?id=` | JSON | 后台任务列表与详情。列表附 `pending_issues`（AI 导入助手待处理异常数），扫描或关联期间附 `pipeline`，汇总活跃批次的扫描、识别、入库、图片、评分和图片传输情况 |
| GET/POST | `/manager/ratings/refresh` | JSON | 评分刷新状态 / 开始刷新 |
| POST | `/manager/<title_id>/artwork` | 重定向 | Plus 专享，设置主海报、背景、Logo |
| GET/POST | `/manager/<title_id>/artwork/remote` | JSON | Plus 在线全量海报/剧照/Logo 检索与下载替换主图 |
| GET | `/manager/artwork/remote-thumb` | 图片字节 | Plus 专享，本机代理在线候选图缩略图，不向浏览器暴露设备令牌 |
| GET/POST | `/title/<title_id>/deletion` | JSON | 删除预览（返回确认 token 和 HTML）/ 凭 token 执行删除 |

关联任务允许部分文件成功；状态中的 `result.rows` 按文件返回 `index`、`path`、`written` 和 `error`。重试默认处理未关联文件；`action=retry` 携带单个任务的 `ids` 和可选 `indexes`（从 1 开始的失败文件序号列表）可只重试指定文件。任务详情中的文件提供 `job_id` / `index`，不需要向前端增加签名地址。`/manager/import/batch` 继续整批原子。

### 网盘（本机限定）

Android 入口另外注册 `POST /android/login/qr`。仅允许应用自身的同源请求，参数 `login_id` 必须对应尚未过期的服务端扫码会话。用户主动保存时，应用将二维码写入相册。接口不接收客户端提供的图片地址或登录令牌。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/manager/drives/save` | 新建或修改挂载 |
| POST | `/manager/drives/<mount>/test` | 检测连接 |
| POST | `/manager/drives/<mount>/toggle` | 启用 / 停用 |
| POST | `/manager/drives/<mount>/delegate` · `/reclaim` | 改由透传提供 / 收回 |
| POST | `/manager/drives/<mount>/delete` | 删除挂载 |
| POST | `/manager/drives/qr-login` | 扫码登录（夸克、UC、阿里、百度、115）：`action=start` 返回二维码与登录编号，`poll` 查询；确认后服务端直接保存挂载，令牌不返回页面 |
| POST | `/manager/drives/oauth` | 网页授权完成（OneDrive、Google Drive）：`url` 为授权结束后的网址或其 # 部分，解码出令牌后保存挂载 |
| POST | `/manager/drives/import-alist` | 从 AList 的 `data.db` / 备份 JSON 导入：`action=preview` 列出处理方式，`apply` 导入所选挂载 |

改变路由的操作返回 `rerouted: true` 时，服务端会在后台重新扫描。

### 设置与首次引导（本机限定）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/setup` | 首次引导页；媒体库建好后跳转到 `/settings` |
| GET | `/setup/status` · `/settings/state` | 当前配置与检测状态。`/setup/status` 的 `metadata_source` 为 `user`、`cloud`、`builtin` 或空字符串，表示待检测的影视资料来源 |
| POST | `/setup/test/<service>` · `/settings/test/<service>` | 检测某项服务；`llm-models` 返回 AI 平台的模型列表和默认模型，拉不到时 `ok: false` 并给出预设的默认模型 |
| POST | `/setup/save` · `/settings/save` | 保存配置，写入 `.env` 并立即生效。首次引导可附带 `scan_roots` 目录数组及其子集 `auto_import_roots`，逐项校验后批量追加。有目录时后台扫描，首次引导保存成功统一返回 `next: "/"` |
| GET/POST | `/settings/imdb-episodes` | 本机单集索引状态 / 后台检查更新；GET 支持 ETag，POST 新任务返回 202，重复任务返回 200；返回 `{ok, started, index}`，更新失败仍可使用旧索引 |
| POST | `/settings/clear` | 清除本机数据，需输入确认词 |
| POST | `/settings/restart` | 桌面版重启 |
| GET | `/cloud/status` | 当前云账号、订阅等级、设备上限与生效通道（`refresh=1` 强制同步） |
| POST | `/cloud/login/start` | 生成防 CSRF `pair_state` 并返回 WorkBuddy 登录门户地址 |
| POST | `/cloud/login/resume` | 仅 Android，本机前台恢复时查询已确认的授权，返回 `completed` 布尔值。无本机待处理请求时不访问网关 |
| POST | `/cloud/login/finish` | 兼容旧门户的 Android 回跳，提交 8 位 `code` 与 `state`，验证并消费本机最新请求后绑定。手动配对仍走 `/cloud/pair` |
| GET | `/cloud/callback` | 接收登录门户回跳的 `code` 与 `state`，换取本机 `device_token` 并保存至 `local.db` |
| POST | `/cloud/pair` | 通过 8 位配对码绑定当前设备 |
| POST | `/cloud/redeem` | 兑换内测码 / Plus 订阅码 |
| POST | `/cloud/logout` | 吊销当前设备令牌并清除本机云会话 |
| GET/POST | `/settings/diagnostics/preview` · `/upload` | 生成脱敏日志预览 / 确认上传并返回 6 位诊断码 |
| POST | `/desktop/show` | 桌面启动器专用（需 `X-MovieDB-Desktop: 1`） |
