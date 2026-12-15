"""对外契约自检 —— 重构 `core/fetcher.py` 期间的安全网。

背景
----
`core/fetcher.py` 已 1600+ 行，计划按职责拆为 session / resolver / registry /
taskops / persist / preview 六个模块，`SessionManager` 降级为 Facade。
拆分必须做到**对外行为完全不变**，而"不变"需要机器可判定的标准，
不能靠人眼 review。

本脚本用 `inspect.signature` 把当前对外接口固化为签名指纹
（参数名 + 是否可选，不含类型注解——注解调整不该误报），
任何改名 / 改序 / 新增必选参数 / 删除接口都会被立刻抓到。

契约来源
--------
1. `contract_snapshot.md` 第 9 节「改造后不允许变化的契约断言清单」；
2. 对 `ui/` 与全部测试脚本的实际调用面扫描（含 UI 直访的私有成员，
   那 4 处是历史遗留的破封装，重构期间按决策保留兼容）；

用法
----
    .\\.venv\\Scripts\\python.exe tests/contract_check.py

退出码：`0` 契约一致 · `1` 契约被破坏 · `2` 环境/依赖缺失。
不启 libtorrent 会话、不联网，秒级完成，可在每个重构阶段随时一键自检。
"""
from __future__ import annotations

import inspect
import os
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

try:
    from core import (cache_guard, cache_quota, config, interfaces, models,
                      parser, persist,
                      pieceview,
                      preview, registry, resolver, scheduler, session,
                      states, stream_server, taskops)
    from core import fetcher as fetcher_mod
    from core.config import AppConfig, DEFAULTS, register_config_key
    from core.fetcher import SessionManager
except Exception as e:          # 依赖缺失：显式 SKIP，绝不假装通过
    print(f"依赖缺失，无法执行契约自检：{e}")
    sys.exit(2)

OK: list[str] = []
FAIL: list[str] = []


def check(cond: bool, msg: str) -> None:
    (OK if cond else FAIL).append(msg)
    print(("  [OK] " if cond else "  [FAIL] ") + msg)


def fp(fn) -> list | None:
    """签名指纹：[(参数名, 是否有默认值)]，排除 self。

    只取参数名与可选性，不取类型注解——注解是给人看的，调整它不应
    触发契约失败；但参数数量、顺序、命名变化必须被抓住。
    """
    if fn is None or not callable(fn):
        return None
    try:
        sig = inspect.signature(fn)
    except (TypeError, ValueError):
        return None
    return [(p.name, p.default is not inspect.Parameter.empty)
            for p in inspect.signature(fn).parameters.values()
            if p.name != "self"]


def sig_check(label: str, owner, table: dict) -> None:
    """逐项比对签名指纹表。"""
    for name, expect in table.items():
        fn = getattr(owner, name, None)
        got = fp(fn)
        check(got == expect,
              f"{label}.{name}{'' if got == expect else f' 签名变化：期望 {expect}，实际 {got}'}")


