"""Штаб 0.8.0, частина для Termux: Команда, месенджер, міст. Відкат: --undo"""
import hashlib, os, shutil, socket, subprocess, sys, tempfile, time
FILES = None
DATA = None
HOME = os.environ.get("SHTAB_HOME") or os.path.expanduser("~")
LIVE = "SHTAB_HOME" not in os.environ
B = os.path.join(HOME, "pocket-agi", "backups", "before_shtab_080")
BRIDGE = "pocket_mcp.py"
sha = lambda b: hashlib.sha256(b).hexdigest()
full = lambda f: os.path.join(HOME, f)


def get(f):
    return open(full(f), "rb").read() if os.path.exists(full(f)) else None


def put(f, data):
    t = full(f)
    with open(t + ".new", "wb") as o:
        o.write(data)
    if os.path.exists(t):
        shutil.copymode(t, t + ".new")
    os.replace(t + ".new", t)


def opened(port, wait):
    end = time.time() + wait
    while time.time() < end:
        try:
            socket.create_connection(("127.0.0.1", port), 1).close()
            return True
        except OSError:
            time.sleep(2)
    return False


def restart(pattern, port, wait):
    """Процес зупиняємо, а піднімають його демон (хаб) і start_mcp.sh (міст)."""
    if not LIVE or not opened(port, 1):
        return None
    subprocess.run(["pkill", "-f", pattern])
    time.sleep(3)
    return opened(port, wait)


def undo():
    for f, (_, was) in FILES.items():
        b = os.path.join(B, os.path.basename(f))
        if os.path.exists(b):
            put(f, open(b, "rb").read())
    restart(r"agi_hub\.py", 8091, 120)
    restart(r"python.*pocket_mcp\.py$", 8766, 40)


if "--undo" in sys.argv:
    undo()
    sys.exit("Повернуто стару версію")
new = {f: DATA[src].encode("utf-8") for f, (src, _) in FILES.items()}
todo, skip = [], []
for f, (_, was) in FILES.items():
    cur = get(f)
    if cur == new[f]:
        continue
    if (cur is None and was == "") or (cur is not None and sha(cur) == was):
        todo.append(f)
    elif f == BRIDGE:
        skip.append(f)
    else:
        sys.exit("НЕ ВСТАНОВЛЕНО: інша версія файлу " + f + ", нічого не змінено")
if not todo:
    print("Вже встановлено" + (", крім моста (інша версія)" if skip else "") + ". Робити нічого не треба")
    sys.exit(0)
print("Проганяю тести…", flush=True)
with tempfile.TemporaryDirectory() as d:
    for k, text in DATA.items():
        p = os.path.join(d, k)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        open(p, "w", encoding="utf-8").write(text)
    for part in ("daemon", "hub"):
        r = subprocess.run([sys.executable, "-W", "ignore", "-m", "unittest", "discover", "-s", "tests"],
                           cwd=os.path.join(d, part), capture_output=True, text=True)
        if r.returncode:
            print(r.stderr[-1500:])
            sys.exit("ТЕСТИ НЕ ПРОЙШЛИ: нічого не змінено")
os.makedirs(B, exist_ok=True)
for f in todo:
    cur = get(f)
    if cur is not None:
        open(os.path.join(B, os.path.basename(f)), "wb").write(cur)
for f in todo:
    put(f, new[f])
print("Файли стоять. Перезапускаю хаб (до 2 хв)…", flush=True)
hub = restart(r"agi_hub\.py", 8091, 120)
bridge = restart(r"python.*pocket_mcp\.py$", 8766, 40) if BRIDGE in todo else None
if hub is False or bridge is False:
    print("Не піднялось: " + ("хаб " if hub is False else "") + ("міст" if bridge is False else ""))
    undo()
    sys.exit("ПОВЕРНУТО СТАРУ ВЕРСІЮ")
if skip:
    print("УВАГА: міст іншої версії, його не чіпав. Claude й GPT поки не побачать месенджер.")
print("ГОТОВО: Штаб у Termux оновлено")
