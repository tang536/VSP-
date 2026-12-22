"""web 后端调用 app 端 vsp.py 的命令行壳。

为什么要有这一层：
- web 后端原来只用 yt-dlp，而 yt-dlp 不认这类「archives」站点的页面（Unsupported URL），
  也正因为它的 HLS 下载器只取一次播放列表，分片签名过期后不会刷新，才会一直卡在 2~3MB。
- app 端 vsp.py 里已经有站点提取器 + 自实现的 HLS 分片下载器（刷新播放列表、指数退避、分片缓存）。
  这里直接把同一份引擎以子进程方式复用，行为与 app 完全一致，不再两套实现各写一遍。

用法：
  python vsp_cli.py parse <url>
      → stdout 输出 vsp.parse 的 JSON（字段与 web 前端一致）
  python vsp_cli.py download <pageUrl> <formatId> <title> <outDir>
      → 每行输出一个 JSON 进度对象，直到 status 变成 done / error
"""
import base64
import json
import os
import random
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
APK_VSP_DIR = os.path.abspath(
    os.path.join(HERE, "..", "..", "..", "apk", "app", "src", "main", "python")
)

# 优先用仓库里 apk 工程的那一份（保证和 app 同一源码，不会各改各的）；
# 找不到时才用同目录里的本地副本（发布/拷贝场景）。
if os.path.isfile(os.path.join(APK_VSP_DIR, "vsp.py")):
    sys.path.insert(0, APK_VSP_DIR)
else:
    sys.path.insert(0, HERE)

import vsp  # noqa: E402


def init_state(legacy_dir=""):
    """把引擎状态（任务表 / 控制文件 / 规则）统一放到全局状态目录，不和下载目录混在一起。"""
    try:
        state_dir = os.environ.get("VSP_STATE_DIR") or vsp.default_state_dir()
        vsp.set_state_dir(state_dir)
        if legacy_dir:
            # 老版本把任务/控制文件写在下载目录里，迁移到新的状态目录
            vsp.migrate_state_from(legacy_dir)
    except Exception:
        pass


def seed_task_counter():
    """桌面端可能并发启动多个 CLI 进程，任务号随机起点避免控制文件里的任务号互相碰撞。"""
    try:
        vsp.task_counter[0] = max(int(vsp.task_counter[0]),
                                  random.randint(100000, 999999999) * 10)
    except Exception:
        pass


def install_patient_watchdog():
    """把「假死保护」的阈值放宽到 10 分钟（仅本进程，app 里的 vsp.py 不动）。

    vsp.py 的分片退避最长 60 秒，而看门狗恰好也是 60 秒无数据就判失败，
    两边撞在一起：限速站点一退避就被掐断，队列里只剩「网络长时间无响应」。
    真正需要兜底的只有「连接被接受后彻底不再回数据」，10 分钟足够区分。
    """
    import threading
    import time as _t

    def loop():
        while True:
            _t.sleep(5)
            now = _t.time()
            for tid, t in list(vsp.tasks.items()):
                if t.get("status") != "running" or vsp.pause_flags.get(tid):
                    continue
                last = vsp.last_activity.get(tid)
                if not last:
                    continue
                idle = now - last
                if idle >= 3 and (t.get("speed") or "").endswith("/s"):
                    vsp._set_task(tid, speed="")
                if idle >= 60:
                    vsp.abort_flags[tid] = True
                    vsp._set_task(tid, status="error", speed="",
                                  error="网络长时间无响应，请重试")

    vsp._watchdog_loop = loop