def main() -> int:
    print("=== 对外契约自检（fetcher 重构安全网）===\n")

    # ------------------------------------------------ [1] SessionManager 公开方法
    print("[1] SessionManager 公开方法签名（23 项，基线 2026-09-07 + 阶段 6 R-4）")
    SESSION_SIG = {
        # 生命周期
        "start": [("proxy", True), ("metadata_timeout", True)],
        "shutdown": [],
        "apply_proxy": [("proxy", False)],
        "apply_rate_limit": [("kbps", False)],
        "apply_metadata_timeout": [("seconds", False)],
        "protected_dirs": [],
        # 解析入口（契约 #1 / #4）
        "resolve": [("source", False)],
        "connect_peer": [("ip", False), ("port", False),
                         ("wait_handle", True), ("task_id", True)],
        # 任务操作（契约 #1）
        "add_task": [("source", False), ("save_subdir", True),
                     ("priority", True), ("seed", True)],
        "set_priority": [("task_id", False), ("priority", False)],
        "pause_task": [("task_id", False)],
        "resume_task": [("task_id", False)],
        "remove_task": [("task_id", False), ("delete_files", True)],
        "focus_task": [("task_id", False)],
        "tasks": [],
        "task_result": [("task_id", False)],
        # 预览（契约 #3）
        "start_preview": [("f", False)],
        "stop_preview": [],
        "have_piece": [("piece", False)],
        "piece_length": [],
        "piece_map_for_path": [("disk_path", False)],
        "demand_for_path": [("disk_path", False), ("start_byte", False),
                            ("end_excl", False)],
        "status": [],
    }
    sig_check("SessionManager", SessionManager, SESSION_SIG)

    # ------------------------------------------------ [2] 属性（property）
    print("\n[2] SessionManager 属性（download_dir / metadata_timeout / current_result）")
    for name in ("download_dir", "metadata_timeout", "current_result"):
        check(hasattr(SessionManager, name), f"属性 {name} 存在")

    # ------------------------------------------------ [3] 实例级兼容属性
    # UI 与测试直访这些成员（历史破封装，决策：重构期间保留兼容）。
    # 均为实例属性，须构造实例检查；__init__ 不启会话，开销可忽略。
    print("\n[3] 实例级兼容属性（UI/测试直访，保留兼容决策）")
    tmp = tempfile.mkdtemp(prefix="mv_contract_")
    try:
        mgr = SessionManager(os.path.join(tmp, "cache"))
    except Exception as e:
        print(f"构造 SessionManager 失败：{e}")
        sys.exit(2)
    for name in ("scheduler", "_ses", "_metadata_timeout", "_active_downloads",
                 "cache_dir", "_handle", "on_metadata", "on_error",
                 "on_file_completed"):
        check(hasattr(mgr, name), f"实例属性 {name} 存在（外部直访依赖）")
    # R-4（阶段 6 收编）：UI 不再直写私有 _metadata_timeout —— 源码级冻结，
    # 谁改回去这里就红。_metadata_timeout 兼容 property 仍保留（测试直读）。
    import io as _io
    mw = _io.open(os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                               "ui", "main_window.py"),
                  encoding="utf-8").read()
    check("._metadata_timeout" not in mw,
          "ui/main_window.py 无私有成员直写（R-4：走 apply_metadata_timeout）")

    # ------------------------------------------------ [4] 协作模块契约
    print("\n[4] 协作模块签名（拆 fetcher 时的误伤防线）")
    sig_check("models", models, {
        "safe_rel_path": [("segments", False)],
        "file_disk_path": [("cache_dir", False), ("f", False)],   # 契约 #7
        "human_size": [("n", False)],
        "contiguous_bytes": [("pm", False), ("limit", True)],
        # P2-1 位图 have 工厂（流服务/scheduler/preview 三条热路径共用）
        "have_from_bitmap": [("pieces", False)],
        "range_available": [("pm", False), ("start", False), ("end_excl", False)],
        # plan/09 方案 D：增量派发层（挂视图时走规模无关快路径，否则等价纯函数）
        "contiguous_bytes_of": [("pm", False), ("limit", True)],
        "ready_until_of": [("pm", False), ("start", False), ("end_excl", False)],
        "range_available_of": [("pm", False), ("start", False),
                               ("end_excl", False)],
        "bytes_up_to_piece": [("piece", False), ("piece_length", False),
                              ("offset", False), ("limit", False)],
        "disk_root": [("cache_dir", False), ("save_subdir", True)],
    })
    # plan/09 方案 D：块可用性视图（惰性 have + 增量连续前缀 + 一次性基线）。
    # 冻结的是「三条查询 + 基线与失效入口」的方法面——实现可优化，
    # 语义由 pieceview_test 的对拍护栏（与位图路径逐值一致）守住。
    sig_check("PieceView", pieceview.PieceView, {
        "have": [("p", False)],
        "contiguous_from": [("start", False), ("limit", True)],
        "range_ready_pieces": [("p0", False), ("p1", False), ("_lock", True)],
        "buffered_runs": [("sa", False), ("sb", False)],
        "rebuild_baseline": [("force", True)],
        "invalidate": [],
        "matches": [("handle", False)],
        "stats": [],
    })
    sig_check("parser", parser, {
        "parse_torrent_file": [("path", False)],
        "parse_magnet_uri": [("uri", False)],
        "torrent_info_hash": [("info", False)],
        "is_pure_v2": [("info", False)],
        "is_torrent_path": [("source", False)],
    })
    sig_check("scheduler.tail_piece_window", scheduler, {
        "tail_piece_window": [("file", False), ("piece_length", False)],
    })
    # plan/07 阶段 1：窗口按字节预算换算（大块种子 240MB 全 ASAP → 16MB 保序）。
    # 纯函数签名 + 两个新常量按同手法冻结；LOOKAHEAD_PIECES 降级为块数上限但
    # 取值不变（上面的 preview 绑定断言仍守着 60）。
    sig_check("scheduler.window_pieces", scheduler, {
        "window_pieces": [("piece_length", False)],
    })
    check(scheduler.LOOKAHEAD_BYTES == 16 * 1024 * 1024,
          "scheduler.LOOKAHEAD_BYTES == 16MB（plan/07 阶段 1 播放窗口字节预算）")
    check(scheduler.DEADLINE_STEP_MS == 400,
          "scheduler.DEADLINE_STEP_MS == 400（窗口内 deadline 递增步长）")
    check(scheduler.LOOKAHEAD_PIECES == 60
          and scheduler.window_pieces(16 * 1024) == 60
          and scheduler.window_pieces(1024 * 1024) == 16
          and scheduler.window_pieces(4 * 1024 * 1024) == 4
          and scheduler.window_pieces(8 * 1024 * 1024) == 4,
          "window_pieces 换算表冻结（16KB→60 上限 / 1MB→16 / 4MB→4 / 8MB→4 下限）")
    # plan/07 阶段 2：尾窗按字节收敛（大块种子整尾窗 44MB→≈10MB）+ 开播门控
    # 改判「尾部入口」（最末 2MB 覆盖块）。纯函数签名 + 常量 + 换算表同手法冻结。
    sig_check("scheduler.tail_window_bytes", scheduler, {
        "tail_window_bytes": [("size", False)],
    })
    sig_check("scheduler.tail_entry_pieces", scheduler, {
        "tail_entry_pieces": [("file", False), ("piece_length", False)],
    })
    check(scheduler.TAIL_BYTES_MIN == 2 * 1024 * 1024
          and scheduler.TAIL_BYTES_MAX == 16 * 1024 * 1024
          and scheduler.TAIL_RATIO == 0.0025
          and scheduler.TAIL_ENTRY_BYTES == 2 * 1024 * 1024
          and scheduler.TAIL_MAX_PIECES == 128,
          "阶段 2 尾窗常量冻结（下限 2MB / 上限 16MB / 0.25% / 入口 2MB / 块上限 128）")
    check(scheduler.tail_window_bytes(500 * 1024 * 1024) == 2 * 1024 * 1024
          and scheduler.tail_window_bytes(1024 ** 3) == int(1024 ** 3 * 0.0025)
          and scheduler.tail_window_bytes(int(4.1 * 1024 ** 3))
          == int(int(4.1 * 1024 ** 3) * 0.0025)
          and scheduler.tail_window_bytes(100 * 1024) == 100 * 1024
          and scheduler.tail_window_bytes(100 * 1024 ** 3) == 16 * 1024 * 1024
          and scheduler.tail_window_bytes(0) == 0,
          "tail_window_bytes 换算表冻结（4.1GB→0.25%≈10.5MB / 1GB→2.56MB / "
          "500MB→2MB 下限 / 100KB→自身 / 上限 16MB / size<=0→0）")
    sig_check("PreviewScheduler", scheduler.PreviewScheduler, {
        "begin": [("handle", False), ("file", False)],              # 契约 #5
        "request_range": [("start_byte", False), ("end_byte", False)],
        "seek_to_byte": [("byte_offset", False)],
        # 阶段 B：stop 新增可选参数 release_only（convert 档只清锚点不
        # 冻结）。可选参数不破坏既有调用面——默认 False 行为与基线逐字一致。
        "stop": [("release_only", True)],
        # 2026-09-17 等待超时专项：三个门控派生量新增**可选** have 参数
        # （一次性位图快照回调），并新增 gate_snapshot()。可选参数不破坏既有
        # 调用面——不传时各自取快照，行为与基线逐字一致；传参只为把一轮 UI
        # 轮询里的 4 次 status()/位图物化折叠为 1 次（论证见 scheduler
        # .gate_snapshot docstring 与 diag_wait_timeout.py D1/D1-s）。
        "contiguous_progress": [("have", True)],
        "tail_ready": [("have", True)],
        # plan/07 阶段 2：门控改用的新方法（tail_ready 保留不删，仍供
        # tick() 判断是否继续补拉整尾窗）。
        "tail_entry_ready": [("have", True)],
        "gate_snapshot": [("have", True)],
        # 2026-09-17：播放失败重试路径新增的无条件重刷入口（见其 docstring：
        # 与 tick() 的差别就是没有「窗口充裕即返回」的防抖）。
        "rearm": [],
        # plan/09 方案 D：注入/读取增量可用性视图（注入前/替身句柄下走位图路径）
        "attach_view": [("view", False)],
        "buffer_progress": [],
    })
    sig_check("stream_server", stream_server, {
        "_is_within": [("root", False), ("path", False)],           # 契约 #9
    })
    sig_check("StreamServer", stream_server.StreamServer, {
        "__init__": [("base_dir", False), ("avail_cb", True),
                     ("pieces_cb", True), ("demand_cb", True),
                     ("wait_timeout", True), ("bases", True),
                     ("max_concurrency", True)],   # P1-1 并发上限（可选，默认 16）
        "url_for": [("rel_path", False)],
    })
    sig_check("cache_guard", cache_guard, {                          # 契约 #8
        "is_risky_dir": [("path", False)],
        "ensure_cache_dir": [("path", False)],
        "guard_ok_for_cleanup": [("path", False), ("require_marker", True)],
    })
    # persist（阶段 1 抽出）：内部模块，但后续 registry/taskops 仍依赖它，
    # 签名同样冻结——后续阶段只能**使用**它，不得顺手改签名。
    sig_check("persist", persist, {
        "is_within": [("root", False), ("path", False)],
        "task_dir": [("download_dir", False), ("ih", False),
                     ("save_subdir", True)],
        "save_subdir_of": [("cache_dir", False), ("path", False)],
        "safe_task_save_path": [("cache_dir", False), ("download_dir", False),
                                ("ih", False), ("save_path", False)],
        "read_resume": [("cache_dir", False), ("ih", False)],
        # 键/待落盘筛选：临时键 tmp-<id> 必须在这里被拦掉，否则 resume_path 的
        # ValueError 会掀翻退出清理——三个阶段（registry/taskops）都会用到。
        "is_resume_key": [("key", False)],
        "missing_resume_keys": [("cache_dir", False), ("torrents", False)],
        "pending_resume_keys": [("cache_dir", False), ("torrents", False)],
    })
    sig_check("persist.TaskPersistence", persist.TaskPersistence, {
        "persist_tasks": [],
        "read_resume": [("ih", False)],
        "request_resume": [("rec", False)],
        "write_resume_from_alert": [("a", False)],
        "drain_resume_alerts": [("timeout", True)],
        "restore_task": [("t", False)],
        # 目录工具只保留模块级纯函数（无状态，registry/taskops 直接取用），
        # 不在 TaskPersistence 上留一层同签名的实例包装，避免两套入口。
    })
    # registry（阶段 3 抽出）：单锁归属 + 注册表 + TaskRecord 本体（R-2）。
    # 后续 taskops/resolver/preview 都建在它上面，签名与别名集冻结。
    sig_check("registry", registry, {
        "hash_key": [("handle", False)],
        "ih_from_params": [("p", False)],
    })
    sig_check("registry.TaskRegistry", registry.TaskRegistry, {
        "find_record": [("handle", False)],
        "find_record_by_ih": [("ih", False)],
        "current_record": [],
        "current": [],
        "resolving_snapshot": [],
        "protected_dirs": [],
        "put_record_locked": [("ih", False), ("rec", False),
                              ("make_current", True)],
        "apply_current_locked": [("rec", False), ("ih", False)],
        "register_current_locked": [("handle", False), ("result", False),
                                    ("gen", False)],
        "detach_record_locked": [("rec", False)],
        "clear_resolving_locked": [],
        "clear_runtime_state_locked": [],
        "focus_current": [("ih", False)],
        "bump_gen": [],
        "clear_resolving_safe": [],
        "set_resolving": [("v", False), ("started", True)],
        "preview_dir": [("ih", False)],
    })
    check(registry.METADATA_TIMEOUT == 90.0
          and registry.DOWNLOADS_SUBDIR == "downloads"
          and registry.PREVIEW_SUBDIR == ".preview",
          "registry 常量取值不变（90.0/downloads/.preview）")
    _tnames = {f.name for f in __import__("dataclasses").fields(
        registry.TaskRecord)}
    check(_tnames == {"handle", "result", "gen", "resolving", "resolve_started",
                      "state", "timeout", "download", "seed", "priority",
                      "save_path", "source", "error"},
          "TaskRecord 字段集不变（13 项，持久化/UI 快照按名取值）")
    check(all(isinstance(getattr(SessionManager, a), property) for a in
              ("_lock", "_torrents", "_tasks", "_current_ih", "_handle",
               "_result", "_resolving", "_resolve_started", "_gen",
               "_metadata_timeout")),
          "fetcher 10 个注册表别名全为 property 代理（单源，无第二份数据）")
    # Wave 2 facade 契约：fetcher 只保留**组装/委托真实依赖**的 registry 符号
    # （TaskRecord 是 PersistDeps.record_cls、TaskRegistry/DOWNLOADS_SUBDIR/
    # PREVIEW_SUBDIR 在 __init__ 与 enforce_preview_cache_limit 委托用），
    # 纯历史再导出 METADATA_TIMEOUT 已删——调用方一律直连 core.registry。
    check(all(hasattr(fetcher_mod, n) for n in
              ("TaskRecord", "TaskRegistry", "DOWNLOADS_SUBDIR",
               "PREVIEW_SUBDIR")),
          "core.fetcher 保留真实依赖 TaskRecord/TaskRegistry/*_SUBDIR")
    check(not hasattr(fetcher_mod, "METADATA_TIMEOUT"),
          "core.fetcher 不再再导出 METADATA_TIMEOUT（Wave 2 瘦身）")
    # resolver（阶段 5 抽出）：解析与元数据编排。alert 双回调是 session
    # 注入线，begin_resolve 换代语义是 P1-10/11 竞态修复机制——全冻结。
    sig_check("resolver", resolver, {
        "result_from_torrent_info": [("ti", False), ("info_hash", False)],
    })
    sig_check("resolver.ResolverCore", resolver.ResolverCore, {
        "resolve": [("source", False)],
        "begin_resolve": [],
        "connect_peer": [("ip", False), ("port", False),
                         ("wait_handle", True), ("task_id", True)],
        "on_metadata_received": [("rec", False)],
        "on_download_finished": [("rec", False)],
    })
    # preview（阶段 5 抽出）：磁盘路径反查→PieceMap→点播补拉→状态快照。
    # find/piece_map/demand 的 None/False「不可判定」语义是流服务安全前提。
    sig_check("preview.PreviewCore", preview.PreviewCore, {
        "start_preview": [("f", False)],
        # 阶段 B：可选参数 release_only（convert 档停预览不冻结）
        "stop_preview": [("release_only", True)],
        "find_record_for_path": [("disk_path", False)],
        "piece_map_for_path": [("disk_path", False)],
        "demand_for_path": [("disk_path", False), ("start_byte", False),
                            ("end_excl", False)],
        "task_result": [("task_id", False)],
        "have_piece": [("piece", False)],
        "piece_length": [],
        "current_result": [],
        "status": [],
    })
    # A1：preview 点播上限复用 scheduler.LOOKAHEAD_PIECES（scheduler 不
    # import preview，零环保持）——常量绑定关系与取值一并冻结。
    check(hasattr(preview, "LOOKAHEAD_PIECES")
          and preview.LOOKAHEAD_PIECES == scheduler.LOOKAHEAD_PIECES == 60,
          "preview.LOOKAHEAD_PIECES 绑定 scheduler 常量且取值 60（A1）")
    # Wave 2：STATE_NAMES 纯历史再导出已删（本体 core.preview，调用方直连）；
    # resolver_result_from_ti 是注入别名（_result_from_torrent_info 委托在用，
    # 且本文件 resolver_test 白盒断言依赖），保留。
    check(not hasattr(fetcher_mod, "STATE_NAMES"),
          "core.fetcher 不再再导出 STATE_NAMES（Wave 2 瘦身）")
    check(hasattr(fetcher_mod, "resolver_result_from_ti"),
          "core.fetcher 保留 resolver 纯函数注入别名（委托方法体在用）")
    # taskops（阶段 4 抽出）：任务 CRUD 全量签名冻结。fetcher 的 7 个任务
    # 公开方法从此只是薄委托；download_mgr_test 是它的端到端对账方。
    sig_check("taskops", taskops, {
        "lt_priority": [("p", False)],
    })
    sig_check("taskops.TaskOps", taskops.TaskOps, {
        "add_task": [("source", False), ("save_subdir", True),
                     ("priority", True), ("seed", True)],
        "task_dir": [("ih", False), ("save_subdir", True)],
        # 阶段 B：preserve_files（convert 转正保留预览 file-priority，
        # 且解除 upload_mode → auto_managed → resume 的调用顺序是转正生效前提）
        "activate_download": [("rec", False), ("preserve_files", True)],
        "set_priority": [("task_id", False), ("priority", False)],
        "pause_task": [("task_id", False)],
        "resume_task": [("task_id", False)],
        "remove_task": [("task_id", False), ("delete_files", True)],
        "delete_task_files": [("key", False), ("path", False)],
        "focus_task": [("task_id", False)],
        "tasks": [],
    })
    # session（阶段 2 抽出）：同 persist 处理——后续阶段只能使用、不得改签名。
    sig_check("session", session, {
        "alert_category_mask": [],
        "build_session_settings": [("listen_port", False),
                                   ("active_downloads", False),
                                   ("proxy", True),
                                   ("port_mapping", True),
                                   ("listen_interface", True)],
    })
    sig_check("session.SessionCore", session.SessionCore, {
        "start": [("proxy", True), ("metadata_timeout", True)],
        "apply_proxy": [("proxy", False)],
        "apply_rate_limit": [("kbps", False)],
        "shutdown": [],
        "alert_loop": [],
        "handle_alert": [("a", False)],
        "metadata_watchdog": [("now", True)],
        "resume_sweep": [("now", True)],
    })
    check(session.ALERT_POLL_INTERVAL == 0.15
          and session.SHUTDOWN_JOIN_TIMEOUT == 2.0
          and session.RESUME_SWEEP_INTERVAL == 60.0,
          "session 三个节奏常量不变（0.15 / 2.0 / 60.0）")
    check(all(hasattr(fetcher_mod, n) for n in ("SessionCore", "SessionDeps")),
          "core.fetcher 仍再导出 SessionCore / SessionDeps")

    # states（阶段 1 下沉的常量层）：取值冻结——改状态名 = 破坏磁盘数据兼容
    for name, val in (("STATE_QUEUED", "QUEUED"),
                      ("STATE_META_FETCH", "META_FETCH"),
                      ("STATE_VALIDATE", "VALIDATE"),
                      ("STATE_DOWNLOADING", "DOWNLOADING"),
                      ("STATE_PAUSED", "PAUSED"),
                      ("STATE_COMPLETED", "COMPLETED"),
                      ("STATE_STOPPED", "STOPPED"),
                      ("STATE_FAILED", "FAILED"),
                      ("STATE_SEEDING", "SEEDING"),
                      ("STATE_DELETED", "DELETED"),
                      ("STATE_READY", "READY")):
        check(getattr(states, name, None) == val, f"states.{name} == {val!r}")
    check(len(states.BOOTSTRAP_TRACKERS) == 5
          and all(t.startswith("udp://") for t in states.BOOTSTRAP_TRACKERS),
          "states.BOOTSTRAP_TRACKERS 5 条 udp tracker 不变")
    check(len(states.DOWNLOAD_STATES) == 10,
          "states.DOWNLOAD_STATES 成员数不变（10）")
    # Wave 2：states 常量的历史再导出兼容层已整体移除——调用方
    # （download_mgr_test/session_test/proxycheck_test 等）全部直连
    # core.states；fetcher 侧 hasattr 必须为假，防止有人「顺手」加回兼容层。
    check(not any(hasattr(fetcher_mod, n) for n in
                  ("STATE_QUEUED", "STATE_DOWNLOADING", "STATE_PAUSED",
                   "STATE_COMPLETED", "STATE_FAILED", "STATE_META_FETCH",
                   "DOWNLOAD_STATES", "BOOTSTRAP_TRACKERS")),
          "core.fetcher 不再再导出 STATE_* / DOWNLOAD_STATES / BOOTSTRAP_TRACKERS")
    sig_check("cache_quota", cache_quota, {
        "dir_size_bytes": [("path", False)],
        "scan_preview_dirs": [("preview_root", False)],
        "enforce_preview_limit": [("preview_root", False), ("limit_mb", False),
                                  ("keep_dirs", True), ("warn", True)],
        # plan/07 阶段 3：缓存**显示**口径改已下载字节（file_progress 汇总），
        # 纯函数冻结；配额判定仍走 dir_size_bytes（管磁盘占用，二者不互换）。
        "downloaded_bytes": [("file_progress", False)],
    })
    check(cache_quota.downloaded_bytes([59 * 1024 * 1024]) == 59 * 1024 * 1024
          and cache_quota.downloaded_bytes([1, 2, 3]) == 6
          and cache_quota.downloaded_bytes([]) == 0
          and cache_quota.downloaded_bytes(None) == 0
          and cache_quota.downloaded_bytes([-1, 5, None, "x"]) == 5,
          "downloaded_bytes 口径冻结（汇总/空/None→0、非法与负值容错）")
    check(cache_guard.CACHE_MARKER == ".magnet_viewer_cache",
          "CACHE_MARKER 常量值不变")

    # ------------------------------------------------ [5] Wave 3 任务 2.1：Protocol 结构满足
    # core/interfaces.py 只做「声明」；本节是满足性回归门禁——实现改名/丢方法/
    # 改签名，这里立刻红（Protocol 不强制实现继承，只能靠结构检查守住）。
    print("\n[5] 实现满足 core.interfaces Protocol（结构化鸭子类型，无显式继承）")
    from core.stream_server import StreamServer as _SS
    import ui.theme as _theme_mod
    check(issubclass(resolver.ResolverCore, interfaces.Resolver),
          "ResolverCore 满足 Resolver Protocol（issubclass 结构检查）")
    check(issubclass(_SS, interfaces.StreamTransport),
          "StreamServer 满足 StreamTransport Protocol")
    check(issubclass(SessionManager, interfaces.CachePolicy),
          "SessionManager 满足 CachePolicy Protocol（facade 清理策略三入口）")
    check(isinstance(_theme_mod, interfaces.ThemeSource),
          "ui.theme 模块满足 ThemeSource Protocol（isinstance hasattr 检查）")
    # 签名逐字一致：Protocol 声明的方法面与实现同名方法指纹必须相等
    # （fp 不含类型注解，参数名/可选性一致即可——与全文件指纹口径统一）
    for proto, impl, label in (
            (interfaces.Resolver, resolver.ResolverCore, "Resolver/ResolverCore"),
            (interfaces.StreamTransport, _SS, "StreamTransport/StreamServer"),
            (interfaces.CachePolicy, SessionManager, "CachePolicy/SessionManager"),
            (interfaces.ThemeSource, _theme_mod, "ThemeSource/ui.theme")):
        drift = []
        for m in dir(proto):
            if m.startswith("_"):
                continue
            pf, imf = fp(getattr(proto, m)), fp(getattr(impl, m, None))
            if pf is None or pf != imf:
                drift.append(f"{m}: 协议 {pf} vs 实现 {imf}")
        check(not drift, f"{label} 方法签名逐字一致"
              + ("" if not drift else f"（漂移：{drift}）"))

    # ------------------------------------------------ [6] Wave 3 任务 2.2：配置注册机制
    print("\n[6] register_config_key / validator（临时键，测后即删，不污染注册表）")
    _rk = "wave3test_rate"
    _cfg = AppConfig()
    try:
        register_config_key(_rk, 7, validator=lambda v: 0 <= int(v) <= 100)
        check(DEFAULTS.get(_rk) == 7 and _cfg.get(_rk) == 7,
              "注册新键后 get 返回 default（未落值时）")
        _cfg.set(_rk, 42)
        check(_cfg.get(_rk) == 42, "validator 放行合法值（42 原样读回）")
        _cfg.set(_rk, 999)
        check(_cfg.get(_rk) == 7, "validator 拒绝非法值 → 回落 default（不抛异常）")
        register_config_key(_rk, 123)      # 重复注册同键、不同 default
        check(DEFAULTS.get(_rk) == 7,
              "重复注册被拒绝：首注册者胜，default 不被覆盖（防 import 顺序耦合）")
        _raised = None
        try:
            register_config_key("", 1)
        except ValueError as e:
            _raised = type(e).__name__
        check(_raised == "ValueError", "空键名注册直接抛 ValueError（编程错误显性化）")
    finally:
        DEFAULTS.pop(_rk, None)
        config._TYPES.pop(_rk, None)
        config._VALIDATORS.pop(_rk, None)
        _cfg.q.remove(_rk)
        _cfg.q.sync()
    check(_rk not in DEFAULTS, "清理：临时键已从 DEFAULTS 移除")
    _noval = AppConfig()
    _nk = "wave3test_plain"
    try:
        register_config_key(_nk, "a")          # 无 validator 的新键
        _noval.set(_nk, "b")
        check(_noval.get(_nk) == "b",
              "无 validator 的键：读值零行为变化（透传，不受校验层影响）")
    finally:
        DEFAULTS.pop(_nk, None)
        config._TYPES.pop(_nk, None)
        _noval.q.remove(_nk)
        _noval.q.sync()

    # ------------------------------------------------ [7] Wave 3 任务 2.3：主题注册表
    print("\n[7] ui.theme 注册表（THEMES + register_theme）")
    check(isinstance(getattr(_theme_mod, "THEMES", None), dict)
          and _theme_mod.THEMES is _theme_mod.PALETTES
          and _theme_mod.THEMES.get("light") is _theme_mod.LIGHT
          and _theme_mod.THEMES.get("dark") is _theme_mod.DARK,
          "LIGHT/DARK 经注册路径进 THEMES；PALETTES 为同一对象别名（读法不变）")
    check(callable(getattr(_theme_mod, "register_theme", None)),
          "register_theme(name, palette) 存在（未来自定义主题接口）")
    _tn = "wave3test-theme"
    try:
        _pal = dict(_theme_mod.LIGHT)
        _pal["bg"] = "#123456"
        check(_theme_mod.register_theme(_tn, _pal) is True
              and _tn in _theme_mod.THEMES,
              "register_theme 注册自定义主题成功进表")
        check(_theme_mod.register_theme(_tn, _theme_mod.DARK) is False
              and _theme_mod.THEMES[_tn] is _pal,
              "重复主题名拒绝：首注册者胜，返回 False 不覆盖")
        _bad = None
        try:
            _theme_mod.register_theme("bad-pal", {"bg": "#ffffff"})
        except ValueError as e:
            _bad = type(e).__name__
        check(_bad == "ValueError", "键集不全的调色板注册抛 ValueError（挡在注册点）")
        check(_theme_mod.resolve_mode(_tn) == _tn
              and _theme_mod.resolve_mode("garbage") == "light",
              "resolve_mode：已注册自定义名可解析；非法值仍回退 light（行为不变）")
    finally:
        _theme_mod.THEMES.pop(_tn, None)
    check(_tn not in _theme_mod.THEMES, "清理：临时主题已从 THEMES 移除")

    # ------------------------------------------------ 汇总
    print(f"\n=== 契约自检：OK {len(OK)} / FAIL {len(FAIL)} ===")
    if FAIL:
        for m in FAIL:
            print(f"  - {m}")
        print("\nX 契约被破坏：重构不得改变对外接口签名（如需变更，"
              "请同步更新 contract_snapshot.md 与本基线表）")
        return 1
    print("- 对外契约一致")
    return 0


if __name__ == "__main__":
    from test_support import isolated_settings
    with isolated_settings():
        sys.exit(main())
