# 历史计划存档（`.planning/`）

本目录作为项目演进过程的历史存档保留，记录各阶段的调研（`findings.md`）、任务计划（`task_plan.md`）与进展（`progress.md`）。

> [!NOTE]
> 许多早期方案已被后续版本重构或推翻。查阅时请先看最后修改时间，与当前代码或 [`docs/design/`](../docs/design/) 冲突时，一律以当前代码和设计文档为准。

## 按时间索引（外层目录）

| 最后更新 | 目录 | 主题 | 文件数 |
|---|---|---|---:|
| 2026-11-20 | `bundled-mpv-20261120/` | 内置 mpv 播放器调研与打包（v0.9.0） | 4 |
| 2026-11-15 | `2026-11-15-cyberpunk-import/` | 夸克剧集关联失败、扫描与删除偏慢排查 | 8 |
| 2026-11-15 | `2026-11-15-association-partial-results/` | 关联任务按文件保留成功与逐文件重试（v0.8.0） | 1 |
| 2026-11-15 | `2026-11-14-overnight/` | 2026-11-14 夜间调研与走查发现 | 3 |
| 2026-11-15 | `2026-11-14-island-buttons/` | 后台任务悬浮岛“忽略 / 重试”按钮多方案对比 | 6 |
| 2026-11-15 | `2026-11-13-drive-workspace-fixes/` | 关联工作区交互与网盘信息修复 | 1 |
| 2026-11-13 | `2026-11-13-association-layout/` | 关联工作区与设置页宽屏改版 | 1 |
| 2026-11-13 | `imdb-episode-index-20261113/` | IMDb 本地单集与评分统一索引实现要点 | 3 |
| 2026-11-13 | `recognition-harness-20261113/` | 多层目录识别与 AI harness | 1 |
| 2026-10-29 | `python_drives/` | 内置 Python 网盘层规格与 OpenList 对照（v0.7.0） | 3 |
| 2026-09-26 | `next_step/` | MovieDB 功能完善路线建议 | 1 |
| 2026-09-26 | `imdb_api_assessment/` | `imdb.db` 替代评估 | 2 |
| 2026-09-26 | `imdb_compaction/` | IMDb 数据集精简方案 | 2 |
| 2026-09-26 | `class_refactor_review/` | 类结构重构审计发现 | 3 |
| 2026-09-26 | `alist_guessit_scan/` | AList 目录扫描与 guessit 识别 | 3 |
| 2026-09-02 | `actor_portraits/` | 演员阵容与剧照同步调研 | 3 |
| 2026-08-31 | `alist_process_orchestration/` | 早期 AList 进程编排（已于 v0.7.0 移除） | 3 |
| 2026-08-31 | `batch_media_import/` | 早期批量媒体导入 | 3 |
| 2026-08-31 | `codebase_archive_cleanup/` | 早期代码仓库归档清理 | 3 |
| 2026-08-31 | `detail_overview_simplification/` | 详情页与概览简化 | 3 |
| 2026-08-31 | `mdblist_rating_flow/` | MDBList 多平台评分流程 | 3 |

## 更早期存档（`archive/`）

`archive/` 下收录了 2026-08 建库初期的 33 个子目录（共 108 个文件），涵盖数据库迁移与字典（`db_migration/`、`database_schema/`、`imdb_primary_schema_redesign/`）、路由与查询重构（`rebuild_route_query/`）、首页与详情页初版 UI（`home_grid/`、`detail_*`）、MPC-HC 播放与进度跟踪（`mpc_playback/`、`watch_progress/`）以及早期导入管线（`import_workflow/`、`media_*`、`tv_*`）。
