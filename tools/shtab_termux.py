#!/usr/bin/env python3
"""Штаб, частина для Termux: демон, хаб і міст однією командою.

  python shtab_termux.py <коміт>    встановити цю версію з GitHub (legioner666/Shtab)
  python shtab_termux.py --undo     повернути те, що стояло до встановлення

Порядок: завантажити → звірити версії на телефоні → прогнати тести → зробити копію → поставити → перезапустити →
перевірити, що все відповідає. Невдача до встановлення нічого не змінює, після — повертає стару версію.
"""
import hashlib
import json
import os
import re
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request

SOURCE = "https://raw.githubusercontent.com/legioner666/Shtab/{}/{}"
HOME = os.environ.get("SHTAB_HOME") or os.path.expanduser("~")
LIVE = "SHTAB_HOME" not in os.environ        # у перевірці на комп'ютері процеси не чіпаємо
BACKUPS = os.path.join(HOME, "pocket-agi", "backups", "shtab")          # по папці на кожне встановлення
MINE = os.path.join(HOME, "pocket-agi", "daemon", "run", "shtab_installed.json")      # суми файлів, які ставив цей скрипт
BRIDGE = "pocket_mcp.py"
# Куди → звідки й які версії могли там стояти до цього скрипта (None — файлу ще немає); свої він пам'ятає сам (MINE).
# Незнайомий файл не перезаписуємо: можливо, його змінив хтось інший, і та робота пропала б.
# Нові модулі — першими, щоб демон не застав пів набору.
FILES = {
    "pocket-agi/daemon/tasklog.py": ("daemon/tasklog.py", [None]),
    "pocket-agi/daemon/team.py": ("daemon/team.py", [None, "fbc61d473083c4309919c24434fca9858823cb24f0c48f6d0ac7ff2176a73d4f"]),
    "pocket-agi/daemon/messenger.py": ("daemon/messenger.py", [None, "443a079384805e7eabfe3f665beff898c7279a64dfad06dd43bbe411bcc82b24"]),
    "pocket-agi/daemon/notion_sync.py": ("daemon/notion_sync.py", [
        "77c3a38f43877377895c4035fbdc4b1d5847b23bf4d371cd08a7cb0bc2085655",      # телефон, 30.12.2026
        "a0e52ebdf011f6882677932516973817f05f2a6205692461cd7a1b1e1f82e712"]),    # 0.8.0
    "pocket-agi/daemon/agi_hub.py": ("hub/agi_hub.py", [
        "646f453a16f160a8266ab79dc9a60a5494d984409fdc3d649559dc9ac7dc0aa7",      # телефон, хаб 2.1
        "4066c35497989454b7b2595f6a9c765eee757a64a63075640d461475c0352e4b"]),    # 2.2.0
    BRIDGE: ("bridge/pocket_mcp.py", [
        "9f8ab9150c993683cfbf6a7d6c0aa75d0a434ec39a11d4b8b091021cfcd181f5",      # 6.5.0
        "dc9619a2370e51112ebe66e562a35c271ceae3c964ff446c12c0cfb19bfbc577",      # 6.6.0 (команда)
        "c24fc63a69e0b28868595b621c16f0b042d57c991cc4c82a0ca75f44f858d447"]),    # 6.6.0 (екран)
}
TESTS = ["daemon/tests/test_messenger.py", "daemon/tests/test_team.py", "daemon/tests/test_tasks.py",
         "hub/tests/notion_sync.py", "hub/tests/test_hub_v2.py"]
full = lambda f: os.path.join(HOME, f)
sha = lambda b: hashlib.sha256(b).hexdigest()


def stop(text):
    sys.exit("\n❌ " + text)


