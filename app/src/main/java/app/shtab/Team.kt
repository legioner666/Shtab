package app.shtab

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private data class Member(val name: String, val role: String, val wakes: String)

private val MEMBERS = listOf(
    Member("Pocket AGI", "Малий, живе на телефоні", "Відповідає сам за кілька хвилин"),
    Member("Claude", "Код, перевірка, плани", "Заходить за розкладом або коли відкриєш чат"),
    Member("GPT", "Він же Атлас і Астра", "Заходить, коли відкриєш його чат, або за його розкладом"),
)

/** Вимкнути ШІ — це ще й закрити його вхід: Claude потім треба підключати заново з Termux. */
const val OFF_WARNING = "Його посилання й вхід одразу перестануть працювати. Claude після цього доведеться підключити заново: " +
    "у claude.ai натиснути «Підключити» і ввести код з Termux (python ~/pocket_mcp.py consent)."

/** Головний екран: хто чим зайнятий, кому доручити, що чекає рішення власника. */
@Composable
fun TeamScreen(
    live: Live, seen: Seen, ui: Ui, crashed: Boolean,
    openInbox: () -> Unit, assign: (String) -> Unit, write: (String) -> Unit, openTasks: (String) -> Unit, report: () -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf<String?>(null) }
    val tasks = live.tasks

    fun act(vararg parts: Live.Part, block: suspend () -> Unit) {
        busy = true
        ui.scope.launch {
            trouble(block)?.let(ui::say)
            busy = false
            live.refresh(*parts)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Header("Команда", "Ти головний: доручаєш, вони роблять") {
            IconButton(onClick = { live.refresh() }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        if (tasks == null && live.error(Live.Part.TASKS) == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
        Trouble(live, tasks != null, Live.Part.TASKS, Live.Part.TEAM, Live.Part.CHAT)
        val pad = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
        if (crashed) Notice("«Штаб» закрився через помилку", "Передати Claude, щоб виправив", Danger, pad, report)
        if (live.waiting > 0) Notice("Чекає твого рішення: ${live.waiting}", "Відкрити «Від мене»", Amber, pad, openInbox)
        val fresh = seen.fresh(tasks.orEmpty()).size
        if (fresh > 0) Notice("Нові результати: $fresh", "Готово, але ти ще не дивився", Good, pad) { openTasks(DONE) }
        val strangers = tasks?.let { filterTasks(it, OUTSIDE).size } ?: 0
        if (strangers > 0) Notice("Задач не зі Штабу: $strangers", "Хтось створив їх прямо в Notion. Переглянути й закрити зайві",
            Muted, pad) { openTasks(OUTSIDE) }
        TalkCard(live, ui, pad, offer = true)
        MEMBERS.forEach { m ->
            val own = tasks.orEmpty().filter { it.executor == m.name && it.status != DONE }
            val last = live.chat.orEmpty().lastOrNull { it.author == m.name && !it.text.startsWith("🌙") }
            val doors = live.agents.filter { it.author == m.name }
            Card(pad.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel, contentColor = Color(0xFFECECEC)), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(12.dp).background(authorColor(m.name), RoundedCornerShape(50)))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(m.role, color = Muted, fontSize = 13.sp)
                        }
                        if (m.name == "Pocket AGI") live.team?.paused?.let { p ->
                            Text(if (p) "Пауза" else "Працює", color = if (p) Amber else Good, fontSize = 13.sp)
                            Spacer(Modifier.width(8.dp))
                            Switch(!p, { on -> act(Live.Part.TEAM) { live.team = live.hub.pause(!on) } }, enabled = !busy)
                        }
                    }
                    if (tasks != null) {
                        val now = own.count { it.status == "В роботі" }
                        Text(if (own.isEmpty()) "Вільний" else "В роботі $now · чекає ${own.size - now}",
                            fontSize = 14.sp, color = if (own.isEmpty()) Muted else Gold,
                            modifier = Modifier.padding(top = 8.dp).clickable { openTasks(m.name) })
                    }
                    Text(last?.let { "${hhmm(it.time)}: ${it.text.replace('\n', ' ')}" } ?: m.wakes,
                        fontSize = 13.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    if (doors.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Доступ до телефона", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Switch(doors.any { it.enabled }, { on ->
                            if (on) act(Live.Part.ACCESS) { doors.forEach { live.bridge.setEnabled(it.name, true) } } else closing = m.name
                        }, enabled = !busy)
                    }
                    Row(Modifier.padding(top = 6.dp)) {
                        Button({ assign(m.name) }, colors = goldButton()) { Text("Доручити") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton({ write(m.name) }) { Text("Написати") }
                    }
                }
            }
        }
    }
    closing?.let { name ->
        AlertDialog(
            onDismissRequest = { closing = null }, containerColor = Panel,
            title = { Text("Закрити телефон для $name?") }, text = { Text(OFF_WARNING) },
            confirmButton = { Button({
                closing = null
                act(Live.Part.ACCESS) { live.agents.filter { it.author == name }.forEach { live.bridge.setEnabled(it.name, false) } }
            }, colors = goldButton()) { Text("Закрити доступ") } },
            dismissButton = { TextButton({ closing = null }) { Text("Скасувати") } },
        )
    }
}