def emit(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def cmd_parse(url, ttl=600, proxy="", cookie_file=""):
    try:
        vsp.set_parse_ttl(ttl)
        vsp.set_network_options(proxy, cookie_file)
        data = vsp.parse(url)
    except Exception as e:
        sys.stderr.write(str(e) + "\n")
        sys.stderr.flush()
        return 3
    # vsp.parse 已经是 JSON 字符串
    sys.stdout.write(data)
    sys.stdout.flush()
    return 0


def cmd_download(page_url, format_id, title, out_dir, limit_kbps=0,
                 name_template="", media_id="", uploader="", source="",
                 proxy="", cookie_file="", start_sec="", end_sec="",
                 split_chapters="", chapters_arg=""):
    init_state(out_dir or "")
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
        vsp.set_private_dir(out_dir)
    vsp.set_speed_limit(limit_kbps)
    vsp.set_network_options(proxy, cookie_file)
    install_patient_watchdog()
    seed_task_counter()
    chapters = None
    if str(chapters_arg or "").strip():
        try:
            decoded = _decode_json_payload(chapters_arg)
            if isinstance(decoded, dict):
                decoded = decoded.get("chapters")
            if isinstance(decoded, list):
                chapters = decoded
        except Exception:
            chapters = None
    tid = vsp.start_download(page_url, format_id, title or "download",
                             media_id=media_id, uploader=uploader, source=source,
                             name_template=name_template,
                             start_sec=start_sec if str(start_sec or "").strip() else None,
                             end_sec=end_sec if str(end_sec or "").strip() else None,
                             split_chapters=vsp._truthy(split_chapters),
                             chapters=chapters)
    last_state = None
    last_bytes = 0
    last_bytes_at = time.time()
    started = time.time()
    while True:
        try:
            tasks = json.loads(vsp.get_tasks())
        except Exception:
            tasks = []
        me = next((t for t in tasks if str(t.get("taskId")) == str(tid)), None)
        if me is not None:
            downloaded = int(me.get("downloaded") or 0)
            if downloaded != last_bytes:
                last_bytes = downloaded
                last_bytes_at = time.time()
            speed = me.get("speed") or ""
            # 源站限流时会一直退避重试，但 vsp 内部为了不被看门狗误杀会持续 _touch，
            # 速度字段于是停在最后一次的旧值——界面上就是「速度还在跳、进度不动」。
            # 这里按「数据多久没涨」自己判，超过 20 秒就不再显示旧速度。
            if speed and time.time() - last_bytes_at > 3:
                speed = "等待源站重试…"
            output_files = me.get("outputFiles") or []
            state = (me.get("status"), round(float(me.get("progress") or 0), 1),
                     speed, me.get("error") or "", me.get("filename") or "",
                     me.get("title") or "", me.get("outputKind") or "",
                     tuple(output_files), me.get("postNotes") or "")
            if state != last_state:
                last_state = state
                emit({
                    "taskId": str(tid),
                    "title": me.get("title") or "",
                    "status": me.get("status") or "running",
                    "progress": float(me.get("progress") or 0),
                    "speed": speed,
                    "error": me.get("error") or "",
                    "filename": me.get("filename") or "",
                    "total": int(me.get("total") or 0),
                    "downloaded": downloaded,
                    "outputKind": me.get("outputKind") or "file",
                    "outputFiles": output_files,
                    "postNotes": me.get("postNotes") or "",
                })
            if me.get("status") in ("done", "error"):
                return 0 if me.get("status") == "done" else 2
        else:
            # 任务已被引擎自行清理
            emit({"status": "error", "progress": 0, "error": "任务已结束"})
            return 2
        # 进度只在变化时输出；这里限一下最长运行时间，避免僵尸进程
        if time.time() - started > 6 * 3600:
            emit({"status": "error", "progress": last_state[1] if last_state else 0,
                  "error": "下载超过 6 小时，已终止"})
            return 2
        time.sleep(0.25)


def cmd_record(page_url, title, out_dir, proxy="", cookie_file=""):
    """录制 HLS 直播。进程持续输出任务状态，父进程取消时由控制文件让引擎收尾。"""
    init_state(out_dir or "")
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
        vsp.set_private_dir(out_dir)
    vsp.set_network_options(proxy, cookie_file)
    install_patient_watchdog()
    seed_task_counter()
    tid = vsp.start_record(page_url, title or "直播录制")
    last_state = None
    started = time.time()
    while True:
        try:
            tasks = json.loads(vsp.get_tasks())
        except Exception:
            tasks = []
        me = next((t for t in tasks if str(t.get("taskId")) == str(tid)), None)
        if me is None:
            emit({"taskId": str(tid), "status": "error", "progress": 0,
                  "speed": "", "error": "录制任务已结束", "filename": "",
                  "total": 0, "downloaded": 0})
            return 2
        downloaded = int(me.get("downloaded") or 0)
        state = (me.get("status"), downloaded, me.get("speed") or "",
                 me.get("error") or "", me.get("filename") or "")
        if state != last_state:
            last_state = state
            emit({
                "taskId": str(tid),
                "status": me.get("status") or "running",
                "progress": float(me.get("progress") or 0),
                "speed": me.get("speed") or "",
                "error": me.get("error") or "",
                "filename": me.get("filename") or "",
                "total": int(me.get("total") or downloaded),
                "downloaded": downloaded,
            })
        if me.get("status") in ("done", "error"):
            return 0 if me.get("status") == "done" else 2
        # 直播可能开很久，但进程不能永远不退；12 小时足够，避免忘记停止。
        if time.time() - started > 12 * 3600:
            vsp.cancel_task(tid)
            emit({"taskId": str(tid), "status": "error", "progress": 0,
                  "speed": "", "error": "录制超过 12 小时，已停止并保存", "filename": "",
                  "total": downloaded, "downloaded": downloaded})
            return 2
        time.sleep(0.5)


def cmd_playlist(url, limit=200, proxy="", cookie_file="", offset=0, cursor=""):
    """只列条目不下载：桌面端/Web 据此把合集逐条加入自己的队列。"""
    vsp.set_network_options(proxy, cookie_file)
    try:
        page = vsp.playlist_page(url, limit, offset, cursor)
    except Exception as e:
        emit({"status": "error", "error": str(e)[:200], "items": [], "count": 0,
              "offset": int(offset or 0), "limit": int(limit or 200),
              "hasMore": False, "channel": {}, "nextCursor": ""})
        return 2
    page["status"] = "ok"
    emit(page)
    return 0


def cmd_danmaku_json(url, proxy="", cookie_file=""):
    """实时弹幕：返回 B 站弹幕事件 JSON（不落盘）。"""
    vsp.set_network_options(proxy, cookie_file)
    try:
        data = json.loads(vsp.bilibili_danmaku_json(url))
    except Exception as e:
        emit({"status": "error", "error": str(e)[:200], "items": [], "count": 0})
        return 2
    data["status"] = "ok"
    emit(data)
    return 0


def cmd_postprocess_stdin():
    """下载完成后处理：从 stdin 读取 {path, saveDir, options, meta}。"""
    try:
        data = _read_stdin_payload()
        if not isinstance(data, dict):
            raise Exception("参数格式不正确")
        result = vsp.postprocess_media(
            data.get("path") or "", data.get("saveDir") or "",
            data.get("options") if isinstance(data.get("options"), dict) else {},
            data.get("meta") if isinstance(data.get("meta"), dict) else {})
        sys.stdout.write(result)
        sys.stdout.flush()
        return 0
    except Exception as e:
        return _command_error(e)


def cmd_danmaku(url, title, out_dir, name_template="", quality="", uploader="",
                media_id="", source="bilibili"):
    init_state(out_dir or "")
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
        vsp.set_private_dir(out_dir)
    try:
        data = json.loads(vsp.download_danmaku(url, title, "", name_template, quality,
                                               uploader, media_id, source))
    except Exception as e:
        emit({"status": "error", "error": str(e)[:200]})
        return 2
    data["status"] = "ok"
    emit(data)
    return 0


def cmd_subtitles(url, title, lang, out_dir, name_template="", quality="", uploader="",
                  media_id="", source="", proxy="", cookie_file=""):
    init_state(out_dir or "")
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
        vsp.set_private_dir(out_dir)
    vsp.set_network_options(proxy, cookie_file)
    try:
        data = json.loads(vsp.download_subtitles(url, title, lang, "", name_template,
                                                 quality, uploader, media_id, source))
    except Exception as e:
        emit({"status": "error", "error": str(e)[:200]})
        return 2
    data["status"] = "ok"
    emit(data)
    return 0


def cmd_subtitles_list(url, proxy="", cookie_file=""):
    vsp.set_network_options(proxy, cookie_file)
    try:
        data = json.loads(vsp.site_subtitles(url))
    except Exception as e:
        emit({"status": "error", "error": str(e)[:200], "items": []})
        return 2
    data["status"] = "ok"
    emit(data)
    return 0


def cmd_preview_info(url, format_id="", hint_url="", fallback="0", proxy="", cookie_file="",
                     audio_format_id=""):
    """给桌面 / Web 预览层一份可直接播放的地址（含可选独立音轨与章节）。"""
    vsp.set_network_options(proxy, cookie_file)
    try:
        if audio_format_id:
            data = json.loads(vsp.get_preview_info(
                url, format_id or "", hint_url or "",
                str(fallback or "").lower() in ("1", "true", "yes", "on"),
                audio_format_id))
        else:
            data = json.loads(vsp.get_preview_info(
                url, format_id or "", hint_url or "",
                str(fallback or "").lower() in ("1", "true", "yes", "on")))
    except Exception as e:
        emit({"status": "error", "url": "", "audioUrl": "", "kind": "", "ext": "",
              "quality": "", "error": str(e)[:200], "chapters": [], "audioTracks": []})
        return 2
    data["status"] = "ok" if not data.get("error") else "error"
    emit(data)
    return 0 if not data.get("error") else 2


def _read_subtitle_text(path):
    """字幕文件编码不统一：带 BOM 的 UTF-16 优先，其次 UTF-8（含 BOM），再回退 GB18030。"""
    with open(path, "rb") as f:
        raw = f.read()
    if raw.startswith((b"\xff\xfe", b"\xfe\xff")):
        try:
            return raw.decode("utf-16")
        except Exception:
            pass
    for enc in ("utf-8-sig", "gb18030"):
        try:
            return raw.decode(enc)
        except Exception:
            continue
    return raw.decode("utf-8", "replace")


def cmd_subtitle_body(url, title, lang, name_template="", quality="", uploader="",
                      media_id="", source="", proxy="", cookie_file=""):
    """下载字幕到临时目录，把正文回传给预览层，随后立即清理临时文件。"""
    import shutil
    import tempfile

    vsp.set_network_options(proxy, cookie_file)
    temp = tempfile.mkdtemp(prefix="vsp-subtitle-")
    try:
        data = json.loads(vsp.download_subtitles(url, title, lang, temp, name_template,
                                                 quality, uploader, media_id, source))
        path = data.get("path") or ""
        if not path or not os.path.isfile(path):
            raise Exception("字幕下载后找不到文件")
        data["body"] = _read_subtitle_text(path)
        data["ext"] = os.path.splitext(path)[1].lstrip(".").lower()
        data["status"] = "ok"
        emit(data)
        return 0
    except Exception as e:
        emit({"status": "error", "error": str(e)[:200]})
        return 2
    finally:
        shutil.rmtree(temp, ignore_errors=True)


def cmd_control(action, out_dir, value=None):
    """暂停/继续/取消/限速：写控制文件，由正在下载的子进程轮询生效。"""
    # 引擎统一从状态目录读取控制文件，控制命令也必须写到同一位置
    init_state(out_dir)
    path = vsp._control_file() or os.path.join(vsp._internal_dir(), "vsp_control.json")
    target_dir = os.path.dirname(path)
    if target_dir:
        os.makedirs(target_dir, exist_ok=True)
    data = {}
    if os.path.exists(path):
        try:
            with open(path, "r", encoding="utf-8") as f:
                data = json.load(f)
        except Exception:
            data = {}
    if action == "speed":
        try:
            data["__speed__"] = max(0, int(value or 0))
        except Exception:
            data["__speed__"] = 0
    else:
        data[str(value)] = action
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False)
    os.replace(tmp, path)
    emit({"status": "ok", "action": action, "value": value})
    return 0


