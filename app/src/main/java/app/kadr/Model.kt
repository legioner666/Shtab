package app.kadr

import org.json.JSONObject
import java.net.URI
import java.util.UUID

enum class Stage(val label: String) {
    IDEA("Ідея"), WORK("У роботі"), REVIEW("На перевірці"), FIX("Потрібні правки"),
    READY("Чекає рішення"), APPROVED("Підтверджено"), PUBLISHED("Опубліковано")
}
enum class Channel(val label: String) { PIP("Pip & Cloud"), FUL("FulFilms") }
val reviews = listOf("Зміст і якість відео", "Обкладинка, опис і теги", "Права на матеріали")
val manualStages = listOf(Stage.IDEA, Stage.WORK, Stage.REVIEW, Stage.FIX)

data class Clip(val uri: String = "", val name: String = "", val size: Long = -1, val modified: Long = 0, val selection:String = "") {
    val present get() = uri.isNotEmpty()
    fun json() = JSONObject().put("uri", uri).put("name", name).put("size", size).put("modified", modified).put("selection",selection)
    companion object {
        fun read(o: JSONObject) = Clip(o.getString("uri"), o.getString("name"), o.getLong("size"), o.optLong("modified"),o.optString("selection",""))
    }
}
data class Episode(
    val id: String = UUID.randomUUID().toString(),
    val rev: Long = 0, val updated: Long = 0,
    val channel: Channel = Channel.PIP, val title: String = "", val description: String = "",
    val tags: String = "", val rights: String = "", val notes: String = "",
    val cover: Clip = Clip(), val video: Clip = Clip(),
    val stage: Stage = Stage.IDEA, val checks: Int = 0, val approvedAt: Long = 0,
    val publishedUrl: String = ""
) {
    val requirements get() = listOf(
        "Назва" to title.isNotBlank(), "Опис" to description.isNotBlank(),
        "Теги" to tags.split(',', '\n').any { it.isNotBlank() }, "Обкладинка" to cover.present,
        "Відео" to video.present, "Права" to rights.isNotBlank()
    )
    val count get() = requirements.count { it.second }
    val complete get() = count == 6 && checks == 7
    val uris get() = setOf(cover.uri, video.uri).filter { it.isNotEmpty() }
    val nextStep get() = when {
        stage == Stage.PUBLISHED -> "Відкрити публікацію"
        stage == Stage.APPROVED -> "Додати посилання на публікацію"
        stage == Stage.READY -> "Підтвердити готовність"
        count < 6 -> "Додати матеріали"
        checks != 7 -> "Пройти ручну перевірку"
        else -> "Перевірити готовність"
    }
    fun json() = JSONObject().put("id",id).put("rev",rev).put("updated",updated)
        .put("channel",channel.name).put("title",title).put("description",description)
        .put("tags",tags).put("rights",rights).put("notes",notes)
        .put("cover",cover.json()).put("video",video.json()).put("stage",stage.name)
        .put("checks",checks).put("approvedAt",approvedAt).put("publishedUrl",publishedUrl)
    companion object {
        fun read(o: JSONObject) = Episode(
            o.getString("id"), o.getLong("rev"), o.getLong("updated"), Channel.valueOf(o.getString("channel")),
            o.getString("title"), o.getString("description"), o.getString("tags"), o.getString("rights"),
            o.getString("notes"), Clip.read(o.getJSONObject("cover")), Clip.read(o.getJSONObject("video")),
            Stage.valueOf(o.getString("stage")), o.getInt("checks"), o.getLong("approvedAt"), o.getString("publishedUrl")
        )
    }
}

sealed interface Change {
    data class Edit(val draft: Episode) : Change
    data class Review(val mask:Int, val approve:Boolean):Change
    data class Mark(val state: Int) : Change
    data class Move(val to: Stage) : Change
    data class Issue(val text: String) : Change
    data class Published(val url: String) : Change
    data object Check : Change
    data object Approve : Change
}

