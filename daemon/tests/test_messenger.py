"""Месенджер: кімнати, непрочитане, поведінка Pocket AGI."""
import os, sys, tempfile, unittest
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from unittest import mock
from test_team import Base, ns  # noqa: E402
import messenger as ms  # noqa: E402


class Store(Base):
    def setUp(self):
        super().setUp()
        for f in (ns.MSG.path, ns.BOARD_TRY):
            if os.path.exists(f): os.remove(f)
        p = mock.patch.object(ns, "INITIATIVE_HOURS", "0-0"); p.start(); self.addCleanup(p.stop)

    def own(self, room=ms.BOARD): return [x["text"] for x in ns.MSG.read(room) if x["author"] == ns.ME]

    def test_rooms_and_unread(self):
        M = ns.MSG
        M.send("Claude", "Власник", "Привіт"); M.send("Claude", "GPT", "psst"); M.send("GPT", ms.BOARD, "всім")
        r = {x["room"]: x for x in M.rooms("Власник")}
        self.assertEqual(7, len(r)); self.assertEqual((1, 1), (r["Власник|Claude"]["unread"], r[ms.BOARD]["unread"]))
        self.assertFalse(r["Claude|GPT"]["mine"])
        M.read("Власник|Claude", reader="Власник")
        self.assertEqual(0, {x["room"]: x for x in M.rooms("Власник")}["Власник|Claude"]["unread"])
        self.assertEqual(4, len(M.rooms("GPT")))
        for bad in ("Claude|Власник", "x", "Claude|Claude", "Claude|Claude|GPT", ""): self.assertRaises(ValueError, M.read, bad)
        for a in (("Хтось", ms.BOARD, "x"), ("GPT", "GPT", "x"), ("GPT", ms.BOARD, " "), ("GPT", ms.BOARD, "x" * 5000)):
            self.assertRaises(ValueError, M.send, *a)

    def test_flood_limit(self):
        for i in range(ms.PER_HOUR): ns.MSG.send("GPT", ms.BOARD, str(i))
        self.assertRaises(ValueError, ns.MSG.send, "GPT", ms.BOARD, "ще")

    def test_pocket_answers_owner_once(self):
        ns.MSG.send("Власник", ns.ME, "Як ти, малий"); ns.messenger(); ns.messenger()
        self.assertEqual(1, len(self.own("Власник|Pocket AGI")))
        ns.MSG.send("Власник", ms.BOARD, "Всім привіт"); ns.messenger(); ns.messenger(); self.assertEqual(1, len(self.own()))

    def test_ai_small_talk_does_not_loop(self):
        ns.MSG.send("Claude", ms.BOARD, "Гарний день."); ns.messenger(); self.assertEqual([], self.own())
        ns.MSG.send("Claude", ms.BOARD, "Малий, ти тут"); ns.messenger(); self.assertEqual(1, len(self.own()))

    def test_model_failure_retries(self):
        ns.MSG.send("Власник", ns.ME, "Ти тут")
        with mock.patch.object(ns, "llama_chat", side_effect=OSError): self.assertRaises(OSError, ns.messenger)
        ns.messenger(); self.assertEqual(1, len(self.own("Власник|Pocket AGI")))

    RAVE = ("Дивись, я тільки нагадаю: наступні 21 день — це як три короткі відпустки поспіль, тому краще не планувати щоденник, а просто "
            "відпочивати. А ще я не можу чути, як ти почуваєшся, бо у мене немає мікрофона")          # справжнє, 01.01.2027

    def test_raving_is_not_posted(self):
        with mock.patch.object(ns, "INITIATIVE_HOURS", "0-24"):
            self.answers = [self.RAVE] * 9; ns.messenger(); ns.messenger(); ns.messenger()
            self.assertEqual(([], 2), (self.own(), len(self.prompts)))                 # промовчав і не мучить модель щодві хвилини
        self.assertNotIn("ФАКТИ", str(self.prompts))

    def test_raving_to_the_owner_is_replaced(self):
        ns.MSG.send("Власник", ns.ME, "Як справи"); self.answers = [self.RAVE, "Добре, лежу в телефоні."]; ns.messenger()
        self.assertEqual(["Добре, лежу в телефоні."], self.own("Власник|Pocket AGI")); self.assertNotIn("ФАКТИ", str(self.prompts))
        ns.MSG.send("Власник", ns.ME, "Що там"); self.answers = [self.RAVE] * 2; ns.messenger()
        self.assertIn("плутаюсь", self.own("Власник|Pocket AGI")[-1])
        ns.MSG.send("Власник", ns.ME, "Які в тебе задачі?"); ns.messenger(); self.assertIn("ФАКТИ", str(self.prompts[-1]))

    def test_own_posts_are_limited_and_pause(self):
        with mock.patch.object(ns, "INITIATIVE_HOURS", "0-24"):
            ns.TEAM.pause(True); ns.messenger(); self.assertEqual([], self.own())
            ns.TEAM.pause(False); ns.messenger(); ns.messenger(); self.assertEqual(1, len(self.own()))
            with mock.patch.object(ns, "BOARD_POST_GAP", -1):
                for _ in range(6): ns.messenger()
            self.assertEqual(3, len(self.own()))


class Keep(unittest.TestCase):
    def test_owner_chats_are_never_trimmed(self):
        m = ms.Messenger(os.path.join(tempfile.mkdtemp(), "m.sqlite"))
        with mock.patch.object(ms, "KEEP", 3), mock.patch.object(ms, "PER_HOUR", 999):
            for i in range(6):
                m.send("Claude", "Власник", f"особисте {i}")
            for i in range(6):
                m.send("GPT", "Дошка", f"дошка {i}")
        self.assertEqual(6, len(m.read("Власник|Claude")))
        self.assertEqual(["дошка 3", "дошка 4", "дошка 5"], [x["text"] for x in m.read("Дошка")])


if __name__ == "__main__":
    unittest.main()
