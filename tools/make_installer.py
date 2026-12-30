"""Збирає shtab_termux.py. Аргумент: git-версія, яка зараз стоїть на телефоні, і файл notion_sync.py звідти."""
import hashlib, pathlib, subprocess, sys
R = pathlib.Path(__file__).resolve().parent.parent
base, phone_sync, out = sys.argv[1:4]
sha = lambda b: hashlib.sha256(b).hexdigest()
old = lambda p: sha(subprocess.run(["git", "show", f"{base}:{p}"], cwd=R, capture_output=True, check=True).stdout)
FILES = {  # куди (від домашньої папки): [звідки, яка версія має стояти; "" — файлу ще немає]
    "pocket-agi/daemon/team.py": ["daemon/team.py", ""],
    "pocket-agi/daemon/messenger.py": ["daemon/messenger.py", ""],
    "pocket-agi/daemon/notion_sync.py": ["daemon/notion_sync.py", sha(pathlib.Path(phone_sync).read_bytes())],
    "pocket-agi/daemon/agi_hub.py": ["hub/agi_hub.py", old("hub/agi_hub.py")],
    "pocket_mcp.py": ["bridge/pocket_mcp.py", old("bridge/pocket_mcp.py")],
}
TESTS = ["daemon/tests/test_team.py", "daemon/tests/test_messenger.py", "hub/tests/test_hub_v2.py", "hub/tests/notion_sync.py"]
data = {k: (R / k).read_text(encoding="utf-8") for k in [v[0] for v in FILES.values()] + TESTS}
code = (R / "tools/installer_body.py").read_text(encoding="utf-8")
pathlib.Path(out).write_text(code.replace("FILES = None", f"FILES = {FILES!r}").replace("DATA = None", f"DATA = {data!r}"), encoding="utf-8")
print(sha(pathlib.Path(out).read_bytes()), out)
