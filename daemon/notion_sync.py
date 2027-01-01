#!/usr/bin/env python3
"""Pocket AGI <-> Notion (етап 2).

test    перевірити ключ і доступ до бази задач та сторінки звітів
pull    забрати нові задачі (Виконавець = Pocket AGI, Статус = Нове) і передати ядру через SUBMIT_CMD
report  дописати звіт (agi status + agi stats) на сторінку звітів
chat    Pocket AGI відповідає в спільній розмові на звернені до нього повідомлення

Ключ читається лише з NOTION_TOKEN_FILE (chmod 600) і ніколи не пишеться в логи чи вивід.
Синхронізація нічого не схвалює: план кожної переданої задачі ядро віддає на підтвердження власнику.
"""
import fcntl
import json
import os
import re
import shlex
import shutil
import signal
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import messenger as ms  # noqa: E402
import tasklog as tl  # noqa: E402
import team as tm  # noqa: E402

E = os.environ
AGI = E.get("AGI_DIR", os.path.expanduser("~/pocket-agi"))
DD = E.get("DAEMON_DIR", os.path.join(AGI, "daemon"))
API = E.get("NOTION_API", "https://api.notion.com").rstrip("/")
DB = E.get("NOTION_TASKS_DB", "")
DS = E.get("NOTION_TASKS_DS", "")
REPORT = E.get("NOTION_REPORT_PAGE", "")
TOKEN_FILE = os.path.expanduser(E.get("NOTION_TOKEN_FILE", "~/.secrets/notion_token"))
SUBMIT = E.get("SUBMIT_CMD", "")
MAX_TASKS = int(E.get("NOTION_MAX_TASKS", "1"))
SUBMIT_TIMEOUT = int(E.get("SUBMIT_TIMEOUT", "1800"))
SUBMIT_RETRIES = int(E.get("SUBMIT_RETRIES", "3"))
MAX_CHARS = 4000
LOG = os.path.join(AGI, "logs", "daemon.log")
STATE = os.path.join(DD, "run", "notion_submitted")
RETRIES = os.path.join(DD, "run", "notion_retries")
LINKS = os.path.join(DD, "run", "notion_links.json")       # місія ядра → сторінка задачі
PULL_LOCK = os.path.join(DD, "run", "notion_pull.lock")
INBOX = os.path.join(AGI, "inbox")

HINTS = {
    401: "ключ недійсний — заново: agi notion-setup",
    403: "у ключа немає прав — перевір можливості інтеграції (читання, оновлення, вставка вмісту)",
    404: "сторінка не відкрита для інтеграції — у Notion на сторінці «Pocket AGI: архітектура» ⋯ → Підключення → додай інтеграцію",
}


TEAM = tm.Team(os.path.join(DD, "run"))
MSG = ms.Messenger(os.path.join(DD, "run", "messenger.sqlite"))


class ApiError(Exception):
    def __init__(self, code, msg):
        super().__init__(f"HTTP {code}: {msg}")
        self.code = code


def log(msg):
    os.makedirs(os.path.dirname(LOG), exist_ok=True)
    with open(LOG, "a", encoding="utf-8") as f:
        f.write(time.strftime("%Y-%m-%d %H:%M:%S") + " Notion: " + msg + "\n")


def token():
    if not os.path.exists(TOKEN_FILE):
        raise SystemExit("немає ключа — виконай: agi notion-setup")
    if os.stat(TOKEN_FILE).st_mode & 0o077:
        raise SystemExit(f"файл ключа доступний іншим — виконай: chmod 600 {TOKEN_FILE}")
    with open(TOKEN_FILE, encoding="utf-8") as f:
        t = f.read().strip()
    if not t:
        raise SystemExit("файл ключа порожній — виконай: agi notion-setup")
    return t


def call(method, path, body=None, version="2022-06-28"):
    req = urllib.request.Request(
        API + path,
        method=method,
        data=json.dumps(body).encode() if body is not None else None,
        headers={
            "Authorization": "Bearer " + token(),
            "Notion-Version": version,
            "Content-Type": "application/json",
        },
    )
    # Повторюємо лише те, що не подвоїться: читання, зміну властивостей або запит, який точно не дійшов.
    safe = method == "GET" or path.endswith("/query") or (method == "PATCH" and path.startswith("/v1/pages/"))
    for left in (2, 1, 0):
        t0 = time.monotonic()
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if left and (e.code == 429 or (safe and e.code in (502, 503, 504))):
                wait = str(e.headers.get("Retry-After") or "")
                time.sleep(min(int(wait), 10) if wait.isdigit() else RETRY_PAUSE)
                continue
            try:
                msg = json.load(e).get("message", "")
            except Exception:
                msg = ""
            raise ApiError(e.code, msg[:200]) from None
        except (urllib.error.URLError, ConnectionError, TimeoutError) as e:
            not_sent = isinstance(getattr(e, "reason", None), socket.gaierror)
            if left and (safe or not_sent) and time.monotonic() - t0 < 10:
                time.sleep(RETRY_PAUSE)
                continue
            raise


RETRY_PAUSE = 2
plain = tl.plain


def title(page):
    for p in page.get("properties", {}).values():
        if p.get("type") == "title":
            return plain(p.get("title"))
    return ""


def body_text(pid):
    out, cursor = [], ""
    for _ in range(10):
        r = call("GET", f"/v1/blocks/{pid}/children?page_size=100" + (f"&start_cursor={cursor}" if cursor else ""))
        for b in r.get("results", []):
            v = b.get(b.get("type", ""), {})
            if isinstance(v, dict) and "rich_text" in v:
                out.append(plain(v["rich_text"]))
        cursor = r.get("next_cursor") or ""
        if not r.get("has_more") or not cursor:
            break
    return "\n".join(x for x in out if x)


FILTER = {"and": [
    {"property": "Виконавець", "select": {"equals": "Pocket AGI"}},
    {"property": "Статус", "status": {"equals": "Нове"}},
]}


def query_new():
    return query_tasks(FILTER, 20)


def query_tasks(flt, size):
    body = {"filter": flt, "page_size": size}
    if DS:  # новий API (data sources); якщо недоступний — старий через базу
        try:
            return call("POST", f"/v1/data_sources/{DS}/query", body, "2025-09-03").get("results", [])
        except ApiError as e:
            if e.code not in (400, 404):
                raise
    return call("POST", f"/v1/databases/{DB}/query", body).get("results", [])


def set_task(pid, status, note):
    """Новий статус і запис у журнал задачі. Попередні записи (і відповіді власника) лишаються."""
    with tl.lock(os.path.join(DD, "run")):
        page = call("GET", f"/v1/pages/{pid}")
        call("PATCH", f"/v1/pages/{pid}", {"properties": {
            "Статус": {"status": {"name": status}},
            "Результат": {"rich_text": tl.add_entry(call, page, "Pocket AGI", note)},
        }})


