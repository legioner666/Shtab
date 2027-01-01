"""Заглушка notion_sync для тестів хаба: без мережі й без Notion."""
import os
import tempfile

AGI = DD = tempfile.mkdtemp(prefix="hubtest_")
TOKEN_FILE = os.path.join(DD, "notion_token")
DS, DB = "", ""
MAX_CHARS = 4000
CHAT_DB = CHAT_DS = ""
HINTS = {}
CREATED = []
LOG = []
CALLS = []
FAIL_DS = False


class ApiError(Exception):
    def __init__(self, code=500, msg="err"):
        super().__init__(msg)
        self.code = code


def call(method, path, body=None, version=None):
    CALLS.append((path, version))
    if method == "POST" and path == "/v1/pages":
        CREATED.append(body)
        n = len(CREATED)
        return {"id": f"{n:032x}", "url": f"https://notion.test/{n}", "properties": {
            "Завдання": {"type": "title", "title": body["properties"]["Завдання"]["title"]},
            "Статус": {"type": "status", "status": {"name": "Нове"}}}}
    if path.endswith("/query"):
        if "/databases/" in path and version != "2022-06-28":
            raise ApiError(400, "HTTP 400: Invalid request URL")
        if "/data_sources/" in path and FAIL_DS:
            raise ApiError(404, "HTTP 404: not found")
        return {"results": []}
    raise ApiError(404, "not found")


def plain(v):
    return "".join(x.get("text", {}).get("content", "") for x in (v or []))


def body_text(tid):
    return ""


def log(m):
    LOG.append(m)


def chat_list(n):
    path = f"/v1/data_sources/{CHAT_DS}/query" if CHAT_DS else f"/v1/databases/{CHAT_DB}/query"
    if path in ("/v1/databases//query", "/v1/data_sources//query"):
        raise ApiError(400, "Invalid request URL.")
    return call("POST", path, {"page_size": n}).get("results", [])


def chat_post(author, to, text):
    return {"author": author, "to": to, "text": text}
