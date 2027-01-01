#!/usr/bin/env python3
"""Pocket AGI hub — локальний API для додатка «Штаб».

Слухає лише 127.0.0.1 (інші пристрої в мережі його не бачать).
Авторизація (код спарювання: agi hub-pair):
  v1  заголовок X-Hub-Token: <код>                     (старий режим, лишається запасним)
  v2  X-Hub-Ts: <unix-час> і X-Hub-Sig: HMAC-SHA256(код, METHOD|PATH|TS|sha256(тіло))
      — «захищений режим»: сам код не передається; запит старший за 60 с відкидається.
Ключ Notion лишається в Termux; додаток його ніколи не отримує.
Шляхи /api/v2/... — синоніми /api/... . POST /api/tasks приймає Idempotency-Key
(повтор із тим самим ключем повертає вже створену задачу) і episode_id.

GET  /api/ping                    перевірка зв'язку
GET  /api/status                  agi status + agi stats
GET  /api/tasks                   останні задачі з бази «Завдання ШІ»
GET  /api/tasks/<id>              задача: поля, опис
POST /api/tasks                   нова задача {title, body, executor, project, priority}
GET  /api/files?dir=<папка>       папки й файли всередині Download/AI
GET  /api/files/<шлях>            завантажити файл
POST /api/files?name=&dir=        вивантажити файл (тіло — вміст)
GET  /api/plans                   плани Pocket AGI, які чекають рішення власника
POST /api/plans/<id>              {decision: approve|reject, hash} — рішення саме щодо цього плану
GET  /api/health                  стан системи для екрана: модель, панель, Notion, копії, місце
GET  /api/chat                    спільна розмова (останні повідомлення)
POST /api/chat                    нове повідомлення від власника {text, to}
POST /api/tasks/<id>              змінити задачу {status, executor, priority, reply}
GET  /api/team                    пауза Pocket AGI й поточна тема обговорення
POST /api/team                    {paused: true|false}
POST /api/talk                    почати тему {topic, who, limit}
POST /api/talk/finish             завершити з підсумком
POST /api/talk/stop               зупинити без підсумку
GET  /api/msg/rooms               дошка й особисті чати (лише на телефоні)
GET  /api/msg?room=<кімната>      повідомлення кімнати
POST /api/msg                     написати від власника {to, text}
"""
import base64
import hashlib
import hmac
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import notion_sync as ns  # noqa: E402
import messenger as ms  # noqa: E402
import tasklog as tl  # noqa: E402
import team as tm  # noqa: E402

E = os.environ
AGI, DD = ns.AGI, ns.DD

# Якщо хаб запущено не демоном (без daemon.conf), змінні NOTION_* порожні, і Notion відповідає
# «Invalid request URL» на /v1/databases//query. Тоді беремо відомі ID баз «Штабу».
_DEFAULT_IDS = {
    "DB": "42d8c17e165f81aabbd4fa45d9fa78e1",          # «Завдання ШІ»
    "DS": "42d8c17e-165f-81e8-9c14-000b91d5dea0",
    "CHAT_DB": "4318c17e165f81d49ae1f97cacd7d259",     # «Розмова»
    "CHAT_DS": "4318c17e-165f-81a7-9369-000b75450d30",
}
for _k, _v in _DEFAULT_IDS.items():
    if not getattr(ns, _k, ""):
        setattr(ns, _k, _v)
PORT = int(E.get("HUB_PORT", "8091"))
PANEL = E.get("PANEL_URL", "http://127.0.0.1:8090").rstrip("/")
MODEL = E.get("LLAMA_URL", "http://127.0.0.1:8080").rstrip("/")
TOKEN_PATH = os.path.join(DD, "run", "hub_token")
MAX_UPLOAD = 25 * 1024 * 1024
EXECUTORS = {"Pocket AGI", "Claude", "GPT", "Власник"}
PROJECTS = {"Pocket AGI", "ACOS", "Відео", "Ігри", "Lirnyk", "Sonic Control"}
PRIORITIES = {"Високий", "Середній", "Низький"}
STATUSES = {"Нове", "В роботі", "Потрібен власник", "Готово"}
TEAM = tm.Team(os.path.join(DD, "run"))
MSG = ms.Messenger(os.path.join(DD, "run", "messenger.sqlite"))
SAFE_NAME = re.compile(r"^[^/\\\x00]{1,180}$")
HUB_VERSION = "2.3.0"
FEATURES = ["plans", "dirs", "health", "offline"]   # додаток показує лише те, що вміє ця версія
PROTOCOL = 2
MAX_SKEW = 60                      # с: запит v2, старший (або «молодший») за це, відкидається
IDEM_PATH = os.path.join(DD, "run", "hub_idempotency.json")
IDEM_TTL = 7 * 24 * 3600
IDEM_MAX = 2000
IDEM_KEY = re.compile(r"^[A-Za-z0-9._:-]{8,128}$")
EPISODE_ID = re.compile(r"^[A-Za-z0-9._:-]{1,100}$")
_idem_lock = threading.Lock()