def sources(ref):
    """Файли поруч із цим скриптом (копія сховища) або з GitHub, саме з указаного коміту."""
    here = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    names = [v[0] for v in FILES.values()] + TESTS
    if not ref and os.path.isfile(os.path.join(here, "hub", "agi_hub.py")):
        return {n: open(os.path.join(here, n), "rb").read() for n in names}
    if not re.fullmatch(r"[0-9a-f]{40}", ref or ""):
        stop("Потрібен номер коміту: python shtab_termux.py <40 знаків>")
    out = {}
    for n in names:
        for left in (2, 1, 0):
            try:
                with urllib.request.urlopen(SOURCE.format(ref, n), timeout=30) as r:
                    out[n] = r.read()
                break
            except OSError as e:
                if not left:
                    stop(f"Не завантажилось: {n} ({e}). Нічого не змінено, спробуй ще раз.")
                time.sleep(3)
    return out


def read(f):
    return open(full(f), "rb").read() if os.path.exists(full(f)) else None


def put(f, data):
    t = full(f)
    with open(t + ".new", "wb") as o:
        o.write(data)
        o.flush()
        os.fsync(o.fileno())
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
            time.sleep(1)
    return False


def answer(url, header, path):
    """Версія, яку каже про себе запущений сервіс."""
    try:
        code = open(path).read().strip()
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(
                urllib.request.Request(url, headers={header: code}), timeout=10) as r:
            return json.load(r).get("version", "")
    except (OSError, ValueError):
        return ""


def pids(script):
    """Процеси Python, що виконують саме цей файл. Android може запускати їх через linker64, тож на початок рядка не зважаємо."""
    out = []
    for p in filter(str.isdigit, os.listdir("/proc")):
        try:
            with open(f"/proc/{p}/cmdline", "rb") as f:
                argv = [os.path.basename(x) for x in f.read().decode("utf-8", "replace").rstrip("\0 ").split("\0")]
            with open(f"/proc/{p}/comm") as f:
                comm = f.read()
        except OSError:
            continue
        if argv[-1] == script and int(p) != os.getpid() and any(x.startswith("python") for x in argv[:-1] + [comm]):
            out.append(int(p))
    return out


def restart(script, port, wait, check, want):
    """Процес зупиняємо, а піднімають його демон (хаб) і start_mcp.sh (міст). None — він і не працював."""
    if not LIVE or not opened(port, 1):
        return None
    old = pids(script)
    if not old:
        print(f"⚠️ Порт {port} відповідає, але процесу {script} не знайдено", flush=True)
        return False
    for p in old:
        try:
            os.kill(p, signal.SIGTERM)
        except OSError as e:
            print(f"⚠️ {script}: процес {p} не зупинився ({e})", flush=True)
    end = time.time() + wait
    while time.time() < end:
        time.sleep(2)
        if opened(port, 1) and (not want or check() == want):
            return True
    print(f"⚠️ {script}: за {wait} с відповідає версія «{check()}», а потрібна «{want}»", flush=True)
    return False


def restart_all(hub="", bridge="", with_bridge=True):
    a = restart("agi_hub.py", 8091, 150, lambda: answer(
        "http://127.0.0.1:8091/api/ping", "X-Hub-Token", full("pocket-agi/daemon/run/hub_token")), hub)
    b = restart("pocket_mcp.py", 8766, 60, lambda: answer(
        "http://127.0.0.1:8766/admin/status", "X-Admin-Token", full(".pocket_mcp_admin")), bridge) if with_bridge else None
    return a, b


def undo():
    """Усі файли — такі, як перед останнім встановленням, а не суміш версій."""
    last = max(os.listdir(BACKUPS), default="") if os.path.isdir(BACKUPS) else ""
    done = 0
    for f in FILES:
        b = os.path.join(BACKUPS, last, os.path.basename(f))
        if last and os.path.exists(b):
            put(f, open(b, "rb").read())
            done += 1
    if done:
        restart_all()
    return done


def mine():
    try:
        with open(MINE) as f:
            return set(json.load(f))
    except (OSError, ValueError, TypeError):
        return set()


