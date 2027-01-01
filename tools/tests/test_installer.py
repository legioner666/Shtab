"""Встановлювач: оновлення поверх оновлення, повний відкат, чужий файл. python -m unittest discover -s tests (з папки tools/)."""
import contextlib, glob, importlib.util, io, os, shutil, subprocess, sys, tempfile, time, unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parent.parent.parent


class Installer(unittest.TestCase):
    def setUp(self):
        self.home = Path(tempfile.mkdtemp(prefix="phone_")); self.addCleanup(shutil.rmtree, self.home)
        self.repo = self.home / "repo"
        for d in ("bridge", "daemon", "hub", "tools"):
            shutil.copytree(ROOT / d, self.repo / d, ignore=shutil.ignore_patterns("__pycache__"))
        (self.home / "pocket-agi" / "daemon" / "run").mkdir(parents=True)
        with mock.patch.dict(os.environ, SHTAB_HOME=str(self.home)):        # процеси телефона не чіпаємо
            spec = importlib.util.spec_from_file_location("installer", self.repo / "tools" / "shtab_termux.py")
            self.m = importlib.util.module_from_spec(spec); spec.loader.exec_module(self.m)
        self.old = {}
        for f, (src, known) in self.m.FILES.items():
            if None not in known:
                self.old[f] = f"# стара версія {f}\n".encode(); (self.home / f).write_bytes(self.old[f])
                known.append(self.m.sha(self.old[f]))

    def run_it(self, *args):
        """Тести частин уже пройшли окремо, тож тут лише їхній успіх."""
        out = io.StringIO()
        with contextlib.redirect_stdout(out), mock.patch.object(self.m.subprocess, "run", return_value=mock.Mock(returncode=0)):
            try: self.m.main(list(args))
            except SystemExit as e: print(e.code, file=out)
        return out.getvalue()

    def state(self): return {f: (self.home / f).read_bytes() if (self.home / f).exists() else None for f in self.m.FILES}
    def repo_state(self): return {f: (self.repo / v[0]).read_bytes() for f, v in self.m.FILES.items()}

    def test_next_update_and_undo(self):
        self.assertIn("Готово", self.run_it()); first = self.state(); self.assertEqual(self.repo_state(), first)
        self.assertIn("Уже встановлено", self.run_it())
        hub = self.repo / "hub" / "agi_hub.py"; hub.write_text(hub.read_text() + "# 2.3.1\n")
        self.assertIn("Готово", self.run_it()); self.assertEqual(self.repo_state(), self.state())      # свій файл упізнано
        self.assertIn("Повернуто", self.run_it("--undo")); self.assertEqual(first, self.state())       # а не суміш двох версій

    def test_undo_of_the_first_install(self):
        self.run_it(); self.run_it("--undo")
        self.assertEqual(self.old, {f: b for f, b in self.state().items() if f in self.old})
        self.assertIn("Готово", self.run_it())

    def test_failed_update_keeps_the_way_back(self):
        self.run_it(); first = self.state()
        hub = self.repo / "hub" / "agi_hub.py"; hub.write_text(hub.read_text() + "# зламана\n")
        with mock.patch.object(self.m, "restart_all", return_value=(False, None)):
            self.assertIn("Повернуто стару версію", self.run_it())
        self.assertEqual(first, self.state()); self.run_it("--undo")
        self.assertEqual(self.old, {f: b for f, b in self.state().items() if f in self.old})

    def test_process_is_found_however_it_was_started(self):
        f = self.home / "довгий_хаб.py"; f.write_text("import time; time.sleep(30)")
        ld = (glob.glob("/lib64/ld-linux-*.so.*") + glob.glob("/lib/ld-linux-*.so.*"))[:1]       # так само Android запускає через linker64
        runs = [subprocess.Popen([*pre, os.path.realpath(sys.executable), str(f)]) for pre in ([], ld)]
        runs.append(subprocess.Popen(["sh", "-c", "sleep 30; true", str(f)]))                     # чужий процес із тією самою назвою
        try:
            time.sleep(0.5); self.assertEqual({r.pid for r in runs[:2]}, set(self.m.pids(f.name)))
        finally:
            for r in runs: r.kill(); r.wait()

    def test_foreign_file_is_not_touched(self):
        f = self.home / "pocket-agi/daemon/agi_hub.py"; f.write_text("# хтось змінив сам\n"); before = self.state()
        self.assertIn("незнайомої версії", self.run_it()); self.assertEqual(before, self.state())


if __name__ == "__main__":
    unittest.main()
