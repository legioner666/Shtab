import json, sys, uuid, itertools
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
DB = {"tasks": [], "chat": []}; seq = itertools.count(1); calls = []
TASKS, CHAT = "42d8c17e165f81aabbd4fa45d9fa78e1", "4318c17e165f81d49ae1f97cacd7d259"
SOURCES = {TASKS: "tasks", CHAT: "chat", "42d8c17e-165f-81e8-9c14-000b91d5dea0": "tasks", "4318c17e-165f-81a7-9369-000b75450d30": "chat"}
def sel(n): return {"type": "select", "select": {"name": n} if n else None}
def rt(t, kind="rich_text"): return {"type": kind, "id": "p%3A" + kind[0], kind: [{"plain_text": x} for x in ([t] if isinstance(t, str) else t)]}
CHILDREN = {}   # id сторінки → блоки
class Bad(Exception): pass
def segs(v):    # межі справжнього Notion: до 100 шматків, у кожному до 2000 знаків UTF-16
    out = [x["text"]["content"] for x in v]
    if len(out) > 100 or any(len(x.encode("utf-16-le")) // 2 > 2000 for x in out): raise Bad()
    return out or [""]
def page(pg):   # сторінка віддає щонайбільше 25 шматків властивості
    props = {k: ({**v, v["type"]: v[v["type"]][:25]} if v.get("type") in ("title", "rich_text") else v) for k, v in pg["properties"].items()}
    return {**pg, "properties": props}
def mk_task(title, ex, status="Нове"):
    n = next(seq); return {"id": str(uuid.uuid4()), "parent": {"type": "database_id", "database_id": "42d8c17e-165f-81aa-bbd4-fa45d9fa78e1"}, "url": f"https://notion.so/t{n}", "created_time": f"2026-12-18T10:{n:02d}:00.000Z",
      "properties": {"ID": {"type": "unique_id", "unique_id": {"prefix": "AGI-TASK", "number": n}}, "Завдання": rt(title, "title"),
      "Статус": {"type": "status", "status": {"name": status}}, "Виконавець": sel(ex), "Проєкт": sel(None), "Пріоритет": sel("Середній"), "Результат": rt("")}}
DB["tasks"] += [mk_task("Перевірити міст", "GPT"), mk_task("Старе", "Claude", "Готово"), mk_task("Задача Pocket", "Pocket AGI")]
DB["chat"] += [{"id": "m1", "created_time": "2026-12-18T09:00:00.000Z", "properties": {"Повідомлення": rt("Привіт", "title"), "Текст": rt("Привіт усім"), "Автор": sel("Власник"), "Кому": sel("Усім")}}]
def conv(props):
    out = {}
    for k, v in props.items():
        if "title" in v: out[k] = rt(segs(v["title"]), "title")
        elif "rich_text" in v: out[k] = rt(segs(v["rich_text"]))
        elif "select" in v: out[k] = sel(v["select"]["name"])
        elif "status" in v: out[k] = {"type": "status", "status": {"name": v["status"]["name"]}}
    return out
def match(pg, f):
    if not f: return True
    if "and" in f: return all(match(pg, x) for x in f["and"])
    p = pg["properties"].get(f["property"], {})
    if "status" in f:
        n = p["status"]["name"]; c = f["status"]
        return n != c["does_not_equal"] if "does_not_equal" in c else n == c["equals"]
    if "select" in f: return (p.get("select") or {}).get("name") == f["select"]["equals"]
    if "unique_id" in f: return p["unique_id"]["number"] == f["unique_id"]["equals"]
    return True
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def parse_request(self):      # міст ходить на /v1 як частину адреси, хаб — як частину шляху
        ok = super().parse_request()
        if ok: self.path = self.path.removeprefix("/v1")
        return ok
    def send(self, code, obj):
        d = json.dumps(obj).encode(); self.send_response(code); self.send_header("Content-Type","application/json"); self.send_header("Content-Length", str(len(d))); self.end_headers(); self.wfile.write(d)
    def body(self): return json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
    def do_POST(self):
        b = self.body(); calls.append((self.path, b))
        if self.headers.get("Authorization") != "Bearer secret_TEST": return self.send(401, {"message": "API token is invalid."})
        if self.path.endswith("/query"):
            key = SOURCES[self.path.split("/")[2]]
            rows = [p for p in DB[key] if match(p, b.get("filter"))]
            rows.sort(key=lambda p: p["created_time"], reverse=True)
            n = b.get("page_size", 100)
            return self.send(200, {"results": [page(x) for x in rows[:n]], "has_more": len(rows) > n})
        if self.path == "/pages":
            key = SOURCES[b["parent"]["database_id"]]
            try: props = conv(b["properties"])
            except Bad: return self.send(400, {"message": "body failed validation"})
            n = next(seq); pg = {"id": str(uuid.uuid4()), "url": f"https://notion.so/p{n}", "created_time": f"2026-12-18T11:{n:02d}:00.000Z", "properties": props, "parent": b["parent"]}
            if key == "tasks":
                pg["properties"]["ID"] = {"type": "unique_id", "unique_id": {"prefix": "AGI-TASK", "number": n}}
                pg["properties"].setdefault("Результат", rt(""))
            CHILDREN[pg["id"]] = b.get("children", [])
            DB[key].append(pg); return self.send(200, page(pg))
        if self.path == "/_dump": return self.send(200, DB)
        self.send(404, {"message": "nf"})
    def do_GET(self):
        calls.append((self.path, None))
        path, _, query = self.path.partition("?")
        if path == "/_calls": return self.send(200, calls)
        if path.startswith("/blocks/"):
            kids = CHILDREN.get(path.split("/")[2], [])
            return self.send(200, {"results": [{"id": "b", "type": "paragraph", "paragraph": {"rich_text": [{"plain_text": x["text"]["content"]} for x in k["paragraph"]["rich_text"]]}} for k in kids], "has_more": False})
        if "/properties/" in path:
            _, _, pid, _, prop = path.split("/")
            pg = next(x for x in DB["tasks"] if x["id"] == pid)
            all_ = next(v for v in pg["properties"].values() if v.get("id") == prop)["rich_text"]
            start = int(dict(x.split("=") for x in query.split("&")).get("start_cursor", 0))
            return self.send(200, {"object": "list", "results": [{"type": "rich_text", "rich_text": x} for x in all_[start:start + 30]],
                                   "has_more": start + 30 < len(all_), "next_cursor": str(start + 30) if start + 30 < len(all_) else None})
        pid = path.split("/")[-1]
        for pg in DB["tasks"] + DB["chat"]:
            if pg["id"].replace("-", "") == pid.replace("-", ""): return self.send(200, page(pg))
        self.send(404, {"message": "nf"})
    def do_PATCH(self):
        b = self.body(); pid = self.path.split("/")[-1]
        for pg in DB["tasks"]:
            if pg["id"] == pid:
                try: pg["properties"].update(conv(b["properties"]))
                except Bad: return self.send(400, {"message": "body failed validation"})
                return self.send(200, page(pg))
        self.send(404, {"message": "nf"})
ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