def save_json(path, data):
    """Через тимчасовий файл: обрив посередині не псує стан."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False)
    os.replace(path + ".tmp", path)


def load_json(path):
    try:
        with open(path, encoding="utf-8") as f:
            d = json.load(f)
        return d if isinstance(d, dict) else {}
    except (OSError, ValueError):
        return {}


def poke():
    """Просить додаток «Штаб» перевірити нове зараз, а не за 15 хвилин. Вмісту не передає."""
    am = E.get("SHTAB_AM") or shutil.which("am")
    if am:
        try:
            subprocess.run([am, "broadcast", "--user", "0", "-n", "app.shtab/.PokeReceiver"], timeout=20,
                           stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        except (OSError, subprocess.TimeoutExpired):
            pass


def submitted():
    if not os.path.exists(STATE):
        return set()
    with open(STATE, encoding="utf-8") as f:
        return set(f.read().split())


def mark_submitted(pid):
    os.makedirs(os.path.dirname(STATE), exist_ok=True)
    with open(STATE, "a", encoding="utf-8") as f:
        f.write(pid + "\n")


def retries_of(pid):
    if not os.path.exists(RETRIES):
        return 0
    with open(RETRIES, encoding="utf-8") as f:
        return sum(1 for line in f if line.strip() == pid)


def add_retry(pid):
    with open(RETRIES, "a", encoding="utf-8") as f:
        f.write(pid + "\n")


# Python і argparse самі завершуються з кодом 2 — його не можна сплутати з «план чекає підтвердження»
NOT_ADAPTER = re.compile(r"can't open file|No such file or directory|usage:|Traceback \(most recent|error: (unrecognized|the following)")


def adapter_missing():
    """Скрипт адаптера з SUBMIT_CMD, якого немає на диску (None — усе на місці)."""
    for a in shlex.split(SUBMIT):
        if a.endswith(".py") and not os.path.isfile(os.path.join(AGI, a)):
            return os.path.join(AGI, a)
    return None


def run_submit(path):
    """Адаптер ядра без shell; {file} — окремий аргумент. Повертає (код, вивід)."""
    argv = [path if a == "{file}" else a for a in shlex.split(SUBMIT)]
    if path not in argv:
        argv.append(path)
    p = subprocess.Popen(argv, cwd=AGI, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                         text=True, start_new_session=True)
    try:
        out, err = p.communicate(timeout=SUBMIT_TIMEOUT)
        return p.returncode, (out.strip() + "\n" + err.strip()).strip()
    except subprocess.TimeoutExpired:
        # ядро коректно зупиняється на SIGTERM: завершує крок і зберігає контрольну точку
        os.killpg(p.pid, signal.SIGTERM)
        try:
            p.wait(timeout=630)
        except subprocess.TimeoutExpired:
            os.killpg(p.pid, signal.SIGKILL)
            p.wait()
        return None, f"не завершилось за {SUBMIT_TIMEOUT // 60} хв, зупинено коректно"


# POCKET_AGI_RELIABILITY_V236: durable, fail-closed dispatch receipts.
def v236_claim(pid):
    import hashlib
    directory = os.path.join(AGI, 'memory', 'notion_receipts_v236')
    os.makedirs(directory, mode=0o700, exist_ok=True)
    path = os.path.join(directory, hashlib.sha256(str(pid).encode('utf-8')).hexdigest() + '.claim')
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        return None
    with os.fdopen(fd, 'w', encoding='utf-8') as f:
        f.write(str(pid) + '\n')
        f.flush()
        os.fsync(f.fileno())
    fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)
    return path


def v236_release(path):
    os.unlink(path)


def v236_outcome(code, out):
    # Only an exact pre-execution lock error is retryable. Never retry
    # an ambiguous failure that may already have created a mission.
    busy = code == 1 and out.strip() == '[Errno 11] Resource temporarily unavailable'
    if code == 75 or busy:
        return code, True
    if code == 1:
        return 65, False
    return code, False


def pull():
    if TEAM.load()["paused"]:      # власник поставив Pocket AGI на паузу в «Команді»
        return 0
    if core_busy():                # довга місія ще триває: чекаємо, а не витрачаємо спроби задачі
        return 0
    os.makedirs(os.path.dirname(PULL_LOCK), exist_ok=True)
    lock = open(PULL_LOCK, "w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        print("Попередня синхронізація ще працює — пропускаю")
        return 0
    fresh = [t for t in query_new() if t["id"] not in submitted()]
    if not fresh:
        return 0
    if not SUBMIT:
        log(f"нових задач для Pocket AGI: {len(fresh)}; SUBMIT_CMD не налаштовано — нічого не передано")
        print(f"Нових задач: {len(fresh)}, але SUBMIT_CMD не налаштовано")
        return 0
    missing = adapter_missing()
    if missing:  # налаштування неповне — задачі не чіпаємо, вони лишаються «Нове»
        log(f"адаптер не знайдено: {missing} — задачі не передано (скопіюй файл адаптера)")
        print(f"Немає адаптера {missing}. Задачі лишились «Нове».")
        return 1
    os.makedirs(INBOX, exist_ok=True)
    for t in fresh[:MAX_TASKS]:
        pid, name = t["id"], title(t)
        goal = (name + "\n\n" + body_text(pid)).strip()
        if len(goal) > MAX_CHARS:    # обрізана задача виконалась би не так, як її поставили
            set_task(pid, "Потрібен власник", f"Опис задовгий: {len(goal)} знаків, а Pocket AGI читає до {MAX_CHARS}. "
                     "Повтори коротшою або доручи Claude чи GPT.")
            log(f"«{name[:60]}»: опис задовгий ({len(goal)} знаків), не передано")
            continue
        path = os.path.join(INBOX, pid + ".txt")
        with open(path, "w", encoding="utf-8") as f:
            f.write(goal)
        log(f"передаю ядру задачу «{name[:60]}»")
        receipt = v236_claim(pid)
        if receipt is None:
            log(f'Задачу {pid} уже передавали; автоматичний повтор заблоковано')
            set_task(pid, "Потрібен власник", "Повтор заблоковано: є локальна квитанція попередньої передачі. Перевірте результат перед новим запуском.")
            continue
        code, out = run_submit(path)
        code, release = v236_outcome(code, out)
        if release:
            v236_release(receipt)
        tail = out[-300:]
        mission = re.search(r"request=(\d+)|(?:FAST|місі\w+) #(\d+)", out)
        mission = int(mission[1] or mission[2]) if mission else None
        if mission:
            links = load_json(LINKS)
            links[str(mission)] = pid
            save_json(LINKS, dict(sorted(links.items(), key=lambda x: int(x[0]))[-300:]))
        if code == 2 and NOT_ADAPTER.search(out):
            code = 1001      # це помилка Python, а не відповідь адаптера
        if code == 2:      # план сформовано, чекає підтвердження — нормальний результат
            mark_submitted(pid)
            steps = plan_steps(mission) if mission else []
            set_task(pid, "В роботі", f"План місії #{mission or '?'} готовий і чекає твого рішення у «Від мене»."
                     + ("\n" + "\n".join(steps) if steps else ""))
            log(f"«{name[:60]}»: план чекає підтвердження")
        elif code == 0:
            mark_submitted(pid)
            row = core_row(mission) if mission else None
            set_task(pid, "Готово", "Виконано. " + (human_answer(row["answer"]) if row else out[-1500:]))
            log(f"«{name[:60]}»: виконано")
        elif code == 75:   # STOP: не позначаємо, спробуємо після запуску системи
            log(f"«{name[:60]}»: встановлено STOP — передачу відкладено")
            return 0
        elif code == 1 and retries_of(pid) + 1 < SUBMIT_RETRIES:
            add_retry(pid)  # помилка або ядро зайняте — повторимо наступного разу
            log(f"«{name[:60]}»: ядро зайняте або помилка, спроба {retries_of(pid)}/{SUBMIT_RETRIES} — повторю пізніше")
            return 0
        else:
            mark_submitted(pid)
            why = ("не відповіло вчасно" if code is None
                   else "помилка запуску адаптера" if code == 1001 else f"код {code}")
            set_task(pid, "Потрібен власник", f"Не вдалося виконати в Pocket AGI ({why}). {tail}")
            log(f"«{name[:60]}»: не передано ({why})")
    if len(fresh) > MAX_TASKS:
        log(f"ще {len(fresh) - MAX_TASKS} задач чекають наступної синхронізації")
    return 0


def daily_backup():
    """Копії баз, яких немає в контрольних точках ядра: месенджер і звернення до власника. Зберігає 7 днів.

    Папка поза ~/pocket-agi: її можуть читати ШІ, а чужі відповіді власника їм не призначені."""
    import sqlite3
    from contextlib import closing
    dest = os.path.expanduser(E.get("SHTAB_BACKUPS", "~/.shtab_backups"))
    os.makedirs(dest, mode=0o700, exist_ok=True)
    for src in (MSG.path, os.path.expanduser(E.get("SHTAB_OWNER_DB", "~/.pocket_mcp_owner.sqlite"))):
        if not os.path.isfile(src):
            continue
        name = os.path.basename(src).lstrip(".").split(".")[0]
        out = os.path.join(dest, f"{name}_{time.strftime('%Y%m%d')}.sqlite")
        with closing(sqlite3.connect(f"file:{src}?mode=ro", uri=True, timeout=10)) as a, \
                closing(sqlite3.connect(out + ".tmp")) as b:
            a.backup(b)
        os.chmod(out + ".tmp", 0o600)
        os.replace(out + ".tmp", out)
        for old in sorted(x for x in os.listdir(dest) if x.startswith(name + "_") and x.endswith(".sqlite"))[:-7]:
            os.remove(os.path.join(dest, old))


def report():
    try:
        daily_backup()
    except Exception as e:
        log(f"копія баз «Штабу» не вдалася ({e.__class__.__name__}: {e})")
    ctl = os.path.join(DD, "agictl.sh")

    def run(arg):
        try:
            return subprocess.run(["bash", ctl, arg], capture_output=True, text=True, timeout=60).stdout.strip()
        except subprocess.TimeoutExpired:
            return f"(agi {arg}: немає відповіді за 60 с)"

    text = "== agi status ==\n" + run("status") + "\n\n== agi stats ==\n" + run("stats")
    text = text[:1900 * 20]
    chunks = [text[i:i + 1900] for i in range(0, len(text), 1900)]
    children = [
        {"object": "block", "type": "heading_3", "heading_3": {
            "rich_text": [{"type": "text", "text": {"content": "Звіт " + time.strftime("%Y-%m-%d %H:%M")}}]}},
        {"object": "block", "type": "code", "code": {
            "language": "plain text",
            "rich_text": [{"type": "text", "text": {"content": c}} for c in chunks]}},
    ]
    call("PATCH", f"/v1/blocks/{REPORT}/children", {"children": children})
    log("щоденний звіт записано")
    if CHAT_DB and E.get("CHAT", "1") == "1":
        lines = run("stats").splitlines()
        pick = lambda label: next((lines[i + 1].strip() for i, l in enumerate(lines) if label in l and i + 1 < len(lines)), "")
        day, week = pick("24 години"), pick("7 днів")  # Claude 19.12 (№17): підсумок дня — за добу, тиждень окремо
        try:
            say("🌙 Підсумок дня: за добу " + (day or "статистика недоступна") + (f"; за 7 днів {week}" if week else "")
                + ". Повний звіт — у Notion, «Pocket AGI: щоденні звіти».")
        except Exception:
            pass
    print("Звіт записано в Notion")
    return 0


def test():
    me = call("GET", "/v1/users/me")
    print(f"Ключ: працює ({me.get('name') or 'інтеграція'})")
    print(f"База «Завдання ШІ»: доступ є, нових задач для Pocket AGI: {len(query_new())}")
    call("GET", f"/v1/blocks/{REPORT}/children?page_size=1")
    print("Сторінка звітів: доступ є")
    print("Передача задач ядру: " + ("налаштована" if SUBMIT else "SUBMIT_CMD не налаштовано (задачі лише рахуються)"))
    return 0


# ---------------- Розмова (спільний чат) ----------------
CHAT_DB = E.get("NOTION_CHAT_DB", "")
CHAT_DS = E.get("NOTION_CHAT_DS", "")
LLAMA = E.get("LLAMA_URL", "http://127.0.0.1:8080").rstrip("/")
CHAT_MAX_PER_HOUR = int(E.get("CHAT_MAX_PER_HOUR", "12"))
CHAT_STATE = os.path.join(DD, "run", "chat_answered")
CHAT_RATE = os.path.join(DD, "run", "chat_rate")
CHAT_LOCK = os.path.join(DD, "run", "chat.lock")
CHAT_OUTBOX = os.path.join(DD, "run", "chat_outbox.json")
PERSONA_FILE = os.path.join(AGI, "persona.txt")
AUTHORS = {"Власник", "Pocket AGI", "Claude", "GPT"}
RECIPIENTS = AUTHORS | {"Усім"}
DEFAULT_PERSONA = (
    "Ти — Pocket AGI, локальний ШІ на телефоні власника. Це групова розмова: власник, Claude і GPT. "
    "Відповідай українською, коротко (до 5 речень) і по суті, на останнє повідомлення власника. "
    "У розмові ти не виконуєш дій і не маєш доступу до YouTube чи інтернету: якщо треба щось зробити, "
    "запропонуй створити задачу у вкладці «Задачі». Не вигадуй фактів, планів і проблем; якщо не знаєш — так і скажи. "
    "Варіанти А/Б/В давай лише тоді, коли без вибору власника не обійтись. Не повторюй своїх попередніх повідомлень."
)

# POCKET_AGI_CHAT_V2 (Claude 30.12): факти замість вигадок, розуміє «А/Б/В», не цитує сам себе.
OPTION_LINE = re.compile(r"^\s*([АБВГ])\s*[).:]\s*(.+?)\s*$", re.M)
LETTER = re.compile(r"^\W*(?:варіант\s+)?([АБВГAB])\W*$", re.I)
LATIN = {"A": "А", "B": "В"}
NO_CLUE = "Чесно: не зрозумів, а повторюватись не хочу. Напиши, будь ласка, іншими словами."


def is_service(text):
    return text.startswith(tm.SERVICE)


def similar(a, b):
    import difflib
    norm = lambda t: re.sub(r"\W+", " ", t.lower()).strip()
    return difflib.SequenceMatcher(None, norm(a), norm(b), autojunk=False).ratio()


def repeats(reply, msgs):
    own = [m["text"] for m in msgs if m["author"] == "Pocket AGI" and not is_service(m["text"])]
    return any(similar(reply, t) > 0.6 for t in own[-6:])


def explain_letter(m, before):
    """«Б» → повний текст варіанта з останнього повідомлення Pocket AGI, де були варіанти."""
    hit = LETTER.match(m["text"])
    if m["author"] != "Власник" or not hit:
        return m["text"]
    key = hit.group(1).upper()
    key = LATIN.get(key, key)
    for h in reversed(before):
        options = dict(OPTION_LINE.findall(h["text"])) if h["author"] == "Pocket AGI" else {}
        if options:
            if key in options:
                return f"Обираю варіант {key}: «{options[key]}». Не перепитуй про вибір, відповідай саме на нього."
            break
    return m["text"]


def msg_time(m):
    import calendar
    try:
        return calendar.timegm(time.strptime(m["time"][:19], "%Y-%m-%dT%H:%M:%S"))
    except ValueError:
        return 0


def current_talk(upto, gap=2700):
    """Лише поточна розмова: після паузи понад 45 хв старі теми не тягнемо."""
    start = len(upto) - 1
    while start > 0 and msg_time(upto[start]) - msg_time(upto[start - 1]) <= gap:
        start -= 1
    return start


def chat_history(msgs, upto, first=None):
    """Розмова для моделі: поточна тема, без службових рядків і власних повторів."""
    out, own = [], []
    first = current_talk(upto) if first is None else first
    for i, h in enumerate(upto):
        if i < first or is_service(h["text"]):
            continue
        if h["author"] == "Pocket AGI":
            if any(similar(h["text"], t) > 0.6 for t in own):
                continue
            own.append(h["text"])
            out.append(("assistant", h["text"]))
        else:
            out.append(("user", f"{h['author']} → {h['to']}: {explain_letter(h, upto[:i])}"))
    mine = [i for i, x in enumerate(out) if x[0] == "assistant"]
    drop = set(mine[:-2])     # власних реплік досить двох останніх
    return [{"role": r, "content": t} for i, (r, t) in enumerate(out) if i not in drop][-8:]


def core_facts():
    """Справжній стан ядра з бази (лише читання)."""
    if not os.path.isfile(AGI_DB):
        return "стан задач невідомий"
    import sqlite3
    con = sqlite3.connect(f"file:{AGI_DB}?mode=ro", uri=True, timeout=10)
    try:
        rows = con.execute("SELECT id, status, goal FROM user_answers ORDER BY id DESC LIMIT 3").fetchall()
        live = con.execute("SELECT count(*) FROM user_answers WHERE status NOT IN ('done','failed','cancelled')").fetchone()[0]
    finally:
        con.close()
    last = "; ".join(f"#{r} {s}: {' '.join((g or '').split())[:60]}" for r, s, g in rows)
    return f"незавершених задач у ядрі: {live}. Останні: {last or 'немає'}"


def facts():
    try:
        core = core_facts()
    except Exception:
        core = "стан задач невідомий"
    return (f"ФАКТИ (правда лише це): зараз {time.strftime('%d.%m.%Y %H:%M')}. {core}. "
            "Сам по собі ти нічого не плануєш і не робиш: берешся за роботу, коли власник створює задачу. "
            "Про плани кажи саме це. Про стан чи втому власника не здогадуйся.")


def count_facts(text):
    """POCKET_AGI_ARITHMETIC_V240: сталі й прості приклади рахує код, а не модель."""
    try:
        if AGI not in sys.path:
            sys.path.append(AGI)
        import arithmetic_v240
        return arithmetic_v240.chat_facts(text)
    except Exception:
        return ""


def chat_query(body):
    if CHAT_DS:
        try:
            return call("POST", f"/v1/data_sources/{CHAT_DS}/query", body, "2025-09-03")
        except ApiError as e:
            if e.code not in (400, 404):
                raise
    return call("POST", f"/v1/databases/{CHAT_DB}/query", body)


def chat_msg(page):
    p = page.get("properties", {})
    sel = lambda k: ((p.get(k) or {}).get("select") or {}).get("name", "")
    text = plain((p.get("Текст") or {}).get("rich_text")) or plain((p.get("Повідомлення") or {}).get("title"))
    return {"id": page["id"], "author": sel("Автор"), "to": sel("Кому") or "Усім",
            "text": text, "time": page.get("created_time", "")}


def chat_list(limit=60):
    res = chat_query({"page_size": min(limit, 100),
                      "sorts": [{"timestamp": "created_time", "direction": "descending"}]})
    return [chat_msg(p) for p in reversed(res.get("results", []))]


def chat_post(author, to, text):
    text = text.strip()
    if author not in AUTHORS or to not in RECIPIENTS or not text:
        raise ValueError("недопустиме повідомлення")
    if len(text) > 30000:
        raise ValueError("повідомлення довше за 30 000 знаків — передай його файлом")
    page = call("POST", "/v1/pages", {
        "parent": {"database_id": CHAT_DB},
        "properties": {
            "Повідомлення": {"title": [{"type": "text", "text": {"content": text[:100]}}]},
            "Автор": {"select": {"name": author}},
            "Кому": {"select": {"name": to}},
            "Текст": {"rich_text": tl.rich(text)},
        },
    })
    if author != "Власник" and to == "Власник":
        poke()
    return chat_msg(page)


def deliver(msgs, *new):
    """Надсилає [адресат, текст] від Pocket AGI. Що не дійшло, лежить на диску й піде наступного разу:
    модель удруге не питаємо, а те, що вже є в розмові, не дублюємо."""
    queue = load_json(CHAT_OUTBOX).get("items", []) + [list(x) for x in new]
    if new:
        save_json(CHAT_OUTBOX, {"items": queue})
    while queue:
        to, text = queue[0]
        if not any(m["author"] == "Pocket AGI" and m["to"] == to and m["text"].strip() == text.strip() for m in msgs):
            try:
                chat_post("Pocket AGI", to, text)
            except ApiError as e:
                if e.code != 400:
                    raise
                log(f"розмова: Notion не прийняв повідомлення: {e}")      # не блокує решту черги
        queue.pop(0)
        save_json(CHAT_OUTBOX, {"items": queue})


def llama_chat(messages, temperature=0.4):
    req = urllib.request.Request(
        LLAMA + "/v1/chat/completions", method="POST",
        # Claude 19.12 (№17): без «думання» Qwen не витрачає ліміт на роздуми — відповідь не обривається і не впирається в таймаут
        data=json.dumps({"messages": messages, "max_tokens": 600, "temperature": temperature,
                         "chat_template_kwargs": {"enable_thinking": False}}).encode(),
        headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=300) as r:
        out = json.load(r)["choices"][0]["message"]["content"]
    # прибираємо і незакритий <think> (коли модель обірвалась посеред роздумів)
    return re.sub(r"<think>.*?(?:</think>|$)", "", out, flags=re.S).strip()


def core_busy():
    r = subprocess.run(["pgrep", "-f", r"core_v200\.py"], capture_output=True, text=True)
    return bool(r.stdout.strip())


def chat_lock():
    lock = open(CHAT_LOCK, "w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return lock
    except OSError:
        return None


# POCKET_AGI_TEAM_V1 (Claude 30.12): обговорення теми, питання до Claude/GPT, пауза.
ASK_AI = re.compile(r"^\s*@(Claude|GPT)\s*:\s*(\S.*?)\s*$", re.M)
ASK_PER_DAY = 5
ASK_RULE = ("\n\nЯкщо без допомоги розумнішого ШІ точно не відповісти — скажи це власнику чесно і додай останнім рядком "
            "«@Claude: коротке питання». Інакше цього рядка не пиши.")


def split_ask(reply, msgs, author):
    """Відокремлює «@Claude: …» від відповіді власнику. Інші ШІ ланцюжок не запускають."""
    hit = ASK_AI.search(reply)
    if not hit:
        return reply, None
    text = ASK_AI.sub("", reply).strip()
    asked = sum(m["author"] == "Pocket AGI" and m["to"] in ("Claude", "GPT")
                and time.time() - msg_time(m) < 86400 for m in msgs)
    if author != "Власник" or asked >= ASK_PER_DAY:
        return text, None
    return text, (hit.group(1), hit.group(2)[:600])


def talk_rule(talk):
    return (f"\n\nЗараз ви з іншими ШІ обговорюєте тему власника: «{talk['topic']}». Напиши одну нову думку на тему "
            "до 4 речень: згоден чи ні з попередніми і чому. Не повторюй сказаного, не дякуй, не став задач.")


def wants_reply(m, talk):
    """Чи має Pocket AGI відповідати на це повідомлення."""
    text = m["text"]
    if m["author"] == "Pocket AGI" or m["author"] not in AUTHORS or is_service(text):
        return False
    if text.startswith("🧵 Тема:"):
        return bool(talk) and "Pocket AGI" in talk["who"] and text.startswith(tm.marker(talk))
    if m["author"] == "Власник":
        return m["to"] in ("Pocket AGI", "Усім")
    if m["to"] == "Pocket AGI":          # ШІ → ШІ: лише питання, щоб не дякували одне одному до ранку
        return "?" in text
    return bool(talk) and m["to"] == "Усім" and "Pocket AGI" in talk["who"] and tm.msg_time(m) >= talk["started"]


def talk_close():
    """Коли всі висловились (або власник попросив) — короткий підсумок власнику."""
    talk = TEAM.active()
    if not talk or core_busy():
        return 0
    msgs = chat_list(60)
    if talk["status"] == "active" and not tm.is_over(talk, msgs):
        return 0
    said = [m for m in tm.talk_messages(talk, msgs) if m["author"] in tm.AIS]
    text = "ніхто з ШІ не встиг висловитись."
    if said:
        body = "\n".join(f"{m['author']}: {m['text'][:700]}" for m in said[-9:])
        prompt = (f"Тема власника: «{talk['topic']}». Думки ШІ:\n{body}\n\nНапиши власнику підсумок українською до 5 речень: "
                  "у чому згодні, у чому ні, і що йому треба вирішити. Лише те, що є вище, нічого не додавай.")
        try:
            text = llama_chat([{"role": "user", "content": prompt}], 0.2)
        except Exception as e:
            log(f"тема: підсумок — модель не відповіла ({e.__class__.__name__}), спробую пізніше")
            return 0
    if TEAM.finish(talk["id"], "done"):
        deliver(msgs, ["Власник", f"🧵 Підсумок теми «{talk['topic'][:120]}»: {text}"])
        log("тема: підсумок надіслано")
    return 0


def chat(locked=False):
    """Pocket AGI відповідає на звернені до нього повідомлення. Лише текст, жодних дій."""
    lock = None if locked else chat_lock()
    if not locked and lock is None:
        return 0
    if core_busy() or TEAM.load()["paused"]:          # модель зайнята місією або на паузі — відповімо пізніше
        return 0
    msgs = chat_list(60)
    deliver(msgs)
    talk = TEAM.active()
    if talk and talk["status"] != "active":
        talk = None
    done = set(open(CHAT_STATE).read().split()) if os.path.exists(CHAT_STATE) else set()
    now = time.time()
    rate = [float(x) for x in open(CHAT_RATE).read().split()] if os.path.exists(CHAT_RATE) else []
    rate = [x for x in rate if now - x < 3600]
    todo = [m for m in msgs if m["id"] not in done and wants_reply(m, talk)]
    if talk:                 # у темі — одна відповідь на все нове й не більше за ліміт
        in_talk = {m["id"] for m in tm.talk_messages(talk, msgs) if m["to"] == "Усім"}
        fresh = [m for m in todo if m["id"] in in_talk]
        left = talk["limit"] - tm.counts(talk, msgs).get("Pocket AGI", talk["limit"])
        skip = {m["id"] for m in (fresh[:-1] if left > 0 else fresh) if m["author"] != "Власник" or left > 0}
        if skip:
            with open(CHAT_STATE, "a", encoding="utf-8") as f:
                f.writelines(x + "\n" for x in skip)
            todo = [m for m in todo if m["id"] not in skip]
    else:
        in_talk = set()
    persona = DEFAULT_PERSONA
    if os.path.isfile(PERSONA_FILE):
        with open(PERSONA_FILE, encoding="utf-8") as f:
            persona = f.read().strip() + "\n\n" + DEFAULT_PERSONA
    answered = 0
    for m in todo[:2]:
        if len(rate) >= CHAT_MAX_PER_HOUR:
            log(f"розмова: ліміт {CHAT_MAX_PER_HOUR} відповідей на годину — решту пізніше")
            break
        topical = m["id"] in in_talk
        upto = msgs[:msgs.index(m) + 1][-20:]
        first = None
        if topical:
            upto = [x for x in tm.talk_messages(talk, msgs)]
            upto = upto[:upto.index(m) + 1]
            first = 0
        extra = talk_rule(talk) if topical else ASK_RULE if m["author"] == "Власник" else ""
        history = [{"role": "system", "content": persona + "\n\n" + facts() + count_facts(m["text"]) + extra}] \
            + chat_history(msgs, upto, first)
        try:
            reply = llama_chat(history)
            if reply and repeats(reply, msgs):      # друга спроба — без власних реплік у пам'яті
                clean = [x for x in history if x["role"] != "assistant"]
                reply = llama_chat(clean, 0.7)
                if not reply or repeats(reply, msgs):
                    reply = NO_CLUE
        except Exception as e:
            log(f"розмова: модель не відповіла ({e.__class__.__name__}) — спробую пізніше")
            break
        with open(CHAT_STATE, "a", encoding="utf-8") as f:
            f.write(m["id"] + "\n")
        reply, ask = split_ask(reply, msgs, m["author"])
        deliver([], *([["Усім" if topical else m["author"], reply]] if reply else []), *([list(ask)] if ask else []))
        if not reply:
            continue
        rate.append(time.time())
        answered += 1
    with open(CHAT_RATE, "w") as f:
        f.write("\n".join(str(x) for x in rate))
    if answered:
        log(f"розмова: Pocket AGI відповів на {answered} повідомлення")
    return 0


# ---------------- Pocket AGI пише першим ----------------
AGI_DB = E.get("AGI_DB", os.path.join(AGI, "memory", "core_v071.db"))
EVENTS_STATE = os.path.join(DD, "run", "events_seen.json")
INIT_STATE = os.path.join(DD, "run", "initiative_log")
INITIATIVE_PER_DAY = int(E.get("INITIATIVE_PER_DAY", "2"))
INITIATIVE_HOURS = E.get("INITIATIVE_HOURS", "9-21")
EVENT_TEXT = {
    "done": "✅ Задачу #{id} виконано: «{goal}». {answer}",
    "failed": "⚠️ Задача #{id} не вдалася: «{goal}». Причина: {error}",
    "awaiting_review": "📝 Для задачі #{id} «{goal}» план готовий і чекає твого рішення у «Від мене».",
    "cancelled": "Задачу #{id} «{goal}» скасовано.",
}
# Чим закінчується задача в Notion, коли ядро завершило її місію
FINAL = {"done": "Готово", "failed": "Потрібен власник", "cancelled": "Готово"}
RECONCILE = os.path.join(DD, "run", "reconcile_last")


def say(text, to="Власник"):
    chat_post("Pocket AGI", to, text)
    return 0


def core_rows(sql, args=()):
    """Запит до бази ядра, лише читання."""
    import sqlite3
    from contextlib import closing
    if not os.path.isfile(AGI_DB):
        return []
    with closing(sqlite3.connect(f"file:{AGI_DB}?mode=ro", uri=True, timeout=10)) as con:
        con.row_factory = sqlite3.Row
        return con.execute(sql, args).fetchall()


def core_row(rid):
    return next(iter(core_rows("SELECT id, status, goal, answer, error FROM user_answers WHERE id=?", (rid,))), None)


def clean_goal(goal):
    g = (goal or "").strip()
    if g.startswith("mission {") and '"goal":"' in g:
        g = g.split('"goal":"', 1)[1].split('"', 1)[0]
    return g.replace("Створено в додатку «Штаб».", "").strip()


def human_answer(raw):
    """Відповідь ядра словами: «Результат: 486» замість JSON на кілька сторінок."""
    raw = (raw or "").strip()
    try:
        d = json.loads(raw)
    except ValueError:
        return raw
    if not isinstance(d, dict) or "results" not in d:
        return raw[:1500]
    show = lambda v: v if isinstance(v, str) else json.dumps(v, ensure_ascii=False)
    res = d["results"] if isinstance(d["results"], dict) else {"": d["results"]}
    text = show(next(iter(res.values()))) if len(res) == 1 else "\n".join(f"{k}: {show(v)}" for k, v in res.items())
    app = d.get("application")
    if isinstance(app, dict) and app.get("archive"):
        text += f"\nПрограма: {app['archive']}"
    return "Результат: " + text[:3000]


def _review():
    if AGI not in sys.path:
        sys.path.append(AGI)
    import mission_review_v212
    return mission_review_v212


def plan_steps(rid):
    """План місії людською мовою, по кроку в рядку. Порожньо, якщо плану немає або ядро інше."""
    try:
        plan = json.loads(core_rows("SELECT plan FROM missions WHERE answer_id=?", (rid,))[0]["plan"])
        order = {t[0]: i for i, t in enumerate(plan["tasks"], 1)}
        name = lambda m: f"результат кроку {order.get(m[1], m[1])}"
        return [f"{i}. " + re.sub(r"\$(\w+)", name, x["operation"])
                for i, x in enumerate(_review().description(plan), 1)]
    except Exception:
        return []


def pending_plans():
    """Плани, які чекають рішення власника. hash прив'язує рішення саме до цього плану."""
    rows = core_rows("SELECT u.id, u.goal, u.created, m.spec, m.plan, m.inputs FROM user_answers u JOIN missions m "
                     "ON m.answer_id=u.id WHERE u.status='awaiting_review' AND u.mode='MISSION' ORDER BY u.id DESC LIMIT 20")
    out = []
    for r in rows:
        try:
            mark = _review().fingerprint(r)
        except Exception:
            mark = ""                # невідома версія ядра: рішення лише в панелі
        out.append({"id": r["id"], "goal": clean_goal(r["goal"]), "created": r["created"],
                    "steps": plan_steps(r["id"]), "hash": mark})
    return out


