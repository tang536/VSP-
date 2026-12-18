import base64
import datetime
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APK_PY = ROOT / "apk" / "app" / "src" / "main" / "python"
CLI = ROOT / "web" / "back" / "python" / "vsp_cli.py"
sys.path.insert(0, str(APK_PY))
import vsp  # noqa: E402


def _b64(obj):
    raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
    return base64.b64encode(raw).decode("ascii")


class CronAndTimezoneTests(unittest.TestCase):
    # 2025-12-17 19:33:20 UTC -> 2025-12-18 03:33:20 Asia/Shanghai
    NOW_MS = 1766000000000

    def _utc(self, ms):
        return datetime.datetime.fromtimestamp(ms / 1000, datetime.timezone.utc)

    def test_cron_weekday_sunday_zero_and_seven_alias(self):
        monday, err = vsp._cron_next("0 0 * * 1", "America/New_York", self.NOW_MS)
        self.assertEqual(err, "")
        # 2025-12-22 00:00 EST = 05:00 UTC
        self.assertEqual(self._utc(monday).isoformat(), "2025-12-22T05:00:00+00:00")
        sunday, err = vsp._cron_next("0 0 * * 0", "America/New_York", self.NOW_MS)
        self.assertEqual(err, "")
        self.assertEqual(self._utc(sunday).isoformat(), "2025-12-21T05:00:00+00:00")
        sunday7, err = vsp._cron_next("0 0 * * 7", "America/New_York", self.NOW_MS)
        self.assertEqual(err, "")
        self.assertEqual(sunday7, sunday)

    def test_cron_default_shanghai_and_fixed_offset(self):
        shanghai, err = vsp._cron_next("0 9 * * *", "Asia/Shanghai", self.NOW_MS)
        self.assertEqual(err, "")
        self.assertEqual(self._utc(shanghai).isoformat(), "2025-12-18T01:00:00+00:00")
        offset, err = vsp._cron_next("0 9 * * *", "+08:00", self.NOW_MS)
        self.assertEqual(err, "")
        self.assertEqual(offset, shanghai)
        windows, err = vsp._cron_next("0 9 * * *", "China Standard Time", self.NOW_MS)
        self.assertEqual(err, "")
        self.assertEqual(windows, shanghai)

    def test_cron_step_range_list_and_dom_dow(self):
        # 每 15 分钟：下一分钟为 19:45 UTC
        n, err = vsp._cron_next("*/15 * * * *", "UTC", self.NOW_MS)
        self.assertEqual(err, "")
        self.assertEqual(self._utc(n).isoformat(), "2025-12-17T19:45:00+00:00")
        n, err = vsp._cron_next("30 8 * * 1-5", "Europe/London", self.NOW_MS)
        self.assertEqual(err, "")
        self.assertEqual(self._utc(n).isoformat(), "2025-12-18T08:30:00+00:00")
        # 日与周同时指定时取并集（cron 语义）
        fields, err = vsp._cron_parse("0 0 1 * 1")
        self.assertEqual(err, "")
        self.assertFalse(fields[2].wildcard)
        self.assertFalse(fields[4].wildcard)

    def test_cron_validation_errors(self):
        cases = ["", "* * * *", "60 * * * *", "* 24 * * *", "* * 0 * *",
                 "* * * 13 *", "* * * * 8", "*/0 * * * *", "a * * * *",
                 "1-10/2/3 * * * *", "-1 * * * *", "1-0 * * * *"]
        for expr in cases:
            fields, err = vsp._cron_parse(expr)
            self.assertIsNone(fields, expr)
            self.assertTrue(err)
        fields, err = vsp._cron_parse("1-10/2 0,12 1-31/7 1,6,12 1-5")
        self.assertIsNotNone(fields)
        self.assertEqual(err, "")
        self.assertEqual(fields[0].values, {1, 3, 5, 7, 9})
        self.assertEqual(fields[1].values, {0, 12})
        self.assertEqual(fields[2].values, {1, 8, 15, 22, 29})
        self.assertEqual(fields[3].values, {1, 6, 12})
        self.assertEqual(fields[4].values, {1, 2, 3, 4, 5})

    def test_cron_impossible_date_reports_error(self):
        n, err = vsp._cron_next("0 0 31 2 *", "UTC", self.NOW_MS)
        self.assertEqual(n, 0)
        self.assertIn("没有可执行时间", err)

    def test_timezone_fallback_dst_transitions(self):
        ny = vsp._resolve_timezone("America/New_York")
        self.assertEqual(ny.offset_at(int(datetime.datetime(2026, 3, 8, 6, 59, tzinfo=datetime.timezone.utc).timestamp())), -300)
        self.assertEqual(ny.offset_at(int(datetime.datetime(2026, 3, 8, 7, 0, tzinfo=datetime.timezone.utc).timestamp())), -240)
        self.assertEqual(ny.offset_at(int(datetime.datetime(2026, 11, 1, 5, 59, tzinfo=datetime.timezone.utc).timestamp())), -240)
        self.assertEqual(ny.offset_at(int(datetime.datetime(2026, 11, 1, 6, 0, tzinfo=datetime.timezone.utc).timestamp())), -300)
        london = vsp._resolve_timezone("Europe/London")
        self.assertEqual(london.offset_at(int(datetime.datetime(2026, 1, 15, tzinfo=datetime.timezone.utc).timestamp())), 0)
        self.assertEqual(london.offset_at(int(datetime.datetime(2026, 7, 15, tzinfo=datetime.timezone.utc).timestamp())), 60)
        sydney = vsp._resolve_timezone("Australia/Sydney")
        self.assertEqual(sydney.offset_at(int(datetime.datetime(2026, 1, 15, tzinfo=datetime.timezone.utc).timestamp())), 660)
        self.assertEqual(sydney.offset_at(int(datetime.datetime(2026, 7, 15, tzinfo=datetime.timezone.utc).timestamp())), 600)
        self.assertIsNone(vsp._resolve_timezone("Mars/Olympus"))
        fixed = vsp._resolve_timezone("UTC+8")
        self.assertEqual(fixed.offset_at(0), 480)

    def test_cron_json_helpers(self):
        valid = json.loads(vsp.cron_validate_json("0 3 * * *"))
        self.assertTrue(valid["ok"])
        invalid = json.loads(vsp.cron_validate_json("bad"))
        self.assertFalse(invalid["ok"])
        preview = json.loads(vsp.cron_next_json("0 9 * * *", "Asia/Shanghai", self.NOW_MS))
        self.assertTrue(preview["ok"])
        self.assertEqual(preview["nextRunAt"], 1766019600000)


class AutomationEngineTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="vsp_auto_")
        self.state_dir = os.path.join(self.base, "state")
        self.download_dir = os.path.join(self.base, "download")
        os.makedirs(self.state_dir)
        os.makedirs(self.download_dir)
        self.real_state = vsp._state_dir
        vsp.set_state_dir(self.state_dir)

    def tearDown(self):
        vsp.set_state_dir(self.real_state or "")
        shutil.rmtree(self.base, ignore_errors=True)

    def _subs(self):
        return json.loads(vsp.get_subscriptions())

    def _schedules(self):
        return json.loads(vsp.get_schedules())

    def _jobs(self):
        return json.loads(vsp.list_pending_jobs())

    def test_state_file_lives_in_state_dir(self):
        vsp.upsert_subscription({"url": "https://example.com/video/1"})
        self.assertTrue(os.path.isfile(os.path.join(self.state_dir, "vsp_automation.json")))
        self.assertFalse(os.path.exists(os.path.join(self.download_dir, "vsp_automation.json")))
        self.assertFalse(os.path.exists(os.path.join(self.state_dir, "vsp_automation.lock")))

    def test_subscription_upsert_normalizes_and_dedupes(self):
        first = json.loads(vsp.upsert_subscription({
            "url": "https://example.com/channel",
            "title": "T" * 250,
            "kind": "AUDIO",
            "intervalMinutes": 1,
            "nowMs": 1000,
        }))
        self.assertEqual(first["kind"], "audio")
        self.assertEqual(first["intervalMinutes"], 15)
        self.assertEqual(len(first["title"]), 200)
        self.assertTrue(first["enabled"])
        self.assertEqual(first["nextRunAt"], 1000 + 15 * 60000)
        again = json.loads(vsp.upsert_subscription({
            "url": "HTTPS://EXAMPLE.COM/CHANNEL",
            "kind": "video",
            "intervalMinutes": 999999,
            "enabled": False,
            "nowMs": 2000,
        }))
        self.assertEqual(again["id"], first["id"])
        self.assertEqual(again["kind"], "video")
        self.assertEqual(again["intervalMinutes"], 10080)
        self.assertFalse(again["enabled"])
        self.assertEqual(len(self._subs()), 1)
        run_now = json.loads(vsp.upsert_subscription({
            "url": "https://example.com/other",
            "runNow": True,
            "nowMs": 5000,
        }))
        self.assertEqual(run_now["nextRunAt"], 5000)
        self.assertEqual(run_now["intervalMinutes"], 360)
        with self.assertRaises(Exception):
            vsp.upsert_subscription({"url": "ftp://example.com/x"})
        self.assertTrue(vsp.remove_subscription(first["id"]))
        self.assertFalse(vsp.remove_subscription(first["id"]))
        self.assertEqual(len(self._subs()), 1)

    def test_subscription_limit_200(self):
        now = 1000
        subs = [vsp._normalize_subscription({
            "id": "s%03d" % i,
            "url": "https://example.com/%d" % i,
            "createdAt": now,
            "nextRunAt": now + 3600000,
        }) for i in range(200)]
        with vsp._AutomationFileLock():
            state = vsp._load_automation_state()
            state["subscriptions"] = subs
            vsp._save_automation_state(state)
        with self.assertRaises(Exception) as ctx:
            vsp.upsert_subscription({"url": "https://example.com/new"})
        self.assertIn("200", str(ctx.exception))

    def test_due_subscription_creates_job_once_and_tracks_seen(self):
        now = 10_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://example.com/video/1",
            "title": "单条",
            "intervalMinutes": 60,
            "runNow": True,
            "nowMs": now,
        }))
        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now))
        self.assertEqual(len(out["jobs"]), 1)
        job = out["jobs"][0]
        self.assertEqual(job["url"], "https://example.com/video/1")
        self.assertEqual(job["formatId"], "best")
        self.assertEqual(job["kind"], "video")
        self.assertEqual(job["saveDir"], self.download_dir)
        self.assertEqual(job["subscriptionId"], sub["id"])
        self.assertEqual(job["title"], "单条")
        self.assertEqual(out["results"][0]["status"], "ok")
        self.assertEqual(out["results"][0]["added"], 1)
        updated = self._subs()[0]
        self.assertEqual(updated["lastRunAt"], now)
        self.assertEqual(updated["lastStatus"], "ok")
        self.assertEqual(updated["lastAdded"], 1)
        self.assertEqual(updated["nextRunAt"], now + 60 * 60000)
        self.assertEqual(updated["seenUrls"], ["https://example.com/video/1"])
        # 下一轮未到期：仍返回待办 job，但不重复生成
        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 1000))
        self.assertEqual(len(out2["jobs"]), 1)
        self.assertEqual(out2["results"], [])
        # 到期后再次运行：URL 已见过，跳过；nextRunAt 继续前进
        later = now + 60 * 60000
        out3 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=later))
        self.assertEqual(len(out3["jobs"]), 1)
        self.assertEqual(out3["results"][0]["status"], "idle")
        self.assertEqual(out3["results"][0]["skipped"], 1)
        self.assertEqual(self._subs()[0]["nextRunAt"], later + 60 * 60000)

    def test_audio_subscription_and_active_download_skip(self):
        now = 20_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://example.com/audio/1",
            "kind": "audio",
            "runNow": True,
            "nowMs": now,
        }))
        active = json.dumps([{"url": "https://example.com/audio/1", "formatId": "audio:best"}])
        out = json.loads(vsp.collect_due_jobs(
            active_json=active, default_dir=self.download_dir, now_ms=now))
        self.assertEqual(out["jobs"], [])
        self.assertEqual(out["results"][0]["status"], "idle")
        self.assertEqual(out["results"][0]["skipped"], 1)
        updated = self._subs()[0]
        self.assertEqual(updated["seenUrls"], ["https://example.com/audio/1"])
        self.assertEqual(updated["nextRunAt"], now + 360 * 60000)
        # 强制立即运行仍遵守 seenUrls 去重
        forced = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, force_sub_id=sub["id"], now_ms=now + 10))
        self.assertEqual(forced["jobs"], [])
        self.assertEqual(forced["results"][0]["status"], "idle")

    def test_playlist_subscription_fetches_jobs_and_skips_seen_and_active(self):
        now = 30_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLdemo",
            "title": "合集",
            "runNow": True,
            "nowMs": now,
        }))

        def fake_fetch(url, limit):
            self.assertEqual(limit, 50)
            self.assertIn("list=PLdemo", url)
            items = []
            for i in range(55):
                items.append({"url": "https://www.youtube.com/watch?v=v%d" % i,
                              "title": "视频 %d" % i,
                              "source": "youtube" if i % 2 else ""})
            return items

        out = json.loads(vsp.collect_due_jobs(
            active_json=[{"url": "https://www.youtube.com/watch?v=v3", "formatId": "best"}],
            default_dir=self.download_dir, now_ms=now, fetch_playlist=fake_fetch))
        # 只取前 50 条，其中 v3 活跃被跳过 -> 49 个 job
        self.assertEqual(len(out["jobs"]), 49)
        self.assertEqual(out["results"][0]["added"], 49)
        self.assertEqual(out["results"][0]["skipped"], 1)
        self.assertEqual(len(out["results"][0]["jobIds"]), 49)
        urls = [j["url"] for j in out["jobs"]]
        self.assertIn("https://www.youtube.com/watch?v=v0", urls)
        self.assertNotIn("https://www.youtube.com/watch?v=v3", urls)
        self.assertNotIn("https://www.youtube.com/watch?v=v54", urls)
        updated_sub = self._subs()[0]
        self.assertIn("https://www.youtube.com/watch?v=v3", updated_sub["seenUrls"])
        self.assertEqual(len(updated_sub["seenUrls"]), 50)
        # 条目 title/source 搬运
        job0 = next(j for j in out["jobs"] if j["url"].endswith("v0"))
        self.assertEqual(job0["title"], "视频 0")
        self.assertEqual(job0["source"], "subscription")
        job1 = next(j for j in out["jobs"] if j["url"].endswith("v1"))
        self.assertEqual(job1["source"], "youtube")
        # 第二轮：所有 50 条都 seen；但 pending jobs 仍返回
        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, force_sub_id=sub["id"],
            now_ms=now + 1000, fetch_playlist=fake_fetch))
        self.assertEqual(out2["results"][0]["added"], 0)
        self.assertEqual(out2["results"][0]["skipped"], 50)
        self.assertEqual(len(out2["jobs"]), 49)

    def test_subscription_fetch_error_recorded_and_rescheduled(self):
        now = 40_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLbad",
            "intervalMinutes": 30,
            "runNow": True,
            "nowMs": now,
        }))

        def broken(url, limit):
            raise Exception("站点暂时不可用")

        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now, fetch_playlist=broken))
        self.assertEqual(out["jobs"], [])
        self.assertEqual(out["results"][0]["status"], "error")
        self.assertIn("站点暂时不可用", out["results"][0]["error"])
        updated = self._subs()[0]
        self.assertEqual(updated["id"], sub["id"])
        self.assertEqual(updated["lastStatus"], "error")
        self.assertIn("站点暂时不可用", updated["lastError"])
        self.assertEqual(updated["nextRunAt"], now + 30 * 60000)

    def test_subscription_seen_urls_trimmed_to_500(self):
        now = 50_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLtrim",
            "runNow": True,
            "nowMs": now,
        }))
        seen = ["https://www.youtube.com/watch?v=old%d" % i for i in range(500)]
        with vsp._AutomationFileLock():
            state = vsp._load_automation_state()
            state["subscriptions"][0]["seenUrls"] = seen
            vsp._save_automation_state(state)

        def fetch(url, limit):
            return [{"url": "https://www.youtube.com/watch?v=new1", "title": "新"}]

        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now, fetch_playlist=fetch))
        self.assertEqual(len(out["jobs"]), 1)
        updated = self._subs()[0]
        self.assertEqual(len(updated["seenUrls"]), 500)
        self.assertNotIn("https://www.youtube.com/watch?v=old0", updated["seenUrls"])
        self.assertIn("https://www.youtube.com/watch?v=new1", updated["seenUrls"])

    def test_force_run_disabled_subscription(self):
        now = 60_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://example.com/disabled",
            "enabled": False,
            "nowMs": now,
        }))
        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 360 * 60000))
        self.assertEqual(out["results"], [])
        forced = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, force_sub_id=sub["id"], now_ms=now + 1000))
        self.assertEqual(len(forced["jobs"]), 1)
        self.assertEqual(forced["results"][0]["status"], "ok")
        updated = self._subs()[0]
        self.assertEqual(updated["nextRunAt"], 0)
        self.assertEqual(updated["lastStatus"], "ok")

    def test_schedule_one_shot_lifecycle_and_ack(self):
        now = 70_000_000
        sched = json.loads(vsp.add_schedule({
            "url": "https://example.com/timed",
            "runAt": now - 1000,  # 过去时间按 now 处理
            "nowMs": now,
        }))
        self.assertEqual(sched["runAt"], now)
        self.assertEqual(sched["status"], "pending")
        self.assertEqual(len(self._schedules()), 1)
        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now))
        self.assertEqual(len(out["jobs"]), 1)
        job = out["jobs"][0]
        self.assertEqual(job["formatId"], "best")
        self.assertEqual(job["source"], "schedule")
        self.assertEqual(job["scheduleId"], sched["id"])
        self.assertEqual(job["title"], "定时下载")
        self.assertEqual(out["results"][0]["status"], "queued")
        queued = self._schedules()[0]
        self.assertEqual(queued["status"], "queued")
        # 未 ack 前不会重复生成 job
        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 1000))
        self.assertEqual(len(out2["jobs"]), 1)
        self.assertEqual(out2["results"], [])
        # ack 成功
        acked = json.loads(vsp.ack_job(job["jobId"], "engine-123", "done", ""))
        self.assertTrue(acked["acked"])
        self.assertEqual(self._jobs(), [])
        done = self._schedules()[0]
        self.assertEqual(done["status"], "done")
        self.assertEqual(done["taskId"], "engine-123")
        self.assertEqual(done["error"], "")
        self.assertFalse(json.loads(vsp.ack_job(job["jobId"]))["acked"])

    def test_schedule_ack_error_marks_error_and_active_duplicate_skips(self):
        now = 80_000_000
        sched1 = json.loads(vsp.add_schedule({
            "url": "https://example.com/fail",
            "runAt": now,
            "nowMs": now,
        }))
        sched2 = json.loads(vsp.add_schedule({
            "url": "https://example.com/dup",
            "runAt": now,
            "nowMs": now,
        }))
        out = json.loads(vsp.collect_due_jobs(
            active_json=[{"url": "https://example.com/dup", "formatId": "best"}],
            default_dir=self.download_dir, now_ms=now))
        self.assertEqual(len(out["jobs"]), 1)
        job = out["jobs"][0]
        self.assertEqual(job["scheduleId"], sched1["id"])
        schedules = {s["id"]: s for s in self._schedules()}
        self.assertEqual(schedules[sched2["id"]]["status"], "done")
        self.assertIn("相同链接已在队列中", schedules[sched2["id"]]["error"])
        ack = json.loads(vsp.ack_job(job["jobId"], "", "error", "网络失败"))
        self.assertTrue(ack["acked"])
        schedules = {s["id"]: s for s in self._schedules()}
        self.assertEqual(schedules[sched1["id"]]["status"], "error")
        self.assertEqual(schedules[sched1["id"]]["error"], "网络失败")
        self.assertEqual(schedules[sched1["id"]]["taskId"], "")

    def test_schedule_bad_save_dir_marks_error(self):
        now = 90_000_000
        blocker = os.path.join(self.base, "blocker")
        with open(blocker, "w", encoding="utf-8") as f:
            f.write("not a dir")
        sched = json.loads(vsp.add_schedule({
            "url": "https://example.com/baddir",
            "runAt": now,
            "saveDir": os.path.join(blocker, "sub"),
            "nowMs": now,
        }))
        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now))
        self.assertEqual(out["jobs"], [])
        self.assertEqual(out["results"][0]["status"], "error")
        stored = self._schedules()[0]
        self.assertEqual(stored["id"], sched["id"])
        self.assertEqual(stored["status"], "error")
        self.assertIn("下载目录不可用", stored["error"])

    def test_schedule_cron_reschedules_and_creates_new_jobs(self):
        # 2025-12-17 19:33:20 UTC = 上海 2025-12-18 03:33:20
        now = 1766000000000
        sched = json.loads(vsp.add_schedule({
            "url": "https://example.com/daily",
            "cron": "0 4 * * *",
            "nowMs": now,
        }))
        self.assertEqual(sched["timezone"], "Asia/Shanghai")
        # 下一次上海 04:00 = UTC 20:00 当日
        self.assertEqual(sched["runAt"], 1766001600000)
        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=sched["runAt"]))
        self.assertEqual(len(out["jobs"]), 1)
        job = out["jobs"][0]
        self.assertEqual(out["results"][0]["status"], "pending")
        stored = self._schedules()[0]
        self.assertEqual(stored["status"], "pending")
        self.assertEqual(stored["runAt"], 1766001600000 + 86400000)
        # ack 不应改动已重排的重复任务
        json.loads(vsp.ack_job(job["jobId"], "t-1", "done", ""))
        stored = self._schedules()[0]
        self.assertEqual(stored["status"], "pending")
        self.assertEqual(stored["runAt"], 1766001600000 + 86400000)
        self.assertEqual(self._jobs(), [])
        # 下一次到期再生成新 job
        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=stored["runAt"]))
        self.assertEqual(len(out2["jobs"]), 1)
        self.assertNotEqual(out2["jobs"][0]["jobId"], job["jobId"])
        self.assertEqual(self._schedules()[0]["runAt"], stored["runAt"] + 86400000)

    def test_schedule_validation_and_limits(self):
        now = 1766000000000
        with self.assertRaises(Exception):
            vsp.add_schedule({"url": "https://example.com/x", "nowMs": now})
        with self.assertRaises(Exception) as ctx:
            vsp.add_schedule({"url": "https://example.com/x",
                              "runAt": now + 366 * 86400000, "nowMs": now})
        self.assertIn("一年", str(ctx.exception))
        with self.assertRaises(Exception) as ctx:
            vsp.add_schedule({"url": "https://example.com/x",
                              "cron": "bad cron", "nowMs": now})
        self.assertTrue(str(ctx.exception))
        with self.assertRaises(Exception) as ctx:
            vsp.add_schedule({"url": "https://example.com/x",
                              "cron": "0 4 * * *", "timezone": "Mars/Olympus",
                              "nowMs": now})
        self.assertIn("时区", str(ctx.exception))
        scheds = [vsp._normalize_schedule({
            "id": "c%03d" % i,
            "url": "https://example.com/%d" % i,
            "runAt": now + 100000 + i,
            "createdAt": now,
        }) for i in range(200)]
        with vsp._AutomationFileLock():
            state = vsp._load_automation_state()
            state["schedules"] = scheds
            vsp._save_automation_state(state)
        with self.assertRaises(Exception) as ctx:
            vsp.add_schedule({"url": "https://example.com/new",
                              "runAt": now + 999999, "nowMs": now})
        self.assertIn("200", str(ctx.exception))
        self.assertFalse(vsp.remove_schedule("missing"))
        self.assertTrue(vsp.remove_schedule("c000"))
        self.assertEqual(len(self._schedules()), 199)

    def test_schedule_more_than_50_due_processes_in_batches(self):
        now = 100_000_000
        scheds = [vsp._normalize_schedule({
            "id": "c%03d" % i,
            "url": "https://example.com/batch/%d" % i,
            "runAt": now - 1000 + i,
            "createdAt": now - 5000,
        }) for i in range(60)]
        with vsp._AutomationFileLock():
            state = vsp._load_automation_state()
            state["schedules"] = scheds
            vsp._save_automation_state(state)
        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now))
        self.assertEqual(len(out["jobs"]), 50)
        # 其余 10 条仍 pending，下轮处理
        remaining = [s for s in self._schedules() if s["status"] == "pending"]
        self.assertEqual(len(remaining), 10)
        self.assertEqual(len([s for s in self._schedules() if s["status"] == "queued"]), 50)
        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 10))
        self.assertEqual(len(out2["jobs"]), 60)
        self.assertEqual(len(out2["results"]), 10)


class AutomationCliTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="vsp_auto_cli_")
        self.state_dir = os.path.join(self.base, "state")
        self.download_dir = os.path.join(self.base, "download")
        os.makedirs(self.state_dir)
        os.makedirs(self.download_dir)
        self.env = dict(os.environ)
        self.env["PYTHONIOENCODING"] = "utf-8"
        self.env["PYTHONUTF8"] = "1"
        self.env["VSP_STATE_DIR"] = self.state_dir

    def tearDown(self):
        shutil.rmtree(self.base, ignore_errors=True)

    def _run(self, *args):
        proc = subprocess.run(
            [sys.executable, str(CLI), *args],
            capture_output=True, text=True, encoding="utf-8", env=self.env,
            timeout=60,
        )
        return proc

    def test_cli_subscription_schedule_poll_ack_roundtrip(self):
        now = 200_000_000
        proc = self._run("sub-upsert", _b64({
            "url": "https://example.com/cli",
            "title": "命令行",
            "kind": "video",
            "intervalMinutes": 60,
            "nowMs": now,
        }))
        self.assertEqual(proc.returncode, 0, proc.stderr)
        sub = json.loads(proc.stdout)
        self.assertEqual(sub["title"], "命令行")
        self.assertEqual(sub["nextRunAt"], now + 60 * 60000)
        self.assertEqual(len(json.loads(self._run("subs").stdout)), 1)

        proc = self._run("schedule-add", _b64({
            "url": "https://example.com/cli-schedule",
            "runAt": now + 5000,
            "kind": "audio",
            "nowMs": now,
        }))
        self.assertEqual(proc.returncode, 0, proc.stderr)
        sched = json.loads(proc.stdout)
        self.assertEqual(sched["kind"], "audio")
        self.assertEqual(json.loads(self._run("schedules").stdout)[0]["id"], sched["id"])

        # 到期 poll：订阅未到期，只有定时任务进入 job
        proc = self._run("poll", _b64([]), self.download_dir, "", str(now + 6000),
                         "", "")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        polled = json.loads(proc.stdout)
        self.assertEqual(len(polled["jobs"]), 1)
        job = polled["jobs"][0]
        self.assertEqual(job["formatId"], "audio:best")
        self.assertEqual(job["scheduleId"], sched["id"])

        # 强制运行订阅立即产生 job
        proc = self._run("poll", _b64([]), self.download_dir, sub["id"], str(now + 7000),
                         "", "")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        polled = json.loads(proc.stdout)
        self.assertEqual(len(polled["jobs"]), 2)
        sub_job = next(j for j in polled["jobs"] if j["subscriptionId"] == sub["id"])
        self.assertEqual(sub_job["url"], "https://example.com/cli")
        self.assertEqual(len(json.loads(self._run("jobs").stdout)), 2)

        # job-ack 定时任务成功，订阅任务失败
        proc = self._run("job-ack", _b64({
            "jobId": job["jobId"], "taskId": "t-9", "status": "done",
        }))
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertTrue(json.loads(proc.stdout)["acked"])
        proc = self._run("job-ack", _b64({
            "jobId": sub_job["jobId"], "taskId": "", "status": "error",
            "error": "失败原因",
        }))
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(len(json.loads(self._run("jobs").stdout)), 0)
        schedules = json.loads(self._run("schedules").stdout)
        self.assertEqual(schedules[0]["status"], "done")
        self.assertEqual(schedules[0]["taskId"], "t-9")
        subs = json.loads(self._run("subs").stdout)
        self.assertEqual(subs[0]["lastStatus"], "ok")

        # 删除
        proc = self._run("sub-remove", sub["id"])
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertTrue(json.loads(proc.stdout)["removed"])
        self.assertEqual(json.loads(self._run("subs").stdout), [])
        proc = self._run("schedule-remove", sched["id"])
        self.assertTrue(json.loads(proc.stdout)["removed"])
        self.assertEqual(json.loads(self._run("schedules").stdout), [])

    def test_cli_cron_commands_and_errors(self):
        proc = self._run("cron-validate", "0 4 * * *")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertTrue(json.loads(proc.stdout)["ok"])
        proc = self._run("cron-validate", "bad")
        self.assertFalse(json.loads(proc.stdout)["ok"])
        proc = self._run("cron-next", "0 9 * * *", "Asia/Shanghai", "1766000000000")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        data = json.loads(proc.stdout)
        self.assertTrue(data["ok"])
        self.assertEqual(data["nextRunAt"], 1766019600000)
        proc = self._run("cron-next", "0 9 * * *", "Mars/Olympus", "1766000000000")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        data = json.loads(proc.stdout)
        self.assertFalse(data["ok"])
        self.assertIn("时区", data["error"])
        proc = self._run("sub-upsert", _b64({"url": "not-a-url"}))
        self.assertNotEqual(proc.returncode, 0)
        self.assertEqual(proc.stdout.strip(), "")
        self.assertIn("http", proc.stderr)
        proc = self._run("schedule-add", _b64({"url": "https://example.com/x"}))
        self.assertNotEqual(proc.returncode, 0)
        self.assertEqual(proc.stdout.strip(), "")

    def test_cli_rejects_invalid_base64_payload(self):
        proc = self._run("sub-upsert", "%%%not-base64%%%")
        self.assertNotEqual(proc.returncode, 0)
        self.assertEqual(proc.stdout.strip(), "")


if __name__ == "__main__":
    unittest.main()
