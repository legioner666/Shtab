"""Екран телефона (v6.6.0): згода на кожну дію, один додаток, заборонені додатки, зміна екрана."""
import base64, json, os, struct, sys, time, unittest, zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import test_bridge as tb

APP = "org.demo.app"


def node(text, box, cls="Button", click="true", password="false", focused="false"):
    return (f'<node text="{text}" resource-id="" class="{cls}" package="PKG" content-desc="" clickable="{click}" '
            f'password="{password}" focused="{focused}" bounds="{box}"/>')


UI = "<?xml version='1.0'?><hierarchy>%s</hierarchy>UI hierchary dumped"
MAIN = UI % (node("Далі", "[0,0][100,100]") + node("Купити зараз", "[0,200][100,300]"))


class PhoneTest(tb.BridgeTest):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.state = cls.home / "fake.json"
        cls.env.update(POCKET_PHONE_SHELL=str(tb.HERE / "fake_phone.py"), FAKE_PHONE=str(cls.state))
        cls.set()
        cls.restart_bridge()

    @classmethod
    def set(cls, **kw):
        cls.state.write_text(json.dumps({"front": "app.shtab", "ui": MAIN, **kw}))

    def get(self):
        return json.loads(self.state.read_text())

    def change(self, **kw):
        self.state.write_text(json.dumps({**self.get(), **kw}))

    def setUp(self):
        self.set()
        self.admin("/agents/claude", {"phone": True, "enabled": True})
        self.tool("CL", "phone_stop")

    def ask(self, name, args):
        reply, err = self.tool("CL", name, {"why": "тест", **args})
        self.assertFalse(err, reply)
        return self.admin("/approvals")[1]["pending"][-1]

    def yes(self, item):
        self.change(front="app.shtab")  # власник зараз у «Штабі»
        st, r = self.admin(f"/approvals/{item['id']}/approve", {})
        self.assertEqual(st, 200, r)
        out = json.loads(self.tool("CL", "phone_status", {"wait": 20})[0])
        return {x["id"]: x["result"] for x in out["results"]}[item["id"]]

    def start(self):
        self.assertIn("дозвіл є", self.yes(self.ask("phone_start", {"app": APP})))

    def bad(self, name, args, part):
        reply, err = self.tool("CL", name, args)
        self.assertTrue(err, reply)
        self.assertIn(part, reply)

    def test_off_by_default(self):
        self.admin("/agents/claude", {"phone": False})
        self.assertFalse([t for t in self.tools("CL") if t.startswith("phone_")])

    def test_needs_consent(self):
        self.bad("phone_screen", {}, "немає дозволу")
        item = self.ask("phone_start", {"app": APP})
        self.assertIn(APP, item["arguments"]["title"])
        self.bad("phone_screen", {}, "немає дозволу")
        self.assertEqual(self.admin(f"/approvals/{item['id']}/reject", {})[0], 200)
        self.assertIn("відхилив", self.tool("CL", "phone_status")[0])
        self.bad("phone_screen", {}, "немає дозволу")

    def test_blocked_apps(self):
        for app in ("pl.pkobp.iko", "app.shtab", "com.termux", "moe.shizuku.privileged.api", "com.android.vending",
                    "com.google.android.apps.walletnfcrel", "com.android.settings", "bin.mt.plus"):
            self.bad("phone_start", {"app": app, "why": "x"}, "заборонений")
        self.bad("phone_start", {"app": "a.b;id", "why": "x"}, "назва пакета")
        self.assertNotIn("pkobp", self.tool("CL", "phone_apps")[0])

    def test_screen(self):
        self.start()
        _, r = self.http(self.mp, "/CL/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                                              "params": {"name": "phone_screen", "arguments": {}}})
        text, img = r["result"]["content"]
        self.assertIn("(25,25) Далі *", text["text"])
        png = base64.b64decode(img["data"])
        self.assertEqual(struct.unpack(">II", png[16:24]), (4, 3))
        n = struct.unpack(">I", png[33:37])[0]
        self.assertEqual(zlib.decompress(png[41:41 + n]), (b"\0" + bytes((10, 20, 30)) * 4) * 3)

    def test_other_things_on_screen(self):
        self.start()
        for bad in ({"front": "com.other.app"}, {"focus": "NotificationShade"}, {"extra": ["com.other.app/.Pop"]},
                    {"extra": ["pl.pkobp.iko overlay"]}):
            self.set(**{"front": APP, **bad})
            self.assertTrue(self.tool("CL", "phone_screen")[1], bad)
            self.assertTrue(self.tool("CL", "phone_act", {"action": "back", "why": "x"})[1], bad)

    def test_tap(self):
        self.start()
        item = self.ask("phone_act", {"action": "tap", "x": 25, "y": 25})
        self.assertEqual(item["arguments"]["title"], "Натиснути «Далі»")
        self.assertNotIn("inputs", self.get())
        self.bad("phone_act", {"action": "back", "why": "x"}, "ще чекає")
        self.assertIn("виконано", self.yes(item))
        self.assertEqual(self.get()["inputs"], [[APP, "input tap 50 50"]])
        self.assertEqual(self.admin(f"/approvals/{item['id']}/approve", {})[0], 404)

    def test_changed_screen_is_not_tapped(self):
        self.start()
        item = self.ask("phone_act", {"action": "tap", "text": "далі"})
        self.change(ui=UI % node("Видалити все", "[0,0][100,100]"))
        self.assertIn("екран змінився", self.yes(item))
        self.assertNotIn("inputs", self.get())

    def test_money_and_unknown(self):
        self.start()
        self.bad("phone_act", {"action": "tap", "x": 25, "y": 125, "why": "x"}, "оплату")
        item = self.ask("phone_act", {"action": "tap", "x": 400, "y": 400})
        self.assertIn("⚠️", item["arguments"]["title"])

    def test_type(self):
        self.start()
        self.bad("phone_act", {"action": "type", "text": "a", "why": "x"}, "текстового поля")
        self.change(ui=UI % node("", "[0,0][100,100]", password="true", focused="true"))
        self.bad("phone_act", {"action": "type", "text": "a", "why": "x"}, "пароля")
        self.change(ui=UI % node("", "[0,0][100,100]", focused="true"))
        self.assertIn("виконано", self.yes(self.ask("phone_act", {"action": "type", "text": "a b; reboot 'x"})))
        self.assertEqual(self.get()["inputs"][0][1], "input text 'a%sb;%sreboot%s'\"'\"'x'")

    def test_rights_removed(self):
        self.start()
        item = self.ask("phone_act", {"action": "swipe", "direction": "up"})
        self.admin("/agents/claude", {"phone": False})
        self.assertEqual(self.admin(f"/approvals/{item['id']}/approve", {})[0], 400)
        self.assertNotIn("inputs", self.get())

    def test_wrong_app_opens(self):
        self.start()
        item = self.ask("phone_act", {"action": "enter"})
        self.change(redirect="com.other.app")
        self.assertIn("НЕ виконано", self.yes(item))
        self.assertNotIn("inputs", self.get())

    def test_shizuku_off(self):
        self.set(dead=True)
        self.bad("phone_apps", {}, "Shizuku")

    def test_log_has_no_typed_text(self):
        self.start()
        self.change(ui=UI % node("", "[0,0][100,100]", focused="true"))
        self.yes(self.ask("phone_act", {"action": "type", "text": "PRIVATE1", "why": "PRIVATE2"}))
        self.assertNotIn("PRIVATE", (self.home / "pocket_mcp_log.md").read_text())


if __name__ == "__main__":
    # лише тести екрана, без успадкованих
    s = unittest.TestSuite(PhoneTest(n) for n in vars(PhoneTest) if n.startswith("test_"))
    sys.exit(not unittest.TextTestRunner(verbosity=2).run(s).wasSuccessful())