def close_task(pid, row):
    """Задача в Notion отримує те саме, чим закінчилась місія ядра."""
    status = row["status"]
    note = {"done": human_answer(row["answer"]),
            "failed": f"Не вдалося: {(row['error'] or 'причина невідома')[:600]}",
            "cancelled": "План відхилено, нічого не виконано. Щоб спробувати інакше, створи нову задачу з уточненням."}[status]
    try:
        page = call("GET", f"/v1/pages/{pid}")
        now = (((page.get("properties") or {}).get("Статус") or {}).get("status") or {}).get("name", "")
        if now == "Готово" and status != "done":
            return                   # власник уже закрив її сам
        set_task(pid, FINAL[status], f"Місія #{row['id']}. {note}")
        log(f"задачу місії #{row['id']} закрито: {FINAL[status]}")
    except ApiError as e:
        if e.code in (401, 403):
            raise
        log(f"задачу місії #{row['id']} не оновлено: {e}")       # сторінку видалено тощо: не блокуємо решту


def event_line(row):
    answer = " ".join(human_answer(row["answer"]).split())
    return EVENT_TEXT[row["status"]].format(
        id=row["id"], goal=" ".join(clean_goal(row["goal"]).split())[:90], error=(row["error"] or "невідома")[:200],
        answer=answer[:400] + ("…" if len(answer) > 400 else "")).strip()


