"""OAuth 2.1 для конектора claude.ai: повний вхід офіційним MCP SDK (OAuthClientProvider) + перевірки безпеки.
Запуск: pip install "mcp>=1.30,<2" && python bridge/tests/test_oauth.py"""
import asyncio, base64, hashlib, json, os, re, socket, subprocess, sys, tempfile, time, unittest
import urllib.error, urllib.parse, urllib.request
from pathlib import Path

BRIDGE = Path(__file__).resolve().parents[1] / "pocket_mcp.py"
TOKEN = "LegacyTokenLegacyTokenLegacy12345"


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
    req = urllib.request.Request(url, data=body, method=method, headers=h)
    opener = urllib.request.build_opener(NoRedirect)
    try:
        r = opener.open(req)
        return r.status, dict(r.headers), r.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()


class OAuthTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.home = Path(tempfile.mkdtemp())
        (cls.home / "AI").mkdir()
        (cls.home / "AI" / "a.txt").write_text("привіт")
        (cls.home / ".pocket_mcp_agents.json").write_text(json.dumps({"agents": {"claude": {
            "token": TOKEN, "read": [str(cls.home / "AI"), str(cls.home)], "write": []}}}))
        cls.port = free()
        env = dict(os.environ, HOME=str(cls.home), POCKET_PORT=str(cls.port), POCKET_ADMIN_PORT=str(free()))
        cls.proc = subprocess.Popen([sys.executable, str(BRIDGE)], env=env,
                                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(100):
            try:
                socket.create_connection(("127.0.0.1", cls.port), .2).close(); break
            except OSError:
                time.sleep(.05)
        cls.base = f"http://127.0.0.1:{cls.port}"
        cls.code = (cls.home / ".pocket_mcp_admin").read_text().strip()

    @classmethod
    def tearDownClass(cls):
        cls.proc.terminate(); cls.proc.wait(5)

    def register(self):
        st, _, b = http("POST", self.base + "/register",
                        {"redirect_uris": ["https://claude.ai/api/mcp/auth_callback"], "client_name": "Claude"})
        self.assertEqual(201, st)
        return json.loads(b)["client_id"]

    def authorize(self, cid, challenge, code=None):
        q = {"response_type": "code", "client_id": cid, "redirect_uri": "https://claude.ai/api/mcp/auth_callback",
             "code_challenge": challenge, "code_challenge_method": "S256", "state": "xyz",
             "resource": self.base + "/mcp"}
        st, _, page = http("GET", self.base + "/authorize?" + urllib.parse.urlencode(q))
        self.assertEqual(200, st)
        self.assertIn("pair_code", page.decode())
        return http("POST", self.base + "/authorize", {**q, "pair_code": code or self.code}, form=True)

    def test_01_unauthenticated_mcp_gets_401_with_metadata_pointer(self):
        st, h, _ = http("POST", self.base + "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}})
        self.assertEqual(401, st)
        self.assertIn('resource_metadata="', h.get("WWW-Authenticate", ""))
        st, _, b = http("GET", self.base + "/.well-known/oauth-protected-resource/mcp")
        self.assertEqual(self.base + "/mcp", json.loads(b)["resource"])
        st, _, b = http("GET", self.base + "/.well-known/oauth-authorization-server")
        meta = json.loads(b)
        self.assertEqual(["S256"], meta["code_challenge_methods_supported"])
        self.assertTrue(meta["registration_endpoint"].endswith("/register"))

    def test_02_wrong_code_and_bad_pkce_rejected(self):
        cid = self.register()
        verifier = "v" * 50
        ch = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
        st, _, _ = self.authorize(cid, ch, code="AAAA-BBBB-CCCC")
        self.assertEqual(403, st)
        st, h, _ = self.authorize(cid, ch)
        self.assertEqual(302, st)
        code = urllib.parse.parse_qs(urllib.parse.urlsplit(h["Location"]).query)["code"][0]
        st, _, b = http("POST", self.base + "/token", {"grant_type": "authorization_code", "code": code,
                        "client_id": cid, "redirect_uri": "https://claude.ai/api/mcp/auth_callback",
                        "code_verifier": "wrong" * 10}, form=True)
        self.assertEqual(400, st)
        # код одноразовий: навіть правильний verifier після невдалої спроби не спрацює
        st, _, _ = http("POST", self.base + "/token", {"grant_type": "authorization_code", "code": code,
                        "client_id": cid, "redirect_uri": "https://claude.ai/api/mcp/auth_callback",
                        "code_verifier": verifier}, form=True)
        self.assertEqual(400, st)

    def test_03_unregistered_redirect_rejected(self):
        cid = self.register()
        q = {"response_type": "code", "client_id": cid, "redirect_uri": "https://evil.example/cb",
             "code_challenge": "x", "code_challenge_method": "S256"}
        st, _, _ = http("GET", self.base + "/authorize?" + urllib.parse.urlencode(q))
        self.assertEqual(400, st)

    def test_04_full_flow_with_official_sdk_oauth_client(self):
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

        async def redirect_handler(url):  # «браузер власника»: відкриває сторінку й вводить код
            q = {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(url).query).items()}
            st, h, _ = http("POST", test.base + "/authorize", {**q, "pair_code": test.code}, form=True)
            assert st == 302, st
            holder["loc"] = h["Location"]

        async def callback_handler():
            q = urllib.parse.parse_qs(urllib.parse.urlsplit(holder["loc"]).query)
            return q["code"][0], q.get("state", [None])[0]

        storage = Mem()
        provider = OAuthClientProvider(
            server_url=self.base + "/mcp",
            client_metadata=OAuthClientMetadata(client_name="Claude", redirect_uris=["https://claude.ai/api/mcp/auth_callback"],
                                                grant_types=["authorization_code", "refresh_token"], response_types=["code"],
                                                token_endpoint_auth_method="none"),
            storage=storage, redirect_handler=redirect_handler, callback_handler=callback_handler)

        async def run():
            async with streamablehttp_client(self.base + "/mcp", auth=provider) as (r, w, _):
                async with ClientSession(r, w) as s:
                    init = await s.initialize()
                    tools = await s.list_tools()
                    res = await s.call_tool("read_file", {"path": str(self.home / "AI" / "a.txt")})
                    return init, tools, res
        init, tools, res = asyncio.run(run())
        self.assertEqual("pocket-agi", init.serverInfo.name)
        self.assertIn("list_roots", [t.name for t in tools.tools])
        self.assertIn("привіт", res.content[0].text)
        # секрети OAuth не читаються інструментами, токенів немає в журналі
        access = storage.tokens.access_token
        st, _, b = http("POST", self.base + "/mcp", {"jsonrpc": "2.0", "id": 9, "method": "tools/call",
                        "params": {"name": "read_file", "arguments": {"path": str(self.home / ".pocket_mcp_oauth.json")}}},
                        headers={"Authorization": "Bearer " + access})
        self.assertTrue(json.loads(b)["result"]["isError"])
        logs = "".join(p.read_text(errors="replace") for p in self.home.rglob("*") if p.is_file() and p.suffix in (".log", ".md"))
        self.assertNotIn(access, logs)
        self.assertNotIn(self.code, logs)
        # refresh: новий токен працює, старий refresh одноразовий
        refresh = storage.tokens.refresh_token
        st, _, b = http("POST", self.base + "/token", {"grant_type": "refresh_token", "refresh_token": refresh}, form=True)
        self.assertEqual(200, st)
        st, _, _ = http("POST", self.base + "/token", {"grant_type": "refresh_token", "refresh_token": refresh}, form=True)
        self.assertEqual(400, st)
        # access-токен не можна використати як refresh
        st, _, _ = http("POST", self.base + "/token", {"grant_type": "refresh_token", "refresh_token": access}, form=True)
        self.assertEqual(400, st)

    def test_05_legacy_token_url_still_works(self):
        st, _, b = http("POST", f"{self.base}/{TOKEN}/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
        self.assertEqual(200, st)
        self.assertTrue(json.loads(b)["result"]["tools"])

    def test_06_bruteforce_limited(self):
        cid = self.register()
        ch = "A" * 43
        codes = [self.authorize(cid, ch, code=f"BAD-{i}")[0] for i in range(6)]
        self.assertEqual([403] * 6, codes)
        st, _, page = self.authorize(cid, ch)  # навіть правильний код блокується на 10 хв
        self.assertEqual(403, st)
        self.assertIn("Забагато", page.decode())


if __name__ == "__main__":
    unittest.main()