def hub_token():
    os.makedirs(os.path.dirname(TOKEN_PATH), exist_ok=True)
    if not os.path.exists(TOKEN_PATH):
        old = os.umask(0o077)
        try:
            with open(TOKEN_PATH, "w") as f:
                f.write(secrets.token_hex(4).upper() + "-" + secrets.token_hex(4).upper() + "\n")
        finally:
            os.umask(old)
    with open(TOKEN_PATH) as f:
        return f.read().strip()


def _b64(b):
    return base64.b64encode(b).decode()


def _sig_candidates(sig):
    """Підпис можна надіслати в hex або base64 (звичайний чи url-safe)."""
    s = sig.strip()
    out = set()
    if re.fullmatch(r"[0-9a-fA-F]{64}", s):
        out.add(bytes.fromhex(s))
    for dec in (base64.b64decode, base64.urlsafe_b64decode):
        try:
            b = dec(s + "=" * (-len(s) % 4))
            if len(b) == 32:
                out.add(b)
        except Exception:
            pass
    return out


def verify_v2(token, method, raw_path, ts, sig, body, now=None):
    """Повертає (True, ключ, яким підписано) або (False, людська причина)."""
    now = time.time() if now is None else now
    try:
        t = float(ts.strip())
    except (ValueError, AttributeError):
        return False, "захищений режим: немає часу запиту (X-Hub-Ts)"
    if t > 1e12:                     # мілісекунди
        t /= 1000
    if abs(now - t) > MAX_SKEW:
        return False, "захищений режим: запит застарів — перевір час на телефоні або повтори"
    want = _sig_candidates(sig or "")
    if not want:
        return False, "захищений режим: підпис у невідомому форматі (X-Hub-Sig)"
    u = urllib.parse.urlsplit(raw_path)
    paths = {raw_path, u.path, urllib.parse.unquote(u.path)}
    h = hashlib.sha256(body or b"")
    hashes = {h.hexdigest(), _b64(h.digest())}
    keys = {token, token.upper(), token.lower()}
    for k in keys:
        for p in paths:
            for bh in hashes:
                for sep in ("|", "\n"):
                    msg = sep.join((method.upper(), p, ts.strip(), bh)).encode()
                    mac = hmac.new(k.encode(), msg, hashlib.sha256).digest()
                    if any(hmac.compare_digest(mac, w) for w in want):
                        return True, k
    return False, "захищений режим: невірний підпис — перевір код спарювання (agi hub-pair)"


def _idem_load():
    try:
        with open(IDEM_PATH, encoding="utf-8") as f:
            d = json.load(f)
        return d if isinstance(d, dict) else {}
    except (OSError, ValueError):
        return {}


def _idem_save(d):
    os.makedirs(os.path.dirname(IDEM_PATH), exist_ok=True)
    now = time.time()
    d = {k: v for k, v in d.items() if now - v.get("time", 0) < IDEM_TTL}
    if len(d) > IDEM_MAX:
        d = dict(sorted(d.items(), key=lambda kv: kv[1].get("time", 0))[-IDEM_MAX:])
    tmp = IDEM_PATH + ".tmp"
    old = os.umask(0o077)
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(d, f, ensure_ascii=False)
        os.replace(tmp, IDEM_PATH)
    finally:
        os.umask(old)


def create_task_once(d, key):
    """Створити задачу не більше одного разу на ключ ідемпотентності."""
    if not key:
        return create_task(d)
    if not IDEM_KEY.match(key):
        raise ValueError("недопустимий Idempotency-Key")
    with _idem_lock:
        store = _idem_load()
        hit = store.get(key)
        if hit and time.time() - hit.get("time", 0) < IDEM_TTL:
            res = dict(hit["result"])
            res["replayed"] = True
            return res
        res = create_task(d)
        store[key] = {"time": time.time(), "result": res}
        try:
            _idem_save(store)
        except OSError as e:
            ns.log(f"додаток «Штаб»: не вдалося зберегти ключ повтору ({e.__class__.__name__})")
        return res


