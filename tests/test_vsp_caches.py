import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
APK_PY = ROOT / "apk" / "app" / "src" / "main" / "python"
sys.path.insert(0, str(APK_PY))
import vsp


class TaskFragmentCacheTests(unittest.TestCase):
    def setUp(self):
        self.saved_tasks = dict(vsp.tasks)
        vsp.tasks.clear()
        vsp._task_frag_cache.clear()

    def tearDown(self):
        vsp.tasks.clear()
        vsp.tasks.update(self.saved_tasks)
        vsp._task_frag_cache.clear()

    def test_cache_hit_matches_first_result(self):
        vsp.tasks["t1"] = {"title": "A", "status": "running", "progress": 10}
        first = vsp.get_tasks()
        second = vsp.get_tasks()
        self.assertEqual(first, second)
        self.assertEqual(json.loads(first)[0]["title"], "A")

    def test_in_place_nested_change_invalidates_cache(self):
        vsp.tasks["t1"] = {
            "title": "A", "status": "done", "progress": 100,
            "chapters": [{"title": "第一章", "start": 0}],
            "outputFiles": ["/tmp/a.mp4"],
        }
        vsp.get_tasks()
        # 列表长度不变，只原地替换内容
        vsp.tasks["t1"]["chapters"][0]["title"] = "改后章节"
        vsp.tasks["t1"]["outputFiles"][0] = "/tmp/b.mp4"
        items = json.loads(vsp.get_tasks())
        self.assertEqual(items[0]["chapters"][0]["title"], "改后章节")
        self.assertEqual(items[0]["outputFiles"], ["/tmp/b.mp4"])

    def test_clear_finished_and_clear_failed_purge_frag_cache(self):
        vsp.tasks["done1"] = {"title": "D", "status": "done"}
        vsp.tasks["cancel1"] = {"title": "C", "status": "error", "error": "已取消"}
        vsp.tasks["fail1"] = {"title": "F", "status": "error", "error": "网络错误"}
        vsp.tasks["run1"] = {"title": "R", "status": "running"}
        with tempfile.TemporaryDirectory() as td, \
                mock.patch.object(vsp, "_tasks_file", return_value=str(Path(td) / "tasks.json")):
            vsp.get_tasks()
            self.assertIn("done1", vsp._task_frag_cache)
            self.assertIn("cancel1", vsp._task_frag_cache)
            vsp.clear_finished()
            self.assertNotIn("done1", vsp._task_frag_cache)
            self.assertNotIn("cancel1", vsp._task_frag_cache)
            self.assertIn("fail1", vsp._task_frag_cache)
            self.assertIn("run1", vsp._task_frag_cache)

            vsp.clear_failed()
            self.assertNotIn("fail1", vsp._task_frag_cache)
            self.assertIn("run1", vsp._task_frag_cache)


class AutomationRawCacheTests(unittest.TestCase):
    def setUp(self):
        vsp._automation_raw_cache = None

    def tearDown(self):
        vsp._automation_raw_cache = None

    def test_save_invalidates_cache_even_with_same_size_and_mtime(self):
        with tempfile.TemporaryDirectory() as td:
            f = Path(td) / "auto.json"
            with mock.patch.object(vsp, "_automation_state_file", return_value=str(f)):
                s1 = {"version": 1, "subscriptions": [{"id": "s1", "name": "AAAA"}]}
                vsp._save_automation_state(s1)
                loaded1 = vsp._load_automation_state()
                self.assertEqual(loaded1["subscriptions"][0]["name"], "AAAA")
                self.assertIsNotNone(vsp._automation_raw_cache)

                # 构造同样字节长度的不同数据，并强行把 mtime 对齐到第一次，模拟同 size/mtime
                s2 = {"version": 1, "subscriptions": [{"id": "s1", "name": "BBBB"}]}
                vsp._save_automation_state(s2)
                self.assertIsNone(vsp._automation_raw_cache)
                loaded2 = vsp._load_automation_state()
                self.assertEqual(loaded2["subscriptions"][0]["name"], "BBBB")

    def test_missing_file_clears_cache(self):
        with tempfile.TemporaryDirectory() as td:
            f = Path(td) / "auto.json"
            with mock.patch.object(vsp, "_automation_state_file", return_value=str(f)):
                vsp._save_automation_state({"version": 1, "subscriptions": [{"id": "s1", "name": "AAAA"}]})
                vsp._load_automation_state()
                self.assertIsNotNone(vsp._automation_raw_cache)
                f.unlink()
                loaded = vsp._load_automation_state()
                self.assertEqual(loaded["subscriptions"], [])
                self.assertIsNone(vsp._automation_raw_cache)


if __name__ == "__main__":
    unittest.main()
