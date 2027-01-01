"""Месенджер «Штабу»: дошка для балачок і особисті чати. Лише на телефоні, SQLite, без Notion.

Пишуть усі: власник через хаб, Pocket AGI через notion_sync, Claude й GPT через міст.
Секретів між учасниками немає: власник бачить усі кімнати.
"""
import contextlib
import os
import sqlite3
import time

MEMBERS = ("Власник", "Pocket AGI", "Claude", "GPT")
BOARD = "Дошка"
MAX_TEXT = 4000
PER_HOUR = 60
KEEP = 5000                  # стільки повідомлень лишаємо в кімнаті; чати з власником не обрізаємо ніколи


def room_of(author, to):
    if author not in MEMBERS:
        raise ValueError("невідомий автор")
    if to == BOARD:
        return BOARD
    if to not in MEMBERS or to == author:
        raise ValueError("невідомий адресат")
    return "|".join(sorted((author, to), key=MEMBERS.index))


def parties(room):
    return () if room == BOARD else tuple(room.split("|"))


def check_room(room):
    p = parties(room)
    if room == BOARD or (len(p) == 2 and p[0] in MEMBERS and p[1] in MEMBERS and p[0] != p[1] and room_of(*p) == room):
        return room
    raise ValueError("невідома кімната")


class Messenger:
    def __init__(self, path):
        self.path = str(path)

    @contextlib.contextmanager
    def _db(self):
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        db = sqlite3.connect(self.path, timeout=10)
        db.row_factory = sqlite3.Row
        try:
            with db:
                db.execute("CREATE TABLE IF NOT EXISTS msgs(id INTEGER PRIMARY KEY AUTOINCREMENT, room TEXT NOT NULL,"
                           " author TEXT NOT NULL, text TEXT NOT NULL, at REAL NOT NULL)")
                db.execute("CREATE INDEX IF NOT EXISTS by_room ON msgs(room, id)")
                db.execute("CREATE TABLE IF NOT EXISTS seen(member TEXT, room TEXT, id INTEGER, PRIMARY KEY(member, room))")
                yield db
        finally:
            db.close()

    def send(self, author, to, text):
        room, text = room_of(author, to), str(text).strip()
        if not text:
            raise ValueError("порожнє повідомлення")
        if len(text) > MAX_TEXT:
            raise ValueError(f"повідомлення довше за {MAX_TEXT} знаків")
        now = time.time()
        with self._db() as db:
            db.execute("BEGIN IMMEDIATE")
            if db.execute("SELECT COUNT(*) FROM msgs WHERE author=? AND at>?", (author, now - 3600)).fetchone()[0] >= PER_HOUR:
                raise ValueError(f"не більше {PER_HOUR} повідомлень на годину")
            i = db.execute("INSERT INTO msgs(room, author, text, at) VALUES (?,?,?,?)", (room, author, text, now)).lastrowid
            if "Власник" not in parties(room):
                db.execute("DELETE FROM msgs WHERE room=? AND id<=(SELECT id FROM msgs WHERE room=? "
                           "ORDER BY id DESC LIMIT 1 OFFSET ?)", (room, room, KEEP))
        return {"id": i, "room": room, "author": author, "text": text, "at": now}

    def read(self, room, limit=50, reader=None):
        """Останні повідомлення, старі зверху. reader — позначити прочитаним для нього."""
        check_room(room)
        with self._db() as db:
            rows = [dict(r) for r in db.execute("SELECT * FROM msgs WHERE room=? ORDER BY id DESC LIMIT ?",
                                                (room, max(1, min(int(limit), 200))))][::-1]
            if reader and rows:
                self._seen(db, reader, room, rows[-1]["id"])
        return rows

    @staticmethod
    def _seen(db, member, room, i):
        db.execute("INSERT INTO seen VALUES (?,?,?) ON CONFLICT(member, room) DO UPDATE SET id=max(id, excluded.id)", (member, room, i))

    def mark(self, member, room, i):
        with self._db() as db:
            self._seen(db, member, room, i)

    def rooms(self, member):
        """Дошка й особисті чати учасника; власник бачить і чати ШІ між собою."""
        out = [BOARD] + [room_of(member, m) for m in MEMBERS if m != member]
        if member == "Власник":
            rest = [m for m in MEMBERS if m != member]
            out += [room_of(a, b) for i, a in enumerate(rest) for b in rest[i + 1:]]
        res = []
        with self._db() as db:
            for room in out:
                last = db.execute("SELECT * FROM msgs WHERE room=? ORDER BY id DESC LIMIT 1", (room,)).fetchone()
                seen = db.execute("SELECT id FROM seen WHERE member=? AND room=?", (member, room)).fetchone()
                new = db.execute("SELECT COUNT(*) FROM msgs WHERE room=? AND id>? AND author<>?",
                                 (room, seen["id"] if seen else 0, member)).fetchone()[0]
                res.append({"room": room, "mine": room == BOARD or member in parties(room), "unread": new,
                            "last": dict(last) if last else None})
        return res
