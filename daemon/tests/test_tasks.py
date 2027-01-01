"""Задачі й події: нічого не перезаписується, не губиться й не висить «В роботі» після виконання."""
import email.message, json, os, socket, sqlite3, sys, tempfile, unittest, urllib.error
from unittest import mock

if "notion_sync" not in sys.modules:       # ніколи не працюємо в справжній ~/pocket-agi, навіть якщо вона в змінних
    _run = tempfile.mkdtemp(prefix="tasktest_")
    os.environ.update(AGI_DIR=_run, DAEMON_DIR=os.path.join(_run, "daemon"))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import notion_sync as ns  # noqa: E402

RUN = ns.AGI
assert RUN.startswith(tempfile.gettempdir()), RUN
for d in ("daemon/run", "logs", "memory"):
    os.makedirs(os.path.join(RUN, d), exist_ok=True)

with open(os.path.join(ns.AGI, "mission_review_v212.py"), "w") as f:      # той самий інтерфейс, що в ядрі на телефоні
    f.write("def fingerprint(r): return 'f'*63 + str(len(r['plan']) % 10)\n"
            "def description(p): return [{'id': t[0], 'operation': f'{t[2]}: {t[3]}, {t[4]}.', 'in_report': True} for t in p['tasks']]\n")
PLAN = json.dumps({"tasks": [["a", "Calc", "mul", 168, 3], ["b", "Calc", "sub", "$a", 18]], "report": ["b"]})
DONE = json.dumps({"report": "x.json", "mission": 34, "results": {"b": 486}})


