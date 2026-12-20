"""Рукостискання конектора Claude з мостом: офіційний MCP SDK (python-httpx), як у claude.ai.
initialize → notifications/initialized → tools/list → tools/call; журнал без токена.
Запуск: pip install "mcp>=1.30,<2" && python bridge/tests/test_connector.py"""
import asyncio, json, os, socket, subprocess, sys, tempfile, time, unittest
from pathlib import Path

BRIDGE = Path(__file__).resolve().parents[1] / "pocket_mcp.py"
TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz012345"


def free():
    s = socket.socket(); s.bind(("127.0.0.1", 0)); p = s.getsockname()[1]; s.close(); return p


class ConnectorTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.home = Path(tempfile.mkdtemp())
        for d in ("AI", ".secrets"):
            (cls.home / d).mkdir()
        (cls.home / "AI" / "a.txt").write_text("привіт")
        (cls.home / ".pocket_mcp_agents.json").write_text(json.dumps({"agents": {"claude": {
            "token": TOKEN, "read": [str(cls.home / "AI")], "write": []}}}))
        cls.port = free()
        env = dict(os.environ, HOME=str(cls.home), POCKET_PORT=str(cls.port), POCKET_ADMIN_PORT=str(free()))
        cls.proc = subprocess.Popen([sys.executable, str(BRIDGE)], env=env,
                                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(100):
            try:
                socket.create_connection(("127.0.0.1", cls.port), .2).close(); break
            except OSError:
                time.sleep(.05)

    @classmethod
    def tearDownClass(cls):
        cls.proc.terminate(); cls.proc.wait(5)

    def test_full_handshake_with_official_sdk(self):
        from mcp import ClientSession
        from mcp.client.streamable_http import streamablehttp_client

        async def run():
            async with streamablehttp_client(f"http://127.0.0.1:{self.port}/{TOKEN}/mcp") as (r, w, _):
                async with ClientSession(r, w) as s:
                    init = await s.initialize()
                    tools = await s.list_tools()
                    roots = await s.call_tool("list_roots", {})
                    return init, tools, roots
        init, tools, roots = asyncio.run(run())
        self.assertIn(init.protocolVersion, ("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"))
        self.assertIn("list_roots", [t.name for t in tools.tools])
        self.assertFalse(roots.isError)
        log = (self.home / "mcp_logs" / "requests.log").read_text()
        self.assertIn("rpc=initialize", log)
        self.assertIn("rpc=notifications/initialized", log)
        self.assertIn("rpc=tools/list", log)
        self.assertNotIn(TOKEN, log)

    def test_unknown_protocol_version_gets_supported_one(self):
        import urllib.request
        body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize",
                           "params": {"protocolVersion": "1999-01-01", "capabilities": {},
                                      "clientInfo": {"name": "x", "version": "1"}}}).encode()
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/{TOKEN}/mcp", data=body,
                                     headers={"Content-Type": "application/json",
                                              "Accept": "application/json, text/event-stream"})
        with urllib.request.urlopen(req) as r:
            self.assertEqual("2025-06-18", json.loads(r.read())["result"]["protocolVersion"])
            self.assertTrue(r.headers.get("Mcp-Session-Id"))


if __name__ == "__main__":
    unittest.main()
