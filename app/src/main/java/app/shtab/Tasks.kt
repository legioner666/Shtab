package app.shtab

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

val EXECUTORS = listOf("Pocket AGI", "Claude", "GPT", "Власник")
val PROJECTS = listOf("Pocket AGI", "ACOS", "Відео", "Ігри", "Lirnyk", "Sonic Control")
val PRIORITIES = listOf("Високий", "Середній", "Низький")

const val ACTIVE = "Активні"
const val OUTSIDE = "Не зі Штабу"
const val DONE = "Готово"
const val NEEDS_OWNER = "Потрібен власник"

/** Готові задачі не заважають: вони лише у своєму фільтрі. */
fun filterTasks(tasks: List<Task>, filter: String): List<Task> = when (filter) {
    DONE -> tasks.filter { it.status == DONE }
    ACTIVE -> tasks.filter { it.status != DONE }
    OUTSIDE -> tasks.filter { it.status != DONE && it.outside }
    else -> tasks.filter { it.status != DONE && it.executor == filter }
}

fun statusColor(s: String) = when (s) {
    DONE -> Good
    "В роботі" -> Color(0xFF6FA8DC)
    NEEDS_OWNER -> Amber
    else -> Muted
}

/** Запис журналу задачі: хто, коли й що написав. */
data class Note(val time: String, val author: String, val text: String)

private val ENTRY = Regex("""(?m)^\d{4}-(\d{2})-(\d{2})(?: (\d{2}:\d{2}))?(?: \(([^)\n]{1,40})\))?: """)

fun journal(result: String): List<Note> {
    val marks = ENTRY.findAll(result).toList()
    val out = mutableListOf<Note>()
    val head = result.substring(0, marks.firstOrNull()?.range?.first ?: result.length).trim()
    if (head.isNotEmpty()) out += Note("", "", head)
    marks.forEachIndexed { i, m ->
        val (month, day, time, who) = m.destructured
        val end = marks.getOrNull(i + 1)?.range?.first ?: result.length
        out += Note("$day.$month $time".trim(), who, result.substring(m.range.last + 1, end).trim())
    }
    return out
}

/** Кому повернути задачу після відповіді: виконавцю, а якщо її передали власнику — тому, хто передав. */
fun returnTo(t: Task, notes: List<Note>): String? = when (t.executor) {
    "Власник" -> notes.lastOrNull { it.author == "Claude" || it.author == "GPT" }?.author
    "Pocket AGI", "" -> null          // малий читає лише назву й опис: відповідь він не побачить
    else -> t.executor
}

/** Власник пише одним текстом: перший рядок стає назвою, решта — описом. */
fun splitTask(text: String): Pair<String, String> {
    val t = text.trim()
    val first = t.substringBefore('\n').trim()
    if (first.length <= 200) return first to t.substringAfter('\n', "").trim()
    val cut = first.take(190)
    return cut.substringBeforeLast(' ', cut).trimEnd(',', '.', ' ') + "…" to t
}

/** Claude і GPT починають роботу лише у своєму чаті: відкриваємо його вже з готовим проханням, щоб нічого не переписувати. */
fun startInChat(ctx: Context, who: String, code: String, title: String): String? {
    val pkg = when (who) { "Claude" -> "com.anthropic.claude"; "GPT" -> "com.openai.chatgpt"; else -> return "$who бере задачі сам" }
    val ask = "Візьми в «Штабі» (конектор Pocket AGI) задачу $code «${title.take(120)}». Виклич shtab_brief, прочитай її через shtab_task і виконай. " +
        "Результат запиши через shtab_update_task; якщо потрібне моє рішення — постав «Потрібен власник»."
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ask).setPackage(pkg)
    if (runCatching { ctx.startActivity(send) }.isSuccess) return null
    val home = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return "Додаток $who не знайдено на телефоні"
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Штаб", ask))
    ctx.startActivity(home)
    return "Прохання скопійовано — встав його в чат"
}

fun hasChat(who: String) = who == "Claude" || who == "GPT"