def cmd_cookies(import_mode, src, dest=""):
    try:
        if import_mode:
            if not dest:
                raise Exception("缺少目标 Cookie 文件路径")
            with open(src, "r", encoding="utf-8", errors="ignore") as f:
                text = f.read()
            data = json.loads(vsp.import_cookies(text, dest))
        else:
            data = json.loads(vsp.cookie_stats(src))
    except Exception as e:
        emit({"status": "error", "error": str(e)[:200]})
        return 2
    data["status"] = "ok"
    emit(data)
    return 0


def cmd_rules(action, out_dir=None, value=None):
    init_state(out_dir or "")
    if action == "rules":
        emit({"status": "ok", "rules": vsp.describe_rules()})
        return 0
    if action == "ttl":
        vsp.set_parse_ttl(value or 600)
        emit({"status": "ok", "ttl": vsp._parse_ttl[0]})
        return 0
    if action == "clearcache":
        vsp.clear_parse_cache()
        emit({"status": "ok", "action": "clearcache"})
        return 0
    return 64


def cmd_rules_save_stdin(payload_arg=None):
    """保存自定义站点规则（stdin JSON 或 base64/JSON 参数：数组或 {"rules": [...]}），返回全部规则供界面刷新。"""
    try:
        data = _decode_json_payload(payload_arg) if payload_arg else _read_stdin_payload()
        rules = data.get("rules") if isinstance(data, dict) else data
        if not isinstance(rules, list):
            raise Exception("规则列表格式不正确")
        count = int(vsp.save_user_rules(rules) or 0)
        emit({"status": "ok", "count": count, "rules": vsp.describe_rules()})
        return 0
    except Exception as e:
        return _command_error(e)


