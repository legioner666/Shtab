"""Тести моста pocket_mcp.py без телефона і без Notion: імітація Notion + тимчасова домашня папка.

Запуск: python bridge/tests/test_bridge.py   (лише стандартна бібліотека)
"""
import json
import os
import socket
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
BRIDGE = HERE.parent / "pocket_mcp.py"


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def wait(port):
    for _ in range(50):
        try:
            socket.create_connection(("127.0.0.1", port), 0.2).close()
            return
        except OSError:
            time.sleep(0.1)
    raise RuntimeError(f"port {port} did not open")


class BridgeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        home = Path(cls.tmp.name)
        cls.home = home
        (home / "pocket-agi").mkdir()
        (home / "AI").mkdir()
        (home / ".secrets").mkdir()
        (home / ".secrets" / "notion").write_text("secret_TEST")
        (home / "pocket-agi" / "core.py").write_text("print('core')")
        (home / "AI" / "notes.md").write_text("нотатка")
        cls.np, cls.mp, cls.ap = free_port(), free_port(), free_port()
        env = dict(os.environ, HOME=str(home), POCKET_NOTION_API=f"http://127.0.0.1:{cls.np}",
                   POCKET_PORT=str(cls.mp), POCKET_ADMIN_PORT=str(cls.ap))
        cls.env = env
        cls.notion = subprocess.Popen([sys.executable, str(HERE / "mock_notion.py"), str(cls.np)])
        # конфіг з одним ШІ «claude» з відомим токеном
        (home / ".pocket_mcp_agents.json").write_text(json.dumps({"agents": {"claude": {
            "token": "CL", "read": [str(home / "pocket-agi")], "write": [str(home / "AI")]}}}))
        cls.bridge = subprocess.Popen([sys.executable, str(BRIDGE)], env=env,
                                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        wait(cls.np), wait(cls.mp), wait(cls.ap)
        cls.code = (home / ".pocket_mcp_admin").read_text().strip()

    @classmethod
    def tearDownClass(cls):
        cls.bridge.terminate()
        cls.notion.terminate()
        cls.bridge.wait(5)
        cls.notion.wait(5)
        cls.tmp.cleanup()

    @classmethod
    def restart_bridge(cls):
        cls.bridge.terminate()
        cls.bridge.wait(5)
        cls.bridge = subprocess.Popen([sys.executable, str(BRIDGE)], env=cls.env,
                                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(50):
            try:
                urllib.request.urlopen(urllib.request.Request(f"http://127.0.0.1:{cls.ap}/admin/status",
                                                              headers={"X-Admin-Token": cls.code}), timeout=1)
                return
            except Exception:
                time.sleep(0.1)

    # --- helpers ---
    def http(self, port, path, body=None, headers=None):
        req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", method="POST" if body is not None else "GET",
                                     data=json.dumps(body).encode() if body is not None else None,
                                     headers={"Content-Type": "application/json", **(headers or {})})
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
                raw = r.read()
                return r.status, json.loads(raw) if raw else None
        except urllib.error.HTTPError as e:
            raw = e.read()
            return e.code, json.loads(raw) if raw else None

    def admin(self, path, body=None, code=None):
        return self.http(self.ap, "/admin" + path, body, {"X-Admin-Token": code or self.code})

    def tool(self, token, name, args=None):
        st, r = self.http(self.mp, f"/{token}/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                                                      "params": {"name": name, "arguments": args or {}}})
        self.assertEqual(st, 200)
        if "error" in r:
            return None, r["error"]["message"]
        return r["result"]["content"][0]["text"], r["result"]["isError"]

    def tools(self, token):
        st, r = self.http(self.mp, f"/{token}/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
        return [t["name"] for t in r["result"]["tools"]]

    def token_of(self, name):
        return json.loads((self.home / ".pocket_mcp_agents.json").read_text())["agents"][name]["token"]

    # --- tests ---
    def test_01_admin_needs_code(self):
        self.assertEqual(self.admin("/status", code="WRONG")[0], 403)
        st, s = self.admin("/status")
        self.assertEqual(st, 200)
        self.assertTrue(s["notion_key"])

    def test_expiry(self):
        from datetime import datetime, timezone
        path = "/agents/claude"
        self.addCleanup(self.admin, path, {"expires": ""})
        self.assertEqual(self.admin(path, {"expires": "2027-01-01T10:00"})[0], 400)
        end = datetime.fromtimestamp(time.time() + 1, timezone.utc).isoformat()
        self.assertEqual(self.admin(path, {"expires": end})[1]["expires"], end)
        self.assertIn("read_file", self.tools("CL"))
        time.sleep(1.05)
        self.assertEqual(self.http(self.mp, "/CL/mcp", {})[0], 404)
        self.admin(path, {"expires": ""})
        self.assertIn("read_file", self.tools("CL"))

    def test_02_admin_not_on_mcp_port(self):
        st, _ = self.http(self.mp, "/admin/status", headers={"X-Admin-Token": self.code})
        self.assertEqual(st, 404)

    def test_limit(self):
        path = "/agents/limited"
        self.admin("/agents", {"name": "limited", "hourly_limit": 1, "read": [],
                               "write": [str(self.home / "AI")], "shtab": True})
        self.addCleanup(self.admin, path + "/delete", {})
        token = self.token_of("limited")
        self.assertEqual(self.admin(path, {"hourly_limit": True})[0], 400)
        self.assertFalse(self.tool(token, "write_file", {"path": "one", "content": "ok"})[1])
        self.assertIn("hourly action limit", self.tool(token, "shtab_new_task", {"title": "X", "executor": "GPT"})[0])
        self.assertIn("ERROR", self.admin("/log")[1]["lines"][0])
        self.assertEqual(self.tool(token, "read_file", {"path": "one"})[0], "ok")
        self.assertTrue(self.tool(token, "trash", {"path": "one"})[1])
        self.admin(path, {"hourly_limit": 2})
        self.assertFalse(self.tool(token, "trash", {"path": "one"})[1])

    def test_03_read_write_limits(self):
        self.assertIn("core", self.tool("CL", "read_file", {"path": "core.py"})[0])
        out, err = self.tool("CL", "write_file", {"path": "core.py", "content": "x"})
        self.assertTrue(err)  # pocket-agi лише читання
        out, err = self.tool("CL", "write_file", {"path": str(self.home / "AI" / "from-claude" / "a.md"), "content": "hi"})
        self.assertFalse(err, out)
        out, err = self.tool("CL", "read_file", {"path": str(self.home / ".secrets" / "notion")})
        self.assertTrue(err)
        out, err = self.tool("CL", "read_file", {"path": "../../etc/passwd"})
        self.assertTrue(err)

    def test_search_files(self):
        root = self.home / "pocket-agi" / "search"
        root.mkdir()
        (root / "a.md").write_text("рядок\n" + "needle\n" * 210)
        (root / "0.key").write_text("needle")
        (root / "1.bin").write_bytes(b"needle\0")
        (root / "2").symlink_to(self.home / ".secrets" / "notion")
        (root / "3").symlink_to(root / "0.key")
        out, err = self.tool("CL", "search_files", {"query": "needle", "path": "search"})
        self.assertFalse(err)
        self.assertEqual(len(out.splitlines()), 200)
        self.assertEqual(out.splitlines()[0], "search/a.md:2:needle")
        self.assertEqual(self.tool("CL", "search_files", {"query": "TEST"})[0], "(no matches)")
        self.assertTrue(self.tool("CL", "search_files", {"query": "x", "path": ".."})[1])
        self.assertTrue(self.tool("CL", "search_files", {"query": ""})[1])

    def test_04_db_read_only(self):
        import sqlite3
        db = self.home / "pocket-agi" / "m.db"
        c = sqlite3.connect(db)
        c.execute("create table t(x)")
        c.execute("insert into t values (1)")
        c.commit()
        c.close()
        self.assertIn("[[1]]", self.tool("CL", "db_query", {"db": "m.db", "sql": "select x from t"})[0])
        self.assertTrue(self.tool("CL", "db_query", {"db": "m.db", "sql": "delete from t"})[1])

    def test_owner_approval(self):
        ai = self.home / "AI"
        src, dst = ai / "before", ai / "after"
        src.write_text("before")
        path = "/agents/claude"
        self.admin(path, {"approval": True})
        self.addCleanup(self.admin, path, {"approval": False, "enabled": True})
        def queue(name, args):
            reply, err = self.tool("CL", name, args)
            self.assertFalse(err, reply)
            key = self.admin("/approvals")[1]["pending"][0]["id"]
            self.assertIn(key, reply)
            return "/approvals/" + key
        request = queue("write_file", {"path": str(src), "content": "after", "mode": "overwrite"})
        self.assertEqual(src.read_text(), "before")
        self.assertEqual(self.admin(request + "/approve", {}, "bad")[0], 403)
        self.assertEqual(self.admin(request + "/approve", {})[0], 200)
        self.assertEqual(src.read_text(), "after")
        self.assertEqual(self.admin(request + "/approve", {})[0], 404)
        request = queue("move", {"src": str(src), "dst": str(dst)})
        self.assertEqual(self.admin(request + "/reject", {})[0], 200)
        self.assertFalse(dst.exists())
        self.admin(path, {"shtab": True})
        self.addCleanup(self.admin, path, {"shtab": False})
        request = queue("shtab_new_task", {"title": "test", "executor": "GPT"})
        self.assertEqual(self.admin(request + "/reject", {})[0], 200)
        request = queue("trash", {"path": str(src)})
        self.admin(path, {"enabled": False})
        self.assertEqual(self.admin(request + "/approve", {})[0], 400)
        self.assertTrue(src.exists())
        self.assertEqual(self.admin("/approvals")[1]["pending"], [])

    def test_05_trash_and_move(self):
        ai = self.home / "AI"
        (ai / "old.txt").write_text("o")
        self.assertFalse(self.tool("CL", "move", {"src": str(ai / "old.txt"), "dst": str(ai / "arch" / "old.txt")})[1])
        self.assertFalse(self.tool("CL", "trash", {"path": str(ai / "arch")})[1])
        self.assertTrue(any((ai / "_trash").rglob("old.txt")))
        self.assertTrue(self.tool("CL", "trash", {"path": str(ai)})[1])  # корінь не можна

    def test_06_agent_lifecycle_and_shtab(self):
        st, a = self.admin("/agents", {"name": "gemini", "read": [str(self.home / "AI")], "shtab": True})
        self.assertEqual(st, 200, a)
        self.assertEqual(a["author"], "Gemini")
        g = self.token_of("gemini")
        names = self.tools(g)
        self.assertIn("shtab_say", names)
        self.assertNotIn("write_file", names)  # лише читання → інструментів запису не видно
        self.assertIn("created task", self.tool(g, "shtab_new_task", {"title": "T", "executor": "GPT"})[0])
        self.assertTrue(self.tool(g, "shtab_update_task", {"task_id": "1", "status": "Готово"})[1])  # чужа задача
        self.assertIn("sent", self.tool(g, "shtab_say", {"text": "привіт"})[0])
        self.assertIn("Gemini → Усім: привіт", self.tool(g, "shtab_chat", {})[0])
        # вимкнення діє одразу
        self.admin("/agents/gemini", {"enabled": False})
        self.assertEqual(self.http(self.mp, f"/{g}/mcp", {"jsonrpc": "2.0", "id": 1, "method": "ping"})[0], 404)
        # новий ключ: старий не працює
        self.admin("/agents/gemini", {"enabled": True})
        self.admin("/agents/gemini/token", {})
        self.assertEqual(self.http(self.mp, f"/{g}/mcp", {"jsonrpc": "2.0", "id": 1, "method": "ping"})[0], 404)
        self.assertEqual(self.admin("/agents/gemini/delete", {})[0], 200)

    def test_owner_reply(self):
        data = {"code": "AGI-TASK-3", "reply": "first", "status": "В роботі"}
        self.assertEqual(self.admin("/task", data, "bad")[0], 403)
        self.assertEqual(self.http(self.mp, "/admin/task", data)[0], 404)
        self.assertEqual(self.admin("/task", data)[0], 200)
        self.assertEqual(self.admin("/task", {"code": "3", "reply": "second"})[0], 200)
        task = self.http(self.np, "/_dump", {}, {"Authorization": "Bearer " + (self.home / ".secrets" / "notion").read_text()})[1]["tasks"][2]["properties"]
        self.assertEqual(task["Статус"]["status"]["name"], "В роботі")
        result = task["Результат"]["rich_text"][0]["plain_text"]
        self.assertLess(result.index("first"), result.index("second"))
        code, body = self.admin("/task", dict(data, status="invalid"))
        self.assertEqual(code, 400)
        self.assertEqual(body["error"], "Невідомий статус")  # власник бачить справжню причину
        code, body = self.admin("/task", {"code": "AGI-TASK-999", "reply": "x"})
        self.assertEqual(code, 400)
        self.assertIn("not found", body["error"])

    def test_task_id_forms(self):
        dump = self.http(self.np, "/_dump", {}, {"Authorization": "Bearer secret_TEST"})[1]
        pocket = next(p for p in dump["tasks"] if p["properties"]["ID"]["unique_id"]["number"] == 3)
        self.assertEqual(self.admin("/agents", {"name": "idtester", "read": [str(self.home / "AI")], "shtab": True})[0], 200)
        t = self.token_of("idtester")
        pid = pocket["id"].replace("-", "")
        # id сторінки, що закінчується на цифру, більше не стає «задачею №<цифра>»
        # остання цифра мусить відрізнятися від справжньої, інакше це той самий id (uuid закінчується на «1» у 1 з 16 запусків)
        wrong = pid[:-1] + ("2" if pid[-1] == "1" else "1")
        out, err = self.tool(t, "shtab_update_task", {"task_id": wrong, "status": "В роботі"})
        self.assertTrue(err)
        self.assertNotIn("AGI-TASK", out)  # не підмінилось на іншу задачу
        for bad in ("abc2", "12abc", "task 1"):
            self.assertTrue(self.tool(t, "shtab_update_task", {"task_id": bad, "status": "В роботі"})[1])
        # справжній id сторінки знаходить саме цю задачу (і перевірка виконавця далі працює)
        out, err = self.tool(t, "shtab_update_task", {"task_id": pid, "status": "В роботі"})
        self.assertTrue(err)
        self.assertIn("AGI-TASK-3 belongs to Pocket AGI", out)

    def test_notion_token_fallback(self):
        # Pocket AGI тримає ключ у ~/.secrets/notion_token — міст має його знайти
        main, agi = self.home / ".secrets" / "notion", self.home / ".secrets" / "notion_token"
        main.rename(agi)
        try:
            self.assertEqual(self.admin("/task", {"code": "3", "reply": "via notion_token"})[0], 200)
            out, err = self.tool("CL", "read_file", {"path": str(agi)})
            self.assertTrue(err)  # ШІ файл ключа не бачать
        finally:
            agi.rename(main)

    def test_07_claude_without_shtab(self):
        self.assertNotIn("shtab_chat", self.tools("CL"))

    def test_binary(self):
        import base64
        ai = self.home / "AI" / "sample.apk"
        data = bytes(range(256)) * (5 * 4096)
        payload = base64.b64encode(data).decode()
        args = {"path": str(ai), "content": payload}
        write, read = "write_file_base64", "read_file_base64"
        self.assertFalse(self.tool("CL", write, args)[1])
        got, offset = b"", 0
        while True:
            part = json.loads(self.tool("CL", read, {"path": str(ai), "offset": offset, "length": 1024 * 1024})[0])
            self.assertLessEqual(part["length"], 1024 * 1024)
            got += base64.b64decode(part["data"])
            offset += part["length"]
            if not part["more"]:
                break
        self.assertEqual(got, data)
        self.assertEqual(json.loads(self.tool("CL", read, {"path": str(ai)})[0])["length"], 256 * 1024)
        self.assertTrue(self.tool("CL", read, {"path": str(ai), "length": 2 * 1024 * 1024})[1])
        self.assertTrue(self.tool("CL", write, args)[1])
        self.assertTrue(self.tool("CL", write, dict(args, content="!!", mode="overwrite"))[1])
        large = base64.b64encode(data + b"!").decode()
        self.assertTrue(self.tool("CL", write, dict(args, content=large, mode="overwrite"))[1])
        self.assertFalse(self.tool("CL", write, dict(args, content="AA==", mode="overwrite"))[1])
        self.assertEqual(ai.read_bytes(), b"\0")
        self.assertEqual(ai.with_name(ai.name + ".bak").read_bytes(), data)
        self.assertTrue(self.tool("CL", write, {"path": "core.py", "content": "AA=="})[1])
        self.assertTrue(self.tool("CL", read, {"path": str(self.home / ".secrets/notion")})[1])
        self.assertNotIn(payload[:80], str(self.admin("/log")))

    def test_08_bad_admin_input(self):
        self.assertEqual(self.admin("/agents", {"name": "Bad Name"})[0], 400)
        self.assertEqual(self.admin("/agents", {"name": "x", "read": ["/"]})[0], 400)
        self.assertEqual(self.admin("/public_url", {"url": "http://insecure"})[0], 400)

    def test_09_log_written(self):
        st, r = self.admin("/log")
        self.assertTrue(any("**claude**" in l for l in r["lines"]))
        self.assertFalse(any("secret_TEST" in l for l in r["lines"]))


    def test_panic(self):
        self.admin("/agents", {"name": "second", "read": []})
        self.addCleanup(self.admin, "/agents/second/delete", {})
        self.addCleanup(self.admin, "/agents/claude", {"enabled": True})
        tokens = ["CL", self.token_of("second")]
        self.assertEqual(self.admin("/panic", {}, "bad")[0], 403)
        self.assertEqual(self.http(self.mp, "/admin/panic", {})[0], 404)
        for token in tokens:
            self.assertIn("list_roots", self.tools(token))
        self.assertEqual(self.admin("/panic", {}), (200, {"disabled": 2}))
        self.assertEqual(self.admin("/panic", {})[1]["disabled"], 0)
        for token in tokens:
            self.assertEqual(self.http(self.mp, f"/{token}/mcp", {})[0], 404)
        self.assertFalse(any(a["enabled"] for a in self.admin("/agents")[1]["agents"]))
        self.assertIn("panic", self.admin("/log")[1]["lines"][0])
        self.admin("/agents/claude", {"enabled": True})
        self.assertIn("write_file", self.tools("CL"))

    # --- A4 «Від мене» ---
    def _ask_setup(self):
        self.admin("/agents/claude", {"shtab": True})
        self.addCleanup(self.admin, "/agents/claude", {"shtab": False})
        self.admin("/agents", {"name": "other", "read": [], "shtab": True})
        self.addCleanup(self.admin, "/agents/other/delete", {})
        return self.token_of("other")

    def _ask_id(self, reply):
        import re
        m = re.search(r"id=([a-f0-9]{16})", reply)
        self.assertTrue(m, reply)
        return m.group(1)

    def _inbox(self):
        st, r = self.admin("/inbox")
        self.assertEqual(st, 200, r)
        return r

    def _ask(self, key):
        return next(a for a in self._inbox()["asks"] if a["id"] == key)

    def test_a4_flow_isolation_dedup(self):
        other = self._ask_setup()
        args = {"question": "Чи починати YouTube?", "title": "YouTube", "reason": "напрям не затверджено",
                "recommendation": "Відкласти", "options": ["Почати", "Відкласти", "Скасувати"],
                "task_id": "25", "dedup_key": "youtube-25", "priority": "high"}
        reply, err = self.tool("CL", "shtab_ask_owner", args)
        self.assertFalse(err, reply)
        key = self._ask_id(reply)
        again, err = self.tool("CL", "shtab_ask_owner", args)
        self.assertIn("already asked", again)
        self.assertIn(key, again)
        a = self._ask(key)
        self.assertEqual((a["status"], a["author"], a["options"], a["task_id"]), ("open", "Claude", args["options"], "25"))
        self.assertGreaterEqual(self._inbox()["counts"]["open"], 1)
        # no answer yet
        self.assertEqual(json.loads(self.tool("CL", "shtab_owner_answers")[0])["answers"], [])
        self.assertTrue(self.tool("CL", "shtab_ack_answer", {"id": key})[1])
        # owner answers
        self.assertEqual(self.admin(f"/asks/{key}/answer", {"answer": ""})[0], 400)
        self.assertEqual(self.admin(f"/asks/{key}/answer", {"answer": "Відкласти"}, "bad")[0], 403)
        self.assertEqual(self.admin(f"/asks/{key}/answer", {"answer": "Відкласти"})[1]["status"], "answered")
        # only the asking AI sees and confirms it
        self.assertEqual(json.loads(self.tool(other, "shtab_owner_answers")[0])["answers"], [])
        out, err = self.tool(other, "shtab_ack_answer", {"id": key})
        self.assertTrue(err)
        self.assertIn("of yours", out)
        got = json.loads(self.tool("CL", "shtab_owner_answers")[0])["answers"]
        self.assertEqual([(g["id"], g["answer"]) for g in got], [(key, "Відкласти")])
        self.assertFalse(self.tool("CL", "shtab_ack_answer", {"id": key})[1])
        self.assertEqual(self._ask(key)["status"], "received")
        self.assertEqual(json.loads(self.tool("CL", "shtab_owner_answers")[0])["answers"], [])
        self.assertFalse(self.tool("CL", "shtab_ack_answer", {"id": key, "done": True, "note": "відклав"})[1])
        self.assertEqual(self._ask(key)["status"], "done")
        # answered/finished question no longer blocks the same dedup_key
        self.assertNotIn("already asked", self.tool("CL", "shtab_ask_owner", args)[0])
        # the log keeps no question or answer text
        lines = "\n".join(self.admin("/log")[1]["lines"])
        for secret in ("YouTube", "Відкласти", "напрям"):
            self.assertNotIn(secret, lines)

    def test_a4_bad_input_and_rights(self):
        self._ask_setup()
        self.assertTrue(self.tool("CL", "shtab_ask_owner", {"question": " "})[1])
        self.assertTrue(self.tool("CL", "shtab_ask_owner", {"question": "q", "type": "grant"})[1])
        self.assertTrue(self.tool("CL", "shtab_ask_owner", {"question": "q", "options": "abc"})[1])
        self.assertTrue(self.tool("CL", "shtab_ask_owner", {"question": "q", "options": list("1234567")})[1])
        self.admin("/agents", {"name": "noshtab", "read": []})
        self.addCleanup(self.admin, "/agents/noshtab/delete", {})
        self.assertNotIn("shtab_ask_owner", self.tools(self.token_of("noshtab")))

    def test_a4_limit_b3(self):
        self.admin("/agents", {"name": "asker", "read": [], "shtab": True, "hourly_limit": 1})
        self.addCleanup(self.admin, "/agents/asker/delete", {})
        t = self.token_of("asker")
        self.assertFalse(self.tool(t, "shtab_ask_owner", {"question": "перше"})[1])
        out, err = self.tool(t, "shtab_ask_owner", {"question": "друге"})
        self.assertTrue(err)
        self.assertIn("limit", out)

    def test_a4_snooze_cancel_restart(self):
        self._ask_setup()
        key = self._ask_id(self.tool("CL", "shtab_ask_owner", {"question": "Відкласти мене", "type": "action"})[0])
        self.assertEqual(self.admin(f"/asks/{key}/snooze", {"until": time.time() - 5})[0], 400)
        self.assertEqual(self.admin(f"/asks/{key}/snooze", {"until": time.time() + 3600})[1]["status"], "snoozed")
        self.assertGreaterEqual(self._inbox()["counts"]["snoozed"], 1)
        self.admin(f"/asks/{key}/snooze", {"until": time.time() + 1})
        time.sleep(1.1)
        self.assertEqual(self._ask(key)["status"], "open")  # snooze over → waiting again
        # survives a bridge restart
        self.restart_bridge()
        self.assertEqual(self._ask(key)["status"], "open")
        self.assertEqual(self.admin(f"/asks/{key}/cancel", {})[1]["status"], "cancelled")
        self.assertTrue(self.tool("CL", "shtab_ack_answer", {"id": key})[1])
        self.assertEqual(self.admin("/asks/0123456789abcdef/answer", {"answer": "x"})[0], 404)

    def test_a4_database_is_blocked(self):
        self._ask_setup()
        self.tool("CL", "shtab_ask_owner", {"question": "секретне питання"})
        self.admin("/agents", {"name": "homer", "read": [str(self.home)]})
        self.addCleanup(self.admin, "/agents/homer/delete", {})
        t = self.token_of("homer")
        for name in (".pocket_mcp_owner.sqlite", ".pocket_mcp_owner.sqlite-wal", ".pocket_mcp_owner.sqlite-journal"):
            self.assertTrue(self.tool(t, "read_file", {"path": str(self.home / name)})[1], name)
            self.assertTrue(self.tool(t, "read_file_base64", {"path": str(self.home / name)})[1], name)
        self.assertTrue(self.tool(t, "db_query", {"db": str(self.home / ".pocket_mcp_owner.sqlite"),
                                                  "sql": "select * from asks"})[1])
        self.assertNotIn("pocket_mcp_owner", self.tool(t, "list_dbs")[0])
        self.assertIn("(no matches)", self.tool(t, "search_files", {"query": "секретне"})[0])

    # --- рецензія Астри для A4 ---
    def test_a4r_name_reuse_gets_no_old_answers(self):
        self.admin("/agents", {"name": "reuse", "read": [], "shtab": True})
        t1 = self.token_of("reuse")
        key = self._ask_id(self.tool(t1, "shtab_ask_owner", {"question": "старе"})[0])
        self.admin(f"/asks/{key}/answer", {"answer": "так"})
        # ротація ключа: той самий ШІ, відповіді лишаються
        self.admin("/agents/reuse/token", {})
        t2 = self.token_of("reuse")
        self.assertEqual([a["id"] for a in json.loads(self.tool(t2, "shtab_owner_answers")[0])["answers"]], [key])
        # видалити і створити знову з тим самим ім'ям: це вже інший ШІ
        self.admin("/agents/reuse/delete", {})
        self.admin("/agents", {"name": "reuse", "read": [], "shtab": True})
        self.addCleanup(self.admin, "/agents/reuse/delete", {})
        t3 = self.token_of("reuse")
        got = json.loads(self.tool(t3, "shtab_owner_answers", {"include_received": True})[0])
        self.assertEqual(got["answers"], [])
        self.assertEqual(got["still_waiting"], 0)
        self.assertTrue(self.tool(t3, "shtab_ack_answer", {"id": key})[1])
        self.assertEqual(self._ask(key)["status"], "answered")  # власник бачить, ШІ — ні

    def test_a4r_sqlite_uri_cannot_escape(self):
        import sqlite3
        ai = self.home / "AI"
        outside = self.home / "outside.db"
        c = sqlite3.connect(outside); c.execute("create table leak(x)"); c.execute("insert into leak values ('LEAK')")
        c.commit(); c.close()
        for name in ("%2E%2E/outside.db", "x/%2e%2e/%2e%2e/outside.db", "outside.db?mode=rw"):
            for tool, args in (("db_query", {"sql": "select x from leak"}), ("db_schema", {})):
                out, err = self.tool("CL", tool, dict(args, db=str(ai / name)))
                self.assertTrue(err, (name, tool, out))
                self.assertNotIn("LEAK", out)
                self.assertNotIn("leak", out)
        # нешкідлива база зі спецсимволами в імені всередині дозволеної папки працює
        odd = ai / "we?ird#50%.db"
        c = sqlite3.connect(odd); c.execute("create table ok(y)"); c.execute("insert into ok values (7)"); c.commit(); c.close()
        self.assertIn("[[7]]", self.tool("CL", "db_query", {"db": str(odd), "sql": "select y from ok"})[0])
        self.assertIn("CREATE TABLE ok", self.tool("CL", "db_schema", {"db": str(odd)})[0])

    def test_a4r_log_has_no_raw_fields(self):
        self._ask_setup()
        marks = {f: f"MARK{f.upper()}{i}" for i, f in enumerate(
            ("question", "title", "reason", "recommendation", "dedup_key", "task_id"))}
        args = dict(marks, options=["MARKOPTION"])
        key = self._ask_id(self.tool("CL", "shtab_ask_owner", args)[0])
        self.tool("CL", "shtab_ask_owner", dict(args, type="MARKBADTYPE"))  # невдалий виклик
        self.tool("CL", "shtab_ack_answer", {"id": "MARKBADID"})  # невдалий виклик
        self.admin(f"/asks/{key}/answer", {"answer": "MARKANSWER"})
        self.tool("CL", "shtab_owner_answers")
        self.tool("CL", "shtab_ack_answer", {"id": key, "done": True, "note": "MARKNOTE"})
        log = "\n".join(self.admin("/log")[1]["lines"]) + (self.home / "pocket_mcp_log.md").read_text()
        self.assertNotIn("MARK", log)

    def test_a4r_answer_locked_after_read(self):
        self._ask_setup()
        key = self._ask_id(self.tool("CL", "shtab_ask_owner", {"question": "версія?"})[0])
        self.admin(f"/asks/{key}/answer", {"answer": "перша"})
        self.assertTrue(self.tool("CL", "shtab_ack_answer", {"id": key})[1])  # не читав — не може підтвердити
        self.assertEqual(self.admin(f"/asks/{key}/answer", {"answer": "друга"})[0], 200)  # ще не прочитано: можна змінити
        got = json.loads(self.tool("CL", "shtab_owner_answers")[0])["answers"]
        self.assertEqual([g["answer"] for g in got if g["id"] == key], ["друга"])
        self.assertEqual(self.admin(f"/asks/{key}/answer", {"answer": "третя"})[0], 400)  # прочитано: заблоковано
        self.assertFalse(self.tool("CL", "shtab_ack_answer", {"id": key})[1])
        self.assertEqual(self._ask(key)["answer"], "друга")

    def test_a4r_old_active_question_survives_long_history(self):
        import sqlite3
        self._ask_setup()
        key = self._ask_id(self.tool("CL", "shtab_ask_owner", {"question": "найстаріше активне"})[0])
        db = sqlite3.connect(self.home / ".pocket_mcp_owner.sqlite")
        now = time.time()
        db.executemany("INSERT INTO asks(id, agent_id, agent, status, question, created_at, answered_at) "
                       "VALUES (?,?,?,?,?,?,?)", [(f"{i:016x}", "hist", "hist", "done", "q", now + 10 + i, now + 10 + i)
                                                  for i in range(320)])
        db.commit(); db.close()
        inbox = self._inbox()
        self.assertIn(key, [a["id"] for a in inbox["asks"]])
        self.assertGreaterEqual(inbox["counts"]["open"], 1)

    def test_a4r_answer_is_not_a_b4_approval(self):
        self._ask_setup()
        f = self.home / "AI" / "keep.txt"
        f.write_text("оригінал")
        self.admin("/agents/claude", {"approval": True})
        self.addCleanup(self.admin, "/agents/claude", {"approval": False})
        reply, err = self.tool("CL", "write_file", {"path": str(f), "content": "змінено", "mode": "overwrite"})
        self.assertIn("чекає підтвердження", reply)
        pending = [p["id"] for p in self.admin("/approvals")[1]["pending"]]
        key = self._ask_id(self.tool("CL", "shtab_ask_owner", {"question": "Можна перезаписати keep.txt?",
                                                               "options": ["Дозволити", "Ні"]})[0])
        self.admin(f"/asks/{key}/answer", {"answer": "Дозволити"})
        self.tool("CL", "shtab_owner_answers")
        self.tool("CL", "shtab_ack_answer", {"id": key, "done": True})
        self.assertEqual(f.read_text(), "оригінал")
        self.assertEqual([p["id"] for p in self.admin("/approvals")[1]["pending"]], pending)
        for p in pending:
            self.admin(f"/approvals/{p}/reject", {})

    def test_a4r_ids_persist_and_questions_survive_restart(self):
        self._ask_setup()
        before = json.loads((self.home / ".pocket_mcp_agents.json").read_text())["agents"]["claude"]["id"]
        key = self._ask_id(self.tool("CL", "shtab_ask_owner", {"question": "переживу перезапуск?"})[0])
        self.restart_bridge()
        after = json.loads((self.home / ".pocket_mcp_agents.json").read_text())["agents"]["claude"]["id"]
        self.assertEqual(before, after)
        self.assertTrue(before)
        self.assertEqual(self._ask(key)["status"], "open")
        self.admin(f"/asks/{key}/answer", {"answer": "так"})
        self.assertIn(key, self.tool("CL", "shtab_owner_answers")[0])


    def test_memory_separate_process(self):
        def local(code):
            return subprocess.check_output(
                [sys.executable, "-c", "import shi_memory as m;" + code],
                cwd=BRIDGE.parent, env=self.env, text=True)
        proposal = dict(new_facts=[], events=[], lessons=[], decisions=[
            dict(kind="decision", importance=2, content="Повторити тест", reason="Перевірка")])
        local(f'm.after_task({json.dumps(proposal)!r}, "cycle-3")')
        key = next(a["id"] for a in self.admin("/inbox")[1]["asks"] if a["agent"] == "shi-memory")
        url = f"/asks/{key}/answer"
        choice = {"answer": "Зберегти"}
        self.assertEqual(self.admin(url, choice, "bad")[0], 403)
        self.assertEqual(self.admin(url, {"answer": "other"})[0], 400)
        self.assertEqual(self.http(self.mp, "/admin" + url, choice)[0], 404)
        self.assertEqual(json.loads(local('print(m.before_task("test"))')), [])
        self.assertEqual(self.admin(url, choice)[0], 200)
        self.assertEqual(len(json.loads(local('print(m.before_task("test"))'))), 1)
        self.assertEqual(self.admin(url, {"answer": "Відхилити"})[0], 400)


class MemoryTest(unittest.TestCase):
    def setUp(self):
        from unittest.mock import patch
        sys.path.insert(0, str(BRIDGE.parent))
        self.addCleanup(sys.path.pop, 0)
        import shi_memory as mem
        self.m = mem
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        home = Path(tmp.name)
        self.path = home / ".pocket_mcp_owner.sqlite"
        mock = patch.multiple(mem.bridge, OWNER_DB=self.path, LOG=home / "log")
        mock.start()
        self.addCleanup(mock.stop)

    def payload(self, kind="fact", content="Локальний рендер", importance=3, reason="Для повтору"):
        data = {field: [] for field in self.m.KINDS}
        field = next(f for f,k in self.m.KINDS.items() if k == kind)
        data[field].append(dict(kind=kind, content=content, importance=importance, reason=reason))
        return json.dumps(data)

    def rows(self):
        with self.m.database() as db:
            return db.execute("SELECT * FROM memories ORDER BY id").fetchall()

    def test_strict_schema(self):
        valid = self.payload()
        for bad in ["{}", valid + "!", valid.replace('"fact"', '"decision"'),
                    valid.replace('"kind":', '"status":"active","kind":'),
                    valid.replace('"kind":', '"kind":"event","kind":'),
                    self.payload(importance=True), self.payload(importance=0), self.payload(importance=6)]:
            with self.assertLogs("shi.memory"), self.assertRaises(ValueError):
                self.m.after_task(bad, "cycle-1")
        self.assertEqual(self.rows(), [])

    def test_secret_rejection(self):
        marks = ["токен: example", "пароль: example", "API_KEY=example",
                 "ключ доступу example", "1111 2222 3333 4444", "UA00" + "0"*25,
                 "account number: example", "123456789012345", "Bearer example",
                 "ghp_" + "Z"*30, "private key example", "pass\u200bword: example"]
        with self.assertLogs("shi.memory", level="WARNING") as logs:
            for mark in marks:
                for field in ("reason","content"):
                    self.assertFalse(self.m.after_task(self.payload(importance=5, **{field:mark}), "task-1"))
                self.assertFalse(self.m.after_task(self.payload(), mark))
        self.assertEqual(len(logs.output), 3*len(marks))
        self.assertFalse(self.rows())
        self.assertFalse(self.m.bridge.owner_inbox())
        for mark in marks:
            self.assertNotIn(mark, str(logs.output))
            self.assertNotIn(mark.encode(), self.path.read_bytes())

    def test_owner_only(self):
        for args in [dict(kind="decision", importance=1), dict(importance=4),
                     dict(content="Власник любить тишу"), dict(reason="Owner preference")]:
            self.m.after_task(self.payload(**args), "job")
        self.assertEqual(self.m.before_task("test"), "[]")
        a,b,c,d = [r["ask_id"] for r in self.rows()]
        self.assertEqual(len(self.m.bridge.owner_inbox()),4)
        import sqlite3
        with self.assertRaises(sqlite3.IntegrityError):
            self.m.bridge.owner_decide(a,"answer",{"answer":"ok"})
        self.m.bridge.owner_decide(a,"answer",{"answer":"Зберегти"})
        self.m.bridge.owner_decide(b,"answer",{"answer":"Відхилити"})
        self.m.bridge.owner_decide(c,"cancel",{})
        self.m.bridge.owner_decide(d,"snooze",{"until":time.time()+500})
        self.assertEqual([r["status"] for r in self.rows()],["active","archived","archived","pending"])
        self.assertNotIn("shi-memory", self.m.bridge.TOOLS)

    def test_recall(self):
        for n in range(22):
            self.m.after_task(self.payload(kind="event",content=f"приклад {n}"),"job")
        self.m.after_task(self.payload(kind="lesson",content="рендер",importance=1),"job")
        self.assertTrue(self.m.archive(22))
        context = json.loads(self.m.before_task("рендер"))
        self.assertEqual(len(context),20)
        self.assertEqual(context[0]["content"],"рендер")
        rows = self.rows()
        self.assertEqual(sum(r["use_count"] for r in rows),20)
        self.assertEqual(sum(r["last_used_at"] is not None for r in rows),20)
        self.assertEqual(rows[21]["use_count"],0)
        self.assertEqual(len(rows),23)

    def test_cycle(self):
        events = []
        def execute(task, memory):
            events.append(json.loads(memory))
            return "ok"
        def propose(prompt, task, result):
            self.assertEqual(result,"ok")
            return self.payload()
        for task in ("рендер", "Про власника"):
            self.assertEqual(self.m.run_task(task,"cycle",execute,propose),"ok")
        self.assertEqual([len(x) for x in events],[0,1])
        self.assertEqual(self.rows()[-1]["status"],"pending")


    def test_atomic_and_private(self):
        import sqlite3
        with self.m.database() as db:
            db.execute("""CREATE TRIGGER simulate_error BEFORE INSERT ON memories
                BEGIN SELECT RAISE(ABORT,'rollback'); END""")
        with self.assertRaises(sqlite3.IntegrityError):
            self.m.after_task(self.payload(kind="decision"),"job")
        self.assertEqual(self.m.bridge.owner_inbox(),[])
        self.assertEqual(self.rows(),[])

    def test_declared_owner_and_isolation(self):
        self.m.after_task(self.payload(),"job",owner_related=True)
        row = self.rows()[0]
        self.assertEqual(row["status"],"pending")
        self.m.bridge.owner_decide(row["ask_id"],"answer",{"answer":"Зберегти"})
        from types import SimpleNamespace
        other = SimpleNamespace(id="abc", shtab=True)
        self.assertEqual(json.loads(self.m.bridge.t_shtab_owner_answers(other))["answers"],[])
        with self.assertRaises(ValueError):
            self.m.bridge.t_shtab_ack_answer(other,row["ask_id"])

    def test_recency_and_weight(self):
        for weight in [1,1,3]:
            self.m.after_task(self.payload(content=f"рядок {len(self.rows())}",importance=weight),"cycle")
        with self.m.database() as db:
            db.execute("UPDATE memories SET last_used_at=1 WHERE id IN (2,3)")
        context=json.loads(self.m.before_task("тест"))
        self.assertEqual([x["content"] for x in context],["рядок 2","рядок 0","рядок 1"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