def files_dir():
    """Робоча папка Download/AI (або Download/Al — назва на телефоні неоднозначна)."""
    base = os.path.expanduser(E.get("HUB_FILES_BASE", "~/storage/downloads"))
    for n in ("AI", "Al"):
        p = os.path.join(base, n)
        if os.path.isdir(p):
            return p
    p = os.path.join(base, "AI")
    os.makedirs(p, exist_ok=True)
    return p


def safe_path(rel):
    """Шлях усередині Download/AI. Приховані файли, «..» і посилання назовні не проходять."""
    parts = str(rel).strip("/").split("/")
    if len(parts) > 20 or any(not SAFE_NAME.match(x) or x.startswith(".") for x in parts):
        raise ValueError("недопустима назва файлу")
    d = os.path.realpath(files_dir())
    p = os.path.realpath(os.path.join(d, *parts))
    if not p.startswith(d + os.sep):
        raise ValueError("недопустима назва файлу")
    return p


def prop_text(p):
    t = p.get("type")
    v = p.get(t)
    if t in ("title", "rich_text"):
        return ns.plain(v)
    if t in ("select", "status"):
        return (v or {}).get("name", "")
    if t == "unique_id":
        return f"{v.get('prefix') or ''}-{v.get('number')}".lstrip("-") if v else ""
    if t == "created_time":
        return v or ""
    return ""


_bot = {"id": None, "at": 0.0}


def bot_id():
    """ID інтеграції Штабу в Notion: задачі з іншим автором створено не в додатку."""
    if _bot["id"] is None and time.time() - _bot["at"] > 600:
        _bot["at"] = time.time()
        try:
            _bot["id"] = ns.call("GET", "/v1/users/me").get("id")
        except Exception:           # без цього задачі просто не матимуть позначки
            pass
    return _bot["id"]


def outside(page):
    author, me = (page.get("created_by") or {}).get("id"), _bot["id"]
    return bool(author and me and author != me)


def task_summary(page):
    props = {k: prop_text(v) for k, v in page.get("properties", {}).items()}
    return {
        "id": page["id"],
        "url": page.get("url", ""),
        "title": props.get("Завдання", ""),
        "status": props.get("Статус", ""),
        "executor": props.get("Виконавець", ""),
        "project": props.get("Проєкт", ""),
        "priority": props.get("Пріоритет", ""),
        "result": props.get("Результат", ""),
        "created": props.get("Створено", "") or page.get("created_time", ""),
        "code": props.get("ID", ""),
        "outside": outside(page),
    }


# База «Завдання ШІ»: джерело даних (data source) — запасне, якщо в notion_sync його не задано.
TASKS_DS = E.get("HUB_TASKS_DS", "42d8c17e-165f-81e8-9c14-000b91d5dea0")
OLD_API = "2022-06-28"      # у новіших версіях Notion /v1/databases/<id>/query — «Invalid request URL»


# notion_sync (розмова, нові повідомлення) кличе Notion без версії. Для запитів, які в новій версії API
# дають «Invalid request URL», хаб явно ставить стару версію. Запити з указаною версією не змінюються.
_ns_call = ns.call
_COMPAT = (re.compile(r"/v1/databases/[^/]+/query"), re.compile(r"/v1/pages"))


def _call_compat(method, path, body=None, *rest, **kw):
    if not rest and not kw and any(r.fullmatch(path) for r in _COMPAT):
        return _ns_call(method, path, body, OLD_API)
    return _ns_call(method, path, body, *rest, **kw)


ns.call = _call_compat


class Cache:
    """Остання відповідь Notion. Екрани питають часто, Notion — раз на кілька секунд; без зв'язку видно останнє відоме."""
    def __init__(self, fetch, ttl):
        self.fetch, self.ttl, self.lock = fetch, ttl, threading.Lock()
        self.value, self.at, self.ok_at, self.pause_till, self.error, self.changes = None, 0, 0, 0, "", 0

    def get(self, fresh=False):
        with self.lock:                 # паралельні запити чекають одного походу в Notion
            now = time.time()
            if self.value is None or ((fresh or now - self.at >= self.ttl) and now >= self.pause_till):
                before = self.changes
                try:
                    self.value = self.fetch()
                    self.ok_at, self.error = time.time(), ""
                    self.at = self.ok_at if before == self.changes else 0   # поки читали, щось змінили — спитаємо ще раз
                except (ns.ApiError, OSError) as e:
                    self.error = f"Notion: {e}" if isinstance(e, ns.ApiError) else "немає зв'язку з Notion"
                    if self.value is None:
                        raise
                    self.pause_till = time.time() + 15
            return self.value, {"offline": bool(self.error), "at": int(self.ok_at), "error": self.error}

    def drop(self):
        """Власник щойно щось змінив — наступний запит іде в Notion."""
        self.changes += 1
        self.at = self.pause_till = 0


