# 07 持久化与恢复（.tasks.json / fastresume）

> 知识单元 ID: `magnet-viewer-07-persistence` ｜ 层: knowledge ｜ 证据: `core/persist.py:217-311`、`core/taskstore.py`、`core/resume.py`、`core/session.py:540-596,816-860`

# 功能名
任务持久化：`.tasks.json` 任务清单（原子写）+ `.resume/<ih>.fastresume` 续传数据；
启动时逐任务恢复，退出时 drain 落盘（有界等待、幂等重发）。

# 生效条件
- 任何下载任务/预览转正任务的增删改（`TaskOps` 触发）
- 元数据到达（要写 fastresume 且带 info 段）
- 程序启动（恢复）与退出（drain）

# 子功能
1. **清单原子写**：`core/taskstore.py` 的 `atomic_write_bytes` —— 临时文件 + `os.replace` 是**唯一**写路径。
   禁止非原子写（半截 JSON 会让下次启动丢全部任务）。纯函数 `normalize_info_hash` 归一路径卫生。
2. **fastresume 编解码**：`core/resume.py` 路径约定 + 编解码（**复用自研 bencode**，不用 `lt.bencode`）。
   `normalized_resume` 修的是「`save_info_dict` 的 info 段是有符号 int 元组 → 自研 bencode 不认 tuple → resume 静默失败」。
   损坏的 fastresume **静默重建**，绝不阻断启动。
3. **请求/落盘/清理编排**：`core/persist.py` `request_resume(rec)`（`:217`）、`restore_task(t)`（`:311`）。
   能力经 `PersistDeps` 回调**注入**——persist 不反向依赖 fetcher（分层纪律）。
4. **退出 drain 有界且幂等**：会话停机 2s join + 最多 3s fastresume drain + 会话析构 + 停流服务 ≈ 0.5s，合计实测约 **3.8s**。
   临时键 `tmp-<id>` 不再掀翻 drain。
5. **启动恢复九组**：无 resume / resume 有效 / resume 损坏 / `.torrent` 来源 / 来源失效 / add 失败 /
   暂停·停止·完成 / 元数据就绪 / 目录冲突。
6. **fastresume 周期脏写**：`core/session.py` 的 `resume_sweep`（`:816`）节流写盘，避免每次状态变化都落盘。

# 执行
```
落盘布局（全部在 cache_dir 下）:
  .tasks.json                 任务清单（原子写）
  .resume/<ih>.fastresume     续传数据（含 info 段）
  .meta/<ih>.torrent          元数据缓存
  downloads/<ih>/             下载任务落盘（目录隔离）
  .preview/<ih>/              预览任务落盘（目录隔离）
  .dht_state                  DHT 路由表快照（桌面专有）
  .magnet_viewer_cache        受管缓存标记（CACHE_MARKER）

写清单:
  改内存状态（持 reg.lock） → 出锁 → taskstore.atomic_write_bytes(...)

请求续传:
  request_resume(rec) → 标记脏 → resume_sweep 周期落盘（节流）
  元数据到达时 save_info_dict 必须同时进 fastresume（否则重启全体重拉元数据）

启动恢复:
  load .tasks.json → 逐条 restore_task
    有有效 resume   → 注入 fastresume 续传
    resume 损坏     → 静默重建
    来源失效/add 失败 → 标记失败，不阻断其余任务

退出:
  shutdown: 停会话（2s join）→ drain fastresume（≤3s，幂等）→ 析构 → 停流服务
  10s 硬超时兜底（SHUTDOWN_HARD_TIMEOUT_MS）
```

# 验证方式
```bash
# 持久化专项（假依赖，91 项）：路径卫生/原子写/请求归属/退出清理/启动恢复九组/Facade 委托
.venv/Scripts/python.exe tests/persist_test.py
# 会话核心专项（shutdown 四步/有界 join/drain 恰一次）
.venv/Scripts/python.exe tests/session_test.py
# 真链路：缓存模式转正/续传/清理保护
.venv/Scripts/python.exe tests/cache_mode_e2e_test.py
# 缓存与重启恢复（fastresume 含 info 段，不再全体重拉）
.venv/Scripts/python.exe tests/perf_cache_test.py
# 退出重启续传端到端（.tasks.json + fastresume 读回、上传增量证不重下）
.venv/Scripts/python.exe tests/download_mgr_test.py
```
判据：`persist_test` 91 项通过（1.6s）；`download_mgr_test` 断言「暂停后磁盘字节快照不变、恢复后进度续增」；
重启恢复后 `perf_cache_test` 断言不再出现全体重拉元数据。

# 不适用条件
- **10s 硬超时会中途结束后台收尾线程**（daemon）→ 最新一次 fastresume 可能来不及落盘，
  下次启动按更早的 `.resume` 续传或对未确认分块重新校验。这是**已知限制**，不是 bug。
- 退出时清理预览缓存本身很快（200MB rmtree 约 15ms），**不是**收尾耗时主因。
- `.dht_state` 是**桌面专有**：libtorrent4j 2.1.0-39 未绑定 `load_state`，安卓存得下读不回，故未移植。

## 复用速查
- 重启丢任务：查 `.tasks.json` 是否被非原子写破坏 → 看是否有 `.tmp-*` 残留
- 重启重下：查 fastresume 是否带 info 段（`save_info_dict` 两处都要）
- 退出卡住：看 drain 是否在 3s 内完成；超过 10s 是硬超时在兜底
- 契约：`docs/contract_spec.md` 持久化节；双端对应 `data/TaskStore.kt`/`ResumeStore.kt`

## 陷阱
- **`save_info_dict` 只加一处 = 白改**：`persist.request_resume` 与 `session.shutdown` 两处都要，否则退出时落的那份又不带 info。
- **非原子写**在断电/强杀下必然产出半截 JSON → 下次启动任务全丢。临时文件 + `os.replace` 是唯一允许路径。
- **`lt.bencode` 不能用于 fastresume**：int 值与键不兼容（2.1.x 绑定），必须自研 bencode。
- **临时键 `tmp-<id>`**：drain 时遇到它不能报错中断——历史修复点，回归项在 `persist_test`。
- 改动持久化路径前先跑 `persist_test` + `session_test`（秒级，是最便宜的失败信号）。