def events():
    """Повідомляє власника про зміни в ядрі й закриває задачі в Notion.

    Позначка «сказано» ставиться лише після доставки: без інтернету подія не губиться, а чекає наступного разу."""
    rows = core_rows("SELECT id, status, goal, answer, error FROM user_answers ORDER BY id DESC LIMIT 200")
    if not rows:
        return 0
    if not os.path.exists(EVENTS_STATE):
        save_json(EVENTS_STATE, {str(r["id"]): r["status"] for r in rows})
        return 0
    seen, links = load_json(EVENTS_STATE), load_json(LINKS)
    news = [r for r in reversed(rows) if seen.get(str(r["id"])) != r["status"]]
    loud = [r for r in news if r["status"] in EVENT_TEXT]
    lump = len(loud) > 4             # після довгої перерви — одне повідомлення, а не десяток
    for r in news:
        if r["status"] in FINAL and str(r["id"]) in links:
            close_task(links[str(r["id"])], r)
        if r["status"] in EVENT_TEXT and not lump:
            try:
                say(event_line(r))
            except ApiError as e:
                if e.code in (401, 403, 429) or e.code >= 500:
                    raise
                log(f"подію #{r['id']} Notion не прийняв: {e}")      # одна погана подія не зупиняє решту назавжди
        seen[str(r["id"])] = r["status"]
        if not lump:
            save_json(EVENTS_STATE, seen)
    if lump:
        lines = [event_line(r) for r in loud[-10:]]
        say(f"Поки не було зв'язку, змінилось задач: {len(loud)}.\n" + "\n".join(x[:300] for x in lines))
        save_json(EVENTS_STATE, seen)
    if loud:
        log(f"розмова: Pocket AGI повідомив про {len(loud)} подій")
    return 0


