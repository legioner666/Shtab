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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val ACTIVE = "Активні"
const val OUTSIDE = "Не зі Штабу"
const val DONE = "Готово"

/** Готові задачі не заважають: вони лише у своєму фільтрі. */
fun filterTasks(tasks: List<Task>, filter: String): List<Task> = when (filter) {
    DONE -> tasks.filter { it.status == DONE }
    ACTIVE -> tasks.filter { it.status != DONE }
    OUTSIDE -> tasks.filter { it.status != DONE && it.outside }
    else -> tasks.filter { it.status != DONE && it.executor == filter }
}

private data class Member(val name: String, val role: String, val wakes: String)

private val MEMBERS = listOf(
    Member("Pocket AGI", "Малий, живе на телефоні", "Відповідає сам за кілька хвилин"),
    Member("Claude", "Код, перевірка, плани", "Заходить за розкладом або коли відкриєш чат"),
    Member("GPT", "Він же Атлас і Астра", "Заходить, коли відкриєш його чат, або за його розкладом"),
)

/** Головний екран: хто чим зайнятий, кому доручити, що чекає рішення власника. */
@Composable
fun TeamScreen(
    hub: Hub, bridge: Bridge, snack: SnackbarHostState, waiting: Int,
    openInbox: () -> Unit, assign: (String) -> Unit, write: (String) -> Unit, openTasks: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tasks by remember { mutableStateOf<List<Task>?>(null) }
    var chat by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var paused by remember { mutableStateOf<Boolean?>(null) }
    var access by remember { mutableStateOf<List<AiAgent>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    suspend fun load() {
        error = try {
            paused = hub.team().paused
            null
        } catch (e: Exception) { e.message }
        try { tasks = hub.tasks(); chat = hub.chat() } catch (e: Exception) { error = error ?: e.message }
        if (bridge.code.isNotBlank()) runCatching { access = bridge.agents() }
    }
    LaunchedEffect(Unit) { while (true) { load(); delay(30_000) } }

    fun act(block: suspend () -> Unit) = scope.launch {
        busy = true
        try { block(); load() } catch (e: Exception) { snack.showSnackbar(e.message ?: "Не вийшло") }
        busy = false
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Header("Команда", "Ти головний: доручаєш, вони роблять") {
            IconButton(onClick = { scope.launch { load() } }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        if (tasks == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
        error?.let { ErrorBox(it) }
        val pad = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
        if (waiting > 0) Notice("Чекає твого рішення: $waiting", "Відкрити «Від мене»", Color(0xFFF0A24A), pad, openInbox)
        val strangers = tasks?.let { filterTasks(it, OUTSIDE).size } ?: 0
        if (strangers > 0) Notice("Задач не зі Штабу: $strangers", "Хтось створив їх прямо в Notion. Переглянути й закрити зайві",
            Muted, pad) { openTasks(OUTSIDE) }
        TalkCard(hub, snack, pad, offer = true)
        MEMBERS.forEach { m ->
            val own = tasks.orEmpty().filter { it.executor == m.name && it.status != DONE }
            val last = chat.lastOrNull { it.author == m.name && !it.text.startsWith("🌙") }
            val doors = access.filter { it.author == m.name }
            Card(pad.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel, contentColor = Color(0xFFECECEC)), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(12.dp).background(authorColor(m.name), RoundedCornerShape(50)))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(m.role, color = Muted, fontSize = 13.sp)
                        }
                        if (m.name == "Pocket AGI") paused?.let { p ->
                            Text(if (p) "Пауза" else "Працює", color = if (p) Color(0xFFF0A24A) else Color(0xFF6FCF7F), fontSize = 13.sp)
                            Spacer(Modifier.width(8.dp))
                            Switch(!p, { on -> act { hub.pause(!on) } }, enabled = !busy)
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
                        Switch(doors.any { it.enabled }, { on -> act { doors.forEach { bridge.setEnabled(it.name, on) } } }, enabled = !busy)
                    }
                    Row(Modifier.padding(top = 6.dp)) {
                        Button({ assign(m.name) }, colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink)) { Text("Доручити") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton({ write(m.name) }) { Text("Написати") }
                    }
                }
            }
        }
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
fun TalkCard(hub: Hub, snack: SnackbarHostState, modifier: Modifier = Modifier, offer: Boolean = false) {
    val scope = rememberCoroutineScope()
    var talk by remember { mutableStateOf<Talk?>(null) }
    var ready by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { talk = hub.team().talk; ready = true }
            delay(20_000)
        }
    }
    fun act(block: suspend () -> TeamState) = scope.launch {
        busy = true
        try { talk = block().talk; asking = false } catch (e: Exception) { asking = false; snack.showSnackbar(e.message ?: "Не вийшло") }
        busy = false
    }
    val t = talk
    if (t != null) TalkView(t, busy, modifier, finish = { act { hub.endTalk(false) } }, stop = { act { hub.endTalk(true) } })
    else if (offer && ready) OutlinedButton({ asking = true }, modifier.fillMaxWidth()) { Text("🧵 Дати їм тему для обговорення") }
    if (asking) TalkDialog(busy, { asking = false }) { topic, who, limit -> act { hub.startTalk(topic, who, limit) } }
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
fun TalkDialog(busy: Boolean, onDismiss: () -> Unit, onStart: (String, List<String>, Int) -> Unit) {
    var topic by remember { mutableStateOf("") }
    var who by remember { mutableStateOf(MEMBERS.map { it.name }.toSet()) }
    var limit by remember { mutableStateOf(3) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panel, title = { Text("Тема для обговорення") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
