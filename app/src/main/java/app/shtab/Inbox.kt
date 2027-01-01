package app.shtab

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val Red = Color(0xFFE5484D)
private val Orange = Color(0xFFF0A24A)
private val Blue = Color(0xFF6FA8DC)
private val Yellow = Color(0xFFE8C46A)
private val Green = Color(0xFF6FCF7F)

/** Що потрібно від власника: заголовок і колір картки за типом звернення. */
fun askKind(type: String): Pair<String, Color> = when (type) {
    "confirm" -> "Потрібне підтвердження" to Orange
    "action" -> "Потрібна твоя дія" to Blue
    "clarify" -> "Потрібне уточнення" to Yellow
    else -> "Потрібне рішення" to Red
}

/** Стан відповіді, щоб видно було, чи ШІ вже отримав рішення. */
fun askState(status: String, fetched: Boolean = false): Pair<String, Color> = when (status) {
    "answered" -> if (fetched) "🔵 ШІ прочитав, ще не підтвердив" to Blue
        else "🔵 Ти відповів — ШІ ще не забрав відповідь (ще можна змінити)" to Blue
    "received" -> "🟢 ШІ отримав рішення" to Green
    "done" -> "✅ Виконано" to Green
    "cancelled" -> "⚪ Скасовано" to Muted
    "snoozed" -> "⏰ Відкладено" to Muted
    else -> "🟡 Чекає твоєї відповіді" to Yellow
}

internal fun toolLabel(tool: String) = when (tool) {
    "write_file", "write_file_base64" -> "Перезапис файлу"
    "move" -> "Переміщення"
    "trash" -> "Видалення в кошик"
    "shtab_new_task" -> "Нова задача"
    "phone_start" -> "Бачити екран телефона"
    "phone_act" -> "Одна дія на екрані телефона"
    else -> tool
}

private fun ago(epochSec: Double): String {
    if (epochSec <= 0) return ""
    val min = ((System.currentTimeMillis() / 1000.0 - epochSec) / 60).toLong()
    return when {
        min < 1 -> "щойно"
        min < 60 -> "$min хв тому"
        min < 24 * 60 -> "${min / 60} год тому"
        else -> SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date((epochSec * 1000).toLong()))
    }
}

private fun at(epochSec: Double) = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date((epochSec * 1000).toLong()))

/** Варіанти «відкласти»: через годину, до вечора (19:00), до завтра (9:00). */
private fun snoozeChoices(): List<Pair<String, Long>> {
    val now = System.currentTimeMillis()
    fun at(h: Int, plusDays: Int): Long = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, plusDays); set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
    }.timeInMillis
    val evening = at(19, 0).let { if (it <= now + 10 * 60_000) at(19, 1) else it }
    return listOf("На годину" to (now + 3_600_000) / 1000, "До вечора" to evening / 1000, "До завтра" to at(9, 1) / 1000)
}