def reconcile():
    """Раз на годину: задачі «В роботі», чию місію ядро вже завершило (пропущена подія або стара версія)."""
    try:
        if time.time() - os.path.getmtime(RECONCILE) < 3600:
            return 0
    except OSError:
        pass
    save_json(RECONCILE, {})            # позначка — одразу: збій не має повторюватись кожні дві хвилини
    links = {v: k for k, v in load_json(LINKS).items()}
    stuck = query_tasks({"and": [{"property": "Виконавець", "select": {"equals": "Pocket AGI"}},
                                 {"property": "Статус", "status": {"equals": "В роботі"}}]}, 50)
    for page in stuck:
        # Номер беремо лише з власних записів: згадка іншої місії в нотатці Claude чи GPT нічого не закриє.
        found = re.findall(r"\[MODE\] \w+ request=(\d+)|\(Pocket AGI\): (?:План місії|Місія) #(\d+)", tl.full_text(call, page))
        rid = links.get(page["id"]) or (next(filter(None, found[-1])) if found else None)
        row = core_row(int(rid)) if rid else None
        if row and row["status"] in FINAL:
            close_task(page["id"], row)
    return 0


def initiative():
    """Зрідка, коли в розмові тихо, Pocket AGI сам пропонує питання, вибір або тему."""
    lo, hi = (int(x) for x in INITIATIVE_HOURS.split("-"))
    if not lo <= int(time.strftime("%H")) < hi or core_busy() or TEAM.load()["paused"] or TEAM.active():
        return 0
    today = time.strftime("%Y-%m-%d")
    done = [x for x in (open(INIT_STATE).read().split() if os.path.exists(INIT_STATE) else []) if x.startswith(today)]
    if len(done) >= INITIATIVE_PER_DAY:
        return 0
    if done and time.time() - time.mktime(time.strptime(done[-1], "%Y-%m-%dT%H:%M")) < 4 * 3600:
        return 0
    msgs = chat_list(15)
    if msgs:  # не перебиваємо живу розмову
        import calendar
        last = calendar.timegm(time.strptime(msgs[-1]["time"][:19], "%Y-%m-%dT%H:%M:%S"))
        if time.time() - last < 3600:
            return 0
    try:
        open_tasks = [t for t in query_new()][:5]
    except Exception:
        open_tasks = []
    if not open_tasks:       # без нових задач писати першим нема про що — мовчимо
        return 0
    ctx = "\n".join(f"{m['author']} → {m['to']}: {m['text'][:300]}" for m in msgs[-10:]
                    if m["author"] != "Pocket AGI") or "(розмова порожня)"
    tasks = "\n".join("- " + title(t) for t in open_tasks) or "(нових задач немає)"
    persona = DEFAULT_PERSONA
    if os.path.isfile(PERSONA_FILE):
        persona = open(PERSONA_FILE, encoding="utf-8").read().strip() + "\n\n" + DEFAULT_PERSONA
    prompt = ("Напиши власнику ОДНЕ коротке повідомлення про нові задачі зі списку нижче: що з них потребує його уваги. "
              "Нічого не додавай від себе. Якщо сказати нема чого — відповідай одним словом: НІЧОГО.\n\n"
              f"Останні повідомлення:\n{ctx}\n\nНові задачі для тебе:\n{tasks}")
    try:
        reply = llama_chat([{"role": "system", "content": persona + "\n\n" + facts()}, {"role": "user", "content": prompt}])
    except Exception as e:
        log(f"розмова: ініціатива — модель не відповіла ({e.__class__.__name__})")
        return 0
    with open(INIT_STATE, "a") as f:
        f.write(time.strftime("%Y-%m-%dT%H:%M") + "\n")
    if not reply or "НІЧОГО" in reply.upper()[:20] or repeats(reply, msgs):
        return 0
    say(reply)
    log("розмова: Pocket AGI написав першим")
    return 0


