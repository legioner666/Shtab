"""Тести хаба «Штабу» v2: python3 -m unittest discover -s tests (з папки hub/)."""
import base64, hashlib, hmac, http.client, json, os, sys, threading, time, unittest
from http.server import ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)                       # заглушка notion_sync
sys.path.insert(1, os.path.dirname(HERE))      # agi_hub.py
sys.path.insert(2, os.path.join(os.path.dirname(os.path.dirname(HERE)), "daemon"))  # team.py
import notion_sync as ns  # noqa: E402
import agi_hub  # noqa: E402

TOKEN = "AB12CD34-EF56A7B8"


def sign(method, path, body=b"", ts=None, key=TOKEN, fmt="hex", sep="|"):
    ts = str(int(time.time())) if ts is None else ts
    msg = sep.join((method, path, ts, hashlib.sha256(body).hexdigest())).encode()
    mac = hmac.new(key.encode(), msg, hashlib.sha256).digest()
    return ts, mac.hex() if fmt == "hex" else base64.b64encode(mac).decode()


class HubV2Test(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        agi_hub.Hub.token = TOKEN
        cls.srv = ThreadingHTTPServer(("127.0.0.1", 0), agi_hub.Hub)
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        cls.port = cls.srv.server_address[1]

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()

    def setUp(self):
        ns.CREATED.clear()
        agi_hub.TASKS.value = agi_hub.CHAT.value = None      # кожен тест — без кешу попереднього
        self.woken = []
        agi_hub.wake_pocket = lambda job="social": self.woken.append(job)
        try:
            os.remove(agi_hub.IDEM_PATH)
        except OSError:
            pass

    def req(self, method, path, body=b"", headers=None):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        c.request(method, path, body=body or None, headers=headers or {})
        r = c.getresponse()
        data = r.read()
        c.close()
        try:
            return r.status, json.loads(data), r
        except ValueError:
            return r.status, data, r

    def v2(self, method, path, body=b"", extra=None, **kw):
        ts, sig = sign(method, path, body, **kw)
        h = {"X-Hub-Ts": ts, "X-Hub-Sig": sig, **(extra or {})}
        if body:
            h["Content-Type"] = "application/json"
        return self.req(method, path, body, h)

    # --- режими авторизації ---
    def test_v1_token_still_works(self):
        st, d, r = self.req("GET", "/api/ping", headers={"X-Hub-Token": TOKEN.lower()})
        self.assertEqual(200, st)
        self.assertEqual("v1", d["auth"])
        self.assertEqual("2", r.getheader("X-Hub-Protocol"))

    def test_ping_announces_protocol_2(self):
        st, d, _ = self.v2("GET", "/api/ping")
        self.assertEqual(200, st)
        self.assertEqual((2, "v2", True), (d["protocol"], d["auth"], d["v2"]))

    def test_v2_base64_signature_and_v2_prefix(self):
        st, d, _ = self.v2("GET", "/api/v2/ping", fmt="b64")
        self.assertEqual(200, st)

    def test_v2_milliseconds_timestamp(self):
        st, _, _ = self.v2("GET", "/api/ping", ts=str(int(time.time() * 1000)))
        self.assertEqual(200, st)

    def test_wrong_key_rejected(self):
        st, d, _ = self.v2("GET", "/api/ping", key="WRONG-CODE")
        self.assertEqual(401, st)
        self.assertIn("невірний підпис", d["error"])

    def test_old_request_rejected(self):
        st, d, _ = self.v2("GET", "/api/ping", ts=str(int(time.time()) - 120))
        self.assertEqual(401, st)
        self.assertIn("застарів", d["error"])

    def test_tampered_body_rejected(self):
        body = json.dumps({"title": "A", "executor": "GPT"}).encode()
        ts, sig = sign("POST", "/api/tasks", body)
        st, _, _ = self.req("POST", "/api/tasks", json.dumps({"title": "B", "executor": "GPT"}).encode(),
                            {"X-Hub-Ts": ts, "X-Hub-Sig": sig})
        self.assertEqual(401, st)
        self.assertEqual([], ns.CREATED)

    def test_no_auth_rejected(self):
        self.assertEqual(401, self.req("GET", "/api/ping")[0])

    def test_v2_never_needs_token_on_the_wire(self):
        ts, sig = sign("GET", "/api/ping")
        self.assertNotIn(TOKEN, sig)
        self.assertNotIn(TOKEN.lower(), sig.lower())

    # --- ідемпотентність (P0-3 / A4) ---
    def test_same_idempotency_key_creates_one_task(self):
        body = json.dumps({"title": "Сценарій · Rain", "body": "x", "executor": "GPT",
                           "project": "Відео", "episode_id": "ep-1"}).encode()
        h = {"Idempotency-Key": "3f1c2a9e-0000-4000-8000-000000000001"}
        st1, d1, _ = self.v2("POST", "/api/tasks", body, h)
        st2, d2, _ = self.v2("POST", "/api/tasks", body, h)
        self.assertEqual((200, 200), (st1, st2))
        self.assertEqual(1, len(ns.CREATED))
        self.assertEqual(d1["id"], d2["id"])
        self.assertTrue(d2.get("replayed"))
        texts = [c["paragraph"]["rich_text"][0]["text"]["content"] for c in ns.CREATED[0]["children"]]
        self.assertIn("Серія: ep-1", texts)

    def test_parallel_same_key_creates_one_task(self):
        body = json.dumps({"title": "T", "executor": "GPT"}).encode()
        h = {"Idempotency-Key": "parallel-key-0001"}
        res = []
        ths = [threading.Thread(target=lambda: res.append(self.v2("POST", "/api/tasks", body, h)[0]))
               for _ in range(5)]
        [t.start() for t in ths]
        [t.join() for t in ths]
        self.assertEqual([200] * 5, res)
        self.assertEqual(1, len(ns.CREATED))

    def test_pocket_agi_starts_at_once(self):
        for who in ("Claude", "Pocket AGI"):
            self.assertEqual(200, self.v2("POST", "/api/tasks", json.dumps({"title": "x", "executor": who}).encode())[0])
        self.assertEqual(["pull"], self.woken)

    def test_answer_read_before_a_change_is_not_kept(self):
        n = []
        def fetch():
            n.append(1)
            if len(n) == 1:
                c.drop()                    # власник змінив задачу, поки йшла стара відповідь
            return len(n)
        c = agi_hub.Cache(fetch, 99)
        self.assertEqual([1, 2, 2], [c.get()[0] for _ in range(3)])

    def test_long_task_for_pocket_agi_is_refused(self):
        b = {"title": "Довга", "body": "я" * 4000}
        for who, code in (("Pocket AGI", 400), ("Claude", 200)):
            st, d, _ = self.v2("POST", "/api/tasks", json.dumps({**b, "executor": who}).encode())
            self.assertEqual(code, st, d)

    def test_different_keys_create_two_tasks(self):
        body = json.dumps({"title": "T", "executor": "GPT"}).encode()
        self.v2("POST", "/api/tasks", body, {"Idempotency-Key": "key-aaaa-0001"})
        self.v2("POST", "/api/tasks", body, {"Idempotency-Key": "key-bbbb-0002"})
        self.assertEqual(2, len(ns.CREATED))

    def test_key_in_body_also_works_v1(self):
        body = json.dumps({"title": "T", "executor": "GPT", "request_id": "body-key-0001"}).encode()
        for _ in range(2):
            self.req("POST", "/api/tasks", body, {"X-Hub-Token": TOKEN})
        self.assertEqual(1, len(ns.CREATED))

    def test_bad_episode_id_rejected(self):
        body = json.dumps({"title": "T", "executor": "GPT", "episode_id": "../etc"}).encode()
        st, d, _ = self.v2("POST", "/api/tasks", body)
        self.assertEqual(400, st)

    def test_bad_json_is_human_message(self):
        st, d, _ = self.v2("POST", "/api/tasks", b"{oops")
        self.assertEqual((400, "недопустимий JSON"), (st, d["error"]))

    # --- список задач (Notion: «Invalid request URL») ---
    def test_tasks_use_data_source(self):
        ns.CALLS.clear()
        st, d, _ = self.v2("GET", "/api/tasks")
        self.assertEqual(200, st, d)
        self.assertIn("/data_sources/", ns.CALLS[0][0])

    def test_tasks_fallback_uses_old_api_version(self):
        ns.CALLS.clear(); ns.FAIL_DS = True
        try:
            st, d, _ = self.v2("GET", "/api/tasks")
        finally:
            ns.FAIL_DS = False
        self.assertEqual(200, st, d)
        self.assertEqual(("/v1/databases/42d8c17e165f81aabbd4fa45d9fa78e1/query", "2022-06-28"), ns.CALLS[-1])

    def test_create_task_uses_old_api_version(self):
        ns.CALLS.clear()
        self.v2("POST", "/api/tasks", json.dumps({"title": "T", "executor": "GPT"}).encode())
        self.assertEqual(("/v1/pages", "2022-06-28"), ns.CALLS[-1])

    def test_chat_works_without_daemon_env(self):
        ns.CALLS.clear()
        st, d, _ = self.v2("GET", "/api/chat")
        self.assertEqual(200, st, d)
        self.assertIn("4318c17e-165f-81a7-9369-000b75450d30", ns.CALLS[-1][0])

    # --- «Кадр» 0.3: підпис відповіді (X-Hub-Nonce → X-Hub-Reply), як у Hub.kt ---
    def kadr(self, method, path, body=b"", extra=None):
        import uuid
        ts, sig = sign(method, path, body)
        nonce = str(uuid.uuid4())
        st, d, r = self.req(method, path, body, {"X-Hub-Ts": ts, "X-Hub-Sig": sig, "X-Hub-Nonce": nonce,
                                                 **({"Content-Type": "application/json; charset=utf-8"} if body else {}),
                                                 **(extra or {})})
        raw = json.dumps(d, ensure_ascii=False).encode()
        return st, d, r, sig, nonce

    def test_kadr_reply_signature(self):
        st, d, r, sig, nonce = self.kadr("GET", "/api/ping")
        self.assertEqual(200, st)
        # перераховуємо так само, як Кадр: по сирих байтах відповіді
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        import uuid
        ts, sig = sign("GET", "/api/ping")
        nonce = str(uuid.uuid4())
        c.request("GET", "/api/ping", headers={"X-Hub-Ts": ts, "X-Hub-Sig": sig, "X-Hub-Nonce": nonce})
        resp = c.getresponse(); raw = resp.read(); c.close()
        want = hmac.new(TOKEN.encode(), f"v2|{sig}|{nonce}|{hashlib.sha256(raw).hexdigest()}".encode(),
                        hashlib.sha256).hexdigest()
        self.assertEqual(want, resp.getheader("X-Hub-Reply"))

    def test_kadr_create_with_request_id_once(self):
        import uuid
        rid = str(uuid.uuid4())
        body = json.dumps({"title": "Сценарій · Rain", "body": "x", "executor": "GPT", "project": "Відео",
                           "priority": "Середній", "episode_id": "ep-9", "request_id": rid}).encode()
        a = self.kadr("POST", "/api/tasks", body, {"Idempotency-Key": rid})
        b = self.kadr("POST", "/api/tasks", body, {"Idempotency-Key": rid})
        self.assertEqual((200, 200), (a[0], b[0]))
        self.assertEqual(a[1]["id"], b[1]["id"])
        self.assertEqual(1, len(ns.CREATED))

    def test_no_reply_header_without_nonce(self):
        st, d, r = self.v2("GET", "/api/ping")
        self.assertIsNone(r.getheader("X-Hub-Reply"))

    # --- файли через v2 ---
    def test_file_upload_v2(self):
        os.environ["HUB_FILES_BASE"] = ns.DD
        data = b"hello" * 1000
        st, d, _ = self.v2("POST", "/api/files?name=t.bin", data)
        self.assertEqual(200, st, d)
        with open(os.path.join(ns.DD, "AI", d["name"]), "rb") as f:
            self.assertEqual(data, f.read())


class TeamApi(HubV2Test):
    """Команда: пауза, тема, зміна задачі."""
    def j(self, path, d=None):
        b = json.dumps(d if d is not None else {}).encode()
        return self.v2("POST", path, b)[:2]

    def setUp(self):
        super().setUp()
        try:
            os.remove(agi_hub.TEAM.path)
        except OSError:
            pass
        self.old = (agi_hub.wake_pocket, ns.chat_post, ns.chat_list, ns.call)
        self.posts = []
        ns.chat_post = lambda a, to, t: self.posts.append((a, to, t)) or {"author": a, "to": to, "text": t}
        ns.chat_list = lambda n: []

    def tearDown(self):
        agi_hub.wake_pocket, ns.chat_post, ns.chat_list, ns.call = self.old

    def test_pause(self):
        self.assertEqual((200, True), (lambda r: (r[0], r[1]["paused"]))(self.j("/api/team", {"paused": True})))
        self.assertEqual(400, self.j("/api/team", {"paused": "yes"})[0])

    def test_talk(self):
        st, d = self.j("/api/talk", {"topic": "Канал", "who": ["Pocket AGI", "Claude"], "limit": 2})
        self.assertEqual((200, {"Pocket AGI": 0, "Claude": 0}), (st, d["talk"]["counts"]))
        self.assertTrue(self.posts[0][2].startswith("🧵 Тема: Канал"))
        self.assertEqual(400, self.j("/api/talk", {"topic": "Ще", "who": ["GPT"]})[0])
        self.assertEqual((200, None), (lambda r: (r[0], r[1]["talk"]))(self.j("/api/talk/stop")))
        self.assertEqual(400, self.j("/api/talk/stop")[0])

    def test_talk_not_opened_if_chat_failed(self):
        def fail(*a):
            raise ns.ApiError(500, "x")
        ns.chat_post = fail
        self.assertEqual(502, self.j("/api/talk", {"topic": "Канал", "who": ["Claude"]})[0])
        self.assertIsNone(agi_hub.TEAM.active())

    def test_messenger(self):
        if os.path.exists(agi_hub.MSG.path):
            os.remove(agi_hub.MSG.path)
        self.assertEqual(200, self.j("/api/msg", {"to": "Claude", "text": "Привіт"})[0])
        self.assertEqual(400, self.j("/api/msg", {"to": "Хтось", "text": "Привіт"})[0])
        agi_hub.MSG.send("GPT", "Дошка", "йо")
        h = {"X-Hub-Token": TOKEN}
        self.assertEqual(1, self.req("GET", "/api/msg/rooms", headers=h)[1]["rooms"][0]["unread"])
        import urllib.parse
        self.assertEqual("йо", self.req("GET", "/api/msg?room=" + urllib.parse.quote("Дошка"), headers=h)[1]["messages"][0]["text"])
        self.assertEqual(0, self.req("GET", "/api/msg/rooms", headers=h)[1]["rooms"][0]["unread"])

    def test_edit_task(self):
        seen = []
        def call(method, path, body=None, version=None):
            seen.append((method, body))
            page = {"id": "a" * 32, "created_by": {"id": "gpt"}, "parent": {"database_id": agi_hub.TASKS_DS if path.endswith("a" * 32) else "x"},
                    "properties": {"Результат": {"type": "rich_text", "rich_text": [{"text": {"content": "було"}}]}}}
            return page
        ns.call = call
        agi_hub._bot["id"] = "me"
        st, d = self.j("/api/tasks/" + "a" * 32, {"status": "Готово", "executor": "GPT", "reply": "досить"})
        self.assertEqual((200, True), (st, d["outside"]))
        p = seen[-1][1]["properties"]
        self.assertEqual("GPT", p["Виконавець"]["select"]["name"])
        self.assertIn("(Власник): досить", p["Результат"]["rich_text"][0]["text"]["content"])
        self.assertTrue(p["Результат"]["rich_text"][0]["text"]["content"].startswith("було"))
        self.assertEqual(400, self.j("/api/tasks/" + "b" * 32, {"status": "Готово"})[0])   # чужа сторінка
        self.assertEqual(400, self.j("/api/tasks/" + "a" * 32, {"status": "Видалено"})[0])
        agi_hub._bot["id"] = None


for _n in dir(HubV2Test):          # успадковуємо лише допоміжні методи, а не самі тести
    if _n.startswith("test_") and _n not in TeamApi.__dict__:
        setattr(TeamApi, _n, None)


if __name__ == "__main__":
    unittest.main()