def _decode_json_payload(text, default=None):
    raw = str(text or "").strip()
    if not raw:
        return {} if default is None else default
    if raw[0] in "[{":
        return json.loads(raw)
    decoded = base64.b64decode(raw.encode("ascii"), validate=True).decode("utf-8")
    return json.loads(decoded)


def _command_error(exc, code=2):
    sys.stderr.write(str(exc) + "\n")
    sys.stderr.flush()
    return code


def cmd_automation_list(kind):
    try:
        if kind == "subscriptions":
            text = vsp.get_subscriptions()
        elif kind == "schedules":
            text = vsp.get_schedules()
        else:
            text = vsp.list_pending_jobs()
    except Exception as e:
        return _command_error(e)
    sys.stdout.write(text)
    sys.stdout.flush()
    return 0


def cmd_automation_sub_upsert(payload_arg):
    try:
        req = _decode_json_payload(payload_arg)
        text = vsp.upsert_subscription(req)
    except Exception as e:
        return _command_error(e)
    sys.stdout.write(text)
    sys.stdout.flush()
    return 0


def cmd_automation_sub_remove(sub_id):
    try:
        removed = vsp.remove_subscription(sub_id)
    except Exception as e:
        return _command_error(e)
    emit({"removed": bool(removed)})
    return 0