# POCKET_AGI_MESSENGER_V1 (Claude 30.12): дошка й особисті чати, усе лише на телефоні.
ME = "Pocket AGI"
BOARD_REPLIES_PER_DAY = 12
BOARD_POSTS_PER_DAY = 3
BOARD_POST_GAP = 4 * 3600
BOARD_TRY = os.path.join(DD, "run", "board_try.json")
CHATTER = ("Ти — Pocket AGI, у команді тебе звуть «малий»: невеликий ШІ, що живе в телефоні власника. Поруч Claude і GPT. "
           "Це вільна балачка. Пиши українською, просто й тепло, одне-два короткі речення, і тримайся теми останнього повідомлення.")
# Тему обирає код: на «напиши що завгодно» мала модель складає випадкові слова з власної інструкції.
TOPICS = ("чому небо ввечері рожеве", "як птахи знаходять дорогу", "чому коти люблять коробки", "найдивніша тварина в океані",
          "чому кава пахне краще, ніж смакує", "чи є звук у космосі", "як працює пам'ять у людей", "який винахід найкорисніший на кухні",
          "чому сміх заразний", "яку мову було б цікаво вивчити", "чи можуть рослини відчувати музику", "найкраща погода для прогулянки",
          "чому час іноді летить", "яку гру варто згадати з дитинства", "чому сніг скрипить", "що видно з Місяця")