def query_tasks(body):
    tries = []
    for ds in dict.fromkeys(x for x in (getattr(ns, "DS", ""), TASKS_DS) if x):
        tries.append((f"/v1/data_sources/{ds}/query", "2025-09-03"))
    tries.append((f"/v1/databases/{ns.DB}/query", OLD_API))
    last = None
    for path, ver in tries:
        try:
            return ns.call("POST", path, body, ver)
        except ns.ApiError as e:
            if e.code not in (400, 403, 404):
                raise
            last = e
    raise last


def list_tasks():
    """Усі незавершені задачі (а не лише 100 найновіших) і 60 останніх готових."""
    bot_id()
    pages, cursor = [], None
    for _ in range(5):
        res = query_tasks({"page_size": 100, "sorts": [{"timestamp": "created_time", "direction": "descending"}],
                           "filter": {"property": "Статус", "status": {"does_not_equal": "Готово"}},
                           **({"start_cursor": cursor} if cursor else {})})
        pages += res.get("results", [])
        cursor = res.get("next_cursor")
        if not res.get("has_more") or not cursor:
            break
    pages += query_tasks({"page_size": 60, "sorts": [{"timestamp": "last_edited_time", "direction": "descending"}],
                          "filter": {"property": "Статус", "status": {"equals": "Готово"}}}).get("results", [])
    # У списку — лише останній запис журналу: увесь текст віддає /api/tasks/<id>.
    rows = [{**t, "result": tl.last_entry(t["result"])[:1500]} for t in map(task_summary, pages)]
    return sorted(rows, key=lambda t: t["created"], reverse=True)


TASKS = Cache(list_tasks, 15)
CHAT = Cache(lambda: ns.chat_list(80), 6)


def get_task(tid):
    if not re.fullmatch(r"[0-9a-fA-F-]{32,36}", tid):
        raise ValueError("недопустимий ID")
    page = ns.call("GET", f"/v1/pages/{tid}")
    t = task_summary(page)
    t["result"] = tl.full_text(ns.call, page)
    t["body"] = ns.body_text(tid)
    return t


def para(text):
    return {"object": "block", "type": "paragraph", "paragraph": {"rich_text": tl.rich(text)}}


def clean(value, limit, what):
    """Задовгий текст — зрозуміла помилка. Мовчки обрізати не можна: власник не помітить, що кінець зник."""
    text = str(value or "").strip()
    if len(text) > limit:
        raise ValueError(f"{what}: {len(text)} знаків, а можна до {limit}")
    return text


def create_task(d):
    title = clean(d.get("title"), 200, "Назва задовга")
    body = clean(d.get("body"), 50_000, "Опис задовгий")
    executor = d.get("executor", "Pocket AGI")
    project = d.get("project") or None
    priority = d.get("priority") or "Середній"
    if not title:
        raise ValueError("потрібна назва задачі")
    if executor not in EXECUTORS or (project and project not in PROJECTS) or priority not in PRIORITIES:
        raise ValueError("недопустиме значення поля")
    if executor == "Pocket AGI" and len(title) + len(body) > ns.MAX_CHARS - 60:      # 60 — службовий рядок і відступи
        raise ValueError(f"Pocket AGI читає до {ns.MAX_CHARS - 60} знаків, а тут {len(title) + len(body)}. Скороти або доручи Claude чи GPT")
    episode = str(d.get("episode_id") or "").strip()
    if episode and not EPISODE_ID.match(episode):
        raise ValueError("недопустимий episode_id")
    props = {
        "Завдання": {"title": [{"type": "text", "text": {"content": title}}]},
        "Статус": {"status": {"name": "Нове"}},
        "Виконавець": {"select": {"name": executor}},
        "Пріоритет": {"select": {"name": priority}},
    }
    if project:
        props["Проєкт"] = {"select": {"name": project}}
    page = ns.call("POST", "/v1/pages", {
        "parent": {"database_id": ns.DB},
        "properties": props,
        "children": [para("Створено в додатку «Штаб».")]
                    + ([para(f"Серія: {episode}")] if episode else [])
                    + ([para(body)] if body else []),
    }, OLD_API)
    TASKS.drop()
    ns.log(f"додаток «Штаб»: нова задача «{title[:60]}» для {executor}")
    if executor == "Pocket AGI":
        wake_pocket("pull")             # береться одразу, а не за чергою раз на 15 хвилин
    return task_summary(page)


