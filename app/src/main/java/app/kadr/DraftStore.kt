package app.kadr

import android.content.Context
import org.json.JSONObject

data class Recovery(val base:Episode, val draft:Episode, val separate:Boolean=false)

/** Only the unsaved card lives here. No pairing code, outgoing requests or decisions. */
class DraftStore(context: Context, name:String="card_draft") {
    private val prefs = context.getSharedPreferences(name,Context.MODE_PRIVATE)

    fun save(card:Episode) {
        prefs.edit().putString("card",card.json().toString()).apply()
    }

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
        // Never replay an old decision or overwrite a newer revision.
        val fresh=Episode(channel=draft.channel)
        val copy=fresh.copy(title=draft.title,description=draft.description,tags=draft.tags,
            rights=draft.rights,notes=draft.notes,video=draft.video,cover=draft.cover)
        return Recovery(fresh,copy,true)
    }

    private fun Episode.sameMaterialsAndNotes(d:Episode) = title==d.title.trim() && channel==d.channel &&
        description==d.description && tags==d.tags && notes==d.notes && rights==d.rights &&
        cover==d.cover && video==d.video
}
