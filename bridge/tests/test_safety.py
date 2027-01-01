"""Міст 6.7.0: нічого не губиться, довгі запити не вішають міст, ШІ передають роботу одне одному."""
import json, os, shutil, socket, stat, sys, time, unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import test_bridge as tb

DAEMON = tb.HERE.parent.parent / "daemon"


class Bridge070(tb.BridgeTest):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        am = cls.home / "am"                       # підставний «am» Android: пише, що його просили
        am.write_text(f"#!/bin/sh\necho \"$@\" >> {cls.home}/am.log\n")
        am.chmod(0o755)
        cls.env.update(POCKET_AM=str(am), POCKET_SQL_SECONDS="1")
        d = cls.home / "pocket-agi" / "daemon"
        (d / "run").mkdir(parents=True)
        for f in ("messenger.py", "team.py"):
            shutil.copy(DAEMON / f, d)
        cls.restart_bridge()

    def setUp(self):
        self.admin("/agents/claude", {"shtab": True, "enabled": True, "approval": False, "hourly_limit": 1000,
                                      "read": [str(self.home / "pocket-agi")], "write": [str(self.home / "AI")]})
        if "atlas" not in {a["name"] for a in self.admin("/agents")[1]["agents"]}:
            self.admin("/agents", {"name": "atlas", "read": [str(self.home / "AI")], "shtab": True, "hourly_limit": 1000})
        self.gpt = self.token_of("atlas")

    def ok(self, token, name, args=None):
        text, err = self.tool(token, name, args)
        self.assertIs(err, False, text)
        return text

    def bad(self, token, name, args, part):
        text, err = self.tool(token, name, args)
        self.assertTrue(err, text)
        self.assertIn(part, text if text else err)

    def new(self, who="Claude", title="Тест", **kw):
        return self.ok("CL", "shtab_new_task", {"title": title, "executor": who, **kw}).split()[2]

    def pokes(self):
        f = self.home / "am.log"
        return f.read_text().splitlines() if f.exists() else []

    # --- втрата даних ---
    def test_notes_are_never_overwritten(self):
        t = self.new()
        self.ok("CL", "shtab_update_task", {"task_id": t, "status": "Потрібен власник", "result": "Варіант А чи Б?"})
        self.assertEqual(self.admin("/task", {"code": t, "reply": "Роби Б", "status": "В роботі"})[0], 200)
        for _ in range(2):   # повтор того самого запиту не дублює запис
            self.ok("CL", "shtab_update_task", {"task_id": t, "status": "Готово", "result": "Зробив Б\n\nдеталі"})
        full = json.loads(self.ok("CL", "shtab_task", {"task_id": t}))["result"]
        self.assertEqual([1, 1, 1], [full.count(x) for x in ("Варіант А чи Б?", "(Власник): Роби Б", "Зробив Б")])
        self.assertLess(full.index("Роби Б"), full.index("Зробив Б"))
        row = next(r for r in json.loads(self.ok("CL", "shtab_tasks", {"include_done": True})) if r["id"] == t)
        self.assertIn("Зробив Б", row["result"])     # у списку — останній запис, а не найстаріший
        self.assertTrue(row["more"])

    def test_long_history_survives(self):
        t = self.new()
        big = "😀рядок " * 12000                       # понад 25 шматків: сторінка Notion віддає їх не всі
        self.ok("CL", "shtab_update_task", {"task_id": t, "status": "В роботі", "result": "ПОЧАТОК " + big + " КІНЕЦЬ"})
        self.assertEqual(self.admin("/task", {"code": t, "reply": "бачу"})[0], 200)
        self.ok("CL", "shtab_update_task", {"task_id": t, "status": "В роботі", "result": "далі"})
        task = next(x for x in self.http(self.np, "/_dump", {}, {"Authorization": "Bearer secret_TEST"})[1]["tasks"]
                    if f"AGI-TASK-{x['properties']['ID']['unique_id']['number']}" == t)
        text = "".join(x["plain_text"] for x in task["properties"]["Результат"]["rich_text"])
        for x in ("ПОЧАТОК", "КІНЕЦЬ", "(Власник): бачу", "(Claude): далі"):
            self.assertIn(x, text)
        self.assertEqual(text.count("😀"), 12000)
        self.bad("CL", "shtab_update_task", {"task_id": t, "status": "В роботі", "result": "я" * 190_000}, "too long")
        self.assertIn("далі", json.loads(self.ok("CL", "shtab_task", {"task_id": t}))["result"])

    def test_every_version_of_a_file_is_kept(self):
        d = self.home / "AI"
        self.ok("CL", "write_file", {"path": str(d / "v.txt"), "content": "перша"})
        for x in ("друга", "третя"):
            self.ok("CL", "write_file", {"path": str(d / "v.txt"), "content": x, "mode": "overwrite"})
        self.assertEqual("третя", (d / "v.txt").read_text())
        self.assertEqual({"перша", "друга"}, {x.read_text() for x in d.glob("v.txt*.bak")})
        self.assertFalse(list(d.glob("*.tmp")))

    def test_nothing_is_cut_silently(self):
        self.bad("CL", "shtab_new_task", {"title": "я" * 201, "executor": "GPT"}, "200")
        t = self.new(details="\n\n".join(f"абзац {i}" for i in range(150)))
        body = json.loads(self.ok(self.gpt, "shtab_task", {"task_id": t}))["details"]
        self.assertIn("абзац 149", body)

    def test_own_files_are_safe(self):
        self.admin("/agents/claude", {"write": [str(self.home)]})
        for f in ("pocket_mcp.py", ".bashrc", ".pocket_phone/rish", ".pocket_mcp_oauth.json.bak", "pocket_mcp_log.old.md"):
            self.bad("CL", "write_file", {"path": str(self.home / f), "content": "x"}, "blocked")

    # --- міст не зависає ---
    def test_endless_sql_is_stopped(self):
        import sqlite3
        with sqlite3.connect(self.home / "pocket-agi" / "big.db") as db:
            db.execute("CREATE TABLE IF NOT EXISTS t(x)")
            db.execute("DELETE FROM t")
            db.executemany("INSERT INTO t VALUES (?)", [("ж" * 30_000,)] * 30)
        q = lambda sql: self.tool("CL", "db_query", {"db": "big.db", "sql": sql})
        t0 = time.time()
        text, err = q("WITH RECURSIVE c(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM c) SELECT max(n) FROM c")
        self.assertTrue(err)
        self.assertIn("stopped", text)
        self.assertLess(time.time() - t0, 5)
        text, err = q("SELECT x FROM t")
        self.assertTrue(json.loads(text)["truncated"])
        self.assertLess(len(text.encode()), 300_000)
        self.assertIn("(30000 chars)", text)

    def test_read_from_any_place(self):
        f = self.home / "AI" / "big.log"
        f.write_text("".join(f"рядок {i}\n" for i in range(40_000)))
        self.assertIn("next: offset=200000", self.ok("CL", "read_file", {"path": str(f)}))
        self.assertTrue(self.ok("CL", "read_file", {"path": str(f), "offset": -100}).endswith("рядок 39999\n"))

    def raw(self, data):
        with socket.create_connection(("127.0.0.1", self.mp), 5) as s:
            s.sendall(data)
            s.settimeout(3)
            out = b""
            try:
                while chunk := s.recv(65536):
                    out += chunk
            except TimeoutError:
                out += b"<OPEN>"
            return out

    def test_leftover_body_is_not_a_request(self):
        ping = b'{"jsonrpc":"2.0","id":1,"method":"ping"}'
        good = b"POST /CL/mcp HTTP/1.1\r\nHost: x\r\nContent-Length: %d\r\n\r\n%s" % (len(ping), ping)
        hidden = b"GET /CL/mcp HTTP/1.1\r\nHost: x\r\n\r\n"
        evil = b"POST /wrong/mcp HTTP/1.1\r\nHost: x\r\nContent-Length: %d\r\n\r\n%s" % (len(hidden), hidden)
        out = self.raw(good + evil)                   # друге тіло не читали — його залишок не виконується
        self.assertEqual(2, out.count(b"HTTP/1.1 "), out)
        self.assertNotIn(b"<OPEN>", out)
        for bad in (b"Content-Length: -5\r\n\r\n", b"Content-Length: 99999999\r\n\r\n", b"Transfer-Encoding: chunked\r\n\r\n7fffffff\r\nx"):
            out = self.raw(b"POST /CL/mcp HTTP/1.1\r\nHost: x\r\n" + bad)
            self.assertIn(b" 400 ", out)
            self.assertNotIn(b"<OPEN>", out)

    def test_headers_do_not_leak_between_requests(self):
        init = b'{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}'
        ping = b'{"jsonrpc":"2.0","id":1,"method":"ping"}'
        post = lambda b: b"POST /CL/mcp HTTP/1.1\r\nHost: x\r\nContent-Length: %d\r\n\r\n%s" % (len(b), b)
        self.assertEqual(1, self.raw(post(init) + post(ping)).count(b"Mcp-Session-Id"))

    def test_strange_messages(self):
        for msg in ({"method": "tools/call", "params": [1]}, {"method": "tools/call", "params": {"name": ["x"]}},
                    {"method": "tools/call", "params": {"name": "list_roots", "arguments": [1]}}, {"method": {"a": 1}}):
            st, r = self.http(self.mp, "/CL/mcp", {"jsonrpc": "2.0", "id": 1, **msg})
            self.assertEqual(200, st)
            self.assertIn("error", r)
        self.assertEqual(400, self.http(self.mp, "/CL/mcp", [{"jsonrpc": "2.0", "id": 1, "method": "ping"}] * 51)[0])

    def test_log_rotates(self):
        log = self.home / "pocket_mcp_log.md"
        log.write_text("- старий рядок\n" * 150_000)
        self.ok("CL", "list_roots")
        self.assertLess(log.stat().st_size, 10_000)
        self.assertGreater((self.home / "pocket_mcp_log.old.md").stat().st_size, 2_000_000)
        self.assertIn("list_roots", self.admin("/log")[1]["lines"][0])

    # --- спільна робота ---
    def test_hand_over_keeps_history_and_has_a_limit(self):
        t = self.new(title="Код плеєра")
        self.bad(self.gpt, "shtab_hand_over", {"task_id": t, "to": "Claude", "note": "x"}, "belongs to Claude")
        self.bad("CL", "shtab_hand_over", {"task_id": t, "to": "GPT", "note": " "}, "note")
        self.bad("CL", "shtab_hand_over", {"task_id": t, "to": "Claude", "note": "x"}, "must be one of")
        self.bad("CL", "shtab_hand_over", {"task_id": t, "to": "Pocket AGI", "note": "x"}, "Pocket AGI reads only")
        pair = [("CL", "GPT"), (self.gpt, "Claude")]
        for i in range(6):
            who, to = pair[i % 2]
            self.ok(who, "shtab_hand_over", {"task_id": t, "to": to, "note": f"крок {i}"})
        self.bad("CL", "shtab_hand_over", {"task_id": t, "to": "GPT", "note": "ще"}, "hand it to the owner")
        self.ok("CL", "shtab_hand_over", {"task_id": t, "to": "Власник", "note": "вирішуй"})
        r = json.loads(self.ok("CL", "shtab_task", {"task_id": t}))
        self.assertEqual(("Власник", "Потрібен власник"), (r["executor"], r["status"]))
        self.assertTrue(all(f"крок {i}" in r["result"] for i in range(6)))

    def test_brief(self):
        self.ok(self.gpt, "shtab_brief")                                   # перший раз — далі лише нове
        t = self.new("GPT", "Оціни сценарій")
        self.ok("CL", "shtab_say", {"text": "Глянь задачу", "to": "GPT"})
        self.ok("CL", "messenger_send", {"text": "йо", "to": "GPT"})
        q = self.ok(self.gpt, "shtab_ask_owner", {"question": "Публікувати?", "title": "Реліз"}).split("id=")[1].split(".")[0]
        self.admin(f"/asks/{q}/answer", {"answer": "Ні, зачекай"})
        sys.path.insert(0, str(DAEMON))
        import team
        team.Team(str(self.home / "pocket-agi" / "daemon" / "run")).start("Назва каналу", ["GPT"], 2)
        text = self.ok(self.gpt, "shtab_brief")
        for x in (t, "Оціни сценарій", "Глянь задачу", "Claude: 1 new", "Ні, зачекай", "Назва каналу", "0 of 2"):
            self.assertIn(x, text)
        again = self.ok(self.gpt, "shtab_brief")
        self.assertNotIn("Глянь задачу", again)                            # прочитане вдруге не показуємо
        self.assertIn("Оціни сценарій", again)                             # а задача чекає, доки не зроблена
        key = self.home / ".secrets" / "notion"
        key.write_text("зламаний")
        try:
            text = self.ok(self.gpt, "shtab_brief")                         # без Notion решта працює
            self.assertIn("unavailable", text)
            self.assertIn("Ні, зачекай", text)
        finally:
            key.write_text("secret_TEST")

    def test_brief_says_what_it_did_not_show(self):
        self.ok(self.gpt, "shtab_brief")
        for i in range(23):
            self.ok("CL", "shtab_say", {"text": f"Думка {i}", "to": "GPT"})
            self.new("GPT", f"Дрібниця {i}")
        text = self.ok(self.gpt, "shtab_brief")
        self.assertIn("Думка 22", text)
        self.assertIn("3 earlier messages", text)
        self.assertIn("more tasks", text)

    def test_ai_learns_the_decision(self):
        self.admin("/agents/claude", {"approval": True})
        for action in ("approve", "reject"):
            r = self.ok("CL", "shtab_new_task", {"title": "З дозволу " + action, "executor": "GPT"})
            key = r.split("id=")[1].split(".")[0]
            self.assertEqual(200, self.admin(f"/approvals/{key}/{action}", {})[0])
        text = self.ok("CL", "shtab_brief")
        self.assertIn("approved and done: created task", text)
        self.assertIn("rejected by the owner", text)
        self.assertNotIn("rejected by the owner", self.ok("CL", "shtab_brief"))

    def test_app_is_woken_once_for_a_burst(self):
        before = len(self.pokes())
        for i in range(3):
            self.ok("CL", "shtab_ask_owner", {"question": f"Питання {i}?"})
        time.sleep(2)
        new = self.pokes()[before:]
        self.assertEqual(1, len(new), new)
        self.assertIn("app.shtab/.PokeReceiver", new[0])
        self.assertNotIn("Питання", new[0])                                # вмісту в сигналі немає


if __name__ == "__main__":
    s = unittest.TestSuite(Bridge070(n) for n in vars(Bridge070) if n.startswith("test_"))
    sys.exit(not unittest.TextTestRunner(verbosity=2).run(s).wasSuccessful())
