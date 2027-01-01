"""Команда: пауза, теми, питання до Claude. python3 -m unittest discover -s tests (з папки daemon/)."""
import os, sys, tempfile, time, unittest, urllib.error
from unittest import mock
RUN = tempfile.mkdtemp(prefix="teamtest_")
os.environ.update(AGI_DIR=RUN, DAEMON_DIR=os.path.join(RUN, "daemon"))
os.makedirs(os.path.join(RUN, "daemon", "run")); os.makedirs(os.path.join(RUN, "logs"))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import notion_sync as ns  # noqa: E402
import team as tm  # noqa: E402


class Base(unittest.TestCase):
    def setUp(self):
        for f in (ns.TEAM.path, ns.CHAT_STATE, ns.CHAT_RATE, os.path.join(ns.DD, "run", "chat_outbox.json")):
            if os.path.exists(f): os.remove(f)
        self.msgs, self.prompts, self.answers, self.n = [], [], [], 0
        def post(author, to, text):
            return self.add(author, to, text)
        def llm(messages, temperature=0.4):
            self.prompts.append(messages)
            return self.answers.pop(0) if self.answers else f"Думка номер {len(self.prompts)}: " + "абвгдежз"[len(self.prompts)] * 40
        for name, f in dict(chat_post=post, llama_chat=llm, chat_list=lambda n=60: list(self.msgs)[-n:],
                            core_busy=lambda: False, facts=lambda: "ФАКТИ.").items():
            p = mock.patch.object(ns, name, f); p.start(); self.addCleanup(p.stop)

    def add(self, author, to, text, ago=0):
        self.n += 1
        m = {"id": f"m{self.n}", "author": author, "to": to, "text": text,
             "time": time.strftime("%Y-%m-%dT%H:%M:00.000Z", time.gmtime(time.time() - ago))}
        self.msgs.append(m); return m

    def said(self, to=None):
        return [m["text"] for m in self.msgs if m["author"] == "Pocket AGI" and (to is None or m["to"] == to)]

    def start(self, who=("Pocket AGI", "Claude"), limit=2):
        t = ns.TEAM.start("Як покращити канал", list(who), limit)
        self.add("Власник", "Усім", tm.announcement(t)); return t


class Talk(Base):
    def test_full_talk_then_summary(self):
        self.start(); ns.chat(True)
        self.assertEqual(1, len(self.said("Усім")))
        self.assertIn("Як покращити канал", self.prompts[0][0]["content"])
        ns.chat(True); self.assertEqual(1, len(self.said()))            # сам із собою не говорить
        self.add("Claude", "Усім", "Моя думка: перші дві секунди."); ns.chat(True)
        self.assertEqual(2, len(self.said("Усім")))
        self.assertIn("перші дві секунди", str(self.prompts[-1]))
        ns.talk_close(); self.assertIsNotNone(ns.TEAM.active())          # Claude ще має слово
        self.add("Claude", "Усім", "Друга думка."); ns.chat(True)
        self.assertEqual(2, len(self.said("Усім")))                      # ліміт
        ns.talk_close(); ns.talk_close()
        self.assertEqual(1, sum(x.startswith("🧵 Підсумок") for x in self.said("Власник")))
        self.assertIsNone(ns.TEAM.active())

    def test_one_answer_for_burst(self):
        self.start(); ns.chat(True)
        for i in range(3): self.add("Claude", "Усім", f"Думка {i}")
        ns.chat(True); self.assertEqual(2, len(self.said())); ns.chat(True); self.assertEqual(2, len(self.said()))

    def test_stop_and_not_invited(self):
        t = self.start(); ns.TEAM.finish(t["id"], "stopped"); self.add("Власник", "Усім", "⛔ Тему зупинено")
        ns.chat(True); ns.talk_close(); self.assertEqual([], self.said())
        self.start(who=("Claude", "GPT")); ns.chat(True); self.assertEqual([], self.said())

    def test_closing_and_timeout(self):
        t = self.start(); ns.TEAM.finish(t["id"], "closing"); ns.talk_close()
        self.assertIn("не встиг", self.said("Власник")[0])
        t = self.start(); self.assertTrue(tm.is_over(t, self.msgs, time.time() + tm.MAX_AGE + 99))

    def test_only_one_and_validation(self):
        self.start()
        for a in (("x", ["Claude"], 2),): self.assertRaises(ValueError, ns.TEAM.start, *a)
        ns.TEAM.finish(ns.TEAM.active()["id"], "done")
        for a in (("", ["Claude"], 2), ("x", ["Хтось"], 2), ("x", ["Claude"], 9)): self.assertRaises(ValueError, ns.TEAM.start, *a)

    def test_owner_still_answered_during_talk(self):
        self.start(limit=1); ns.chat(True); self.add("Власник", "Pocket AGI", "Ти тут?"); ns.chat(True)
        self.assertEqual(1, len(self.said("Власник")))


