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
CLI = ROOT / "desktop" / "python" / "vsp_cli.py"
sys.path.insert(0, str(APK_PY))
import vsp


def _b64(obj):
    raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
    return base64.b64encode(raw).decode("ascii")


class CronAndTimezoneTests(unittest.TestCase):

    NOW_MS = 1766000000000

    def _utc(self, ms):
        return datetime.datetime.fromtimestamp(ms / 1000, datetime.timezone.utc)

    def test_cron_weekday_sunday_zero_and_seven_alias(self):
        monday, err = vsp._cron_next("0 0 * * 1", "America/New_York", self.NOW_MS)
        self.assertEqual(err, "")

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

        n, err = vsp._cron_next("*/15 * * * *", "UTC", self.NOW_MS)
        self.assertEqual(err, "")
        self.assertEqual(self._utc(n).isoformat(), "2025-12-17T19:45:00+00:00")
        n, err = vsp._cron_next("30 8 * * 1-5", "Europe/London", self.NOW_MS)
        self.assertEqual(err, "")
        self.assertEqual(self._utc(n).isoformat(), "2025-12-18T08:30:00+00:00")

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

        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 1000))
        self.assertEqual(len(out2["jobs"]), 1)
        self.assertEqual(out2["results"], [])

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

        job0 = next(j for j in out["jobs"] if j["url"].endswith("v0"))
        self.assertEqual(job0["title"], "视频 0")
        self.assertEqual(job0["source"], "subscription")
        job1 = next(j for j in out["jobs"] if j["url"].endswith("v1"))
        self.assertEqual(job1["source"], "youtube")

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
            "runAt": now - 1000,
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

        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 1000))
        self.assertEqual(len(out2["jobs"]), 1)
        self.assertEqual(out2["results"], [])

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

        now = 1766000000000
        sched = json.loads(vsp.add_schedule({
            "url": "https://example.com/daily",
            "cron": "0 4 * * *",
            "nowMs": now,
        }))
        self.assertEqual(sched["timezone"], "Asia/Shanghai")

        self.assertEqual(sched["runAt"], 1766001600000)
        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=sched["runAt"]))
        self.assertEqual(len(out["jobs"]), 1)
        job = out["jobs"][0]
        self.assertEqual(out["results"][0]["status"], "pending")
        stored = self._schedules()[0]
        self.assertEqual(stored["status"], "pending")
        self.assertEqual(stored["runAt"], 1766001600000 + 86400000)

        json.loads(vsp.ack_job(job["jobId"], "t-1", "done", ""))
        stored = self._schedules()[0]
        self.assertEqual(stored["status"], "pending")
        self.assertEqual(stored["runAt"], 1766001600000 + 86400000)
        self.assertEqual(self._jobs(), [])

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

        remaining = [s for s in self._schedules() if s["status"] == "pending"]
        self.assertEqual(len(remaining), 10)
        self.assertEqual(len([s for s in self._schedules() if s["status"] == "queued"]), 50)
        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 10))
        self.assertEqual(len(out2["jobs"]), 60)
        self.assertEqual(len(out2["results"]), 10)

    def test_preview_due_jobs_is_read_only_and_records_history(self):
        now = 100_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://example.com/preview-sub",
            "title": "预演订阅",
            "intervalMinutes": 60,
            "runNow": True,
            "nowMs": now,
        }))
        sched = json.loads(vsp.add_schedule({
            "url": "https://example.com/preview-schedule",
            "title": "预演定时",
            "runAt": now,
            "nowMs": now,
        }))
        state_path = os.path.join(self.state_dir, "vsp_automation.json")
        with open(state_path, "rb") as f:
            before = f.read()
        preview = json.loads(vsp.preview_due_jobs(
            default_dir=self.download_dir, now_ms=now))
        self.assertTrue(preview["dryRun"])
        self.assertEqual(preview["jobs"], [])
        self.assertEqual(
            {j["url"] for j in preview["previewJobs"]},
            {"https://example.com/preview-sub",
             "https://example.com/preview-schedule"},
        )
        by_type = {r["type"]: r for r in preview["results"]}
        self.assertEqual(set(by_type), {"subscription", "schedule"})
        self.assertEqual(by_type["subscription"]["id"], sub["id"])
        self.assertEqual(by_type["subscription"]["status"], "ok")
        self.assertEqual(by_type["subscription"]["added"], 1)
        self.assertEqual(by_type["schedule"]["id"], sched["id"])
        self.assertEqual(by_type["schedule"]["status"], "queued")
        with open(state_path, "rb") as f:
            self.assertEqual(f.read(), before)
        self.assertEqual(json.loads(vsp.get_automation_history()), [])
        self.assertEqual(self._subs()[0]["seenUrls"], [])
        self.assertEqual(self._subs()[0]["nextRunAt"], now)
        self.assertEqual(self._schedules()[0]["status"], "pending")
        self.assertEqual(self._jobs(), [])


        real = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now))
        self.assertEqual(len(real["jobs"]), 2)
        history = json.loads(vsp.get_automation_history())
        self.assertEqual(len(history), 2)
        self.assertEqual({h["type"] for h in history},
                         {"subscription", "schedule"})
        self.assertTrue(all(h["trigger"] == "auto" for h in history))
        self.assertTrue(all(h["at"] == now for h in history))
        self.assertTrue(all(h["runId"] for h in history))
        sub_hist = next(h for h in history if h["type"] == "subscription")
        self.assertEqual(sub_hist["sourceId"], sub["id"])
        self.assertEqual(sub_hist["status"], "ok")
        self.assertEqual(sub_hist["added"], 1)
        self.assertEqual(len(sub_hist["jobIds"]), 1)
        sched_hist = next(h for h in history if h["type"] == "schedule")
        self.assertEqual(sched_hist["sourceId"], sched["id"])
        self.assertEqual(sched_hist["status"], "queued")
        sched_job = next(j for j in real["jobs"]
                         if j.get("scheduleId") == sched["id"])
        self.assertEqual(sched_hist["jobId"], sched_job["jobId"])

    def test_forced_subscription_history_marks_manual(self):
        now = 110_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://example.com/manual-sub",
            "intervalMinutes": 15,
            "runNow": True,
            "nowMs": now,
        }))
        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, force_sub_id=sub["id"], now_ms=now))
        self.assertEqual(len(out["jobs"]), 1)
        history = json.loads(vsp.get_automation_history())
        self.assertEqual(len(history), 1)
        self.assertEqual(history[0]["type"], "subscription")
        self.assertEqual(history[0]["trigger"], "manual")
        self.assertEqual(history[0]["sourceId"], sub["id"])
        self.assertEqual(self._subs()[0]["nextRunAt"], now + 15 * 60000)

    def test_history_query_limits_remove_and_clear(self):
        with vsp._AutomationFileLock():
            state = vsp._load_automation_state()
            state["history"] = [vsp._normalize_history_entry({
                "runId": "run-%03d" % i,
                "at": 1000 + i,
                "type": "schedule" if i % 2 else "subscription",
                "sourceId": "s%d" % i,
                "url": "https://example.com/%d" % i,
                "title": "记录 %d" % i,
                "status": "ok",
                "added": i % 3,
                "trigger": "manual" if i % 5 == 0 else "auto",
            }) for i in range(1, 121)]
            vsp._save_automation_state(state)
        all_items = json.loads(vsp.get_automation_history(500))
        self.assertEqual(len(all_items), vsp._AUTOMATION_HISTORY_MAX)
        self.assertEqual(all_items[0]["runId"], "run-120")
        self.assertEqual(all_items[-1]["runId"], "run-021")
        latest = json.loads(vsp.get_automation_history(5))
        self.assertEqual([h["runId"] for h in latest],
                         ["run-120", "run-119", "run-118",
                          "run-117", "run-116"])
        fallback = json.loads(vsp.get_automation_history("bad"))
        self.assertEqual(len(fallback), 50)
        self.assertTrue(vsp.remove_automation_history("run-120"))
        self.assertFalse(vsp.remove_automation_history("run-120"))
        self.assertFalse(vsp.remove_automation_history(""))
        self.assertEqual(
            json.loads(vsp.get_automation_history(1))[0]["runId"], "run-119")
        self.assertTrue(vsp.clear_automation_history())
        self.assertEqual(json.loads(vsp.get_automation_history()), [])

    def test_subscription_filters_notify_only_and_filtered_history(self):
        now = 120_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLfilter",
            "title": "筛选订阅",
            "includeKeywords": ["教程"],
            "excludeKeywords": ["广告"],
            "minDurationSec": 60,
            "maxDurationSec": 600,
            "maxPerRun": 2,
            "notifyOnly": True,
            "runNow": True,
            "nowMs": now,
        }))
        self.assertEqual(sub["includeKeywords"], ["教程"])
        self.assertEqual(sub["excludeKeywords"], ["广告"])
        self.assertEqual(sub["maxPerRun"], 2)
        self.assertTrue(sub["notifyOnly"])

        def fetch(url, limit):
            return [
                {"url": "https://example.com/v/ad", "title": "教程 广告", "duration": 120},
                {"url": "https://example.com/v/long", "title": "教程 超长", "duration": 900},
                {"url": "https://example.com/v/short", "title": "教程 太短", "duration": 10},
                {"url": "https://example.com/v/other", "title": "无关视频", "duration": 120},
                {"url": "https://example.com/v/ok1", "title": "教程 正常一", "duration": 120},
                {"url": "https://example.com/v/ok2", "title": "教程 正常二", "duration": 300},
            ]

        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now, fetch_playlist=fetch))
        self.assertEqual(len(out["jobs"]), 2)
        self.assertTrue(all(j.get("notifyOnly") for j in out["jobs"]))
        result = out["results"][0]
        self.assertEqual(result["added"], 2)
        self.assertEqual(result["filtered"], 4)
        reasons = [it["reason"] for it in result["filteredItems"]]
        self.assertEqual(reasons, ["exclude", "max_duration", "min_duration", "include"])
        history = json.loads(vsp.get_automation_history())
        self.assertEqual(history[0]["filtered"], 4)
        self.assertEqual(len(history[0]["filteredItems"]), 4)
        self.assertEqual(history[0]["filteredItems"][0]["reason"], "exclude")

    def test_subscription_conditions_roundtrip_and_clamp(self):
        now = 140_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLcond",
            "title": "条件订阅",
            "wifiOnly": True,
            "quietEnabled": True,
            "quietStart": 1380,
            "quietEnd": 420,
            "runNow": True,
            "nowMs": now,
        }))
        self.assertTrue(sub["wifiOnly"])
        self.assertFalse(sub["chargingOnly"])
        self.assertTrue(sub["quietEnabled"])
        self.assertEqual(sub["quietStart"], 1380)
        self.assertEqual(sub["quietEnd"], 420)

        # 只改其他字段时，已保存的执行条件原样保留
        upd = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLcond",
            "title": "条件订阅",
            "intervalMinutes": 120,
            "nowMs": now + 60_000,
        }))
        self.assertTrue(upd["wifiOnly"])
        self.assertTrue(upd["quietEnabled"])
        self.assertFalse(upd["chargingOnly"])
        self.assertEqual(upd["quietStart"], 1380)
        self.assertEqual(upd["quietEnd"], 420)

        # 非法时段被夹取到 0..1439
        clamped = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLcond",
            "title": "条件订阅",
            "quietStart": 99999,
            "quietEnd": -5,
            "nowMs": now + 120_000,
        }))
        self.assertEqual(clamped["quietStart"], 1439)
        self.assertEqual(clamped["quietEnd"], 0)

        # 关闭条件后回落为全不设置
        cleared = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLcond",
            "title": "条件订阅",
            "wifiOnly": False,
            "quietEnabled": False,
            "nowMs": now + 180_000,
        }))
        self.assertFalse(cleared["wifiOnly"])
        self.assertFalse(cleared["quietEnabled"])

    def test_preview_selection_enqueue_and_retry_failed_history(self):
        now = 130_000_000
        s1 = json.loads(vsp.add_schedule({
            "url": "https://example.com/select-1", "title": "选中",
            "runAt": now, "nowMs": now,
        }))
        s2 = json.loads(vsp.add_schedule({
            "url": "https://example.com/select-2", "title": "取消",
            "runAt": now, "nowMs": now,
        }))
        preview = json.loads(vsp.preview_due_jobs(
            default_dir=self.download_dir, now_ms=now))
        self.assertEqual(len(preview["previewJobs"]), 2)
        self.assertEqual(self._jobs(), [])
        chosen = preview["previewJobs"][0]
        enq = json.loads(vsp.enqueue_jobs([chosen]))
        self.assertEqual(enq["added"], 1)
        self.assertEqual(enq["jobs"][0]["jobId"], chosen["jobId"])

        again = json.loads(vsp.enqueue_jobs([chosen]))
        self.assertEqual(again["added"], 0)
        self.assertEqual(len(self._jobs()), 1)


        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLfail",
            "title": "失败重试",
            "notifyOnly": True,
            "runNow": True,
            "nowMs": now,
        }))

        def fetch(url, limit):
            return [
                {"url": "https://example.com/ok", "title": "成功"},
                {"url": "https://example.com/bad", "title": "失败"},
            ]

        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now, fetch_playlist=fetch))
        jobs = [j for j in out["jobs"] if j.get("subscriptionId") == sub["id"]]
        self.assertEqual(len(jobs), 2)
        ok_job = next(j for j in jobs if "ok" in j["url"])
        bad_job = next(j for j in jobs if "bad" in j["url"])
        self.assertTrue(json.loads(vsp.ack_job(ok_job["jobId"], "t-1", "done", ""))["acked"])
        self.assertTrue(json.loads(vsp.ack_job(
            bad_job["jobId"], "", "error", "网络失败"))["acked"])
        history = json.loads(vsp.get_automation_history())
        entry = next(h for h in history if bad_job["jobId"] in (h.get("jobIds") or []))
        self.assertEqual(entry["failed"], 1)
        self.assertEqual(len(entry["failedJobs"]), 1)
        self.assertEqual(entry["failedJobs"][0]["url"], "https://example.com/bad")
        self.assertEqual(entry["failedJobs"][0]["error"], "网络失败")
        retry = json.loads(vsp.retry_failed_automation_history(entry["runId"]))
        self.assertEqual(retry["added"], 1)
        self.assertEqual(retry["remainingFailed"], 0)
        retried_job = retry["jobs"][0]
        self.assertEqual(retried_job["url"], "https://example.com/bad")
        self.assertEqual(retried_job["retryOf"], bad_job["jobId"])
        self.assertTrue(retried_job["notifyOnly"])
        history2 = json.loads(vsp.get_automation_history())
        entry2 = next(h for h in history2 if h["runId"] == entry["runId"])
        self.assertEqual(entry2["failedJobs"], [])
        self.assertEqual(entry2["status"], "retried")
        self.assertTrue(entry2["retriedAt"] > 0)
        again_retry = json.loads(vsp.retry_failed_automation_history(entry["runId"]))
        self.assertEqual(again_retry["added"], 0)
        self.assertIn("error", again_retry)
        self.assertEqual(s1["id"], s1["id"])
        self.assertEqual(s2["id"], s2["id"])

    def test_subscription_title_clear_and_template_retry_chain(self):
        now = 150_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLtitle",
            "title": "原标题",
            "nameTemplate": "{uploader}-{title}",
            "intervalMinutes": 30,
            "runNow": True,
            "nowMs": now,
        }))
        kept = json.loads(vsp.upsert_subscription({
            "url": sub["url"], "kind": "video", "nowMs": now + 100,
        }))
        self.assertEqual(kept["title"], "原标题")
        cleared = json.loads(vsp.upsert_subscription({
            "url": sub["url"], "title": "", "nowMs": now + 200,
        }))
        self.assertEqual(cleared["title"], "")

        def fetch(url, limit):
            return [{"url": "https://example.com/t1", "title": "视频1", "uploader": "测试UP主"}]

        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 1000, fetch_playlist=fetch))
        job = out["jobs"][0]
        self.assertEqual(job.get("nameTemplate"), "{uploader}-{title}")
        self.assertEqual(job.get("uploader"), "测试UP主")
        self.assertTrue(json.loads(vsp.ack_job(job["jobId"], "", "error", "网络中断"))["acked"])
        history = json.loads(vsp.get_automation_history())
        entry = next(h for h in history if h.get("failedJobs"))
        self.assertEqual(entry["failedJobs"][0]["nameTemplate"], "{uploader}-{title}")
        self.assertEqual(entry["failedJobs"][0]["uploader"], "测试UP主")

        retry = json.loads(vsp.retry_failed_automation_history(entry["runId"]))
        self.assertEqual(retry["added"], 1)
        rjob = retry["jobs"][0]
        self.assertEqual(rjob.get("nameTemplate"), "{uploader}-{title}")
        self.assertEqual(rjob.get("uploader"), "测试UP主")
        self.assertTrue(json.loads(vsp.ack_job(rjob["jobId"], "", "error", "再次失败"))["acked"])
        entry2 = next(h for h in json.loads(vsp.get_automation_history())
                      if h["runId"] == entry["runId"])
        self.assertEqual(len(entry2["failedJobs"]), 1)
        self.assertEqual(entry2["failedJobs"][0]["error"], "再次失败")

    def test_preview_commit_consumes_sources_and_tracks_failures(self):
        now = 160_000_000
        s1 = json.loads(vsp.add_schedule({
            "url": "https://example.com/pc-1", "title": "定时1", "runAt": now, "nowMs": now,
        }))
        s2 = json.loads(vsp.add_schedule({
            "url": "https://example.com/pc-2", "title": "定时2", "runAt": now, "nowMs": now,
        }))
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/playlist?list=PLpreviewcommit",
            "title": "预演确认订阅", "intervalMinutes": 60, "runNow": True, "nowMs": now,
        }))

        def fetch(url, limit):
            return [
                {"url": "https://example.com/pc-a", "title": "A"},
                {"url": "https://example.com/pc-b", "title": "B"},
            ]

        preview = json.loads(vsp.preview_due_jobs(
            default_dir=self.download_dir, now_ms=now, fetch_playlist=fetch))
        all_pj = preview["previewJobs"]
        chosen = [
            j for j in all_pj
            if j.get("scheduleId") == s1["id"] or j.get("url") == "https://example.com/pc-a"
        ]
        self.assertEqual(len(chosen), 2)

        committed = json.loads(vsp.enqueue_jobs(
            json.dumps(chosen), json.dumps(all_pj), json.dumps(preview["results"]), now))
        self.assertEqual(committed["added"], 2)
        self.assertEqual(len(self._jobs()), 2)

        sub_after = next(s for s in self._subs() if s["id"] == sub["id"])
        self.assertEqual(sub_after["nextRunAt"], now + 60 * 60000)
        self.assertIn("https://example.com/pc-b", sub_after["seenUrls"])
        s2_after = next(s for s in self._schedules() if s["id"] == s2["id"])
        self.assertNotEqual(s2_after["status"], "pending")

        followup = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 2000, fetch_playlist=fetch))
        self.assertEqual(followup["results"], [])
        self.assertEqual(len(followup["jobs"]), 2)

        target_jid = chosen[0]["jobId"]
        self.assertTrue(json.loads(vsp.ack_job(target_jid, "", "error", "预演任务失败"))["acked"])
        history = json.loads(vsp.get_automation_history())
        match = [h for h in history
                 if target_jid in (h.get("jobIds") or []) and h.get("failedJobs")]
        self.assertEqual(len(match), 1)
        self.assertEqual(match[0]["failedJobs"][0]["error"], "预演任务失败")
        self.assertEqual(match[0]["trigger"], "manual")

    def test_legacy_state_without_history_loads_safely(self):
        path = os.path.join(self.state_dir, "vsp_automation.json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump({"subscriptions": [], "schedules": [], "jobs": []}, f)
        state = vsp._load_automation_state()
        self.assertEqual(state["history"], [])
        self.assertEqual(json.loads(vsp.get_automation_history()), [])
        with open(path, "w", encoding="utf-8") as f:
            json.dump({
                "subscriptions": [], "schedules": [], "jobs": [],
                "history": [
                    None, "bad",
                    {"runId": "old", "type": "schedule", "at": 123,
                     "trigger": "manual"},
                ],
            }, f, ensure_ascii=False)
        history = json.loads(vsp.get_automation_history())
        self.assertEqual(len(history), 1)
        self.assertEqual(history[0]["runId"], "old")
        self.assertEqual(history[0]["type"], "schedule")
        self.assertEqual(history[0]["at"], 123)
        self.assertEqual(history[0]["trigger"], "manual")

    def test_subscription_remove_ex_and_restore_preserves_state(self):
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://example.com/remove-undo",
            "intervalMinutes": 15,
            "nowMs": 50_000,
        }))
        with vsp._AutomationFileLock():
            state = vsp._load_automation_state()
            entry = next(s for s in state["subscriptions"] if s["id"] == sub["id"])
            entry["seenUrls"] = ["https://example.com/seen-1"]
            entry["lastStatus"] = "ok"
            entry["lastAdded"] = 2
            entry["nextRunAt"] = 123456
            vsp._save_automation_state(state)
        raw = vsp.remove_subscription_ex(sub["id"])
        self.assertTrue(raw)
        self.assertEqual(vsp.remove_subscription_ex(sub["id"]), "")
        self.assertEqual(json.loads(vsp.get_subscriptions()), [])
        self.assertTrue(vsp.restore_subscription(raw))
        self.assertFalse(vsp.restore_subscription(raw))
        restored = json.loads(vsp.get_subscriptions())[0]
        self.assertEqual(restored["id"], sub["id"])
        self.assertEqual(restored["seenUrls"], ["https://example.com/seen-1"])
        self.assertEqual(restored["lastStatus"], "ok")
        self.assertEqual(restored["lastAdded"], 2)
        self.assertEqual(restored["nextRunAt"], 123456)

    def test_schedule_remove_ex_and_restore_preserves_state(self):
        now = 95_000_000
        sched = json.loads(vsp.add_schedule({
            "url": "https://example.com/sched-undo",
            "runAt": now + 5000,
            "nowMs": now,
        }))
        with vsp._AutomationFileLock():
            state = vsp._load_automation_state()
            entry = next(s for s in state["schedules"] if s["id"] == sched["id"])
            entry["status"] = "error"
            entry["taskId"] = "task-abc"
            entry["error"] = "boom"
            entry["enabled"] = False
            vsp._save_automation_state(state)
        raw = vsp.remove_schedule_ex(sched["id"])
        self.assertTrue(raw)
        self.assertEqual(vsp.remove_schedule_ex(sched["id"]), "")
        self.assertEqual(json.loads(vsp.get_schedules()), [])
        self.assertTrue(vsp.restore_schedule(raw))
        self.assertFalse(vsp.restore_schedule(raw))
        restored = json.loads(vsp.get_schedules())[0]
        self.assertEqual(restored["id"], sched["id"])
        self.assertEqual(restored["status"], "error")
        self.assertEqual(restored["taskId"], "task-abc")
        self.assertEqual(restored["error"], "boom")
        self.assertFalse(restored["enabled"])

    def test_schedule_enabled_pause_resume_and_cron_recalc(self):
        now = 1766000000000
        one_shot = json.loads(vsp.add_schedule({
            "url": "https://example.com/timed-pause",
            "runAt": now,
            "nowMs": now,
        }))
        legacy = vsp._normalize_schedule({
            "id": "legacy-sched",
            "url": "https://example.com/legacy",
            "runAt": now,
            "createdAt": now - 1000,
        })
        self.assertTrue(legacy["enabled"])
        paused = json.loads(vsp.set_schedule_enabled(one_shot["id"], False, now))
        self.assertFalse(paused["enabled"])
        self.assertEqual(paused["status"], "pending")

        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now))
        self.assertEqual(out["results"], [])
        self.assertEqual(out["jobs"], [])
        self.assertEqual(self._schedules()[0]["status"], "pending")
        resumed = json.loads(vsp.set_schedule_enabled(one_shot["id"], True, now + 1))
        self.assertTrue(resumed["enabled"])
        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now + 2))
        self.assertEqual(len(out2["jobs"]), 1)
        self.assertEqual(out2["jobs"][0]["scheduleId"], one_shot["id"])


        cron = json.loads(vsp.add_schedule({
            "url": "https://example.com/cron-pause",
            "cron": "0 4 * * *",
            "timezone": "Asia/Shanghai",
            "nowMs": now,
        }))
        original_run_at = cron["runAt"]
        vsp.set_schedule_enabled(cron["id"], False, now)
        later = now + 2 * 86400000
        reenabled = json.loads(vsp.set_schedule_enabled(cron["id"], True, later))
        expected, err = vsp._cron_next("0 4 * * *", "Asia/Shanghai", later)
        self.assertEqual(err, "")
        self.assertEqual(reenabled["runAt"], expected)
        self.assertGreater(reenabled["runAt"], later)
        self.assertNotEqual(reenabled["runAt"], original_run_at)
        with self.assertRaises(Exception):
            vsp.set_schedule_enabled("missing-schedule", True, later)
        with self.assertRaises(Exception):
            vsp.set_schedule_enabled("", False, later)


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


        proc = self._run("poll", _b64([]), self.download_dir, "", str(now + 6000),
                         "", "")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        polled = json.loads(proc.stdout)
        self.assertEqual(len(polled["jobs"]), 1)
        job = polled["jobs"][0]
        self.assertEqual(job["formatId"], "audio:best")
        self.assertEqual(job["scheduleId"], sched["id"])


        proc = self._run("poll", _b64([]), self.download_dir, sub["id"], str(now + 7000),
                         "", "")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        polled = json.loads(proc.stdout)
        self.assertEqual(len(polled["jobs"]), 2)
        sub_job = next(j for j in polled["jobs"] if j["subscriptionId"] == sub["id"])
        self.assertEqual(sub_job["url"], "https://example.com/cli")
        self.assertEqual(len(json.loads(self._run("jobs").stdout)), 2)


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
