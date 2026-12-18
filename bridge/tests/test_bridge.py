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
        self.assertEqual(self.admin("/task", dict(data, status="invalid"))[0], 400)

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


if __name__ == "__main__":
    unittest.main(verbosity=2)
