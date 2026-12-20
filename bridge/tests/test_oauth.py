"""OAuth 2.1 конектора claude.ai — регресійні тести (v6.5.0, за рев'ю Атласа).
Критерії: непідтверджений клієнт і чужий ресурс не отримують токен; відкликаний доступ не оживає після
повторного ввімкнення; штатний вхід Claude (офіційний MCP SDK) працює.
Запуск: pip install "mcp>=1.30,<2" && python bridge/tests/test_oauth.py"""
import asyncio, base64, hashlib, json, os, re, socket, subprocess, sys, tempfile, time, unittest
import urllib.error, urllib.parse, urllib.request
from pathlib import Path

BRIDGE = Path(__file__).resolve().parents[1] / "pocket_mcp.py"
LEGACY = "LegacyTokenLegacyTokenLegacy12345"
CB = "https://claude.ai/api/mcp/auth_callback"


def free():
    s = socket.socket(); s.bind(("127.0.0.1", 0)); p = s.getsockname()[1]; s.close(); return p


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


def http(method, url, data=None, headers=None, form=False):
    body = None
    if data is not None:
        body = urllib.parse.urlencode(data).encode() if form else json.dumps(data).encode()
    h = {"Content-Type": "application/x-www-form-urlencoded" if form else "application/json", **(headers or {})}
    try:
        r = urllib.request.build_opener(NoRedirect).open(urllib.request.Request(url, data=body, method=method, headers=h))
        return r.status, dict(r.headers), r.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()


def pkce():
    v = base64.urlsafe_b64encode(os.urandom(40)).rstrip(b"=").decode()
    return v, base64.urlsafe_b64encode(hashlib.sha256(v.encode()).digest()).rstrip(b"=").decode()


class OAuthTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.home = Path(tempfile.mkdtemp())
        (cls.home / "AI").mkdir()
        (cls.home / "AI" / "a.txt").write_text("привіт")
        cls.port = free()
        cls.base = f"http://127.0.0.1:{cls.port}"
        cls.res = cls.base + "/mcp"
        cls.conf = cls.home / ".pocket_mcp_agents.json"
        cls.conf.write_text(json.dumps({"public_url": cls.base, "agents": {"claude": {
            "token": LEGACY, "id": "aid-claude-1", "read": [str(cls.home / "AI"), str(cls.home)], "write": []}}}))
        cls.env = dict(os.environ, HOME=str(cls.home), POCKET_PORT=str(cls.port), POCKET_ADMIN_PORT=str(free()))
        cls.proc = subprocess.Popen([sys.executable, str(BRIDGE)], env=cls.env,
                                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(100):
            try:
                socket.create_connection(("127.0.0.1", cls.port), .2).close(); break
            except OSError:
                time.sleep(.05)
        cls.admin = (cls.home / ".pocket_mcp_admin").read_text().strip()

    @classmethod
    def tearDownClass(cls):
        cls.proc.terminate(); cls.proc.wait(5)

    # ---------- помічники ----------
    def consent(self):
        out = subprocess.run([sys.executable, str(BRIDGE), "consent"], env=self.env, capture_output=True, text=True).stdout
        m = re.search(r"код згоди ([0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4})", out)
        self.assertTrue(m, out)
        return m.group(1)

    def register(self):
        st, _, b = http("POST", self.base + "/register", {"redirect_uris": [CB], "client_name": "Claude"})
        self.assertEqual(201, st, b)
        return json.loads(b)["client_id"]

    def open_request(self, cid, challenge, resource=None):
        q = {"response_type": "code", "client_id": cid, "redirect_uri": CB, "code_challenge": challenge,
             "code_challenge_method": "S256", "state": "st", "resource": resource or self.res}
        st, _, page = http("GET", self.base + "/authorize?" + urllib.parse.urlencode(q))
        return st, page.decode()

    def rid(self, page):
        return re.search(r'name="rid" value="([^"]+)"', page).group(1)

    def approve(self, rid, code):
        return http("POST", self.base + "/authorize", {"rid": rid, "consent_code": code}, form=True)

    def login(self):
        """Штатний вхід: реєстрація → сторінка згоди → код з Termux → токени."""
        cid = self.register()
        v, ch = pkce()
        st, page = self.open_request(cid, ch)
        self.assertEqual(200, st, page)
        st, h, _ = self.approve(self.rid(page), self.consent())
        self.assertEqual(302, st)
        code = urllib.parse.parse_qs(urllib.parse.urlsplit(h["Location"]).query)["code"][0]
        st, _, b = http("POST", self.base + "/token", {"grant_type": "authorization_code", "code": code, "client_id": cid,
                        "redirect_uri": CB, "code_verifier": v, "resource": self.res}, form=True)
        self.assertEqual(200, st, b)
        return cid, json.loads(b)

    def call(self, access):
        st, _, b = http("POST", self.base + "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
                        headers={"Authorization": "Bearer " + access})
        return st

    def set_enabled(self, on):
        c = json.loads(self.conf.read_text())
        c["agents"]["claude"]["enabled"] = on
        self.conf.write_text(json.dumps(c))
        time.sleep(0.05)

    # ---------- метадані й ресурс ----------
    def test_metadata_from_canonical_address_not_host(self):
        st, h, _ = http("POST", self.base + "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}},
                        headers={"Host": "evil.example"})
        self.assertEqual(401, st)
        self.assertIn(self.base, h.get("WWW-Authenticate", ""))
        self.assertNotIn("evil", h.get("WWW-Authenticate", ""))
        _, _, b = http("GET", self.base + "/.well-known/oauth-protected-resource/mcp", headers={"Host": "evil.example"})
        self.assertEqual(self.res, json.loads(b)["resource"])
        _, _, b = http("GET", self.base + "/.well-known/oauth-authorization-server")
        self.assertEqual(["S256"], json.loads(b)["code_challenge_methods_supported"])

    def test_foreign_resource_gets_no_token(self):
        cid = self.register()
        v, ch = pkce()
        st, _ = self.open_request(cid, ch, resource="https://other.example/mcp")
        self.assertEqual(400, st)
        # чесний код, але інший resource на обміні
        st, page = self.open_request(cid, ch)
        _, h, _ = self.approve(self.rid(page), self.consent())
        code = urllib.parse.parse_qs(urllib.parse.urlsplit(h["Location"]).query)["code"][0]
        st, _, b = http("POST", self.base + "/token", {"grant_type": "authorization_code", "code": code, "client_id": cid,
                        "redirect_uri": CB, "code_verifier": v, "resource": "https://other.example/mcp"}, form=True)
        self.assertEqual(400, st)
        self.assertEqual("invalid_target", json.loads(b)["error"])

    # ---------- клієнт і згода ----------
    def test_unverified_client_rejected(self):
        st, _, _ = http("POST", self.base + "/register", {"redirect_uris": ["https://evil.example/cb"], "client_name": "Claude"})
        self.assertEqual(400, st)
        st, _ = self.open_request("c_unknown", "x" * 43)
        self.assertEqual(400, st)

    def test_admin_code_is_not_a_consent_code(self):
        cid = self.register()
        st, page = self.open_request(cid, pkce()[1])
        st, _, _ = self.approve(self.rid(page), self.admin)
        self.assertEqual(403, st)

    def test_consent_code_is_bound_to_one_request(self):
        cid = self.register()
        _, page1 = self.open_request(cid, pkce()[1])
        code = self.consent()  # видано для найсвіжішого запиту = page1
        _, page2 = self.open_request(cid, pkce()[1])
        st, _, _ = self.approve(self.rid(page2), code)  # не той запит
        self.assertEqual(403, st)
        st, _, _ = self.approve(self.rid(page1), code)
        self.assertEqual(302, st)
        st, _, _ = self.approve(self.rid(page1), code)  # одноразовий
        self.assertEqual(403, st)

    def test_lockout_is_per_request_owner_not_locked(self):
        cid = self.register()
        _, page = self.open_request(cid, pkce()[1])
        rid = self.rid(page)
        self.consent()
        for i in range(5):
            self.assertEqual(403, self.approve(rid, f"0000-0000-000{i}")[0])
        _, _, b = self.approve(rid, "0000-0000-0009")
        self.assertIn("застарів", b.decode())  # запит згорів
        cid, tok = self.login()  # новий запит — власник заходить
        self.assertEqual(200, self.call(tok["access_token"]))

    # ---------- відкликання й refresh ----------
    def test_disable_revokes_and_reenable_does_not_revive(self):
        cid, tok = self.login()
        self.assertEqual(200, self.call(tok["access_token"]))
        self.set_enabled(False)
        self.assertEqual(401, self.call(tok["access_token"]))
        self.set_enabled(True)
        self.assertEqual(401, self.call(tok["access_token"]))
        st, _, _ = http("POST", self.base + "/token", {"grant_type": "refresh_token", "client_id": cid,
                        "refresh_token": tok["refresh_token"]}, form=True)
        self.assertEqual(400, st)

    def test_refresh_requires_client_and_reuse_revokes_session(self):
        cid, tok = self.login()
        st, _, _ = http("POST", self.base + "/token", {"grant_type": "refresh_token",
                        "refresh_token": tok["refresh_token"]}, form=True)
        self.assertEqual(400, st)  # без client_id
        st, _, b = http("POST", self.base + "/token", {"grant_type": "refresh_token", "client_id": cid,
                        "refresh_token": tok["refresh_token"]}, form=True)
        self.assertEqual(200, st)
        new = json.loads(b)
        self.assertEqual(3600, new["expires_in"])
        self.assertEqual(200, self.call(new["access_token"]))
        st, _, _ = http("POST", self.base + "/token", {"grant_type": "refresh_token", "client_id": cid,
                        "refresh_token": tok["refresh_token"]}, form=True)  # повтор старого — крадіжка
        self.assertEqual(400, st)
        self.assertEqual(401, self.call(new["access_token"]))  # уся сесія відкликана
        st, _, _ = http("POST", self.base + "/token", {"grant_type": "refresh_token", "client_id": cid,
                        "refresh_token": new["refresh_token"]}, form=True)
        self.assertEqual(400, st)

    def test_revoke_all_command(self):
        cid, tok = self.login()
        out = subprocess.run([sys.executable, str(BRIDGE), "oauth-revoke"], env=self.env, capture_output=True, text=True).stdout
        self.assertIn("Відкликано", out)
        self.assertEqual(401, self.call(tok["access_token"]))

    # ---------- штатний вхід Claude ----------
    def test_full_flow_with_official_sdk_oauth_client(self):
        from mcp import ClientSession
        from mcp.client.auth import OAuthClientProvider, TokenStorage
        from mcp.client.streamable_http import streamablehttp_client
        from mcp.shared.auth import OAuthClientMetadata
        test = self

        class Mem(TokenStorage):
            tokens = client = None
            async def get_tokens(self): return self.tokens
            async def set_tokens(self, t): self.tokens = t
            async def get_client_info(self): return self.client
            async def set_client_info(self, c): self.client = c

        holder = {}

        async def redirect_handler(url):  # «браузер власника»: сторінка згоди + код із Termux
            st, _, page = http("GET", url)
            assert st == 200, page
            st, h, _ = test.approve(test.rid(page.decode()), test.consent())
            assert st == 302, st
            holder["loc"] = h["Location"]

        async def callback_handler():
            q = urllib.parse.parse_qs(urllib.parse.urlsplit(holder["loc"]).query)
            return q["code"][0], q.get("state", [None])[0]

        storage = Mem()
        provider = OAuthClientProvider(
            server_url=self.res,
            client_metadata=OAuthClientMetadata(client_name="Claude", redirect_uris=[CB],
                                                grant_types=["authorization_code", "refresh_token"],
                                                response_types=["code"], token_endpoint_auth_method="none"),
            storage=storage, redirect_handler=redirect_handler, callback_handler=callback_handler)

        async def run():
            async with streamablehttp_client(self.res, auth=provider) as (r, w, _):
                async with ClientSession(r, w) as s:
                    await s.initialize()
                    tools = await s.list_tools()
                    res = await s.call_tool("read_file", {"path": str(self.home / "AI" / "a.txt")})
                    return tools, res
        tools, res = asyncio.run(run())
        self.assertIn("list_roots", [t.name for t in tools.tools])
        self.assertIn("привіт", res.content[0].text)
        access = storage.tokens.access_token
        # файл OAuth закритий від інструментів; токенів і кодів немає в журналах
        st, _, b = http("POST", self.base + "/mcp", {"jsonrpc": "2.0", "id": 9, "method": "tools/call",
                        "params": {"name": "read_file", "arguments": {"path": str(self.home / ".pocket_mcp_oauth.json")}}},
                        headers={"Authorization": "Bearer " + access})
        self.assertTrue(json.loads(b)["result"]["isError"])
        logs = "".join(p.read_text(errors="replace") for p in self.home.rglob("*") if p.is_file() and p.suffix in (".log", ".md"))
        self.assertNotIn(access, logs)
        self.assertNotIn(self.admin, logs)

    def test_legacy_token_url_still_works(self):
        st, _, b = http("POST", f"{self.base}/{LEGACY}/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
        self.assertEqual(200, st)



class MigrationFrom641Test(unittest.TestCase):
    """Перехід 6.4.1 → 6.5.0: токени старого формату (без сесії, aud і id ШІ) більше не діють,
    а новий вхід після згоди працює (рев'ю Атласа)."""

    def test_old_641_tokens_rejected_and_new_login_works(self):
        home = Path(tempfile.mkdtemp())
        (home / "AI").mkdir()
        port = free()
        base = f"http://127.0.0.1:{port}"
        (home / ".pocket_mcp_agents.json").write_text(json.dumps({"public_url": base, "agents": {"claude": {
            "token": LEGACY, "id": "aid-1", "read": [str(home / "AI")], "write": []}}}))
        old_access, old_refresh = "old-access-" + "a" * 30, "old-refresh-" + "b" * 30
        h = lambda t: hashlib.sha256(t.encode()).hexdigest()
        far = time.time() + 86400
        (home / ".pocket_mcp_oauth.json").write_text(json.dumps({  # точний формат 6.4.1
            "clients": {"c_old": {"redirect_uris": [CB], "created": time.time(), "name": "Claude"}},
            "codes": {},
            "tokens": {h(old_access): {"agent": "claude", "cid": "c_old", "kind": "access", "exp": far},
                       h(old_refresh): {"agent": "claude", "cid": "c_old", "kind": "refresh", "exp": far}}}))
        env = dict(os.environ, HOME=str(home), POCKET_PORT=str(port), POCKET_ADMIN_PORT=str(free()))
        proc = subprocess.Popen([sys.executable, str(BRIDGE)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            for _ in range(100):
                try:
                    socket.create_connection(("127.0.0.1", port), .2).close(); break
                except OSError:
                    time.sleep(.05)
            st, _, _ = http("POST", base + "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
                            headers={"Authorization": "Bearer " + old_access})
            self.assertEqual(401, st)
            st, _, _ = http("POST", base + "/token", {"grant_type": "refresh_token", "client_id": "c_old",
                            "refresh_token": old_refresh}, form=True)
            self.assertEqual(400, st)
            # старий файл після першого звернення очищено від токенів без сесії
            self.assertEqual({}, json.loads((home / ".pocket_mcp_oauth.json").read_text())["tokens"])
            # новий штатний вхід працює
            t = OAuthTest()
            t.base, t.res, t.env = base, base + "/mcp", env
            cid, tok = t.login()
            st, _, _ = http("POST", base + "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
                            headers={"Authorization": "Bearer " + tok["access_token"]})
            self.assertEqual(200, st)
        finally:
            proc.terminate(); proc.wait(5)


if __name__ == "__main__":
    unittest.main()
