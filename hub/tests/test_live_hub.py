"""Справжній хаб із справжнім notion_sync, як вони лежать на телефоні, проти підставних Notion і панелі."""
import http.server, json, os, shutil, socket, sqlite3, subprocess, sys, tempfile, threading, time, unittest, urllib.error, urllib.parse, urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
PLAN = json.dumps({"tasks": [["a", "Calc", "mul", 168, 3], ["b", "Calc", "sub", "$a", 18]], "report": ["b"]})
HASH = "a" * 64


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Panel(http.server.BaseHTTPRequestHandler):
    """Ті самі поля форми й відповіді, що в panel_v202.py."""
    db = busy = None

    def log_message(self, *a): pass

    def reply(self, code, text="", **h):
        b = text.encode()
        self.send_response(code)
        for k, v in {"Content-Length": str(len(b)), **h}.items(): self.send_header(k, v)
        self.end_headers(); self.wfile.write(b)

    def do_GET(self):
        self.reply(200, '<form><input type="hidden" name="token" value="T-1_x"><input type="hidden" name="goal" value="x">')

    def do_POST(self):
        d = {k: v[0] for k, v in urllib.parse.parse_qs(self.rfile.read(int(self.headers["Content-Length"])).decode()).items()}
        if d["token"] != "T-1_x": return self.reply(403, "Forbidden")
        if Panel.busy: return self.reply(400, '<div class="error" role="alert">Панель вже запустила процес</div>')
        assert d["goal"] == HASH
        with sqlite3.connect(Panel.db) as c:
            c.execute("UPDATE user_answers SET status=? WHERE id=?", ({"approve_mission": "running", "reject_mission": "cancelled"}[d["action"]], d["run"]))
        self.reply(303, Location="/projects")