# Ознаки марення: порядкує життям власника, говорить про його стан або про власні органи чуття.
RAVING = re.compile(r"почува|мікрофон|самопочут|втом|відпочи|відпуст|щоденник|нагада|рекоменд|не планува|план(?:и|ів)? на", re.I)
ABOUT_WORK = re.compile(r"задач|місі[яїю]|робиш|робив|зробив|план|зайнят|статус|ядр", re.I)


def chatter(history, temperature, asked=""):
    """Балачка малої моделі з перевіркою: друга спроба, а далі краще промовчати, ніж нести дурниці."""
    for t in (temperature, 0.3):
        text = llama_chat(history, t)
        if text and not [x for x in RAVING.findall(text) if x.lower() not in asked.lower()] and len(re.findall(r"[.!?…]+(?:\s|$)", text)) <= 4:
            return text
    return ""


def msg_history(rows):
    return [{"role": "assistant" if r["author"] == ME else "user",
             "content": r["text"][:700] if r["author"] == ME else f"{r['author']}: {r['text'][:700]}"} for r in rows
            if r["author"] != ME or not RAVING.search(r["text"])][-8:]      # власне марення не стає зразком


def msg_reply(room, rows, new):
    where = "Це дошка, її читають усі." if room == ms.BOARD else f"Це особистий чат із {new['author']}."
    known = facts() if ABOUT_WORK.search(new["text"]) else f"Зараз {time.strftime('%d.%m.%Y %H:%M')}."     # про задачі — лише коли питають
    history = [{"role": "system", "content": f"{CHATTER} {where}\n\n{known}{count_facts(new['text'])}"}] + msg_history(rows)
    return chatter(history, 0.5, new["text"]) or ("Тут я вже плутаюсь, я ж малий 😅 Спитай простіше." if new["author"] == "Власник" else "")


