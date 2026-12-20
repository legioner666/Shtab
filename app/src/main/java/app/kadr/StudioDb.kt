package app.kadr

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Event(val episodeId: String, val title: String, val text: String, val time: Long)
data class Ticket(val episodeId: String, val id: String, val title: String, val agent: String, val status: String, val result: String, val code: String)
data class Studio(val episodes: List<Episode> = emptyList(), val events: List<Event> = emptyList(), val tickets: List<Ticket> = emptyList())

class Conflict : IllegalStateException("Картку вже змінено. Знову відкрийте серію з черги.")

class StudioDb(context: Context, name: String? = "kadr.db") : SQLiteOpenHelper(context, name, null, 1) {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE episodes(id TEXT PRIMARY KEY, rev INTEGER NOT NULL, updated INTEGER NOT NULL, data TEXT NOT NULL)")
        db.execSQL("CREATE TABLE events(seq INTEGER PRIMARY KEY, episode TEXT NOT NULL REFERENCES episodes(id) ON DELETE CASCADE, text TEXT NOT NULL, time INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE tickets(id TEXT PRIMARY KEY, episode TEXT NOT NULL REFERENCES episodes(id) ON DELETE CASCADE, title TEXT NOT NULL, agent TEXT NOT NULL, status TEXT NOT NULL, result TEXT NOT NULL, code TEXT NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Потрібна міграція бази даних")
    private fun <T> tx(block: SQLiteDatabase.() -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = db.block()
            db.setTransactionSuccessful()
            return result
        } finally { db.endTransaction() }
    }
    private fun <T> SQLiteDatabase.list(sql: String, map: (Cursor) -> T) =
        rawQuery(sql,null).use { c -> buildList { while(c.moveToNext()) add(map(c)) } }

    fun snapshot() = tx {
        val episodes = list("SELECT data FROM episodes ORDER BY updated DESC,rowid DESC") { Episode.read(JSONObject(it.getString(0))) }
        val byId = episodes.associate { it.id to it.title }
        val events = list("SELECT episode,text,time FROM events ORDER BY seq DESC LIMIT 500") {
            Event(it.getString(0), byId[it.getString(0)].orEmpty(), it.getString(1), it.getLong(2))
        }
        val tickets = list("SELECT episode,id,title,agent,status,result,code FROM tickets ORDER BY rowid DESC") {
            Ticket(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5),it.getString(6))
        }
        Studio(episodes, events, tickets)
    }

    private fun SQLiteDatabase.record(id: String, message: String, now: Long = System.currentTimeMillis()) {
        execSQL("INSERT INTO events(episode,text,time) VALUES(?,?,?)", arrayOf(id,message,now))
    }
    private fun Episode.values() = ContentValues().apply {
        put("id",id); put("rev",rev); put("updated", updated); put("data",json().toString())
    }

    fun change(base: Episode, action: Change, verify: (Episode) -> Unit): Episode {
        // Check the file provider outside the DB lock. CAS below rejects stale decisions.
        val (next, message) = base.transition(action, System.currentTimeMillis(), verify)
        return tx {
            if (base.rev == 0L) {
                require(action is Change.Edit)
                if (insertWithOnConflict("episodes", null, next.values(), SQLiteDatabase.CONFLICT_IGNORE) < 0) throw Conflict()
            } else {
                val n = update("episodes",next.values(),"id=? AND rev=?", arrayOf(base.id,base.rev.toString()))
                if (n != 1) throw Conflict()
            }
            record(base.id,message,next.updated)
            next
        }
    }

    fun deleteEpisode(e: Episode) = tx {
        if (delete("episodes","id=? AND rev=?",arrayOf(e.id,e.rev.toString())) != 1) throw Conflict()
    }

    fun saveTicket(ticket: Ticket, created: Boolean) = tx {
        val values = ContentValues().apply {
            put("id",ticket.id); put("episode",ticket.episodeId); put("agent",ticket.agent)
            put("title",ticket.title); put("status",ticket.status); put("result",ticket.result); put("code",ticket.code)
        }
        if (created) {
            insertOrThrow("tickets",null,values)
            record(ticket.episodeId,"Завдання для ${ticket.agent} · ${ticket.title}")
        } else {
            check(update("tickets",values,"id=? AND episode=?", arrayOf(ticket.id,ticket.episodeId)) == 1)
        }
    }

    // Metadata only. File grants, task IDs and pairing credentials do not travel.
    fun export(): String {
        val s = snapshot()
        val cards = JSONArray()
        for (e in s.episodes) cards.put(e.copy(cover=Clip(),video=Clip()).json())
        val history = JSONArray()
        for (item in s.events.asReversed()) history.put(JSONObject().put("id",item.episodeId).put("text",item.text).put("time",item.time))
        return JSONObject().put("format","kadr-1").put("cards",cards).put("events",history).toString(2)
    }

    fun restore(text: String): Int {
        val obj = JSONObject(text)
        require(obj.getString("format") == "kadr-1") { "Це не експорт Кадру" }
        val cards = obj.getJSONArray("cards")
        val history = obj.getJSONArray("events")
        require(cards.length() in 1..5000 && history.length() <= 500)
        return tx {
            val added = mutableSetOf<String>()
            for (i in 0 until cards.length()) {
                val e = Episode.read(cards.getJSONObject(i))
                require(UUID.fromString(e.id).toString() == e.id && e.title.isNotBlank() && e.title.length<=200)
                require(e.description.length<=10000 && e.notes.length<=5000 && e.tags.length<=1800 && e.rights.length<=5000)
                val safe = e.copy(cover=Clip(),video=Clip(),checks=0,rev=1,approvedAt=0,
                    stage=if (e.stage in manualStages) e.stage else Stage.REVIEW,
                    publishedUrl=e.publishedUrl.takeIf(::validLink).orEmpty(),updated=System.currentTimeMillis())
                if (insertWithOnConflict("episodes",null,safe.values(),SQLiteDatabase.CONFLICT_IGNORE) >= 0) added.add(safe.id)
            }
            for (i in 0 until history.length()) {
                val ev = history.getJSONObject(i)
                val id = ev.getString("id")
                if (id in added) record(id,ev.getString("text").take(2500),ev.getLong("time"))
            }
            added.forEach { record(it,"Імпортовано. Прикріпіть файли й повторіть перевірку") }
            added.size
        }
    }
}
