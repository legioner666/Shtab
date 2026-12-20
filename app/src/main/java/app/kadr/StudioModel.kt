package app.kadr

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class StudioModel @JvmOverloads constructor(
    private val app:Application,
    private val db:StudioDb=StudioDb(app),
    private val drafts:DraftStore=DraftStore(app),
    private val makeHub:(String,Boolean)->Hub={ code,old -> Hub(code,old) },
    private val vault:PairVault=PairVault(app)
):AndroidViewModel(app) {
    private enum class Op { DB, FILE, HUB }
    private val ops=mutableStateMapOf<Op,Boolean>()
    private var checkpoint:Job?=null
    private var pendingOpen:String?=null
    val files=LocalFiles(app.contentResolver)
    var studio by mutableStateOf(Studio())
        private set
    var loaded by mutableStateOf(false)
    val busy get() = ops.containsKey(Op.DB) || ops.containsKey(Op.FILE)
    val hubBusy get()=ops.containsKey(Op.HUB)
    var notice by mutableStateOf("")
    var problem by mutableStateOf("")
    var base by mutableStateOf<Episode?>(null)
        private set
    var draft by mutableStateOf(Episode())
        private set
    var section by mutableIntStateOf(0)
    var group by mutableStateOf<Group?>(null)
    private var briefState by mutableStateOf<Brief?>(null)
    var brief:Brief?
        get()=briefState
        set(value) {
            briefState=value
            base?.let { drafts.saveBrief(it.id,value) }
        }
    var tab by mutableIntStateOf(0)
    var query by mutableStateOf("")
    var filter by mutableStateOf<Channel?>(null)
    var stage by mutableStateOf<Stage?>(null)
    @Volatile private var hub:Hub?=null
    var paired by mutableStateOf(false)
        private set
    var connected by mutableStateOf(false)
        private set
    var notion by mutableStateOf(false)
        private set
    var legacy by mutableStateOf(false)
        private set
    var sending by mutableStateOf<String?>(null)
        private set
    val dirty get()=base!=null && (draft!=base || draft.rev==0L)

    init {
        viewModelScope.launch { StatusSync.changes.collect { if(loaded) refreshTickets() } }
        load()
    }

    private fun explain(e:Exception) {
        problem=when(e) {
            is ExpiredCode -> { connected=false;notion=false;e.message.orEmpty() }
            is Conflict -> "Картка змінилася. Відкрийте її знову або перезапустіть Кадр, щоб відновити чернетку."
            is SecurityException -> "Немає доступу до файлу. Виберіть його заново."
            is IllegalArgumentException,is IllegalStateException ->
                e.message?.takeIf { it.any { c -> c in 'А'..'я' } }?.take(280) ?: "Перевірте дані та повторіть дію."
            else -> "Не вдалося завершити дію. Перевірте файл або підключення."
        }
    }
    private fun <T> work(task:()->T,op:Op=Op.DB,accept:(T)->Unit) {
        if(busy) { notice="Зачекайте завершення роботи з карткою";return }
        ops[op]=true
        problem=""
        viewModelScope.launch {
            try { accept(withContext(Dispatchers.IO) {task()}) }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) { explain(e) }
            finally { ops.remove(op);openQueued() }
        }
    }
    private suspend fun refreshTickets() {
        val tasks=try { withContext(Dispatchers.IO) { db.snapshot().tickets } }
        catch(e:CancellationException) { throw e }
        catch(_:android.database.SQLException) { notice="Не вдалося прочитати статуси. Відкрийте Штаб знову.";return }
        studio=studio.copy(tickets=tasks.filter { t -> studio.episodes.any { it.id==t.episodeId } })
    }
    private fun remote(block:suspend ()->Unit) {
        if(hubBusy) { notice="Штаб уже обробляє запит";return }
        ops[Op.HUB]=true
        viewModelScope.launch {
            try { block() }
            catch(e:CancellationException) {throw e}
            catch(e:Exception) { explain(e) }
            finally {
                sending=null
                ops.remove(Op.HUB)
            }
        }
    }

    fun load()=work({
        val snapshot=db.snapshot()
        val recovery=drafts.recover(snapshot.episodes)
        cleanup(snapshot,recovery?.draft)
        Triple(snapshot,recovery,runCatching { vault.load() })
    }) { (s,recovery,pair) ->
        studio=s
        loaded=true
        if(recovery!=null) {
            base=recovery.base;draft=recovery.draft
            briefState=drafts.getBrief(draft.id)
            notice=if(recovery.separate) "Відновлено зміни. Звірте їх перед збереженням." else "Чернетку відновлено"
            if(recovery.separate) problem=if(recovery.base.rev>0) "Серію оновлено після створення чернетки. Перевірте відновлені матеріали. Збереження замінить їх у цій серії." else "Серію видалено. Збереження створить нову картку."
        }
        pair.getOrNull()?.let { p ->
            hub=makeHub(p.code,p.legacy);legacy=p.legacy;paired=true
            StatusSync.schedule(app,true)
            foreground()
        }
        if(pair.isFailure) notice="Підключіть Штаб повторно"
    }

    fun foreground() {
        if(!loaded || !paired || hubBusy) return
        val client=hub ?: return
        remote {
            refreshTickets()
            val ready=withContext(Dispatchers.IO) {runCatching { client.ping() }}
            connected=ready.isSuccess
            notion=ready.getOrDefault(false)
            if(!connected) notice=if(ready.exceptionOrNull() is ExpiredCode)
                "Штаб відхилив код. Підключіться повторно." else "Штаб недоступний. Код збережено."
            if(notion) withContext(Dispatchers.IO) { StatusSync.poll(app,db,client) {hub===client} }
            refreshTickets()
        }
    }
    fun openFromNotice(id:String) {
        pendingOpen=id;openQueued()
    }
    private fun openQueued() {
        val id=pendingOpen ?: return
        if(!loaded || busy) return
        if(dirty) { notice="Збережіть зміни перед переходом до відповіді";return }
        pendingOpen=null
        val e=studio.episodes.find {it.id==id}
        if(e==null) {notice="Серію вже видалено";return}
        inbox(e)
    }

    private fun cleanup(snapshot: Studio, unsaved:Episode?=null) =
        files.releaseUnused((snapshot.episodes.flatMap { it.uris }+unsaved?.uris.orEmpty()).toSet())

    fun saveDraft() {
        checkpoint?.cancel()
        if(!loaded || base==null) return
        if(dirty && (draft.rev!=0L || draft!=base)) drafts.save(draft) else drafts.clear()
    }
    private fun discardDraft() { checkpoint?.cancel();drafts.clear() }
    fun open(e:Episode,target:Int=0,template:Template?=null) {
        if(busy) {notice="Картка ще зберігається";return}
        notice=""
        base=e;draft=e;section=target;group=null
        val tickets=studio.tickets.filter { it.episodeId==e.id }
        briefState=when {
            tickets.any { it.pending } -> null
            else -> drafts.getBrief(e.id) ?: template?.let { Brief(it) } ?: if(e.rev!=0L && tickets.isEmpty()) Brief() else null
        }
        if(e.rev==0L && briefState!=null) drafts.saveBrief(e.id,briefState)
    }
    fun inbox(e:Episode) {
        open(e,2)
        if(!busy && base?.id==e.id) briefState=null
    }
    fun hasBrief(id:String)=drafts.getBrief(id)!=null
    fun resumeBrief(id:String) {
        briefState=drafts.getBrief(id) ?: Brief()
    }
    fun goTo(field:Group) {group=field;section=0}
    fun clearFilters() {query="";filter=null;stage=null}
    fun newCard(template:Template?=null) {open(Episode(channel=filter?:Channel.PIP),template=template)}
    fun edit(e:Episode) {
        if(busy) { notice="Зачекайте завершення збереження";return }
        draft=e
        checkpoint?.cancel()
        checkpoint=viewModelScope.launch { delay(300);saveDraft() }
    }
    fun close() {
        if(busy) {notice="Картка ще зберігається";return}
        if(base?.rev==0L) base?.let {drafts.saveBrief(it.id,null)}
        val s=studio
        discardDraft()
        base=null;section=0;group=null;briefState=null;notice=""
        work({cleanup(s)},Op.FILE) {}
    }
    fun attach(uri:Uri,video:Boolean) {
        val old=draft
        work({ files.choose(uri,video) },Op.FILE) {
            draft=if(video) old.copy(video=it) else old.copy(cover=it)
            saveDraft()
        }
    }
    fun commit(action:Change=Change.Edit(draft),done:()->Unit={}) {
        val current=base ?: return
        if(action !is Change.Edit && dirty) {problem="Спочатку збережіть матеріали";return}
        work({
            val saved=db.change(current,action,files::verify)
            val snapshot=db.snapshot()
            if(action is Change.Edit) cleanup(snapshot)
            saved to snapshot
        }) { (saved,s) ->
            discardDraft()
            studio=s;base=saved;draft=saved
            if(current.rev==0L) {
                clearFilters();tab=0
                section=if(brief!=null) 2 else 0
                if(brief==null) briefState=Brief()
            }
            notice=when {
                current.rev==0L || action is Change.Mark -> ""
                action is Change.Edit -> "Зміни збережено"
                action is Change.Issue -> "Зауваження додано"
                action is Change.Check && !saved.complete -> "Перевірте незаповнені пункти"
                else -> s.events.firstOrNull()?.text?.take(100).orEmpty()
            }
            done()
        }
    }
    fun remove() {
        val current=base ?: return
        if(sending==current.id || studio.tickets.any { it.pending && it.episodeId==current.id }) {
            problem="Спочатку перевірте непідтверджений запит у Штабі.";return
        }
        work({db.deleteEpisode(current);db.snapshot().also {cleanup(it)}}) {
            drafts.saveBrief(current.id,null);discardDraft()
            studio=it;base=null;section=0;group=null;briefState=null;notice="Серію видалено. Файли залишилися на телефоні."
        }
    }
    fun export(uri:Uri)=work({files.writeBackup(uri,db.export())},Op.FILE) {notice="Картки та журнал експортовано"}
    fun diagnostic(uri:Uri)=work({Diagnostics.export(app,uri)},Op.FILE) {notice="Діагностику збережено"}
    fun restore(uri:Uri)=work({db.restore(files.readBackup(uri)) to db.snapshot()},Op.FILE) { (n,s) ->
        studio=s;notice="Додано карток · $n. Наявні картки збережено";tab=0;clearFilters()
    }

    fun pair(code:String,old:Boolean=false,done:()->Unit={})=remote {
        val client=makeHub(code.trim(),old)
        val ready=withContext(Dispatchers.IO) {
            val result=client.ping()
            vault.save(Pairing(code.trim(),old))
            result
        }
        hub=client;connected=true;paired=true;legacy=old;notion=ready
        StatusSync.schedule(app,true)
        done()
        notice=if(ready) "Штаб підключено" else "Штаб відповідає. Notion не підключено"
        if(ready) withContext(Dispatchers.IO) {StatusSync.poll(app,db,client) {hub===client}}
        refreshTickets()
    }
    fun disconnect()=remote {
        StatusSync.schedule(app,false)
        hub=null;connected=false;notion=false;paired=false;legacy=false
        withContext(Dispatchers.IO) { vault.clear() }
        notice="Штаб від’єднано"
    }
    fun ping() {foreground()}

    fun send(order:Order) {
        val current=base ?: return
        val client=hub
        if(dirty || !connected || !notion || current.rev==0L || client==null) {
            problem="Збережіть зміни й перевірте підключення до Штабу";return
        }
        val template=brief?.template ?: Template.CUSTOM
        remote {
            sending=current.id
            val pending=withContext(Dispatchers.IO) {db.stage(current,order,template,client.legacy,UUID.randomUUID().toString())}
            drafts.saveBrief(current.id,null)
            if(base?.id==current.id) briefState=null
            refreshTickets()
            deliver(client,pending)
        }
    }
    private suspend fun deliver(client:Hub,t:Ticket) {
        withContext(Dispatchers.IO) {
            val receipt=client.create(t.episodeId,Order(t.title,t.body.orEmpty(),t.agent),t.requestId)
            db.receipt(t,receipt)
        }
        refreshTickets()
        notice="Завдання передано до Штабу"
    }
    fun retry(t:Ticket) {
        val client=hub ?: return
        if(!t.pending || t.legacy || client.legacy || !notion) {
            problem="Для повтору з тим самим номером потрібен Штаб v2. Перевірте завдання в Notion.";return
        }
        remote {sending=t.episodeId;deliver(client,t)}
    }
    fun dismiss(t:Ticket) {
        if(hubBusy) {notice="Дочекайтеся відповіді Штабу";return}
        work({db.dismissUnconfirmed(t);db.snapshot()}) {studio=it;notice="Запит закрито на телефоні"}
    }
    fun updateTicket(t:Ticket) {
        val client=hub ?: return
        if(!notion) return
        remote {
            withContext(Dispatchers.IO) {StatusSync.lock.withLock {
                val last=db.snapshot().tickets.find {it.id==t.id} ?: error("Завдання видалено")
                db.saveTicket(client.refresh(last),false)
            }}
            refreshTickets()
            notice="Статус оновлено"
        }
    }
    fun applyMeta(e:Episode,t:Ticket,m:Metadata) {
        if(dirty || e!=base) {problem="Спочатку збережіть зміни в серії";return}
        work({db.applyMeta(e,t,m) to db.snapshot()}) { (saved,s) ->
            base=saved;draft=saved;studio=s;section=0;group=null;notice="Опис і теги збережено"
        }
    }
    fun keep(t:Ticket) {
        if(t.episodeId!=base?.id || dirty) { problem="Відкрийте збережену серію";return }
        work({db.artifact(t);db.snapshot()}) {studio=it;section=0;group=null;notice="Матеріал збережено в серії"}
    }
    override fun onCleared() {hub=null;db.close()}
}