def edit_task(tid, d):
    if not re.fullmatch(r"[0-9a-fA-F-]{32,36}", tid):
        raise ValueError("недопустимий ID")
    props = {}
    for key, name, allowed, kind in (("status", "Статус", STATUSES, "status"), ("executor", "Виконавець", EXECUTORS, "select"),
                                     ("priority", "Пріоритет", PRIORITIES, "select")):
        v = d.get(key)
        if v:
            if v not in allowed:
                raise ValueError("недопустиме значення поля")
            props[name] = {kind: {"name": v}}
    reply = clean(d.get("reply"), 20_000, "Відповідь задовга")
    if not props and not reply:
        raise ValueError("нічого змінювати")
    with tl.lock(os.path.join(DD, "run")):
        page = write_task(tid, props, reply)
    TASKS.drop()
    ns.log("додаток «Штаб»: змінено задачу (" + ", ".join(props) + ")")
    return task_summary(page)


def write_task(tid, props, reply):
    page = ns.call("GET", f"/v1/pages/{tid}")
    parent = page.get("parent") or {}
    ours = {x.replace("-", "") for x in (ns.DB, getattr(ns, "DS", ""), TASKS_DS) if x}
    if not {str(parent.get(k) or "").replace("-", "") for k in ("database_id", "data_source_id")} & ours:
        raise ValueError("це не задача Штабу")
    if reply:
        props["Результат"] = {"rich_text": tl.add_entry(ns.call, page, "Власник", reply)}
    return ns.call("PATCH", f"/v1/pages/{tid}", {"properties": props})


def wake_pocket(job="social"):
    subprocess.Popen([sys.executable, os.path.join(DD, "notion_sync.py"), job], cwd=AGI,
                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)


def team_state():
    d = TEAM.load()
    t = d["talk"]
    if t and t["status"] in ("active", "closing"):
        t = dict(t, counts=tm.counts(t, CHAT.get()[0]))
    else:
        t = None
    return {"paused": d["paused"], "talk": t}


def talk_start(d):
    try:
        limit = int(d.get("limit", 3))
    except (TypeError, ValueError):
        raise ValueError("ліміт — від 1 до 5 повідомлень")
    who = d.get("who")
    t = TEAM.start(d.get("topic", ""), who if isinstance(who, list) else [], limit)
    try:
        ns.chat_post("Власник", "Усім", tm.announcement(t))
    except Exception:
        TEAM.finish(t["id"], "stopped")      # у «Розмову» не потрапило — теми немає
        raise
    CHAT.drop()
    ns.log(f"додаток «Штаб»: нова тема «{t['topic'][:60]}»")
    if "Pocket AGI" in t["who"]:
        wake_pocket()
    return team_state()


def talk_end(stop):
    t = TEAM.active()
    if not t:
        raise ValueError("відкритої теми немає")
    TEAM.finish(t["id"], "stopped" if stop else "closing")
    if stop:
        ns.chat_post("Власник", "Усім", f"⛔ Тему «{t['topic'][:120]}» зупинено. Більше на неї не відповідайте.")
        CHAT.drop()
    else:
        wake_pocket()
    return team_state()


def status():
    ctl = os.path.join(DD, "agictl.sh")
    out = {}
    for arg in ("status", "stats"):
        try:
            out[arg] = subprocess.run(["bash", ctl, arg], capture_output=True, text=True, timeout=60).stdout.strip()
        except subprocess.TimeoutExpired:
            out[arg] = f"(agi {arg}: немає відповіді)"
    return out


def list_files(rel=""):
    rel = rel.strip("/")
    d = safe_path(rel) if rel else files_dir()
    if not os.path.isdir(d):
        raise ValueError("такої папки вже немає")
    dirs, files = [], []
    with os.scandir(d) as it:
        for e in it:
            if e.name.startswith("."):
                continue
            try:
                st = e.stat()
                (dirs if e.is_dir() else files).append({"name": e.name, "size": st.st_size, "mtime": int(st.st_mtime)})
            except OSError:
                continue            # файл зник, поки читали папку
    files.sort(key=lambda x: -x["mtime"])
    dirs.sort(key=lambda x: (x["name"] == "_trash", x["name"].lower()))
    return {"dir": rel, "dirs": dirs, "files": files[:500], "more": max(0, len(files) - 500)}


# ---------------- плани Pocket AGI: рішення власника без переходу в панель ----------------
class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a):
        return None


_panel = urllib.request.build_opener(urllib.request.ProxyHandler({}), _NoRedirect)