class LiveHub(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(); home = cls.home = Path(cls.tmp.name)
        agi = home / "pocket-agi"; d = agi / "daemon"
        for x in (d / "run", agi / "memory", agi / "logs", home / "dl" / "AI" / "claude" / "звіти", home / ".secrets"): x.mkdir(parents=True)
        for f in ("notion_sync.py", "messenger.py", "team.py", "tasklog.py"): shutil.copy(ROOT / "daemon" / f, d)
        shutil.copy(ROOT / "hub" / "agi_hub.py", d)
        (agi / "mission_review_v212.py").write_text("def fingerprint(r): return 'a'*64\ndef description(p): return [{'operation': f'{t[2]}: {t[3]}, {t[4]}.'} for t in p['tasks']]\n")
        key = home / ".secrets" / "notion_token"; key.write_text("secret_TEST"); key.chmod(0o600)
        (d / "run" / "hub_token").write_text("ABCD-1234")
        Panel.db = str(agi / "memory" / "core_v071.db")
        with sqlite3.connect(Panel.db) as c:
            c.execute("CREATE TABLE user_answers(id INTEGER PRIMARY KEY, mode TEXT, status TEXT, goal TEXT, answer TEXT DEFAULT '', error TEXT DEFAULT '', created TEXT DEFAULT '2026-12-30 15:14:01')")
            c.execute("CREATE TABLE missions(answer_id INTEGER, spec TEXT, plan TEXT, inputs TEXT)")
        cls.np, cls.hp = free_port(), free_port()
        cls.panel = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Panel)
        threading.Thread(target=cls.panel.serve_forever, daemon=True).start()
        env = {k: v for k, v in os.environ.items() if not k.startswith(("NOTION", "AGI", "DAEMON"))}
        env.update(HOME=str(home), AGI_DIR=str(agi), DAEMON_DIR=str(d), NOTION_API=f"http://127.0.0.1:{cls.np}", HUB_PORT=str(cls.hp),
                   NOTION_TASKS_DB="42d8c17e165f81aabbd4fa45d9fa78e1", NOTION_TASKS_DS="42d8c17e-165f-81e8-9c14-000b91d5dea0",
                   NOTION_CHAT_DB="4318c17e165f81d49ae1f97cacd7d259", NOTION_CHAT_DS="4318c17e-165f-81a7-9369-000b75450d30",
                   HUB_FILES_BASE=str(home / "dl"), PANEL_URL=f"http://127.0.0.1:{cls.panel.server_port}", LLAMA_URL="http://127.0.0.1:9")
        cls.notion = cls.start_notion()
        cls.err = open(home / "hub.log", "w")
        cls.hub = subprocess.Popen([sys.executable, str(d / "agi_hub.py")], env=env, stdout=cls.err, stderr=cls.err)
        cls.wait(cls.np), cls.wait(cls.hp)

    @classmethod
    def start_notion(cls):
        return subprocess.Popen([sys.executable, str(ROOT / "bridge" / "tests" / "mock_notion.py"), str(cls.np)], stderr=subprocess.DEVNULL)

    @classmethod
    def tearDownClass(cls):
        for p in (cls.hub, cls.notion): p.terminate(); p.wait(5)
        cls.panel.shutdown(); cls.panel.server_close(); cls.err.close(); cls.tmp.cleanup()

    @staticmethod
    def wait(port):
        for _ in range(100):
            try: return socket.create_connection(("127.0.0.1", port), 1).close()
            except OSError: time.sleep(0.05)
        raise RuntimeError("порт не відкрився")

    def api(self, path, body=None, raw=None):
        data = raw if raw is not None else json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(f"http://127.0.0.1:{self.hp}/api{path}", data=data, method="POST" if data is not None else "GET",
                                     headers={"X-Hub-Token": "ABCD-1234"})
        try:
            with urllib.request.urlopen(req, timeout=20) as r: code, b = r.status, r.read()
        except urllib.error.HTTPError as e: code, b = e.code, e.read()
        try: return code, json.loads(b)
        except ValueError: return code, b

    def mission(self, i, status="awaiting_review"):
        with sqlite3.connect(Panel.db) as c:
            c.execute("INSERT OR REPLACE INTO user_answers(id, mode, status, goal) VALUES (?,'MISSION',?,'Скільки годин?')", (i, status))
            c.execute("DELETE FROM missions WHERE answer_id=?", (i,)); c.execute("INSERT INTO missions VALUES (?,'{}',?,'{}')", (i, PLAN))

    def test_task_keeps_every_word(self):
        body = "початок " + "слово 😀 " * 2000 + "\n\nкінець"
        code, t = self.api("/tasks", {"title": "Довга", "body": body, "executor": "Claude"}); self.assertEqual(200, code, t)
        for reply in ("перша відповідь", "друга " * 2000 + "хвіст"):
            self.assertEqual(200, self.api(f"/tasks/{t['id']}", {"reply": reply})[0])
        self.assertEqual(200, self.api(f"/tasks/{t['id']}", {"reply": "третя " * 3000 + "межа", "status": "В роботі"})[0])
        self.assertEqual(200, self.api(f"/tasks/{t['id']}", {"reply": "третя2 " * 2500})[0])
        full = self.api(f"/tasks/{t['id']}")[1]
        for x in ("перша відповідь", "хвіст", "межа", "третя2"): self.assertIn(x, full["result"])
        self.assertTrue(full["body"].rstrip().endswith("кінець")); self.assertEqual(2000, full["body"].count("😀"))
        self.assertIn("Довга", [x["title"] for x in self.api("/tasks")[1]["tasks"]])
        code, e = self.api("/tasks", {"title": "я" * 201, "executor": "GPT"}); self.assertEqual(400, code); self.assertIn("до 200", e["error"])
        code, e = self.api(f"/tasks/{t['id']}", {"reply": "я" * 20001}); self.assertEqual(400, code); self.assertIn("20001", e["error"])

    def test_last_known_data_without_internet(self):
        code, first = self.api("/tasks"); self.assertEqual((200, False), (code, first["offline"]))
        self.api("/chat", {"text": "довге " * 2000, "to": "Claude"}); self.assertEqual(200, self.api("/chat")[0])
        cls = type(self); cls.notion.terminate(); cls.notion.wait(5)
        try:
            time.sleep(6.5)                            # кеш розмови вже старий
            code, chat = self.api("/chat"); self.assertEqual((200, True), (code, chat["offline"])); self.assertTrue(chat["messages"])
            t0 = time.time(); self.api("/chat"); self.assertLess(time.time() - t0, 1)      # не чекає мережу щоразу
            self.assertTrue(self.api("/health")[1]["notion_error"])
            code, e = self.api("/tasks", {"title": "Без мережі", "executor": "GPT"}); self.assertEqual(502, code)
        finally:
            cls.notion = cls.start_notion(); cls.wait(cls.np)
        self.assertEqual(200, self.api("/tasks", {"title": "Знову є", "executor": "GPT"})[0])
        fresh = self.api("/tasks")[1]; self.assertFalse(fresh["offline"]); self.assertIn("Знову є", [x["title"] for x in fresh["tasks"]])

    def test_plans(self):
        self.mission(33); self.mission(34)
        plans = {p["id"]: p for p in self.api("/plans")[1]["plans"]}
        self.assertEqual(["1. mul: 168, 3.", "2. sub: результат кроку 1, 18."], plans[33]["steps"])
        Panel.busy = True
        code, e = self.api("/plans/33", {"decision": "approve", "hash": HASH}); self.assertEqual(400, code); self.assertIn("вже запустила", e["error"])
        Panel.busy = None
        self.assertEqual((200, "cancelled"), (lambda r: (r[0], r[1]["status"]))(self.api("/plans/33", {"decision": "reject", "hash": HASH})))
        self.assertEqual((200, "running"), (lambda r: (r[0], r[1]["status"]))(self.api("/plans/34", {"decision": "approve", "hash": HASH})))
        for path, d in (("/plans/34", {"decision": "approve", "hash": HASH}), ("/plans/34", {"decision": "approve", "hash": "b" * 64}),
                        ("/plans/34", {"decision": "maybe", "hash": HASH}), ("/plans/99", {"decision": "reject", "hash": HASH})):
            self.assertEqual(400, self.api(path, d)[0])
        self.assertEqual([], self.api("/plans")[1]["plans"])

    def test_folders(self):
        root = self.home / "dl" / "AI"; (root / "верх.txt").write_text("1"); (root / "claude" / "звіти" / "a b.txt").write_text("вміст")
        (root / "claude" / ".secret").write_text("x"); (self.home / "поза.txt").write_text("x"); os.symlink(self.home, root / "назовні")
        q = urllib.parse.quote
        top = self.api("/files")[1]; self.assertIn("claude", [x["name"] for x in top["dirs"]]); self.assertEqual(["верх.txt"], [x["name"] for x in top["files"]])
        self.assertEqual([], self.api("/files?dir=claude")[1]["files"])           # прихованого не видно
        self.assertEqual("вміст".encode(), self.api("/files/" + q("claude/звіти/a b.txt"))[1])
        code, r = self.api("/files?dir=" + q("claude/звіти") + "&name=" + q("новий.bin"), raw=b"123"); self.assertEqual((200, 3), (code, r["size"]))
        self.assertEqual(b"123", (root / "claude" / "звіти" / "новий.bin").read_bytes())
        for bad in ("/files?dir=" + q("../"), "/files/" + q("../поза.txt"), "/files/" + q("claude/../../поза.txt"), "/files/" + q("назовні/поза.txt"),
                    "/files/claude/.secret", "/files?dir=нема".replace("нема", q("нема"))):
            self.assertEqual(400, self.api(bad)[0], bad)
        self.assertEqual(400, self.api("/files?name=" + q("../x.txt"), raw=b"1")[0]); os.remove(root / "назовні")

    def test_health_and_unexpected_errors(self):
        h = self.api("/health")[1]
        self.assertEqual((False, True, True), (h["model"], h["panel"], h["notion_key"])); self.assertGreater(h["free_gb"], 0)
        self.assertIn("plans", self.api("/ping")[1]["features"])
        code, e = self.api("/tasks", {"title": "x", "executor": ["список"]}); self.assertEqual(500, code); self.assertIn("хаба", e["error"])


if __name__ == "__main__":
    unittest.main()
