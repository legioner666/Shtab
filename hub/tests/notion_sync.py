"""Заглушка notion_sync для тестів хаба: без мережі й без Notion."""
import os
import tempfile

AGI = DD = tempfile.mkdtemp(prefix="hubtest_")
TOKEN_FILE = os.path.join(DD, "notion_token")
DS, DB = "", "db"
HINTS = {}
CREATED = []
LOG = []


class ApiError(Exception):
    def __init__(self, code=500, msg="err"):
        super().__init__(msg)
        self.code = code


def call(method, path, body=None, version=None):
    if method == "POST" and path == "/v1/pages":
        CREATED.append(body)
        n = len(CREATED)
        return {"id": f"{n:032x}", "url": f"https://notion.test/{n}", "properties": {
            "Завдання": {"type": "title", "title": body["properties"]["Завдання"]["title"]},
            "Статус": {"type": "status", "status": {"name": "Нове"}}}}
    if path.endswith("/query"):
        return {"results": []}
    raise ApiError(404, "not found")


def plain(v):
    return "".join(x.get("text", {}).get("content", "") for x in (v or []))


def body_text(tid):
    return ""


def log(m):
    LOG.append(m)


def chat_list(n):
    return []


def chat_post(author, to, text):
    return {"author": author, "to": to, "text": text}