class Tasks(unittest.TestCase):
    def setUp(self):
        for f in (ns.EVENTS_STATE, ns.LINKS, ns.RECONCILE, ns.STATE, ns.RETRIES):
            if os.path.exists(f): os.remove(f)
        self.db = os.path.join(RUN, "memory", "test.db")
        if os.path.exists(self.db): os.remove(self.db)
        self.sql("CREATE TABLE user_answers(id INTEGER PRIMARY KEY, mode TEXT DEFAULT 'MISSION', status TEXT, goal TEXT, answer TEXT DEFAULT '', error TEXT DEFAULT '', created TEXT DEFAULT '2026-12-30 16:46:00')")
        self.sql("CREATE TABLE missions(answer_id INTEGER, spec TEXT, plan TEXT, inputs TEXT)")
        self.pages, self.said, self.queries, self.down = {}, [], 0, False
        for name, v in (("AGI_DB", self.db), ("call", self.call), ("CHAT_DB", "chat"), ("DS", ""), ("DB", "tasks"), ("poke", lambda: None)):
            p = mock.patch.object(ns, name, v); p.start(); self.addCleanup(p.stop)

    def sql(self, q, a=()):
        with sqlite3.connect(self.db) as c: c.execute(q, a)

    def mission(self, i, status, **kw):
        self.sql("INSERT OR REPLACE INTO user_answers(id, status, goal, answer, error) VALUES (?,?,?,?,?)",
                 (i, status, "Скільки годин?\n\nСтворено в додатку «Штаб».", kw.get("answer", ""), kw.get("error", "")))
        self.sql("INSERT INTO missions VALUES (?,?,?,?)", (i, "{}", PLAN, "{}"))

    def page(self, pid, status="В роботі", text=""):
        self.pages[pid] = {"id": pid, "properties": {"Статус": {"type": "status", "status": {"name": status}},
            "Завдання": {"type": "title", "title": [{"plain_text": "Задача"}]},
            "Результат": {"id": "r", "type": "rich_text", "rich_text": [{"plain_text": text}] if text else []}}}

    def call(self, method, path, body=None, version=None):
        if self.down: raise urllib.error.URLError("No address associated with hostname")
        if path.endswith("/query"):
            self.queries += 1
            want = body["filter"]["and"][1]["status"]["equals"]
            return {"results": [p for p in self.pages.values() if p["properties"]["Статус"]["status"]["name"] == want]}
        if method == "POST":
            self.said.append("".join(x["text"]["content"] for x in body["properties"]["Текст"]["rich_text"]))
            return {"id": "m", "properties": {}}
        if "/children" in path: return {"results": []}
        pid = path.split("/")[3]
        if pid not in self.pages: raise ns.ApiError(404, "not found")
        p = self.pages[pid]["properties"]
        if method == "PATCH":
            self.assertLessEqual(len(body["properties"]["Результат"]["rich_text"]), 100)
            p["Статус"]["status"] = body["properties"]["Статус"]["status"]
            p["Результат"]["rich_text"] = [{"plain_text": x["text"]["content"]} for x in body["properties"]["Результат"]["rich_text"]]
        return self.pages[pid]

    def text(self, pid): return ns.plain(self.pages[pid]["properties"]["Результат"]["rich_text"])
    def status(self, pid): return self.pages[pid]["properties"]["Статус"]["status"]["name"]

    def begin(self, text="2026-12-30 (Власник): не забудь про 18"):
        self.mission(34, "awaiting_review"); self.page("p1", text=text)
        ns.events(); ns.save_json(ns.LINKS, {"34": "p1"})
        self.sql("UPDATE user_answers SET status='done', answer=? WHERE id=34", (DONE,))

    def test_finished_mission_closes_its_task(self):
        self.begin(); ns.events()
        self.assertEqual("Готово", self.status("p1"))
        self.assertIn("не забудь про 18", self.text("p1")); self.assertIn("Місія #34. Результат: 486", self.text("p1"))
        self.assertEqual(1, len(self.said)); self.assertIn("«Скільки годин?». Результат: 486", self.said[0])
        ns.events(); self.assertEqual(1, len(self.said))

    def test_nothing_is_lost_without_internet(self):
        self.begin(); self.down = True
        with self.assertRaises(urllib.error.URLError): ns.events()
        self.down = False
        with mock.patch.object(ns, "say", side_effect=urllib.error.URLError("x")), self.assertRaises(urllib.error.URLError):
            ns.events()                                          # задачу закрито, а повідомлення не дійшло
        ns.events()
        self.assertEqual(1, len(self.said)); self.assertEqual(1, self.text("p1").count("486"))

    def test_bad_event_does_not_block_the_rest(self):
        self.begin(); self.mission(35, "done", answer="друга"); said = []
        def say(t):
            if "#34" in t: raise ns.ApiError(400, "validation")
            said.append(t)
        with mock.patch.object(ns, "say", say): ns.events(); ns.events()
        self.assertEqual(1, len(said)); self.assertIn("друга", said[0])

    def test_app_is_poked_only_for_the_owner(self):
        pokes = []
        with mock.patch.object(ns, "poke", lambda: pokes.append(1)):
            ns.chat_post("Pocket AGI", "Claude", "a"); ns.chat_post("Власник", "Claude", "b"); self.assertEqual([], pokes)
            ns.say("готово"); self.assertEqual([1], pokes)

    def test_long_break_is_one_message(self):
        self.begin(); ns.events(); self.said.clear()
        for i in range(40, 47): self.mission(i, "done", answer=f"відповідь {i}")
        ns.events(); ns.events()
        self.assertEqual(1, len(self.said)); self.assertIn("змінилось задач: 7", self.said[0]); self.assertIn("відповідь 46", self.said[0])

    def test_old_stuck_task_is_found(self):
        self.mission(34, "done", answer=DONE); self.mission(35, "awaiting_review")
        self.page("old", text="2026-12-30 17:47: план сформовано. [MODE] MISSION request=34\n[MISSION_PLAN]")
        self.page("wait", text="2027-01-01 10:00 (Pocket AGI): План місії #35 готовий"); self.page("mine", text="2027-01-01 10:00 (Claude): схоже на місію #34, глянь Місія #34")
        ns.reconcile(); n = self.queries
        self.assertEqual(["Готово", "В роботі", "В роботі"], [self.status(x) for x in ("old", "wait", "mine")])
        self.assertIn("486", self.text("old")); ns.reconcile(); self.assertEqual(n, self.queries)      # не частіше ніж раз на годину

    def test_outcomes(self):
        self.mission(1, "done")
        ns.events(); ns.save_json(ns.LINKS, {"2": "a", "3": "b", "4": "c", "5": "немає"})
        for p, st in (("a", "В роботі"), ("b", "В роботі"), ("c", "Готово")): self.page(p, st)
        self.mission(2, "failed", error="немає файлу"); self.mission(3, "cancelled"); self.mission(4, "failed")
        ns.events(); self.mission(5, "done"); ns.events()        # сторінки вже немає — решту це не зупиняє
        self.assertEqual(["Потрібен власник", "Готово", "Готово"], [self.status(x) for x in "abc"])
        self.assertIn("немає файлу", self.text("a")); self.assertEqual("", self.text("c"))

    def test_pull_explains_the_plan(self):
        self.page("t1", "Нове", "2026-12-30 (Claude): дивись сюди"); self.mission(41, "awaiting_review")
        with mock.patch.object(ns, "SUBMIT", "python x.py {file}"), mock.patch.object(ns, "adapter_missing", lambda: None), \
                mock.patch.object(ns, "run_submit", lambda p: (2, "[MODE] MISSION request=41\n[ANSWER] 41: awaiting_review")):
            with mock.patch.object(ns, "core_busy", lambda: True):
                for _ in range(5): ns.pull()                     # довга місія не робить нову задачу «невдалою»
            self.assertEqual(("Нове", 0), (self.status("t1"), ns.retries_of("t1")))
            with mock.patch.object(ns, "core_busy", lambda: False): self.assertEqual(0, ns.pull())
        t = self.text("t1")
        for x in ("дивись сюди", "План місії #41", "1. mul: 168, 3.", "2. sub: результат кроку 1, 18."): self.assertIn(x, t)
        self.assertNotIn("[MODE]", t); self.assertEqual({"41": "t1"}, ns.load_json(ns.LINKS))

    def test_long_task_is_refused_not_cut(self):
        self.page("long", "Нове")
        with mock.patch.object(ns, "SUBMIT", "python x.py {file}"), mock.patch.object(ns, "adapter_missing", lambda: None), \
                mock.patch.object(ns, "core_busy", lambda: False), mock.patch.object(ns, "body_text", lambda p: "я" * 4100), \
                mock.patch.object(ns, "run_submit", side_effect=AssertionError("обрізану задачу передано ядру")):
            ns.pull()
        self.assertEqual("Потрібен власник", self.status("long")); self.assertIn("4000", self.text("long"))

    def test_pending_plans(self):
        self.mission(7, "awaiting_review"); self.mission(8, "done")
        p = ns.pending_plans()
        self.assertEqual([7], [x["id"] for x in p]); self.assertEqual("Скільки годин?", p[0]["goal"])
        self.assertEqual(64, len(p[0]["hash"])); self.assertEqual(2, len(p[0]["steps"]))

    def test_answers_in_words(self):
        for raw, want in ((DONE, "Результат: 486"), ("Просто текст", "Просто текст"), ('{"results": {"a": 1, "b": "два"}}', "a: 1\nb: два"),
                          ('{"results": {"w": {"count": 3}}, "application": {"archive": "x.zip"}}', "Програма: x.zip")):
            self.assertIn(want, ns.human_answer(raw))

    def test_long_message_is_refused_not_cut(self):
        with self.assertRaises(ValueError): ns.chat_post("Власник", "Claude", "я" * 30001)
        ns.chat_post("Власник", "Claude", "я" * 20000 + "КІНЕЦЬ"); self.assertTrue(self.said[0].endswith("КІНЕЦЬ"))