def cmd_automation_schedule_add(payload_arg):
    try:
        req = _decode_json_payload(payload_arg)
        text = vsp.add_schedule(req)
    except Exception as e:
        return _command_error(e)
    sys.stdout.write(text)
    sys.stdout.flush()
    return 0


def cmd_automation_schedule_remove(schedule_id):
    try:
        removed = vsp.remove_schedule(schedule_id)
    except Exception as e:
        return _command_error(e)
    emit({"removed": bool(removed)})
    return 0


def cmd_automation_ack(payload_arg):
    try:
        data = _decode_json_payload(payload_arg)
        if not isinstance(data, dict):
            raise Exception("参数格式不正确")
        text = vsp.ack_job(data.get("jobId") or "", data.get("taskId") or "",
                           data.get("status") or "done", data.get("error") or "")
    except Exception as e:
        return _command_error(e)
    sys.stdout.write(text)
    sys.stdout.flush()
    return 0


def cmd_automation_poll(active_arg, default_dir, force_sub_id="", now_ms="0",
                        proxy="", cookie_file=""):
    try:
        if default_dir:
            init_state(default_dir)
        vsp.set_network_options(proxy or "", cookie_file or "")
        active = _decode_json_payload(active_arg, default=[])
        now = int(str(now_ms or "0").strip() or "0")
        if force_sub_id:
            text = vsp.collect_due_jobs(active_json=active, default_dir=default_dir,
                                        force_sub_id=force_sub_id, now_ms=now)
        else:
            text = vsp.collect_due_jobs(active_json=active, default_dir=default_dir,
                                        now_ms=now)
    except Exception as e:
        return _command_error(e)
    sys.stdout.write(text)
    sys.stdout.flush()
    return 0


