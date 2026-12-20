package app.kadr

import android.content.Context
import org.json.JSONObject

data class Recovery(val base:Episode, val draft:Episode, val separate:Boolean=false)

/** Unsaved card and per-episode briefs only. No pairing code or outgoing request queue. */
class DraftStore(context: Context, name:String="card_draft") {
    private val prefs = context.getSharedPreferences(name,Context.MODE_PRIVATE)

    fun save(card:Episode) {
        prefs.edit().putString("card",card.json().toString()).apply()
    }

    fun saveBrief(id:String,b:Brief?) {
        val key="brief.$id"
        if(b==null) { prefs.edit().remove(key).apply();return }
        val value=JSONObject().put("template",b.template.name).put("seconds",b.seconds)
            .put("executor",b.executor).put("title",b.heading).put("body",b.details)
        prefs.edit().putString(key,value.toString()).apply()
    }
    fun getBrief(id:String):Brief? = runCatching {
        val v=JSONObject(prefs.getString("brief.$id",null) ?: return null)
        Brief(Template.valueOf(v.getString("template")),v.getInt("seconds"),v.getString("executor"),
            v.opt("title") as? String,v.opt("body") as? String)
    }.getOrNull()

    fun clear() { prefs.edit().remove("card").apply() }

    fun recover(episodes:List<Episode>):Recovery? {
        val raw=prefs.getString("card", null) ?: return null
        val draft=runCatching { Episode.read(JSONObject(raw)) }.getOrNull()
        if(draft==null) { clear(); return null }
        val saved=episodes.firstOrNull { it.id==draft.id }
        // A crash between SQL commit and clearing the draft must not re-create it.
        if(saved!=null && saved.sameMaterialsAndNotes(draft)) {
            clear()
            return null
        }
        if(saved==null && draft.rev==0L) {
            return Recovery(Episode(id=draft.id,channel=draft.channel),draft)
        }
        if(saved!=null && draft.rev==saved.rev && draft.updated==saved.updated) {
            return Recovery(saved,draft)
        }
        // Rebase material edits only on explicit save. Never copy a stale approval.
        if(saved!=null) {
            val merged=saved.copy(title=draft.title,description=draft.description,tags=draft.tags,
                rights=draft.rights,notes=draft.notes,video=draft.video,cover=draft.cover,channel=draft.channel,
                checks=0,approvedAt=0L,stage=if(saved.stage==Stage.PUBLISHED) Stage.PUBLISHED else Stage.REVIEW)
            return Recovery(saved,merged,separate=true)
        }
        // If the original was deleted, offer a new, unsaved card.
        val fresh=Episode(channel=draft.channel)
        val copy=fresh.copy(title=draft.title,description=draft.description,tags=draft.tags,
            rights=draft.rights,notes=draft.notes,video=draft.video,cover=draft.cover)
        return Recovery(fresh,copy,true)
    }

    private fun Episode.sameMaterialsAndNotes(d:Episode) = title==d.title.trim() && channel==d.channel &&
        description==d.description && tags==d.tags && notes==d.notes && rights==d.rights &&
        cover==d.cover && video==d.video
}
