package app.kadr

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StudioModel @JvmOverloads constructor(
    app:Application,
    private val db:StudioDb=StudioDb(app),
    private val drafts:DraftStore=DraftStore(app),
    private val makeHub:(String)->Hub={ Hub(it) }
): AndroidViewModel(app) {
    private var checkpoint:Job?=null
    val files=LocalFiles(app.contentResolver)
    var studio by mutableStateOf(Studio())
        private set
    var loaded by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf("")
    var problem by mutableStateOf("")
    var base by mutableStateOf<Episode?>(null)
        private set
    var draft by mutableStateOf(Episode())
        private set
    var section by mutableIntStateOf(0)
    var group by mutableStateOf<Group?>(null)
    var brief by mutableStateOf<Brief?>(null)
    var tab by mutableIntStateOf(0)
    var query by mutableStateOf("")
    var filter by mutableStateOf<Channel?>(null)
    var stage by mutableStateOf<Stage?>(null)
    private var hub: Hub? = null
    var connected by mutableStateOf(false)
        private set
    var notion by mutableStateOf(false)
        private set
    val dirty get() = base!=null && (draft!=base || draft.rev==0L)

    init { load() }
    private fun <T> work(task:()->T, accept:(T)->Unit) {
        if(busy) return
        busy=true
        problem=""
        viewModelScope.launch {
            try {
                val value=withContext(Dispatchers.IO) { task() }
                accept(value)
            } catch (e:CancellationException) { throw e }
            catch (e:ExpiredCode) {
                disconnect()
                problem=e.message.orEmpty()
            } catch (_:Conflict) {
                studio=withContext(Dispatchers.IO) { db.snapshot() }
                problem="Версія застаріла. Чернетка лишилася відкритою. Скопіюйте потрібні зміни й знову відкрийте серію."
            } catch (_:SecurityException) { problem="Немає доступу до файлу. Виберіть його через системне меню ще раз." }
            catch (e:Exception) {
                problem=when(e) {
                    is IllegalStateException, is IllegalArgumentException -> e.message?.take(280) ?: "Перевірте дані"
                    else -> "Не вдалося завершити дію. Перевірте файл або доступ і повторіть."
                }
            } finally { busy=false }
        }
    }
    fun load() = work({
        val snapshot=db.snapshot()
        val recovery=drafts.recover(snapshot.episodes)
        cleanup(snapshot,recovery?.draft)
        snapshot to recovery
    }) { (s,recovery) ->
        studio=s
        loaded=true
        if(recovery!=null) {
            base=recovery.base
            draft=recovery.draft
            notice=if(recovery.separate) "Картка змінилася. Відновлено окрему чернетку" else "Чернетку відновлено"
        }
    }

    private fun cleanup(snapshot: Studio, unsaved:Episode?=null) =
        files.releaseUnused((snapshot.episodes.flatMap { it.uris }+unsaved?.uris.orEmpty()).toSet())

    fun saveDraft() {
        checkpoint?.cancel()
        if(!loaded || base==null) return
        if(dirty && (draft.rev!=0L || draft!=base)) drafts.save(draft) else drafts.clear()
    }

    private fun discardDraft() {
        checkpoint?.cancel()
        drafts.clear()
    }

    fun open(e:Episode, target:Int=0, template:Template?=null) {
        if(busy) return
        notice=""
        base=e; draft=e; section=target
        group=null
        brief=template?.let { Brief(it) } ?: if(e.rev!=0L && studio.tickets.none { it.episodeId==e.id }) Brief() else null
    }
    fun goTo(field:Group) {
        group=field
        section=0
    }
    fun clearFilters() {
        query="";filter=null;stage=null
    }
    fun newCard(template:Template?=null) {
        open(Episode(channel=filter?:Channel.PIP),template=template)
    }
    fun edit(e:Episode) {
        if(busy) return
        draft=e
        checkpoint?.cancel()
        checkpoint=viewModelScope.launch { delay(350); saveDraft() }
    }
    fun close() {
        if(busy) return
        val s=studio
        discardDraft()
        base=null; section=0; group=null; brief=null;notice=""
        work({ cleanup(s) }) {}
    }
    fun attach(uri:Uri,video:Boolean) {
        val old=draft
        work({ files.choose(uri,video) }) {
            draft=if(video) old.copy(video=it) else old.copy(cover=it)
            saveDraft()
        }
    }
    fun commit(action:Change = Change.Edit(draft)) {
        val current=base ?: return
        if(action !is Change.Edit && dirty) { problem="Спочатку збережіть матеріали"; return }
        work({
            val saved=db.change(current,action,files::verify)
            val snapshot=db.snapshot()
            if(action is Change.Edit) cleanup(snapshot)
            saved to snapshot
        }) { (saved,s) ->
            discardDraft()
            studio=s; base=saved; draft=saved
            if(current.rev==0L) {
                clearFilters()
                tab=0
                section=if(brief!=null) 2 else 0
                if(brief==null) brief=Brief()
            }
            notice=when {
                current.rev==0L || action is Change.Mark -> ""
                action is Change.Edit -> "Зміни збережено"
                action is Change.Issue -> "Зауваження додано"
                action is Change.Check && !saved.complete -> "Перевірте незаповнені пункти"
                else -> s.events.firstOrNull()?.text?.take(100).orEmpty()
            }
        }
    }
    fun remove() {
        val current=base ?: return
        work({ db.deleteEpisode(current); db.snapshot().also { cleanup(it) } }) {
            discardDraft()
            studio=it; base=null; section=0; group=null; brief=null; notice="Серію видалено. Оригінали файлів збережено"
        }
    }
    fun export(uri:Uri) = work({ files.writeBackup(uri,db.export()) }) { notice="Картки та журнал експортовано" }
    fun restore(uri:Uri) = work({ db.restore(files.readBackup(uri)) to db.snapshot() }) { (n,s) ->
        studio=s; notice="Додано карток · $n. Наявні картки збережено"; tab=0; query=""; stage=null; filter=null
    }
    fun pair(code:String) {
        work({ val client=makeHub(code); client to client.ping() }) { (client,ready) ->
            hub=client; connected=true; notion=ready
            notice=if(ready) "Штаб підключено" else "Хаб відповідає. Notion не підключено"
        }
    }
    fun disconnect() { hub=null; connected=false; notion=false }
    fun ping() {
        val client=hub ?: return
        work({ runCatching { client.ping() } }) { response ->
            if(response.isFailure) disconnect()
            notion=response.getOrThrow()
            notice=if(notion) "Зв’язок є" else "Notion не підключено"
        }
    }
    fun send(order:Order) {
        val current=base ?: return
        val client=hub ?: return
        if(dirty || !connected || !notion || current.rev==0L) {
            problem="Збережіть зміни й перевірте підключення до Штабу"
            return
        }
        work({
            val ticket=client.create(current.id,order)
            try { db.saveTicket(ticket,true); db.snapshot() }
            catch (_:Exception) { error("Хаб прийняв завдання. Не надсилайте знову, перевірте його у Штабі") }
        }) { studio=it; brief=null; notice="Завдання передано до Штабу" }
    }
    fun updateTicket(t:Ticket) {
        val client=hub ?: return
        if(!notion) return
        work({ val fresh=client.refresh(t); db.saveTicket(fresh,false); db.snapshot() }) {
            studio=it;notice="Статус оновлено"
        }
    }
    override fun onCleared() { hub=null; db.close() }
}