fun validLink(url: String) = runCatching {
    val u = URI(url)
    u.scheme.equals("https", true) && !u.host.isNullOrBlank() && u.userInfo == null && url.length <= 2048
}.getOrDefault(false)

fun Episode.transition(action: Change, now: Long, verify: (Episode) -> Unit): Pair<Episode,String> {
    val (next, message) = when (action) {
        is Change.Edit -> {
            val d = action.draft
            require(d.title.isNotBlank()) { "Введіть назву серії" }
            val edited = copy(title=d.title.trim(), description=d.description, tags=d.tags, channel=d.channel,
                rights=d.rights, notes=d.notes, cover=d.cover, video=d.video)
            val changed = edited.copy(notes=notes) != this
            if(changed && stage==Stage.PUBLISHED) edited.copy(checks=0) to "Змінено після публікації"
            else if (changed || (d.approvedAt==0L && approvedAt!=0L && stage!=Stage.PUBLISHED)) edited.copy(checks=0, approvedAt=0,
                stage=if (stage == Stage.IDEA || stage == Stage.WORK) stage else Stage.REVIEW) to
                if (rev == 0L) "Створено серію" else "Матеріали оновлено. Перевірте їх знову"
            else edited to "Примітки оновлено"
        }
        is Change.Review -> {
            require(stage!=Stage.PUBLISHED && action.mask in 0..7) { "Цю серію не можна перевірити" }
            val marked=copy(checks=action.mask,approvedAt=0L,stage=Stage.REVIEW)
            val (checked,message)=marked.transition(Change.Check,now,verify)
            if(action.approve) {
                require(checked.stage==Stage.READY) { "Завершіть перевірку всіх матеріалів" }
                checked.copy(stage=Stage.APPROVED,approvedAt=now) to "Перевірено й підтверджено власником"
            } else checked to message
        }
        is Change.Mark -> {
            require(stage != Stage.PUBLISHED && action.state in 0..7) { "Перевірка недоступна" }
            copy(checks=action.state, approvedAt=0, stage=if(stage in manualStages) stage else Stage.REVIEW) to
                "Ручна перевірка · ${action.state.countOneBits()} з 3"
        }
        Change.Check -> {
            require(stage in manualStages) { "Поверніть серію на перевірку" }
            val missing = requirements.filterNot { it.second }.joinToString { it.first }
            when {
                missing.isNotEmpty() -> copy(stage=Stage.FIX) to "Бракує матеріалів · $missing"
                checks != 7 -> copy(stage=Stage.REVIEW) to "Завершіть ручну перевірку"
                else -> { verify(this); copy(stage=Stage.READY) to "Серія чекає рішення власника" }
            }
        }
        Change.Approve -> {
            require(stage == Stage.READY && complete) { "Спочатку перевірте серію" }
            verify(this)
            copy(stage=Stage.APPROVED,approvedAt=now) to "Готовність підтверджено вручну"
        }
        is Change.Published -> {
            require(stage == Stage.APPROVED && approvedAt > 0 && complete) { "Потрібне підтвердження" }
            val url = action.url.trim()
            require(validLink(url)) { "Потрібне коректне HTTPS-посилання" }
            verify(this)
            copy(stage=Stage.PUBLISHED, publishedUrl=url) to "Записано публікацію · $url"
        }
        is Change.Move -> {
            require(action.to in manualStages && stage != Stage.PUBLISHED) { "Недоступний етап" }
            copy(stage=action.to,approvedAt=0) to "Новий етап · ${action.to.label}"
        }
        is Change.Issue -> {
            require(action.text.isNotBlank()) { "Опишіть зауваження" }
            val result = if (stage == Stage.PUBLISHED) this else copy(stage=Stage.FIX,approvedAt=0,checks=0)
            result to "Зауваження · ${action.text.trim()}"
        }
    }
    return next.copy(rev=rev+1, updated=now) to message
}