class Rules(Base):
    def test_pause(self):
        self.add("Власник", "Pocket AGI", "Привіт"); ns.TEAM.pause(True); ns.chat(True)
        with mock.patch.object(ns, "query_new", side_effect=AssertionError): self.assertEqual(0, ns.pull())
        self.assertEqual([], self.said()); ns.TEAM.pause(False); ns.chat(True); self.assertEqual(1, len(self.said("Власник")))

    def test_ai_thanks_do_not_loop(self):
        self.add("Claude", "Pocket AGI", "Дякую, все гаразд."); ns.chat(True); self.assertEqual([], self.said())
        self.add("Claude", "Pocket AGI", "Скільки буде 2 + 2?"); ns.chat(True); self.assertEqual(1, len(self.said("Claude")))
        self.add("GPT", "Усім", "Моя думка?"); ns.chat(True); self.assertEqual(1, len(self.said()))

    def test_ask_claude(self):
        self.answers = ["Точно не знаю, спитаю.\n@Claude: Яка столиця Бутану?"]
        self.add("Власник", "Pocket AGI", "Столиця Бутану?"); ns.chat(True)
        self.assertEqual(["Точно не знаю, спитаю."], self.said("Власник")); self.assertEqual(["Яка столиця Бутану?"], self.said("Claude"))
        for _ in range(5): self.add("Pocket AGI", "Claude", "питання?")
        self.answers = ["Не знаю.\n@GPT: А це?"]; self.add("Власник", "Pocket AGI", "А ще?"); ns.chat(True)
        self.assertEqual([], self.said("GPT"))

    def test_old_rules_kept(self):
        self.add("Власник", "Усім", "Б"); ns.chat(True); self.assertEqual(1, len(self.said("Власник")))
        self.add("Власник", "Claude", "Ти де?"); ns.chat(True); self.assertEqual(1, len(self.said()))


class Delivery(Base):
    """Відповідь, яку модель уже склала, не губиться через зв'язок і не приходить двічі."""
    def fail_once(self, error, arrived=False):
        real, left = ns.chat_post, [1]
        def post(author, to, text):
            if left:
                left.pop()
                if arrived: real(author, to, text)
                raise error
            return real(author, to, text)
        p = mock.patch.object(ns, "chat_post", post); p.start(); self.addCleanup(p.stop)

    def test_answer_waits_for_the_connection(self):
        self.fail_once(urllib.error.URLError("x")); self.add("Власник", "Pocket AGI", "Ти тут?")
        with self.assertRaises(urllib.error.URLError): ns.chat(True)
        self.assertEqual([], self.said()); ns.chat(True); ns.chat(True)
        self.assertEqual((1, 1), (len(self.said("Власник")), len(self.prompts)))       # модель удруге не питали

    def test_arrived_answer_is_not_doubled(self):
        self.fail_once(TimeoutError(), arrived=True); self.add("Власник", "Pocket AGI", "Ти тут?")
        with self.assertRaises(TimeoutError): ns.chat(True)
        ns.chat(True); self.assertEqual(1, len(self.said()))

    def test_refused_answer_does_not_block_the_next(self):
        self.fail_once(ns.ApiError(400, "validation")); self.add("Власник", "Pocket AGI", "Раз?"); ns.chat(True)
        self.add("Власник", "Pocket AGI", "Два?"); ns.chat(True); self.assertEqual(1, len(self.said()))

    def test_summary_waits_too(self):
        t = self.start(); ns.TEAM.finish(t["id"], "closing"); self.fail_once(urllib.error.URLError("x"))
        with self.assertRaises(urllib.error.URLError): ns.talk_close()
        ns.chat(True); ns.talk_close()
        self.assertEqual(1, sum(x.startswith("🧵 Підсумок") for x in self.said("Власник")))

    def test_private_chats_work_without_notion(self):
        called = []
        with mock.patch.object(ns, "events", side_effect=ns.ApiError(401, "x")), mock.patch.object(ns, "reconcile", lambda: 0), \
                mock.patch.object(ns, "messenger", lambda: called.append(1)), mock.patch.object(ns, "initiative", lambda: 0):
            with self.assertRaises(ns.ApiError): ns.social()
        self.assertEqual([1], called)


if __name__ == "__main__":
    unittest.main()