def decide_plan(rid, d):
    """Натискає ті самі кнопки, що й у панелі: перевірки ядра (план не змінився, ядро вільне) лишаються його."""
    action, mark = {"approve": "approve_mission", "reject": "reject_mission"}.get(d.get("decision")), str(d.get("hash", ""))
    if not action or not re.fullmatch(r"[0-9a-f]{64}", mark):
        raise ValueError("недопустиме рішення")
    if not any(p["id"] == rid and p["hash"] == mark for p in ns.pending_plans()):
        raise ValueError("цей план уже вирішено або він змінився — онови екран")
    try:
        with _panel.open(f"{PANEL}/answer/{rid}", timeout=15) as r:
            token = re.search(r'name="token" value="([^"]+)"', r.read().decode("utf-8", "replace"))
        if not token:
            raise ValueError("панель Pocket AGI іншої версії — виріши цей план у самій панелі")
        form = urllib.parse.urlencode({"token": token[1], "action": action, "run": rid, "goal": mark}).encode()
        try:
            _panel.open(urllib.request.Request(PANEL + "/", data=form, method="POST"), timeout=30).close()
        except urllib.error.HTTPError as e:
            if e.code != 303:           # 303 — панель прийняла рішення
                why = re.search(r'role="alert">([^<]+)<', e.read().decode("utf-8", "replace"))
                raise ValueError(why[1] if why else f"панель не прийняла рішення ({e.code})")
    except (urllib.error.URLError, TimeoutError, ConnectionError):
        raise ValueError("панель Pocket AGI не відповідає — перевір «Стан» на вкладці Pocket AGI")
    for _ in range(20):                 # ядро записує рішення за секунду-дві
        row = ns.core_row(rid)
        if row and row["status"] != "awaiting_review":
            break
        time.sleep(PLAN_PAUSE)
    ns.log(f"додаток «Штаб»: план місії #{rid} " + ("підтверджено" if d["decision"] == "approve" else "відхилено"))
    return {"id": rid, "status": row["status"] if row else ""}


PLAN_PAUSE = 0.5


# ---------------- стан системи ----------------
def _alive(url):
    try:
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(url, timeout=3) as r:
            return r.status < 500
    except urllib.error.HTTPError as e:
        return e.code < 500
    except (OSError, ValueError):
        return False


def _newest(folder, ends):
    try:
        return max((int(e.stat().st_mtime) for e in os.scandir(folder) if e.name.endswith(ends)), default=0)
    except OSError:
        return 0


def health():
    """Коротко й людською мовою: що працює, що ні. Деталі — у /api/status."""
    try:
        with open(os.path.join(DD, "run", "lock", "pid")) as f:
            os.kill(int(f.read()), 0)
        daemon = True
    except (OSError, ValueError):
        daemon = False
    free = shutil.disk_usage(AGI)
    return {"hub": HUB_VERSION, "daemon": daemon, "stopped": os.path.exists(os.path.join(AGI, "STOP")),
            "model": _alive(MODEL + "/health"), "panel": _alive(PANEL + "/api/state"), "paused": TEAM.load()["paused"],
            "notion_key": os.path.exists(ns.TOKEN_FILE), "notion_ok": TASKS.ok_at or CHAT.ok_at, "notion_error": TASKS.error or CHAT.error,
            "core_backup": _newest(os.path.join(AGI, "backups"), ".db"),
            "own_backup": _newest(os.path.expanduser("~/.shtab_backups"), ".sqlite"),
            "free_gb": round(free.free / 2 ** 30, 1)}