def messenger():
    """Відповідає в особистих чатах і на дошці; зрідка сам пише щось на дошку."""
    if TEAM.load()["paused"] or core_busy():
        return 0
    for r in MSG.rooms(ME):
        if not r["unread"]:
            continue
        room, rows = r["room"], MSG.read(r["room"], 30)
        fresh = [x for x in rows[-r["unread"]:] if x["author"] != ME] or rows[-1:]
        call_me = [x for x in fresh if x["author"] == "Власник" or "?" in x["text"]
                   or re.search(r"\bмал(?:ий|ого|ому|им)\b|pocket", x["text"], re.I)]
        own_today = [x for x in MSG.read(ms.BOARD, 200) if x["author"] == ME and time.time() - x["at"] < 86400]
        if call_me and not (room == ms.BOARD and len(own_today) >= BOARD_REPLIES_PER_DAY):
            reply = msg_reply(room, rows, call_me[-1])      # помилка моделі — не позначаємо, повторимо
            if reply:
                to = ms.BOARD if room == ms.BOARD else next(p for p in ms.parties(room) if p != ME)
                MSG.send(ME, to, reply[:ms.MAX_TEXT])
                if to == "Власник":
                    poke()
        MSG.mark(ME, room, fresh[-1]["id"])
        if call_me:
            return 0            # одна відповідь за прохід, щоб не тримати модель
    lo, hi = (int(x) for x in INITIATIVE_HOURS.split("-"))
    board = MSG.read(ms.BOARD, 200)
    own = [x for x in board if x["author"] == ME]
    today = [x for x in own if time.time() - x["at"] < 86400]
    if (not lo <= int(time.strftime("%H")) < hi or TEAM.active() or len(today) >= BOARD_POSTS_PER_DAY
            or (own and time.time() - own[-1]["at"] < BOARD_POST_GAP)
            or time.time() - load_json(BOARD_TRY).get("at", 0) < BOARD_POST_GAP):
        return 0
    save_json(BOARD_TRY, {"at": time.time()})      # невдала спроба не має повторюватись кожні дві хвилини й садити батарею
    topic = TOPICS[int(time.time() // 3600) % len(TOPICS)]
    text = chatter([{"role": "system", "content": CHATTER}, {"role": "user", "content":
                    f"Постав команді на дошці одне коротке цікаве питання на тему «{topic}». Лише саме питання, без вступу."}], 0.5)
    if text and not any(similar(text, x["text"]) > 0.6 for x in own[-10:]):
        MSG.send(ME, ms.BOARD, text[:ms.MAX_TEXT])
        log("дошка: Pocket AGI написав сам")
    return 0


def social():
    """Один прохід: події, відповіді, ініціатива — під спільним блокуванням."""
    lock = chat_lock()
    if lock is None:
        return 0
    refused = None
    for step in (events, reconcile, lambda: chat(locked=True), talk_close, messenger, initiative):
        try:
            step()
        except ApiError as e:            # дошка й особисті чати обходяться без Notion, тож ідемо далі
            refused = refused or e
        except Exception as e:
            log(f"розмова: крок {getattr(step, '__name__', 'chat')} — помилка {e.__class__.__name__}: {e}")
    if refused:
        raise refused
    return 0


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    if cmd == "say":
        sys.exit(say(" ".join(sys.argv[2:])))
    fn = {"test": test, "pull": pull, "report": report, "chat": chat, "events": events, "reconcile": reconcile,
          "initiative": initiative, "social": social}.get(cmd)
    if not fn:
        print(__doc__)
        sys.exit(2)
    try:
        sys.exit(fn())
    except ApiError as e:
        msg = f"{cmd}: {e}" + (f" — {HINTS[e.code]}" if e.code in HINTS else "")
        print("Помилка " + msg)
        log("помилка " + msg)
        sys.exit(1)
    except (urllib.error.URLError, OSError) as e:
        if cmd == "report":          # демон уже позначив звіт зробленим — знімаємо позначку, хай повторить
            try:
                os.remove(os.path.join(DD, "run", "notion_last_report"))
            except OSError:
                pass
        print(f"Помилка {cmd}: немає зв'язку з Notion ({e.__class__.__name__})")
        log(f"помилка {cmd}: немає зв'язку з Notion")
        sys.exit(1)