def cmd_cron_next(expression, timezone="", after_ms="0"):
    try:
        text = vsp.cron_next_json(expression, timezone or "",
                                  int(str(after_ms or "0").strip() or "0"))
    except Exception as e:
        return _command_error(e)
    sys.stdout.write(text)
    sys.stdout.flush()
    return 0


def cmd_cron_validate(expression):
    try:
        text = vsp.cron_validate_json(expression)
    except Exception as e:
        return _command_error(e)
    sys.stdout.write(text)
    sys.stdout.flush()
    return 0


def cmd_sync_defs_export():
    try:
        data = vsp.sync_defs_export()
    except Exception as e:
        return _command_error(e)
    emit(data)
    return 0


def cmd_sync_defs_apply(payload_arg):
    try:
        payload = _decode_json_payload(payload_arg)
        data = vsp.sync_defs_apply(payload)
    except Exception as e:
        return _command_error(e)
    emit(data)
    return 0


def _read_stdin_payload():
    raw = sys.stdin.buffer.read().decode("utf-8-sig")
    return json.loads(raw) if raw.strip() else {}


def cmd_sync_defs_merge():
    try:
        data = _read_stdin_payload()
        if not isinstance(data, dict):
            raise Exception("参数格式不正确")
        result = vsp.sync_defs_merge(data.get("local") or {}, data.get("remote") or {})
    except Exception as e:
        return _command_error(e)
    emit(result)
    return 0


def cmd_sync_defs_apply_stdin():
    try:
        data = _read_stdin_payload()
        result = vsp.sync_defs_apply(data)
    except Exception as e:
        return _command_error(e)
    emit(result)
    return 0


def cmd_clip_local_stdin():
    """本地媒体裁剪/章节拆分：stdin {source, outputPath, startSec, endSec, splitChapters, chapters, saveDir, title}。"""
    try:
        data = _read_stdin_payload()
        if not isinstance(data, dict):
            raise Exception("参数格式不正确")
        text = vsp.clip_local(
            data.get("source") or data.get("path") or "",
            data.get("outputPath") or data.get("output_path") or "",
            data.get("startSec", data.get("start_sec", data.get("start", 0))),
            data.get("endSec", data.get("end_sec", data.get("end"))),
            data.get("splitChapters", data.get("split_chapters", False)),
            data.get("chapters"),
            data.get("saveDir") or data.get("save_dir") or "",
            data.get("title") or "",
        )
        sys.stdout.write(text)
        sys.stdout.flush()
        return 0
    except Exception as e:
        return _command_error(e)


def cmd_ai_config_get():
    sys.stdout.write(vsp.get_ai_config())
    sys.stdout.flush()
    return 0


def cmd_ai_config_set(payload_arg=None):
    try:
        payload = _decode_json_payload(payload_arg) if payload_arg else _read_stdin_payload()
        if not isinstance(payload, dict):
            raise Exception("AI 配置格式不正确")
        text = vsp.set_ai_config(payload)
        sys.stdout.write(text)
        sys.stdout.flush()
        return 0
    except Exception as e:
        return _command_error(e)


def cmd_ai_op(payload_arg=None, proxy="", cookie_file=""):
    try:
        if proxy or cookie_file:
            vsp.set_network_options(proxy or "", cookie_file or "")
        payload = _decode_json_payload(payload_arg) if payload_arg else _read_stdin_payload()
        text = vsp.ai_operation(payload)
        sys.stdout.write(text)
        sys.stdout.flush()
        return 0
    except Exception as e:
        return _command_error(e)