private fun priorityRank(p: String) = when (p) { "high" -> 0; "low" -> 2; else -> 1 }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InboxScreen(live: Live, ui: Ui, openChat: () -> Unit, openPanel: () -> Unit, openTask: (String) -> Unit) {
    val bridge = live.bridge
    var filter by rememberSaveable { mutableStateOf("Очікують") }
    var busy by remember { mutableStateOf<String?>(null) }
    var replying by remember { mutableStateOf<OwnerAsk?>(null) }

    fun act(id: String, done: String, block: suspend () -> Unit) {
        if (busy != null) return
        busy = id
        ui.scope.launch {
            val why = trouble(block)
            busy = null
            live.refresh(Live.Part.INBOX)
            ui.say(why ?: done)
        }
    }

    val asks = live.asks
    val approvals = live.approvals
    val ownerTasks = live.ownerTasks
    val waiting = live.openAsks.sortedWith(compareBy({ priorityRank(it.priority) }, { it.createdAt }))
    val snoozed = asks.filter { it.status == "snoozed" }.sortedBy { it.snoozeUntil }
    val history = asks.filter { it.status in listOf("answered", "received", "done", "cancelled") }
        .sortedByDescending { maxOf(it.answeredAt, it.createdAt) }
    val dayAgo = System.currentTimeMillis() - 86_400_000
    val chatToMe = live.chat.orEmpty().count { it.to == "Власник" && utcMs(it.time) >= dayAgo }

    Column(Modifier.fillMaxSize()) {
        Header("Від мене", "${live.waiting} очікують · ${snoozed.size} відкладено · ${history.size} вирішено") {
            IconButton(onClick = { live.refresh() }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            listOf("Очікують" to live.waiting, "Відкладені" to snoozed.size, "Історія" to history.size).forEach { (f, n) ->
                FilterChip(filter == f, { filter = f }, { Text(if (n > 0) "$f · $n" else f) }, Modifier.padding(end = 6.dp))
            }
        }
        live.error(Live.Part.INBOX)?.let { ErrorBox("Міст: $it") }
        Trouble(live, live.tasks != null, Live.Part.TASKS, Live.Part.PLANS)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp)) {
            if (bridge.code.isBlank()) item {
                InfoCard("Звернення ШІ й підтвердження з'являться тут, коли підключиш міст у вкладці «Доступи».")
            }
            when (filter) {
                "Очікують" -> {
                    if (live.waiting == 0 && live.tasks != null) item {
                        Text("Від тебе зараз нічого не потрібно 👌", color = Muted, modifier = Modifier.padding(8.dp))
                    }
                    items(approvals, key = { "ap-" + it.optString("id") }) { a ->
                        ApprovalCard(a, busy == a.optString("id"),
                            onYes = { act(a.optString("id"), "Дозволено") { bridge.decide(a.optString("id"), true) } },
                            onNo = { act(a.optString("id"), "Відхилено") { bridge.decide(a.optString("id"), false) } })
                    }
                    items(waiting, key = { "ask-" + it.id }) { a ->
                        AskCard(a, busy == a.id,
                            onOption = { opt -> act(a.id, "Відповідь «$opt» передано ${a.author}") { bridge.answerAsk(a.id, opt) } },
                            onReply = { replying = a },
                            onSnooze = { label, until -> act(a.id, "Відкладено: ${label.lowercase()}") { bridge.snoozeAsk(a.id, until) } },
                            onCancel = { act(a.id, "Звернення скасовано") { bridge.cancelAsk(a.id) } })
                    }
                    items(live.plans, key = { "plan-" + it.id }) { p -> PlanCard(p, live, ui, openPanel) }
                    items(ownerTasks, key = { "task-" + it.id }) { t -> OwnerTaskCard(t) { openTask(t.id) } }
                    if (chatToMe > 0) item {
                        InfoCard("Тобі написали в «Розмові»: $chatToMe за добу. Це обговорення, а не рішення — глянь, коли буде час.",
                            action = "Відкрити розмову", onAction = openChat)
                    }
                }
                "Відкладені" -> {
                    if (snoozed.isEmpty()) item { Text("Нічого не відкладено.", color = Muted, modifier = Modifier.padding(8.dp)) }
                    items(snoozed, key = { "sn-" + it.id }) { a ->
                        AskCard(a, busy == a.id,
                            onOption = { opt -> act(a.id, "Відповідь «$opt» передано ${a.author}") { bridge.answerAsk(a.id, opt) } },
                            onReply = { replying = a },
                            onSnooze = { label, until -> act(a.id, "Відкладено: ${label.lowercase()}") { bridge.snoozeAsk(a.id, until) } },
                            onCancel = { act(a.id, "Звернення скасовано") { bridge.cancelAsk(a.id) } })
                    }
                }
                else -> {
                    if (history.isEmpty()) item { Text("Історія порожня.", color = Muted, modifier = Modifier.padding(8.dp)) }
                    items(history, key = { "h-" + it.id }) { a -> HistoryCard(a) }
                }
            }
        }
    }

    replying?.let { a ->
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val drafts = remember { Drafts(ctx) }
        var text by remember(a.id) { mutableStateOf(drafts["ask.${a.id}"]) }
        var sending by remember(a.id) { mutableStateOf(false) }
        var error by remember(a.id) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { replying = null }, containerColor = Panel,
            title = { Text("Відповідь для ${a.author}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    error?.let { ErrorBox(it) }
                    Text(a.question, fontSize = 14.sp)
                    OutlinedTextField(
                        text, { text = it; drafts["ask.${a.id}"] = it }, label = { Text("Твоя відповідь") }, minLines = 3,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    Text("Відповідь не дає ШІ нових прав: захищені дії все одно проходять через «Дозволити».",
                        fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = {
                Button(enabled = text.isNotBlank() && !sending, onClick = {
                    sending = true
                    ui.scope.launch {
                        val why = trouble { bridge.answerAsk(a.id, text.trim()) }
                        sending = false
                        if (why == null) {
                            drafts.clear("ask.${a.id}"); replying = null
                            live.refresh(Live.Part.INBOX); ui.say("Відповідь передано ${a.author}")
                        } else error = "$why Текст лишився."
                    }
                }, colors = goldButton()) { Text(if (sending) "Надсилаю…" else "Надіслати") }
            },
            dismissButton = { TextButton(onClick = { replying = null }) { Text("Скасувати") } },
        )
    }
}

/** Картка з кольоровою смугою: з одного погляду видно, що саме потрібно. */
@Composable
internal fun CardBox(accent: Color, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        colors = CardDefaults.cardColors(containerColor = Panel, contentColor = Bright), shape = RoundedCornerShape(14.dp),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(accent))
            Column(Modifier.padding(14.dp, 10.dp).fillMaxWidth(), content = content)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskCard(
    a: OwnerAsk, busy: Boolean,
    onOption: (String) -> Unit, onReply: () -> Unit, onSnooze: (String, Long) -> Unit, onCancel: () -> Unit,
) {
    val (kind, color) = askKind(a.type)
    var snoozeMenu by remember { mutableStateOf(false) }
    CardBox(color) {
        Text((if (a.priority == "high") "❗ " else "") + kind, color = color, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(
            listOf(a.author, if (a.taskId.isNotBlank()) "Задача №${a.taskId}" else "", a.title, ago(a.createdAt))
                .filter { it.isNotBlank() }.joinToString(" · "),
            fontSize = 12.sp, color = Muted,
        )
        Text(a.question, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        if (a.reason.isNotBlank()) {
            Text("Чому питаю", color = Gold, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Text(a.reason, fontSize = 13.sp)
        }
        if (a.recommendation.isNotBlank()) {
            Text("Рекомендація", color = Gold, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Text(a.recommendation, fontSize = 13.sp)
        }
        if (a.status == "snoozed" && a.snoozeUntil > 0) Text("⏰ Нагадаю ${at(a.snoozeUntil)}", fontSize = 12.sp, color = Muted)
        FlowRow(Modifier.padding(top = 6.dp)) {
            a.options.forEach { opt ->
                Button(
                    onClick = { onOption(opt) }, enabled = !busy, modifier = Modifier.padding(end = 6.dp, bottom = 4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (opt == a.recommendation) Gold else Color(0xFF2A2E38),
                        contentColor = if (opt == a.recommendation) Ink else Color(0xFFECECEC),
                    ),
                ) { Text(opt) }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = onReply, enabled = !busy) { Text("💬 Своя відповідь") }
            Box {
                TextButton(onClick = { snoozeMenu = true }, enabled = !busy) { Text("⏰ Відкласти") }
                DropdownMenu(snoozeMenu, { snoozeMenu = false }) {
                    snoozeChoices().forEach { (label, until) ->
                        DropdownMenuItem({ Text(label) }, { snoozeMenu = false; onSnooze(label, until) })
                    }
                }
            }
            TextButton(onClick = onCancel, enabled = !busy) { Text("Скасувати", color = Muted) }
        }
    }
}

@Composable
private fun ApprovalCard(a: JSONObject, busy: Boolean, onYes: () -> Unit, onNo: () -> Unit) {
    var details by remember { mutableStateOf(false) }
    val args = a.optJSONObject("arguments") ?: JSONObject()
    val target = args.optString("path").ifBlank { args.optString("src") }.ifBlank { args.optString("title") }
    val phone = a.optString("tool").startsWith("phone_")
    CardBox(Orange) {
        Text(if (phone) "Потрібен дозвіл · екран телефона" else "Потрібне підтвердження · захищена дія", color = Orange, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text("${a.optString("agent")} · ${toolLabel(a.optString("tool"))}", fontSize = 12.sp, color = Muted)
        if (target.isNotBlank()) Text(shortDir(target), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        if (a.optString("tool") == "write_file" || a.optString("tool") == "write_file_base64")
            Text("Попередня версія збережеться як .bak.", fontSize = 13.sp)
        // Дія на екрані необоротна: причину й додаток видно одразу, а не за кнопкою «Деталі».
        if (phone) args.keys().asSequence().filter { it != "title" }.forEach { k ->
            Text("$k: ${args.optString(k)}", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
        }
        if (details) Text(approvalArgs(args), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        Text(if (phone) "Запит діє 10 хвилин. Після «Дозволити» відкриється той додаток, і дію виконає міст."
            else "Виконається тільки після «Дозволити». Якщо міст перезапуститься, запит зникне — ШІ спитає знову.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onYes, enabled = !busy, colors = goldButton()) { Text("Дозволити") }
            TextButton(onClick = onNo, enabled = !busy) { Text("Відхилити", color = Danger) }
            if (!phone) TextButton(onClick = { details = !details }) { Text(if (details) "Сховати" else "Деталі") }
        }
    }
}

@Composable
private fun OwnerTaskCard(t: Task, onOpen: () -> Unit) {
    CardBox(Red) {
        Text("Потрібне рішення · задача", color = Red, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(listOf(t.executor, t.code, t.project).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 12.sp, color = Muted)
        Text(t.title, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        journal(t.result).lastOrNull()?.let { Text(it.text, fontSize = 13.sp, color = Muted, maxLines = 5, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
        TextButton(onClick = onOpen) { Text("Прочитати й вирішити") }
    }
}

@Composable
private fun HistoryCard(a: OwnerAsk) {
    val (state, color) = askState(a.status, a.fetchedAt > 0)
    CardBox(color) {
        Text(state, color = color, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(listOf(a.author, if (a.taskId.isNotBlank()) "Задача №${a.taskId}" else "", a.title).filter { it.isNotBlank() }
            .joinToString(" · "), fontSize = 12.sp, color = Muted)
        Text(a.question, modifier = Modifier.padding(top = 4.dp))
        if (a.answer.isNotBlank()) Text("Твоє рішення: ${a.answer}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp))
        if (a.answeredAt > 0) Text("Відповів ${at(a.answeredAt)}", fontSize = 11.sp, color = Muted)
        if (a.note.isNotBlank()) Text("${a.author}: ${a.note}", fontSize = 12.sp, color = Muted)
    }
}

@Composable
private fun InfoCard(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Card(Modifier.fillMaxWidth().padding(bottom = 10.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF23262F))) {
        Column(Modifier.padding(14.dp)) {
            Text(text, fontSize = 13.sp, color = Muted)
            if (action != null) TextButton(onClick = onAction) { Text(action) }
        }
    }
}
