"""Журнал задачі «Штабу»: поле «Результат» у Notion. Записи лише додаються, чуже ніколи не перезаписується.

Спільне для хаба й notion_sync. Міст має ті самі правила у себе, бо працює й без цієї папки.
Запис: «2027-01-01 14:30 (Claude): текст».
"""
import contextlib
import fcntl
import os
import re
import time
import urllib.parse

ENTRY = re.compile(r"^\d{4}-\d{2}-\d{2}(?: \d{2}:\d{2})?(?: \(([^)\n]{1,40})\))?: ", re.M)


def chunks(text, size=1900):
    """Notion приймає до 2000 знаків у шматку й рахує емодзі за два."""
    out, cur, n = [], [], 0
    for ch in text:
        w = 2 if ord(ch) > 0xFFFF else 1
        if n + w > size:
            out.append("".join(cur))
            cur, n = [], 0
        cur.append(ch)
        n += w
    return out + (["".join(cur)] if cur else [])


def rich(text):
    """Текст для Notion. Задовгий — помилка, а не мовчазне обрізання."""
    parts = chunks(text)
    if len(parts) > 100:
        raise ValueError(f"текст задовгий для Notion ({len(text)} знаків, межа близько 190 000) — збережи його файлом")
    return [{"type": "text", "text": {"content": x}} for x in parts]


def plain(rt):
    return "".join(x.get("plain_text", "") or x.get("text", {}).get("content", "") for x in rt or [])


def full_text(call, page, name="Результат"):
    """Весь текст властивості. У сторінці Notion буває лише 25 шматків, решту дочитуємо окремо."""
    prop = (page.get("properties") or {}).get(name) or {}
    parts = prop.get("rich_text") or []
    if len(parts) < 25 or not prop.get("id"):
        return plain(parts)
    out, cursor = [], ""
    for _ in range(20):
        r = call("GET", f"/v1/pages/{page['id']}/properties/{prop['id']}?page_size=100"
                 + (f"&start_cursor={urllib.parse.quote(cursor)}" if cursor else ""))
        out += [plain([x.get("rich_text") or {}]) for x in r.get("results", [])]
        cursor = r.get("next_cursor") or ""
        if not r.get("has_more"):
            return "".join(out)
    raise ValueError("«Результат» задовгий, щоб прочитати його повністю")


def last_entry(text):
    starts = [m.start() for m in ENTRY.finditer(text)]
    return text[starts[-1]:] if starts else text


def add_entry(call, page, author, text):
    """Новий вміст «Результату»: усе, що було, плюс запис. Повтор того самого запису не дублює."""
    old, text = full_text(call, page).rstrip(), text.strip()
    last = last_entry(old)
    m = ENTRY.match(last)
    if m and m[1] == author and last[m.end():].strip() == text:
        return rich(old)
    return rich((old + "\n\n" if old else "") + f"{time.strftime('%Y-%m-%d %H:%M')} ({author}): {text}")


@contextlib.contextmanager
def lock(run_dir):
    """Міст, хаб і демон дописують по черзі: читання й запис — одна дія."""
    os.makedirs(run_dir, exist_ok=True)
    with open(os.path.join(run_dir, ".shtab_tasks.lock"), "w") as f:
        fcntl.flock(f, fcntl.LOCK_EX)
        yield
