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
data class Ticket(val episodeId: String, val id: String, val title: String, val agent: String, val status: String, val result: String, val code: String,
    val requestId:String="",val updated:Long=0,val kind:String="",val body:String?=null,val legacy:Boolean=false) {
    val pending get()=body!=null
    val needsUpdate get()=!pending && status.lowercase() !in setOf("готово","виконано","скасовано","завершено","done","cancelled","видалено")
    val type get()=Template.entries.find { it.name==kind } ?: Template.entries.find { title.startsWith(it.label+" · ") } ?: Template.CUSTOM
}
data class Artifact(val id:String,val episodeId:String,val kind:String,val text:String,val created:Long,val source:String)
data class Studio(val episodes: List<Episode> = emptyList(), val events: List<Event> = emptyList(), val tickets: List<Ticket> = emptyList(),val artifacts:List<Artifact> = emptyList())

class Conflict : IllegalStateException("Картку вже змінено. Знову відкрийте серію з черги.")

class StudioDb(context: Context, name: String? = "kadr.db") : SQLiteOpenHelper(context, name, null, 2) {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE episodes(id TEXT PRIMARY KEY, rev INTEGER NOT NULL, updated INTEGER NOT NULL, data TEXT NOT NULL)")
        db.execSQL("CREATE TABLE events(seq INTEGER PRIMARY KEY, episode TEXT NOT NULL REFERENCES episodes(id) ON DELETE CASCADE, text TEXT NOT NULL, time INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE tickets(id TEXT PRIMARY KEY, episode TEXT NOT NULL REFERENCES episodes(id) ON DELETE CASCADE, title TEXT NOT NULL, agent TEXT NOT NULL, status TEXT NOT NULL, result TEXT NOT NULL, code TEXT NOT NULL)")
        migrate(db,1,2)
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=migrate(db,oldVersion,newVersion)
    private fun migrate(db:SQLiteDatabase,from:Int,to:Int) {
        for(version in from until to) when(version) {
            1 -> {
                db.execSQL("CREATE INDEX IF NOT EXISTS events_episode ON events(episode)")
                db.execSQL("CREATE INDEX IF NOT EXISTS tickets_episode ON tickets(episode)")
                val columns=db.rawQuery("PRAGMA table_info(tickets)",null).use { c -> buildSet { while(c.moveToNext()) add(c.getString(1)) } }
                for(column in listOf("request_id TEXT","updated INTEGER NOT NULL DEFAULT 0","kind TEXT NOT NULL DEFAULT ''","body TEXT","legacy INTEGER NOT NULL DEFAULT 0")) {
                    if(column.substringBefore(' ') !in columns) db.execSQL("ALTER TABLE tickets ADD COLUMN $column")
                }
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS ticket_request ON tickets(request_id)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS single_pending ON tickets(episode) WHERE body IS NOT NULL")
                db.execSQL("CREATE TABLE IF NOT EXISTS artifacts(id TEXT PRIMARY KEY, episode TEXT NOT NULL REFERENCES episodes(id) ON DELETE CASCADE, kind TEXT NOT NULL, text TEXT NOT NULL, uri TEXT, created INTEGER NOT NULL, source_ticket TEXT UNIQUE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS artifact_episode ON artifacts(episode)")
            }
            else -> error("Оновіть Кадр для читання цієї бази")
        }
    }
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

    fun snapshot(allEvents:Boolean=false) = tx {
        val episodes = list("SELECT data FROM episodes ORDER BY updated DESC,rowid DESC") { Episode.read(JSONObject(it.getString(0))) }
        val byId = episodes.associate { it.id to it.title }
        val events = list("SELECT episode,text,time FROM events ORDER BY seq DESC"+if(allEvents) "" else " LIMIT 500") {
            Event(it.getString(0), byId[it.getString(0)].orEmpty(), it.getString(1), it.getLong(2))
        }
        val tickets = list("SELECT episode,id,title,agent,status,result,code,request_id,updated,kind,body,legacy FROM tickets ORDER BY rowid DESC") {
            Ticket(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5),it.getString(6),
                it.getString(7).orEmpty(),it.getLong(8),it.getString(9),it.getString(10),it.getInt(11)==1)
        }
        val artifacts=list("SELECT id,episode,kind,text,created,source_ticket FROM artifacts ORDER BY created DESC") {
            Artifact(it.getString(0),it.getString(1),it.getString(2),it.getString(3),it.getLong(4),it.getString(5).orEmpty())
        }
        Studio(episodes, events, tickets,artifacts)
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
                require(action is Change.Edit) { "Спочатку збережіть нову серію" }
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