@Composable
fun TasksScreen(
    live: Live, seen: Seen, ui: Ui, filter: String, setFilter: (String) -> Unit,
    create: (String) -> Unit, open: (String) -> Unit,
) {
    var closing by remember { mutableStateOf<List<Task>?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf<String?>(null) }
    val tasks = live.tasks

    Column(Modifier.fillMaxSize()) {
        Header("Задачі", "Ти доручаєш, вони роблять") {
            IconButton(onClick = { search = if (search == null) "" else null }) {
                Icon(if (search == null) Icons.Filled.Search else Icons.Filled.Close, "Пошук", tint = Gold)
            }
            IconButton(onClick = { live.refresh(Live.Part.TASKS) }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        search?.let { q ->
            OutlinedTextField(q, { search = it }, placeholder = { Text("Назва, номер або останній запис") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(12.dp, 0.dp, 12.dp, 6.dp))
        }
        if (search.isNullOrBlank()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            val fresh = seen.fresh(tasks.orEmpty()).size
            (listOf(ACTIVE, DONE, OUTSIDE) + EXECUTORS).forEach { f ->
                FilterChip(
                    selected = filter == f, onClick = { setFilter(f) },
                    label = { Text(if (f == DONE && fresh > 0) "$f · $fresh нових" else f) }, modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
        if (tasks == null && live.error(Live.Part.TASKS) == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
        Trouble(live, tasks != null, Live.Part.TASKS)
        val fresh = seen.fresh(tasks.orEmpty()).map { it.id }.toSet()
        val q = search.orEmpty().trim()
        val shown = (if (q.isNotEmpty()) tasks.orEmpty().filter { t -> listOf(t.title, t.code, t.result).any { it.contains(q, ignoreCase = true) } }
            else filterTasks(tasks.orEmpty(), filter)).sortedByDescending { it.id in fresh }
        progress?.let { Text(it, color = Gold, fontSize = 13.sp, modifier = Modifier.padding(16.dp, 4.dp)) }
        if (filter == OUTSIDE && q.isEmpty() && shown.isNotEmpty() && progress == null) Row(
            Modifier.fillMaxWidth().padding(12.dp, 4.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Ці задачі створив не ти в Штабі, а хтось прямо в Notion.", color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { closing = shown }) { Text("Закрити зайві") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 88.dp)) {
                if (shown.isEmpty() && tasks != null) item {
                    Text(if (q.isNotEmpty()) "Нічого не знайдено." else "Тут поки порожньо. Натисни «+», щоб поставити задачу.",
                        color = Muted, modifier = Modifier.padding(8.dp))
                }
                items(shown, key = { it.id }) { t -> TaskCard(t, t.id in fresh) { open(t.id) } }
            }
            ExtendedFloatingActionButton(
                onClick = { create("") }, containerColor = Gold, contentColor = Ink,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                icon = { Icon(Icons.Filled.Add, "Нова задача") }, text = { Text("Задача") },
            )
        }
    }

    closing?.let { all ->
        // Позначено лише нові: те, що вже в роботі або чекає рішення, власник додає сам.
        var picked by remember(all) { mutableStateOf(all.filter { it.status == "Нове" }.map { it.id }.toSet()) }
        val batch = all.filter { it.id in picked }
        AlertDialog(
            onDismissRequest = { closing = null }, containerColor = Panel,
            title = { Text("Закрити задачі: ${batch.size}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Отримають статус «Готово». Нічого не видаляється: знайдеш їх у фільтрі «Готово».", color = Muted, fontSize = 13.sp)
                    all.forEach { t ->
                        fun flip() { picked = if (t.id in picked) picked - t.id else picked + t.id }
                        Row(Modifier.fillMaxWidth().clickable { flip() }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(t.id in picked, { flip() })
                            Column {
                                Text(t.title, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${t.executor} · ${t.status}", fontSize = 12.sp, color = Muted)
                            }
                        }
                    }
                }
            },
            confirmButton = { Button(enabled = batch.isNotEmpty(), onClick = {
                closing = null
                ui.scope.launch {
                    var ok = 0
                    var fail: String? = null
                    for (t in batch) {
                        progress = "Закриваю ${ok + 1} з ${batch.size}…"
                        seen.add(t.id)   // закрив сам — це не «новий результат»
                        fail = trouble { live.hub.editTask(t.id, status = DONE, reply = "Закрито власником: задача не зі Штабу.") }
                        if (fail != null) break
                        ok++
                    }
                    progress = null
                    live.refresh(Live.Part.TASKS)
                    ui.say(if (fail == null) "Закрито: $ok" else "Закрито $ok з ${batch.size}. $fail")
                }
            }) { Text("Закрити") } },
            dismissButton = { TextButton({ closing = null }) { Text("Скасувати") } },
        )
    }
}

@Composable
fun TaskCard(t: Task, fresh: Boolean = false, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = if (fresh) Color(0xFF22302A) else Panel), shape = RoundedCornerShape(14.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(statusColor(t.status), RoundedCornerShape(50)))
                Spacer(Modifier.width(8.dp))
                Text(if (fresh) "Готово · ще не переглянуто" else t.status, fontSize = 12.sp, color = statusColor(t.status))
                Spacer(Modifier.weight(1f))
                Text(t.executor, fontSize = 12.sp, color = authorColor(t.executor))
            }
            Spacer(Modifier.height(6.dp))
            Text(t.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // Останній запис журналу: саме він каже, що зараз із задачею.
            journal(t.result).lastOrNull()?.let { n ->
                Spacer(Modifier.height(4.dp))
                Text((if (n.author.isBlank()) "" else "${n.author}: ") + n.text, fontSize = 13.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val meta = listOf(t.code, t.project, t.priority, if (t.outside) "не зі Штабу" else "").filter { it.isNotBlank() }.joinToString(" · ")
            if (meta.isNotBlank()) Text(meta, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** Задача на весь екран: опис, журнал і відповідь. У вікні опис нової задачі не було видно взагалі. */
@Composable
fun TaskScreen(
    live: Live, drafts: Drafts, seen: Seen, ui: Ui, id: String, repeat: (Task) -> Unit, close: () -> Unit,
) {
    val ctx = LocalContext.current
    val alive = rememberAlive()
    var full by remember(id) { mutableStateOf<Task?>(null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var again by remember(id) { mutableIntStateOf(0) }
    var reply by remember(id) { mutableStateOf(drafts["reply.$id"]) }
    var saving by remember(id) { mutableStateOf(false) }
    var more by remember(id) { mutableStateOf(false) }
    var allBody by rememberSaveable(id) { mutableStateOf(false) }
    val known = live.tasks?.find { it.id == id }
    val t = full ?: known

    BackHandler { close() }
    LaunchedEffect(id, again, known?.status, known?.result?.length) {
        error = trouble { full = live.hub.task(id) }
        if (full?.status == DONE) seen.add(id)
    }

    fun save(done: String, status: String = "", executor: String = "", leave: Boolean = true) {
        saving = true
        ui.scope.launch {
            if (status == DONE) seen.add(id)
            val why = trouble { live.hub.editTask(id, status, executor, reply.trim()) }
            saving = false
            if (why == null) {
                drafts.clear("reply.$id"); reply = ""
                live.refresh(Live.Part.TASKS)
                if (leave && alive()) close() else { again++; more = false }
                ui.say(done)
            } else {
                error = "Не збережено. $why Текст лишився, спробуй ще раз."
                if (!alive()) ui.say(error!!)
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp, 8.dp, 8.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Filled.ArrowBack, "Назад", tint = Gold) }
            Text(t?.code ?: "Задача", color = Gold, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            var menu by remember { mutableStateOf(false) }
            if (t != null) Box {
                IconButton({ menu = true }, enabled = !saving) { Icon(Icons.Filled.MoreVert, "Інші дії", tint = Gold) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Змінити статус або виконавця") }, { menu = false; more = !more })
                    DropdownMenuItem({ Text("Повторити новою задачею") }, { menu = false; repeat(t) })
                    if (t.url.startsWith("http")) DropdownMenuItem({ Text("Відкрити в Notion") }, {
                        menu = false; runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(t.url))) }
                    })
                }
            }
        }
        error?.let { ErrorBox(it) }
        if (t == null) { if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold); return@Column }
        val notes = journal(t.result)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp, 4.dp)) {
            SelectionContainer { Text(t.title, fontSize = 19.sp, fontWeight = FontWeight.Bold) }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(statusColor(t.status), RoundedCornerShape(50)))
                Spacer(Modifier.width(8.dp))
                Text("${t.status} · ${t.executor}", color = statusColor(t.status), fontSize = 13.sp)
            }
            Text(listOf(t.project, t.priority, hhmm(t.created), if (t.outside) "не зі Штабу" else "").filter { it.isNotBlank() }.joinToString(" · "),
                fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 2.dp))
            if (hasChat(t.executor) && (t.status == "Нове" || t.status == "В роботі")) OutlinedButton({
                startInChat(ctx, t.executor, t.code, t.title)?.let { ui.say(it) }
            }, Modifier.padding(top = 8.dp)) { Text("Запустити в чаті ${t.executor}") }
            if (full == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp), color = Gold)
            val body = t.body.replace("Створено в додатку «Штаб».", "").trim()
            if (body.isNotBlank()) {
                Label("Опис")
                SelectionContainer { Text(body, maxLines = if (allBody) Int.MAX_VALUE else 12, overflow = TextOverflow.Ellipsis) }
                if (body.length > 500 || body.count { it == '\n' } > 11) TextButton({ allBody = !allBody }) { Text(if (allBody) "Згорнути" else "Показати все") }
            }
            if (notes.isNotEmpty()) Label("Хід роботи, нове зверху")
            notes.asReversed().forEach { n ->
                Column(Modifier.fillMaxWidth().padding(top = 8.dp)
                    .background(if (n.author == "Власник") Color(0xFF3A3424) else Panel, RoundedCornerShape(12.dp)).padding(12.dp, 8.dp)) {
                    if (n.author.isNotBlank() || n.time.isNotBlank()) Row {
                        Text(n.author.ifBlank { "Запис" }, color = authorColor(n.author), fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(n.time, color = Muted, fontSize = 11.sp)
                    }
                    SelectionContainer { Text(n.text, fontSize = 14.sp) }
                }
            }
            if (more) {
                Label("Статус")
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf("Нове", "В роботі", NEEDS_OWNER, DONE).forEach { v ->
                        FilterChip(t.status == v, { if (t.status != v) save("Статус: $v", status = v, leave = false) }, { Text(v) },
                            Modifier.padding(end = 6.dp), enabled = !saving)
                    }
                }
                Label("Виконавець")
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    EXECUTORS.forEach { v ->
                        FilterChip(t.executor == v, { if (t.executor != v) save("Передано: $v", executor = v, leave = false) }, { Text(v) },
                            Modifier.padding(end = 6.dp), enabled = !saving)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Column(Modifier.fillMaxWidth().background(Panel).padding(12.dp, 8.dp)) {
            val back = returnTo(t, notes).takeIf { t.status == NEEDS_OWNER }
            if (t.executor == "Pocket AGI" && t.status != DONE) Text(
                "Pocket AGI відповідей у задачі не читає. Щоб він зробив інакше, повтори її новою з уточненням.", color = Muted, fontSize = 12.sp)
            OutlinedTextField(
                reply, { reply = it; drafts["reply.$id"] = it }, enabled = !saving, maxLines = 6,
                placeholder = { Text(if (back != null) "Твоє рішення для $back" else "Дописати в задачу") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (back != null) Button({
                    val passed = t.executor != back
                    save("Рішення передано: $back", status = if (passed) "Нове" else "В роботі", executor = if (passed) back else "")
                }, Modifier.weight(1f), enabled = reply.isNotBlank() && !saving, colors = goldButton()) { Text(if (saving) "Зберігаю…" else "Відповісти → $back") }
                else Button({ save("Записано в задачу", leave = false) }, Modifier.weight(1f), enabled = reply.isNotBlank() && !saving, colors = goldButton()) {
                    Text(if (saving) "Зберігаю…" else "Дописати")
                }
                if (t.status != DONE) {
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton({ save("Задачу закрито", status = DONE) }, enabled = !saving) { Text("Закрити задачу") }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, color = Gold, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))

/** Нова задача на весь екран. Текст зберігається під час набору, а форма закривається лише після успіху. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewTaskScreen(live: Live, drafts: Drafts, ui: Ui, first: String, close: () -> Unit) {
    val alive = rememberAlive()
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(drafts["new.text"]) }
    var executor by remember { mutableStateOf(first.ifBlank { drafts["new.to"].ifBlank { "Pocket AGI" } }) }
    var project by remember { mutableStateOf(drafts["new.project"]) }
    var priority by remember { mutableStateOf(drafts["new.priority"].ifBlank { "Середній" }) }
    var extra by remember { mutableStateOf(project.isNotBlank() || priority != "Середній") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val (title, body) = splitTask(text)
    val twin = live.tasks.orEmpty().any { it.status != DONE && it.title.trim().equals(title, ignoreCase = true) }

    BackHandler { close() }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Filled.ArrowBack, "Назад", tint = Gold) }
            Text("Нова задача", color = Gold, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
            if (text.isNotBlank()) TextButton({ text = ""; drafts.clear("new.text") }, enabled = !sending) { Text("Очистити") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp, 4.dp)) {
            OutlinedTextField(
                text, { text = it; drafts["new.text"] = it }, label = { Text("Що зробити") }, minLines = 4, enabled = !sending,
                supportingText = { Text(if (body.isBlank()) "Перший рядок стане назвою, решта — описом" else "Назва: $title") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxWidth(),
            )
            if (twin) Text("Така задача вже є серед активних — у списку їх буде дві.", color = Amber, fontSize = 12.sp)
            Label("Кому")
            FlowRow { EXECUTORS.forEach { e -> FilterChip(executor == e, { executor = e; drafts["new.to"] = e }, { Text(e) }, Modifier.padding(end = 6.dp)) } }
            Text(
                when (executor) {
                    "Pocket AGI" -> "Складе план на телефоні. План з'явиться у «Від мене», і робота почнеться після твого «Дозволити»."
                    "Claude", "GPT" -> "Візьме в роботу, коли відкриєш його чат, або за його розкладом."
                    else -> "Нагадування для тебе."
                }, fontSize = 12.sp, color = Muted,
            )
            TextButton({ extra = !extra }) { Text(if (extra) "Сховати проєкт і пріоритет" else "Проєкт і пріоритет") }
            if (extra) {
                Label("Проєкт")
                FlowRow { PROJECTS.forEach { p -> FilterChip(project == p, { project = if (project == p) "" else p; drafts["new.project"] = project }, { Text(p) }, Modifier.padding(end = 6.dp)) } }
                Label("Пріоритет")
                FlowRow { PRIORITIES.forEach { p -> FilterChip(priority == p, { priority = p; drafts["new.priority"] = p }, { Text(p) }, Modifier.padding(end = 6.dp)) } }
            }
        }
        error?.let { ErrorBox(it) }
        Button(
            enabled = title.isNotBlank() && !sending,
            onClick = {
                sending = true; error = null
                ui.scope.launch {
                    var made: Task? = null
                    val why = trouble {
                        made = live.hub.createTask(title, body, executor, project.ifBlank { null }, priority, drafts.key(title, body, executor, project, priority))
                    }
                    sending = false
                    if (why == null) {
                        drafts.clear("new.text", "new.project", "new.priority")
                        live.refresh(Live.Part.TASKS)
                        if (alive()) close()
                        if (hasChat(executor)) ui.say("Задачу для $executor створено", "Запустити") {
                            startInChat(ctx, executor, made?.code.orEmpty(), title)?.let { ui.say(it) }
                        } else ui.say("Задачу для $executor створено")
                    } else {
                        error = "Не створено. $why Текст лишився, спробуй ще раз."
                        if (!alive()) ui.say(error!!)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().padding(16.dp, 8.dp), colors = goldButton(),
        ) { Text(if (sending) "Надсилаю…" else "Створити") }
    }
}