class Hub(BaseHTTPRequestHandler):
    server_version = "PocketAGIHub/2"
    timeout = 120
    token = ""
    auth_mode = ""
    _body = None
    _reply_key = ""

    def log_message(self, *a):
        pass

    def send_json(self, code, obj):
        b = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("X-Hub-Protocol", str(PROTOCOL))
        if self._reply_key:   # «Кадр» 0.3 перевіряє підпис відповіді: v2|<підпис запиту>|<nonce>|sha256(тіло)
            sig, nonce = self.headers.get("X-Hub-Sig", "").strip(), self.headers.get("X-Hub-Nonce", "").strip()
            msg = f"v2|{sig}|{nonce}|{hashlib.sha256(b).hexdigest()}".encode()
            self.send_header("X-Hub-Reply", hmac.new(self._reply_key.encode(), msg, hashlib.sha256).hexdigest())
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def length(self):
        try:
            n = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            raise ValueError("недопустимий Content-Length")
        if n < 0:
            raise ValueError("недопустимий Content-Length")
        return n

    def body(self, limit, too_big):
        if self._body is None:
            n = self.length()
            if n > limit:
                raise ValueError(too_big)
            self._body = self.rfile.read(n) if n else b""
            if len(self._body) < n:
                raise ValueError("передачу перервано")
        if len(self._body) > limit:
            raise ValueError(too_big)
        return self._body

    def authorized(self, method):
        self.auth_mode = ""
        sig = self.headers.get("X-Hub-Sig", "")
        if sig:
            try:
                data = self.body(MAX_UPLOAD, "запит завеликий")
            except ValueError as e:
                self.send_json(400, {"error": str(e)})
                return False
            ok, why = verify_v2(self.token, method, self.path, self.headers.get("X-Hub-Ts", ""), sig, data)
            if ok:
                self.auth_mode = "v2"
                if self.headers.get("X-Hub-Nonce"):
                    self._reply_key = why
                return True
            self.send_json(401, {"error": why})
            return False
        got = self.headers.get("X-Hub-Token", "")
        if got and hmac.compare_digest(got.strip().upper(), self.token.upper()):
            self.auth_mode = "v1"
            return True
        self.send_json(401, {"error": "невірний токен спарювання — agi hub-pair"})
        return False

    def route(self, method):
        self._body = None
        self._reply_key = ""
        if not self.authorized(method):
            return
        u = urllib.parse.urlparse(self.path)
        path = urllib.parse.unquote(u.path)
        if path.startswith("/api/v2/"):
            path = "/api/" + path[len("/api/v2/"):]
        q = urllib.parse.parse_qs(u.query)
        try:
            if method == "GET" and path == "/api/ping":
                return self.send_json(200, {"ok": True, "notion": os.path.exists(ns.TOKEN_FILE),
                                            "version": HUB_VERSION, "protocol": PROTOCOL, "protocols": [1, 2],
                                            "v2": True, "hmac": True, "secure": True,
                                            "idempotency": True, "auth": self.auth_mode, "features": FEATURES})
            if method == "GET" and path == "/api/status":
                return self.send_json(200, status())
            if method == "GET" and path == "/api/tasks":
                tasks, net = TASKS.get("fresh" in q)
                return self.send_json(200, {"tasks": tasks, **net})
            if method == "GET" and path == "/api/health":
                return self.send_json(200, health())
            if method == "GET" and path == "/api/plans":
                return self.send_json(200, {"plans": ns.pending_plans()})
            if method == "POST" and re.fullmatch(r"/api/plans/\d{1,12}", path):
                d = json.loads(self.body(4096, "запит завеликий") or b"{}")
                if not isinstance(d, dict):
                    raise ValueError("очікувався JSON-об'єкт")
                return self.send_json(200, decide_plan(int(path.rsplit("/", 1)[1]), d))
            if method == "GET" and path.startswith("/api/tasks/"):
                return self.send_json(200, get_task(path[len("/api/tasks/"):]))
            if method == "POST" and path == "/api/tasks":
                d = json.loads(self.body(512 * 1024, "задача завелика") or b"{}")
                if not isinstance(d, dict):
                    raise ValueError("очікувався JSON-об'єкт")
                key = (self.headers.get("Idempotency-Key") or d.get("idempotency_key")
                       or d.get("request_id") or "").strip()
                return self.send_json(200, create_task_once(d, key))
            if method == "POST" and (path.startswith("/api/tasks/") or path in ("/api/team", "/api/talk")):
                d = json.loads(self.body(512 * 1024, "запит завеликий") or b"{}")
                if not isinstance(d, dict):
                    raise ValueError("очікувався JSON-об'єкт")
                if path == "/api/talk":
                    return self.send_json(200, talk_start(d))
                if path == "/api/team":
                    if not isinstance(d.get("paused"), bool):
                        raise ValueError("paused: true або false")
                    TEAM.pause(d["paused"])
                    ns.log("додаток «Штаб»: Pocket AGI " + ("на паузі" if d["paused"] else "знову працює"))
                    return self.send_json(200, team_state())
                return self.send_json(200, edit_task(path[len("/api/tasks/"):], d))
            if method == "GET" and path == "/api/msg/rooms":
                return self.send_json(200, {"rooms": MSG.rooms("Власник")})
            if method == "GET" and path == "/api/msg":
                return self.send_json(200, {"messages": MSG.read((q.get("room") or [ms.BOARD])[0], 100, "Власник")})
            if method == "POST" and path == "/api/msg":
                d = json.loads(self.body(32 * 1024, "повідомлення завелике") or b"{}")
                if not isinstance(d, dict):
                    raise ValueError("очікувався JSON-об'єкт")
                m = MSG.send("Власник", str(d.get("to", ms.BOARD)), d.get("text", ""))
                if m["room"] == ms.BOARD or "Pocket AGI" in m["room"]:
                    wake_pocket()
                return self.send_json(200, m)
            if method == "GET" and path == "/api/team":
                return self.send_json(200, team_state())
            if method == "POST" and path in ("/api/talk/finish", "/api/talk/stop"):
                return self.send_json(200, talk_end(path.endswith("stop")))
            if method == "GET" and path == "/api/chat":
                msgs, net = CHAT.get("fresh" in q)
                return self.send_json(200, {"messages": msgs, **net})
            if method == "POST" and path == "/api/chat":
                d = json.loads(self.body(256 * 1024, "повідомлення завелике") or b"{}")
                if not isinstance(d, dict):
                    raise ValueError("очікувався JSON-об'єкт")
                m = ns.chat_post("Власник", d.get("to", "Усім"), str(d.get("text", "")))
                CHAT.drop()
                if m["to"] in ("Pocket AGI", "Усім"):   # Pocket AGI відповість одразу, у фоні
                    subprocess.Popen([sys.executable, os.path.join(DD, "notion_sync.py"), "chat"], cwd=AGI,
                                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
                return self.send_json(200, m)
            if method == "GET" and path == "/api/files":
                return self.send_json(200, list_files((q.get("dir") or [""])[0]))
            if method == "GET" and path.startswith("/api/files/"):
                p = safe_path(path[len("/api/files/"):])
                if not os.path.isfile(p):
                    return self.send_json(404, {"error": "файл не знайдено"})
                size = os.path.getsize(p)
                self.send_response(200)
                self.send_header("X-Hub-Protocol", str(PROTOCOL))
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(size))
                self.end_headers()
                with open(p, "rb") as f:
                    while chunk := f.read(65536):
                        self.wfile.write(chunk)
                return
            if method == "POST" and path == "/api/files":
                name, folder = (q.get("name") or [""])[0], (q.get("dir") or [""])[0].strip("/")
                if "/" in name:
                    raise ValueError("недопустима назва файлу")
                p = safe_path(f"{folder}/{name}" if folder else name)
                if not os.path.isdir(os.path.dirname(p)):
                    raise ValueError("такої папки вже немає")
                n = self.length()
                if n > MAX_UPLOAD:
                    raise ValueError("файл більший за 25 МБ")
                if os.path.exists(p):
                    base, ext = os.path.splitext(p)
                    i = 1
                    while os.path.exists(f"{base} ({i}){ext}"):
                        i += 1
                    p = f"{base} ({i}){ext}"
                tmp = p + ".part"
                with open(tmp, "wb") as f:
                    left = n
                    if self._body is not None:      # v2: тіло вже прочитане для підпису
                        f.write(self._body[:n])
                        left = n - min(n, len(self._body))
                    while left > 0:
                        chunk = self.rfile.read(min(65536, left))
                        if not chunk:
                            break
                        f.write(chunk)
                        left -= len(chunk)
                if left:
                    os.remove(tmp)
                    raise ValueError("передачу файлу перервано")
                os.replace(tmp, p)
                ns.log(f"додаток «Штаб»: отримано файл {os.path.basename(p)}")
                return self.send_json(200, {"name": os.path.basename(p), "size": n})
            self.send_json(404, {"error": "невідомий запит"})
        except ValueError as e:   # включно з JSONDecodeError
            self.send_json(400, {"error": str(e) if not isinstance(e, json.JSONDecodeError)
                                 else "недопустимий JSON"})
        except ns.ApiError as e:
            hint = ns.HINTS.get(e.code, "")
            self.send_json(502, {"error": f"Notion: {e}" + (f" — {hint}" if hint else "")})
        except SystemExit as e:  # немає ключа Notion тощо
            self.send_json(503, {"error": str(e)})
        except OSError as e:
            self.send_json(502, {"error": f"немає зв'язку або помилка файлу ({e.__class__.__name__})"})
        except Exception as e:          # несподіване: додаток має отримати відповідь, а не обрив
            ns.log(f"хаб: помилка {method} {path}: {e.__class__.__name__}: {e}")
            self.send_json(500, {"error": f"внутрішня помилка хаба ({e.__class__.__name__}) — деталі в logs/daemon.log"})

    def do_GET(self):
        self.route("GET")

    def do_POST(self):
        self.route("POST")


def main():
    if len(sys.argv) > 1 and sys.argv[1] == "token":
        print(hub_token())
        return
    Hub.token = hub_token()
    srv = ThreadingHTTPServer(("127.0.0.1", PORT), Hub)
    ns.log(f"хаб для додатка «Штаб» слухає 127.0.0.1:{PORT}")
    srv.serve_forever()


if __name__ == "__main__":
    main()