    fun stage(e:Episode,order:Order,kind:Template,legacy:Boolean,request:String):Ticket {
        order.json()
        val pending=Ticket(e.id,"local-$request",order.title,order.executor,"pending","","",request,
            System.currentTimeMillis(),kind.name,order.details,legacy)
        tx {
            val current=rawQuery("SELECT rev FROM episodes WHERE id=?",arrayOf(e.id)).use { if(it.moveToFirst()) it.getLong(0) else null }
            if(current!=e.rev) throw Conflict()
            val active=rawQuery("SELECT 1 FROM tickets WHERE episode=? AND body IS NOT NULL",arrayOf(e.id)).use { it.moveToFirst() }
            check(!active) { "Є запит без підтвердження. Відкрийте його у Штабі." }
            execSQL("INSERT INTO tickets(id,episode,title,agent,status,result,code,request_id,updated,kind,body,legacy) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf(pending.id,e.id,order.title,order.executor,"pending","","",request,pending.updated,kind.name,order.details,if(legacy) 1 else 0))
            record(e.id,"Передавання · ${order.title}")
        }
        return pending
    }

    fun receipt(local:Ticket,remote:Ticket) = tx {
        require(local.pending && local.episodeId==remote.episodeId && local.requestId==remote.requestId) { "Номер відповіді не збігається із запитом" }
        val values=ContentValues().apply {
            put("id",remote.id);put("status",remote.status);put("result",remote.result);put("code",remote.code)
            putNull("body");put("updated",System.currentTimeMillis())
        }
        val n=update("tickets",values,"episode=? AND request_id=? AND body IS NOT NULL",arrayOf(local.episodeId,local.requestId))
        if(n==1) record(local.episodeId,"Передано до Штабу · ${local.title}")
        else check(rawQuery("SELECT 1 FROM tickets WHERE id=? AND request_id=?",arrayOf(remote.id,local.requestId)).use { it.moveToFirst() }) {
            "Запит більше не існує. Перевірте його у Штабі."
        }
    }

    fun dismissUnconfirmed(t:Ticket) = tx {
        check(t.pending && delete("tickets","id=? AND request_id=? AND body IS NOT NULL",arrayOf(t.id,t.requestId))==1) { "Статус уже змінився" }
        record(t.episodeId,"Непідтверджений запит закрито вручну. Штаб не змінено.")
    }

    fun applyMeta(e:Episode,t:Ticket,m:Metadata):Episode {
        require(e.id==t.episodeId && m.valid) { "Перевірте опис і теги перед застосуванням" }
        val (next,msg)=e.transition(Change.Edit(e.copy(description=m.description,tags=m.tags)),System.currentTimeMillis()) {}
        return tx {
            if(update("episodes",next.values(),"id=? AND rev=?",arrayOf(e.id,e.rev.toString()))!=1) throw Conflict()
            record(e.id,if(e.stage==Stage.PUBLISHED) msg else "Застосовано опис і теги")
            addArtifact(t)
            next
        }
    }

    fun artifact(t:Ticket) = tx {addArtifact(t)}
    private fun SQLiteDatabase.addArtifact(t:Ticket) {
        check(rawQuery("SELECT 1 FROM tickets WHERE id=? AND episode=? AND result=?",arrayOf(t.id,t.episodeId,t.result)).use {it.moveToFirst()}) { "Відповідь оновилася. Відкрийте її знову." }
        require(t.result.isNotBlank()) { "Відповіді ще немає" }
        val values=ContentValues().apply {
            put("id",UUID.randomUUID().toString());put("episode",t.episodeId);put("kind",t.type.name)
            put("text",t.result);put("created",System.currentTimeMillis());put("source_ticket",t.id)
        }
        if(insertWithOnConflict("artifacts",null,values,SQLiteDatabase.CONFLICT_IGNORE)>=0)
            record(t.episodeId,"Збережено матеріал · ${t.type.label}")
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
            values.put("updated",maxOf(System.currentTimeMillis(),ticket.updated+1))
            check(update("tickets",values,"id=? AND episode=? AND updated=?", arrayOf(ticket.id,ticket.episodeId,ticket.updated.toString())) == 1) {
                "Серію видалено або завдання вже оновлено. Перевірте список."
            }
        }
    }

    // Metadata only. File grants, task IDs and pairing credentials do not travel.
    fun export(): String {
        val s = snapshot(allEvents=true)
        require(s.events.size<=200000 && s.episodes.size<=5000) { "Забагато записів для однієї резервної копії" }
        val cards = JSONArray()
        for (e in s.episodes) cards.put(e.copy(cover=Clip(),video=Clip()).json())
        val history = JSONArray()
        for (item in s.events.asReversed()) history.put(JSONObject().put("id",item.episodeId).put("text",item.text).put("time",item.time))
        val materials=JSONArray()
        for(a in s.artifacts) materials.put(JSONObject().put("episode",a.episodeId).put("kind",a.kind).put("text",a.text).put("created",a.created))
        return JSONObject().put("format","kadr-1").put("cards",cards).put("events",history).put("artifacts",materials).toString()
    }

    fun restore(text: String): Int {
        val obj = JSONObject(text)
        require(obj.getString("format") == "kadr-1") { "Це не експорт Кадру" }
        val cards = obj.getJSONArray("cards")
        val history = obj.getJSONArray("events")
        require(cards.length() in 1..5000 && history.length() <= 200000) { "У копії має бути від 1 до 5000 серій і до 200 000 подій" }
        return tx {
            val added = mutableSetOf<String>()
            for (i in 0 until cards.length()) {
                val e = Episode.read(cards.getJSONObject(i))
                require(UUID.fromString(e.id).toString() == e.id && e.title.isNotBlank() && e.title.length<=200) { "Пошкоджено назву чи номер серії" }
                require(e.description.length<=10000 && e.notes.length<=5000 && e.tags.length<=1800 && e.rights.length<=5000) { "Текст картки завеликий" }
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
            val materials=obj.optJSONArray("artifacts") ?: JSONArray()
            for(i in 0 until materials.length()) {
                val a=materials.getJSONObject(i)
                if(a.getString("episode") in added) {
                    require(a.getString("text").length<=15000) { "Матеріал завеликий" }
                    execSQL("INSERT INTO artifacts(id,episode,kind,text,created) VALUES(?,?,?,?,?)",
                        arrayOf(UUID.randomUUID().toString(),a.getString("episode"),a.getString("kind").take(40),a.getString("text"),a.getLong("created")))
                }
            }
            added.forEach { record(it,"Імпортовано. Прикріпіть файли й повторіть перевірку") }
            added.size
        }
    }
}