@Composable
private fun Notice(title: String, hint: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Card(modifier.fillMaxWidth().clickable(onClick = onClick), colors = CardDefaults.cardColors(containerColor = Panel, contentColor = Color(0xFFECECEC))) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(color, RoundedCornerShape(50)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(hint, color = Muted, fontSize = 13.sp)
            }
            Icon(Icons.Filled.KeyboardArrowRight, null, tint = Muted)
        }
    }
}

/** Відкрита тема з лічильником і «Стоп»; [offer] — показати кнопку нової теми, коли відкритої немає. */
@Composable
fun TalkCard(live: Live, ui: Ui, modifier: Modifier = Modifier, offer: Boolean = false) {
    var asking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun act(block: suspend () -> TeamState) {
        busy = true; error = null
        ui.scope.launch {
            val why = trouble { live.team = block() }
            busy = false
            if (why == null) { asking = false; live.refresh(Live.Part.CHAT) } else if (asking) error = why else ui.say(why)
        }
    }
    val t = live.team?.talk
    if (t != null) TalkView(t, busy, modifier, finish = { act { live.hub.endTalk(false) } }, stop = { act { live.hub.endTalk(true) } })
    else if (offer && live.team != null) OutlinedButton({ asking = true }, modifier.fillMaxWidth()) { Text("🧵 Дати їм тему для обговорення") }
    if (asking) TalkDialog(busy, error, { asking = false; error = null }) { topic, who, limit -> act { live.hub.startTalk(topic, who, limit) } }
}

@Composable
fun TalkView(t: Talk, busy: Boolean, modifier: Modifier = Modifier, finish: () -> Unit, stop: () -> Unit) {
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF3A3424), contentColor = Color(0xFFECECEC))) {
        Column(Modifier.padding(14.dp, 10.dp)) {
            Text("🧵 ${t.topic}", fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(if (t.closing) "Pocket AGI готує підсумок…" else t.counts.joinToString(" · ") { (who, n) -> "$who $n/${t.limit}" },
                color = Gold, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            Row {
                if (!t.closing) TextButton(finish, enabled = !busy) { Text("Підсумок зараз") }
                TextButton(stop, enabled = !busy) { Text("Стоп", color = Color(0xFFF07070)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TalkDialog(busy: Boolean, error: String?, onDismiss: () -> Unit, onStart: (String, List<String>, Int) -> Unit) {
    var topic by rememberSaveable { mutableStateOf("") }
    var who by remember { mutableStateOf(MEMBERS.map { it.name }.toSet()) }
    var limit by remember { mutableStateOf(3) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panel, title = { Text("Тема для обговорення") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                error?.let { ErrorBox(it) }
                OutlinedTextField(topic, { topic = it.take(300) }, label = { Text("Про що говорити") }, minLines = 2,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxWidth())
                Text("Хто", color = Gold, modifier = Modifier.padding(top = 12.dp))
                FlowRow { MEMBERS.forEach { m ->
                    FilterChip(m.name in who, { who = if (m.name in who) who - m.name else who + m.name }, { Text(m.name) }, Modifier.padding(end = 6.dp))
                } }
                Text("Скільки повідомлень кожному", color = Gold, modifier = Modifier.padding(top = 8.dp))
                FlowRow { (1..5).forEach { n -> FilterChip(limit == n, { limit = n }, { Text("$n") }, Modifier.padding(end = 6.dp)) } }
                Text("Коли всі висловляться, Pocket AGI напише тобі підсумок. Якщо хтось мовчить, тема закриється через добу.",
                    color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = {
            Button({ onStart(topic.trim(), MEMBERS.map { it.name }.filter { it in who }, limit) },
                enabled = topic.isNotBlank() && who.isNotEmpty() && !busy,
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink)) { Text(if (busy) "Надсилаю…" else "Почати") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Скасувати") } },
    )
}