def main(argv):
    if len(argv) < 2:
        sys.stderr.write("usage: vsp_cli.py parse <url> [ttl] [proxy] [cookieFile] | "
                         "download <pageUrl> <formatId> <title> <outDir> "
                         "[limitKBps] [nameTemplate] [id] [uploader] [source] [proxy] [cookieFile] "
                         "[startSec] [endSec] [splitChapters] [chaptersJSON] | "
                         "playlist <url> [limit] [proxy] [cookieFile] [offset] [cursor] | "
                         "clip-local (JSON via stdin) | ai-config | ai-config-set [JSON|base64] (also stdin) | "
                         "ai-op [JSON|base64] [proxy] [cookieFile] (also stdin) | "
                         "danmaku-json <url> [proxy] [cookieFile] | postprocess (JSON via stdin) | "
                         "record <pageUrl> <title> <outDir> [proxy] [cookieFile] | "
                         "danmaku <url> <title> <outDir> [nameTemplate] [quality] [uploader] [id] [source] | "
                         "subtitles <url> <title> <lang> <outDir> [nameTemplate] [quality] [uploader] [id] [source] [proxy] [cookieFile] | "
                         "subtitles-list <url> [proxy] [cookieFile] | "
                         "preview-info <url> [formatId] [hintUrl] [fallback] [proxy] [cookieFile] [audioFormatId] | "
                         "subtitle-body <url> <title> <lang> [nameTemplate] [quality] [uploader] [id] [source] [proxy] [cookieFile] | "
                         "cookies-stats <cookieFile> | cookies-import <srcFile> <destFile> | "
                         "pause|resume|cancel <engineTaskId> <outDir> | speed <kbps> <outDir> | "
                         "rules [outDir] | rules-save [JSON|base64] (also stdin) | ttl <seconds> [outDir] | clearcache [outDir]\n")
        return 64
    cmd = argv[1]
    init_state()
    if cmd == "parse":
        if len(argv) < 3:
            return 64
        ttl = int(argv[3]) if len(argv) > 3 else 600
        proxy = argv[4] if len(argv) > 4 else ""
        cookie_file = argv[5] if len(argv) > 5 else ""
        return cmd_parse(argv[2], ttl, proxy, cookie_file)
    if cmd == "download":
        if len(argv) < 6:
            return 64
        extra = argv[6:] + [""] * (11 - min(11, len(argv[6:])))
        return cmd_download(argv[2], argv[3], argv[4], argv[5],
                            extra[0], extra[1], extra[2], extra[3], extra[4],
                            extra[5], extra[6], extra[7], extra[8], extra[9], extra[10])
    if cmd == "clip-local":
        return cmd_clip_local_stdin()
    if cmd == "ai-config":
        return cmd_ai_config_get()
    if cmd == "ai-config-set":
        return cmd_ai_config_set(argv[2] if len(argv) > 2 else None)
    if cmd == "ai-op":
        return cmd_ai_op(argv[2] if len(argv) > 2 else None,
                         argv[3] if len(argv) > 3 else "",
                         argv[4] if len(argv) > 4 else "")
    if cmd == "playlist":
        if len(argv) < 3:
            return 64
        limit = int(argv[3]) if len(argv) > 3 and argv[3] else 200
        proxy = argv[4] if len(argv) > 4 else ""
        cookie_file = argv[5] if len(argv) > 5 else ""
        offset = int(argv[6]) if len(argv) > 6 and argv[6] else 0
        cursor = argv[7] if len(argv) > 7 else ""
        return cmd_playlist(argv[2], limit, proxy, cookie_file, offset, cursor)
    if cmd == "danmaku-json":
        if len(argv) < 3:
            return 64
        proxy = argv[3] if len(argv) > 3 else ""
        cookie_file = argv[4] if len(argv) > 4 else ""
        return cmd_danmaku_json(argv[2], proxy, cookie_file)
    if cmd == "postprocess":
        return cmd_postprocess_stdin()
    if cmd == "record":
        if len(argv) < 5:
            return 64
        proxy = argv[5] if len(argv) > 5 else ""
        cookie_file = argv[6] if len(argv) > 6 else ""
        return cmd_record(argv[2], argv[3], argv[4], proxy, cookie_file)
    if cmd == "danmaku":
        if len(argv) < 5:
            return 64
        extra = argv[5:] + [""] * (5 - min(5, len(argv[5:])))
        return cmd_danmaku(argv[2], argv[3], argv[4],
                           extra[0], extra[1], extra[2], extra[3], extra[4] or "bilibili")
    if cmd == "subtitles":
        if len(argv) < 6:
            return 64
        extra = argv[6:] + [""] * (7 - min(7, len(argv[6:])))
        return cmd_subtitles(argv[2], argv[3], argv[4], argv[5],
                             extra[0], extra[1], extra[2], extra[3], extra[4],
                             extra[5], extra[6])
    if cmd == "subtitles-list":
        if len(argv) < 3:
            return 64
        proxy = argv[3] if len(argv) > 3 else ""
        cookie_file = argv[4] if len(argv) > 4 else ""
        return cmd_subtitles_list(argv[2], proxy, cookie_file)
    if cmd == "preview-info":
        if len(argv) < 3:
            return 64
        extra = argv[3:] + [""] * (6 - min(6, len(argv[3:])))
        return cmd_preview_info(argv[2], extra[0], extra[1], extra[2] or "0",
                                extra[3], extra[4], extra[5])
    if cmd == "subtitle-body":
        if len(argv) < 5:
            return 64
        extra = argv[5:] + [""] * (7 - min(7, len(argv[5:])))
        return cmd_subtitle_body(argv[2], argv[3], argv[4],
                                 extra[0], extra[1], extra[2], extra[3],
                                 extra[4], extra[5], extra[6])
    if cmd == "cookies-stats":
        if len(argv) < 3:
            return 64
        return cmd_cookies(False, argv[2])
    if cmd == "cookies-import":
        if len(argv) < 4:
            return 64
        return cmd_cookies(True, argv[2], argv[3])
    if cmd in ("pause", "resume", "cancel"):
        if len(argv) < 4:
            return 64
        return cmd_control(cmd, argv[3], argv[2])
    if cmd == "speed":
        if len(argv) < 4:
            return 64
        return cmd_control("speed", argv[3], argv[2])
    if cmd == "rules":
        return cmd_rules("rules", argv[3] if len(argv) > 3 else None)
    if cmd == "rules-save":
        return cmd_rules_save_stdin(argv[3] if len(argv) > 3 else None)
    if cmd == "ttl":
        if len(argv) < 3:
            return 64
        return cmd_rules("ttl", argv[3] if len(argv) > 3 else None, int(argv[2]))
    if cmd == "clearcache":
        return cmd_rules("clearcache", argv[3] if len(argv) > 3 else None)
    if cmd == "subs":
        return cmd_automation_list("subscriptions")
    if cmd == "sub-upsert":
        if len(argv) < 3:
            return 64
        return cmd_automation_sub_upsert(argv[2])
    if cmd == "sub-remove":
        if len(argv) < 3:
            return 64
        return cmd_automation_sub_remove(argv[2])
    if cmd == "schedules":
        return cmd_automation_list("schedules")
    if cmd == "schedule-add":
        if len(argv) < 3:
            return 64
        return cmd_automation_schedule_add(argv[2])
    if cmd == "schedule-remove":
        if len(argv) < 3:
            return 64
        return cmd_automation_schedule_remove(argv[2])
    if cmd == "jobs":
        return cmd_automation_list("jobs")
    if cmd == "job-ack":
        if len(argv) < 3:
            return 64
        return cmd_automation_ack(argv[2])
    if cmd == "poll":
        if len(argv) < 5:
            return 64
        extra = argv[5:] + [""] * (3 - min(3, len(argv[5:])))
        return cmd_automation_poll(argv[2], argv[3], argv[4],
                                   extra[0], extra[1], extra[2])
    if cmd == "cron-next":
        if len(argv) < 3:
            return 64
        timezone = argv[3] if len(argv) > 3 else ""
        after = argv[4] if len(argv) > 4 else "0"
        return cmd_cron_next(argv[2], timezone, after)
    if cmd == "cron-validate":
        if len(argv) < 3:
            return 64
        return cmd_cron_validate(argv[2])
    if cmd == "sync-defs-export":
        return cmd_sync_defs_export()
    if cmd == "sync-defs-apply":
        if len(argv) < 3:
            return 64
        return cmd_sync_defs_apply(argv[2])
    if cmd == "sync-defs-merge":
        return cmd_sync_defs_merge()
    if cmd == "sync-defs-apply-stdin":
        return cmd_sync_defs_apply_stdin()
    sys.stderr.write("unknown command: %s\n" % cmd)
    return 64


if __name__ == "__main__":
    sys.exit(main(sys.argv))