class Network(unittest.TestCase):
    def attempts(self, method, path, error, ok_after=1):
        n = []
        def urlopen(req, timeout):
            n.append(1)
            if len(n) <= ok_after: raise error() if callable(error) else error
            r = mock.MagicMock(); r.__enter__.return_value.read.return_value = b"{}"; return r
        with mock.patch.object(ns, "token", lambda: "t"), mock.patch.object(ns, "RETRY_PAUSE", 0), \
                mock.patch.object(ns.time, "sleep", lambda s: None), mock.patch.object(ns.urllib.request, "urlopen", urlopen):
            try: ns.call(method, path, {} if method != "GET" else None)
            except (ns.ApiError, urllib.error.URLError, ConnectionError): return -len(n)
        return len(n)

    def test_retries_only_what_cannot_double(self):
        reset, dns = ConnectionResetError, urllib.error.URLError(socket.gaierror(7, "No address"))
        http = lambda code: (lambda: urllib.error.HTTPError("u", code, "x", email.message.Message(), None))
        self.assertEqual(2, self.attempts("GET", "/v1/pages/x", reset)); self.assertEqual(2, self.attempts("PATCH", "/v1/pages/x", reset))
        self.assertEqual(-1, self.attempts("POST", "/v1/pages", reset)); self.assertEqual(2, self.attempts("POST", "/v1/pages", dns))
        self.assertEqual(-1, self.attempts("PATCH", "/v1/blocks/x/children", reset))
        self.assertEqual(2, self.attempts("POST", "/v1/pages", http(429))); self.assertEqual(-1, self.attempts("POST", "/v1/pages", http(502)))
        self.assertEqual(-1, self.attempts("GET", "/v1/pages/x", http(404))); self.assertEqual(-3, self.attempts("GET", "/v1/x", reset, 9))


class Copies(unittest.TestCase):
    def test_daily_copies(self):
        d = tempfile.mkdtemp(); owner = os.path.join(d, ".pocket_mcp_owner.sqlite")
        with sqlite3.connect(owner) as c: c.execute("CREATE TABLE asks(x)"); c.execute("INSERT INTO asks VALUES ('так')")
        ns.MSG.send("Claude", "Дошка", "йо")
        for i in range(9): open(os.path.join(d, f"messenger_2026120{i}.sqlite"), "w").close()
        with mock.patch.dict(ns.E, SHTAB_BACKUPS=d, SHTAB_OWNER_DB=owner): ns.daily_backup(); ns.daily_backup()
        names = sorted(os.listdir(d)); self.assertEqual(7, sum(x.startswith("messenger_") for x in names), names)
        copy = os.path.join(d, next(x for x in names if x.startswith("pocket_mcp_owner_")))
        self.assertEqual([("так",)], sqlite3.connect(copy).execute("SELECT x FROM asks").fetchall())
        self.assertEqual(0o600, os.stat(copy).st_mode & 0o777)


if __name__ == "__main__":
    unittest.main()
