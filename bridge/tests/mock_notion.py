import json, sys, uuid, itertools
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
DB = {"tasks": [], "chat": []}; seq = itertools.count(1); calls = []
TASKS, CHAT = "42d8c17e165f81aabbd4fa45d9fa78e1", "4318c17e165f81d49ae1f97cacd7d259"
def sel(n): return {"type": "select", "select": {"name": n} if n else None}
def rt(t, kind="rich_text"): return {"type": kind, kind: [{"plain_text": t}]}
def mk_task(title, ex, status="Нове"):
    n = next(seq); return {"id": str(uuid.uuid4()), "parent": {"type": "database_id", "database_id": "42d8c17e-165f-81aa-bbd4-fa45d9fa78e1"}, "url": f"https://notion.so/t{n}", "created_time": f"2026-12-18T10:{n:02d}:00.000Z",
      "properties": {"ID": {"type": "unique_id", "unique_id": {"prefix": "AGI-TASK", "number": n}}, "Завдання": rt(title, "title"),
      "Статус": {"type": "status", "status": {"name": status}}, "Виконавець": sel(ex), "Проєкт": sel(None), "Пріоритет": sel("Середній"), "Результат": rt("")}}
DB["tasks"] += [mk_task("Перевірити міст", "GPT"), mk_task("Старе", "Claude", "Готово"), mk_task("Задача Pocket", "Pocket AGI")]
DB["chat"] += [{"id": "m1", "created_time": "2026-12-18T09:00:00.000Z", "properties": {"Повідомлення": rt("Привіт", "title"), "Текст": rt("Привіт усім"), "Автор": sel("Власник"), "Кому": sel("Усім")}}]
def conv(props):
    out = {}
    for k, v in props.items():
        if "title" in v: out[k] = rt("".join(x["text"]["content"] for x in v["title"]), "title")
        elif "rich_text" in v: out[k] = rt("".join(x["text"]["content"] for x in v["rich_text"]))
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
    def send(self, code, obj):
        d = json.dumps(obj).encode(); self.send_response(code); self.send_header("Content-Type","application/json"); self.send_header("Content-Length", str(len(d))); self.end_headers(); self.wfile.write(d)
    def body(self): return json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
    def do_POST(self):
        b = self.body(); calls.append((self.path, b))
        if self.headers.get("Authorization") != "Bearer secret_TEST": return self.send(401, {"message": "API token is invalid."})
        if self.path.endswith("/query"):
            key = "tasks" if TASKS in self.path else "chat"
            rows = [p for p in DB[key] if match(p, b.get("filter"))]
            rows.sort(key=lambda p: p["created_time"], reverse=True)
            return self.send(200, {"results": rows[: b.get("page_size", 100)]})
        if self.path == "/pages":
            key = "tasks" if b["parent"]["database_id"] == TASKS else "chat"
            n = next(seq); pg = {"id": str(uuid.uuid4()), "url": f"https://notion.so/p{n}", "created_time": f"2026-12-18T11:{n:02d}:00.000Z", "properties": conv(b["properties"])}
            if key == "tasks": pg["properties"]["ID"] = {"type": "unique_id", "unique_id": {"prefix": "AGI-TASK", "number": n}}
            DB[key].append(pg); return self.send(200, pg)
        if self.path == "/_dump": return self.send(200, DB)
        self.send(404, {"message": "nf"})
    def do_GET(self):
        pid = self.path.split("/")[-1]
        for pg in DB["tasks"] + DB["chat"]:
            if pg["id"].replace("-", "") == pid: return self.send(200, pg)
        self.send(404, {"message": "nf"})
    def do_PATCH(self):
        b = self.body(); pid = self.path.split("/")[-1]
        for pg in DB["tasks"]:
            if pg["id"] == pid: pg["properties"].update(conv(b["properties"])); return self.send(200, pg)
        self.send(404, {"message": "nf"})
ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