def version(code, name):
    return re.search(name + r' = "([^"]+)"', code.decode())[1]


def main(argv):
    if "--undo" in argv:
        sys.exit("Повернуто попередню версію" if undo() else "Копії немає: повертати нічого")
    print("1/5 Завантажую…", flush=True)
    data = sources(argv[0] if argv else "")
    print("2/5 Звіряю версії на телефоні", flush=True)
    todo, skip, own = [], [], mine()
    for f, (src, known) in FILES.items():
        cur = read(f)
        if cur == data[src]:
            continue
        if (sha(cur) if cur is not None else None) in own.union(known):
            todo.append(f)
        elif f == BRIDGE:
            skip.append(f)                  # міст міг оновити хтось інший; решта працює і без нього
        else:
            stop(f"Не встановлено: {f} на телефоні незнайомої версії. Нічого не змінено. Надішли це Claude.")
    if not todo:
        sys.exit("✅ Уже встановлено, робити нічого не треба" + (" (міст іншої версії, його не чіпав)" if skip else ""))
    print("3/5 Проганяю тести", flush=True)
    clean = {k: v for k, v in os.environ.items() if not k.startswith(("AGI", "DAEMON", "NOTION", "CHAT", "HUB", "SHTAB", "LLAMA"))}
    with tempfile.TemporaryDirectory() as d:
        for n, b in data.items():
            os.makedirs(os.path.dirname(os.path.join(d, n)), exist_ok=True)
            open(os.path.join(d, n), "wb").write(b)
        for part in ("daemon", "hub"):
            r = subprocess.run([sys.executable, "-W", "ignore", "-m", "unittest", "discover", "-s", "tests"],
                               cwd=os.path.join(d, part), capture_output=True, text=True, env=clean)
            if r.returncode:
                print(r.stderr[-1500:])
                stop("Тести не пройшли. Нічого не змінено. Надішли цей текст Claude.")
    print("4/5 Роблю копію і ставлю", flush=True)
    sec, ns = divmod(time.time_ns(), 10 ** 9)        # одна мить на обидві частини: за назвою шукаємо останню папку
    folder = os.path.join(BACKUPS, time.strftime("%Y%m%d_%H%M%S", time.localtime(sec)) + f"_{ns:09d}")
    os.makedirs(folder)
    for f in FILES:
        cur = read(f)
        if cur is not None and f not in skip:
            with open(os.path.join(folder, os.path.basename(f)), "wb") as o:
                o.write(cur)
    try:
        with open(MINE + ".new", "w") as o:
            json.dump(sorted(own | {sha(b) for b in data.values()}), o)
        os.replace(MINE + ".new", MINE)
        for f in todo:
            put(f, data[FILES[f][0]])
    except OSError as e:
        undo()
        shutil.rmtree(folder)        # «--undo» і далі веде до версії перед останнім вдалим встановленням
        stop(f"Не записалось ({e}). Повернуто стару версію.")
    print("5/5 Перезапускаю, це до 3 хвилин", flush=True)
    hub, bridge = restart_all(version(data["hub/agi_hub.py"], "HUB_VERSION"), version(data["bridge/pocket_mcp.py"], "VERSION"), BRIDGE in todo)
    if hub is False or bridge is False:
        undo()
        shutil.rmtree(folder)
        stop("Не запустилось: " + " і ".join(n for n, x in (("хаб", hub), ("міст", bridge)) if x is False) + ". Повернуто стару версію.")
    if skip:
        print("⚠️ Міст іншої версії, його не чіпав. Напиши про це Claude.")
    if LIVE and None in (hub, bridge if BRIDGE in todo else True):
        print("ℹ️ Хаб або міст зараз не працює. Запусти: agi start, а міст: bash ~/start_mcp.sh")
    print("\n✅ Готово: частину «Штабу» в Termux оновлено. Тепер постав новий APK.")


if __name__ == "__main__":
    main(sys.argv[1:])
