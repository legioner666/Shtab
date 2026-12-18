package app.shtab

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private const val AI_DIR = "/storage/emulated/0/Download/AI"
private val Warn = Color(0xFFF0A24A)

/** Коротко для екрана: /storage/emulated/0/Download/AI → Download/AI, домашня папка Termux → ~ */
fun shortDir(p: String) = p
    .replace("/data/data/com.termux/files/home", "~")
    .removePrefix("/storage/emulated/0/")

fun splitDirs(s: String) = s.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }

private class Confirm(val text: String, val action: suspend () -> Unit)

private data class Preset(val label: String, val name: String, val author: String)

private val PRESETS = listOf(
    Preset("Claude", "claude", "Claude"),
    Preset("GPT · Атлас", "atlas", "GPT"),
    Preset("Gemini", "gemini", "Gemini"),
    Preset("Інший", "", ""),
)

@Composable
fun AccessScreen(bridge: Bridge, snack: SnackbarHostState) {
    var paired by remember { mutableStateOf(bridge.code.isNotBlank()) }
    if (!paired) {
        BridgePairing(bridge, snack) { paired = true }
        return
    }
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    var status by remember { mutableStateOf<BridgeStatus?>(null) }
    var agents by remember { mutableStateOf<List<AiAgent>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<AiAgent?>(null) }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    var approvals by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var editUrl by remember { mutableStateOf(false) }

    fun load() = scope.launch {
        loading = true
        error = try {
            status = bridge.status(); agents = bridge.agents(); null
        } catch (e: Exception) { e.message }
        loading = false
    }

    fun act(done: String, block: suspend () -> Unit) = scope.launch {
        try { block(); snack.showSnackbar(done); load() } catch (e: Exception) { snack.showSnackbar(e.message ?: "Помилка") }
    }
    LaunchedEffect(Unit) { load() }

    Column(Modifier.fillMaxSize()) {
        Header("Доступи", "Хто з ШІ що бачить на цьому телефоні") {
            IconButton(onClick = { load() }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        var stopping by remember { mutableStateOf(false) }
        Button(
            enabled = !stopping,
            modifier = Modifier.fillMaxWidth().padding(12.dp, 6.dp).heightIn(min = 56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C), contentColor = Color.White),
            onClick = {
                stopping = true
                scope.launch {
                    val message = try {
                        val count = bridge.panic()
                        agents = agents.map { it.copy(enabled = false) }
                        "Доступ закрито для всіх. Вимкнено ШІ — $count"
                    } catch (e: Exception) {
                        e.message ?: "Не вдалося вимкнути ШІ"
                    } finally {
                        stopping = false
                        load()
                    }
                    snack.showSnackbar(message)
                }
            },
        ) { Text(if (stopping) "Вимикаю…" else "Вимкнути всіх", fontWeight = FontWeight.Bold) }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
        error?.let {
            ErrorBox(it)
            if (it.startsWith("Невірний код")) TextButton(onClick = { bridge.code = ""; paired = false }) {
                Text("Ввести код заново")
            }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 88.dp)) {
                status?.let { s ->
                    item {
                        Card(Modifier.fillMaxWidth().padding(bottom = 10.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
                            Column(Modifier.padding(14.dp)) {
                                Text("Міст v${s.version} · працює", color = Color(0xFF6FCF7F), fontWeight = FontWeight.Bold)
                                Text(
                                    if (s.publicUrl.isBlank()) "Тунель не запущено — ШІ ззовні зараз не дістануться до телефона."
                                    else "Адреса: ${s.publicUrl}" + if (s.fixedUrl) " (постійна)" else " (тимчасова, зміниться після перезапуску)",
                                    fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 4.dp),
                                )
                                if (!s.notionKey) Text(
                                    "Ключа Notion немає — задачі й «Розмова» через міст не працюватимуть (agi notion-setup).",
                                    fontSize = 12.sp, color = Warn, modifier = Modifier.padding(top = 4.dp),
                                )
                                Row {
                                    TextButton(onClick = { approvals = true }) { Text("Підтвердження") }
                                }
                                Row {
                                    TextButton(onClick = { showLog = true }) { Text("Журнал дій") }
                                    TextButton(onClick = { editUrl = true }) { Text("Постійна адреса") }
                                }
                            }
                        }
                    }
                }
                if (agents.isEmpty() && !loading && error == null) item {
                    Text("Поки жоден ШІ не має доступу. Натисни «+ ШІ».", color = Muted, modifier = Modifier.padding(8.dp))
                }
                items(agents, key = { it.name }) { a ->
                    AgentCard(
                        a,
                        onEnabled = { on -> act(if (on) "${a.name}: доступ увімкнено" else "${a.name}: доступ вимкнено — посилання не працює") { bridge.setEnabled(a.name, on) } },
                        onShtab = { on -> act(if (on) "${a.name} бачить задачі й «Розмову»" else "${a.name} більше не бачить Штаб") { bridge.setShtab(a.name, on) } },
                        onCopy = {
                            clip.setText(AnnotatedString(a.url))
                            scope.launch { snack.showSnackbar("Посилання скопійовано. Вставляй лише в конектор ${a.author}.") }
                        },
                        onApproval = { on ->
                            act("Режим підтвердження змінено") {
                                bridge.update(a.name, org.json.JSONObject().put("approval", on))
                            }
                        },
                        onEdit = { editing = a },
                        onNewToken = {
                            confirm = Confirm("Нове посилання для ${a.name}? Старе одразу перестане працювати, у конекторі ${a.author} його треба буде замінити.") {
                                val n = bridge.newToken(a.name)
                                if (n.url.isNotBlank()) clip.setText(AnnotatedString(n.url))
                                snack.showSnackbar(if (n.url.isNotBlank()) "Нове посилання скопійовано" else "Ключ змінено")
                            }
                        },
                        onDelete = {
                            confirm = Confirm("Забрати в ${a.name} доступ назавжди? Його посилання перестане працювати.") {
                                bridge.delete(a.name); snack.showSnackbar("${a.name} видалено")
                            }
                        },
                    )
                }
            }
            ExtendedFloatingActionButton(
                onClick = { adding = true }, containerColor = Gold, contentColor = Ink,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                icon = { Icon(Icons.Filled.Add, null) }, text = { Text("ШІ") },
            )
        }
    }

    if (adding) AddAgentDialog(onDismiss = { adding = false }) { name, author, read, write, shtab, hours ->
        scope.launch {
            try {
                val a = bridge.add(name, author, read, write, shtab, hours)
                adding = false
                if (a.url.isNotBlank()) clip.setText(AnnotatedString(a.url))
                snack.showSnackbar(if (a.url.isNotBlank()) "${a.name} додано, посилання скопійовано" else "${a.name} додано. Запусти тунель, щоб отримати посилання")
                load()
            } catch (e: Exception) { snack.showSnackbar(e.message ?: "Помилка") }
        }
    }
    editing?.let { a ->
        FoldersDialog(a, onDismiss = { editing = null }) { read, write ->
            editing = null
            act("Папки ${a.name} збережено") { bridge.setFolders(a.name, read, write) }
        }
    }
    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null }, containerColor = Panel,
            text = { Text(c.text) },
            confirmButton = {
                Button(
                    onClick = {
                        confirm = null
                        scope.launch { try { c.action(); load() } catch (e: Exception) { snack.showSnackbar(e.message ?: "Помилка") } }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
                ) { Text("Так") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Скасувати") } },
        )
    }
    if (approvals) ApprovalDialog(bridge) { approvals = false }
    if (showLog) LogDialog(bridge) { showLog = false }
    if (editUrl) PublicUrlDialog(status?.takeIf { it.fixedUrl }?.publicUrl ?: "", onDismiss = { editUrl = false }) { url ->
        editUrl = false
        act(if (url.isBlank()) "Адреса знову автоматична (з тунелю)" else "Постійну адресу збережено") { bridge.setPublicUrl(url) }
    }
}

@Composable
private fun AgentCard(
    a: AiAgent,
    onEnabled: (Boolean) -> Unit,
    onShtab: (Boolean) -> Unit,
    onCopy: () -> Unit,
    onApproval: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onNewToken: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp),
    ) {
        Column(Modifier.padding(14.dp, 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.name, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = authorColor(a.author))
                    Text("у Штабі: ${a.author}", fontSize = 12.sp, color = Muted)
                }
                Switch(a.enabled, onEnabled, colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = Ink))
            }
            if (a.expires.isNotBlank()) Text(expiryText(a.expires), color = Warn, fontSize = 12.sp)
            if (!a.enabled) Text("Вимкнено: посилання зараз не працює.", fontSize = 12.sp, color = Warn)
            Text(
                "Читає: " + (a.read.map(::shortDir).joinToString(", ").ifBlank { "нічого" }),
                fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                "Пише: " + (a.write.map(::shortDir).joinToString(", ").ifBlank { "нічого (лише читання)" }),
                fontSize = 13.sp, color = if (a.write.isEmpty()) Muted else Color.Unspecified,
            )
            Row(
                Modifier.fillMaxWidth().clickable { onShtab(!a.shtab) }.padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Задачі й «Розмова» Штабу", fontSize = 13.sp, modifier = Modifier.weight(1f))
                Switch(a.shtab, onShtab, colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = Ink))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Підтверджувати перезапис, переміщення, кошик і нові задачі",
                    fontSize = 13.sp, modifier = Modifier.weight(1f))
                Switch(a.approval, onApproval)
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = onCopy, enabled = a.url.isNotBlank()) { Text("Копіювати посилання") }
                TextButton(onClick = onEdit) { Text("Папки") }
                TextButton(onClick = onNewToken) { Text("Новий ключ") }
                TextButton(onClick = onDelete) { Text("Видалити", color = Color(0xFFF07070)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddAgentDialog(onDismiss: () -> Unit, onAdd: (String, String, List<String>, List<String>, Boolean, Int) -> Unit) {
    var hours by remember { mutableStateOf(0) }
    var preset by remember { mutableStateOf(PRESETS[1]) }
    var name by remember { mutableStateOf(PRESETS[1].name) }
    var author by remember { mutableStateOf(PRESETS[1].author) }
    var read by remember { mutableStateOf("$AI_DIR/${PRESETS[1].name}") }
    var write by remember { mutableStateOf("") }
    var shtab by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panel,
        title = { Text("Новий доступ") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FlowRow {
                    PRESETS.forEach { p ->
                        FilterChip(preset == p, {
                            preset = p; name = p.name; author = p.author
                            read = if (p.name.isBlank()) "" else "$AI_DIR/${p.name}"
                            write = ""; shtab = false
                        }, { Text(p.label) }, Modifier.padding(end = 6.dp))
                    }
                }
                OutlinedTextField(
                    name, {
                        val next = it.lowercase().trim()
                        if (read == "$AI_DIR/$name" || (name.isBlank() && read.isBlank())) {
                            read = if (next.isBlank()) "" else "$AI_DIR/$next"
                        }
                        name = next
                    }, label = { Text("Ім'я (латиницею)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                OutlinedTextField(
                    author, { author = it }, label = { Text("Як підписується у Штабі") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                OutlinedTextField(
                    read, { read = it }, label = { Text("Може читати (папка на рядок)") }, minLines = 2,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                OutlinedTextField(
                    write, { write = it }, label = { Text("Може писати (порожньо = лише читання)") }, minLines = 1,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Text("Задачі й «Розмова» Штабу", modifier = Modifier.weight(1f))
                    Switch(shtab, { shtab = it }, colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = Ink))
                }
                Text("Термін доступу", color = Gold)
                FlowRow {
                    listOf(0 to "Назавжди", 1 to "1 год", 24 to "24 год", 168 to "7 днів").forEach { (h, label) ->
                        FilterChip(hours == h, { hours = h }, { Text(label) }, Modifier.padding(end = 6.dp))
                    }
                }
                Text(
                    "Усе, що ШІ прочитає, потрапляє на сервери його компанії. Почни з окремої папки — розширити можна будь-коли. " +
                        "Папки всередині Download/AI, яких ще немає, міст створить сам.",
                    fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = { onAdd(name, author.ifBlank { name }, splitDirs(read), splitDirs(write), shtab, hours) },
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
            ) { Text("Додати") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Скасувати") } },
    )
}

@Composable
private fun FoldersDialog(a: AiAgent, onDismiss: () -> Unit, onSave: (List<String>, List<String>) -> Unit) {
    // Папки для запису міст і так відкриває на читання — показуємо їх лише в «пише»
    var read by remember { mutableStateOf(a.read.filter { it !in a.write }.joinToString("\n")) }
    var write by remember { mutableStateOf(a.write.joinToString("\n")) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panel,
        title = { Text("Папки: ${a.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(read, { read = it }, label = { Text("Лише читає (папка на рядок)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    write, { write = it }, label = { Text("Читає й пише") }, minLines = 2,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Text(
                    "Приклади: ~/pocket-agi, $AI_DIR. Уся пам'ять телефона (/storage/emulated/0) — це фото й документи, її краще не відкривати.",
                    fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(splitDirs(read), splitDirs(write)) },
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
            ) { Text("Зберегти") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Скасувати") } },
    )
}

@Composable
private fun ApprovalDialog(bridge: Bridge, close: () -> Unit) {
    var rows by remember { mutableStateOf<List<org.json.JSONObject>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun reload(id: String? = null, yes: Boolean = false) {
        if (busy) return
        busy = true
        scope.launch {
            error = null
            try {
                if (id != null) bridge.decide(id, yes)
                rows = bridge.approvals()
            } catch (e: Exception) {
                rows = emptyList()
                error = e.message ?: "Не вдалося отримати відповідь"
            } finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { reload() }
    AlertDialog(
        onDismissRequest = close, title = { Text("Підтвердження") },
        text = {
            Column {
                if (busy) LinearProgressIndicator()
                error?.let { Text(it, color = Warn) }
                if (!busy && error == null && rows.isEmpty()) Text("Запитів немає")
                LazyColumn(Modifier.heightIn(max = 440.dp)) {
                    items(rows, key = { it.getString("id") }) { row ->
                        val id = row.getString("id")
                        Text(row.getString("agent") + " · " + row.getString("tool"), color = Gold)
                        Text(row.getString("root"), fontSize = 12.sp)
                        Text(approvalArgs(row.getJSONObject("arguments")), fontSize = 13.sp)
                        Row {
                            TextButton({ reload(id, false) }, enabled = !busy) { Text("Відхилити") }
                            Button({ reload(id, true) }, enabled = !busy) { Text("Схвалити") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Закрити") } },
        dismissButton = { TextButton({ reload() }, enabled = !busy) { Text("Оновити") } },
    )
}

@Composable
private fun LogDialog(bridge: Bridge, onDismiss: () -> Unit) {
    var lines by remember { mutableStateOf<List<String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { error = try { lines = bridge.log(); null } catch (e: Exception) { e.message } }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panel,
        title = { Text("Журнал дій ШІ") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                error?.let { Text(it, color = Color(0xFFF07070)) }
                when {
                    lines == null && error == null -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
                    lines?.isEmpty() == true -> Text("Поки жодної дії.", color = Muted)
                }
                lines?.forEach { l ->
                    val bad = "→ ERROR" in l
                    Text(
                        l.removePrefix("- ").replace("**", ""), fontFamily = FontFamily.Monospace, fontSize = 10.sp,
                        lineHeight = 13.sp, color = if (bad) Warn else Color.Unspecified, modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрити") } },
    )
}

@Composable
private fun PublicUrlDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var url by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Panel,
        title = { Text("Постійна адреса") },
        text = {
            Column {
                Text(
                    "Якщо є постійний тунель (наприклад, безкоштовна адреса ngrok), впиши її — посилання ШІ не мінятимуться. " +
                        "Порожньо = брати тимчасову адресу з тунелю Cloudflare.",
                    fontSize = 13.sp, color = Muted,
                )
                OutlinedTextField(
                    url, { url = it.trim() }, label = { Text("https://…") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(url) }, colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink)) {
                Text("Зберегти")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Скасувати") } },
    )
}

@Composable
private fun BridgePairing(bridge: Bridge, snack: SnackbarHostState, done: () -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Header("Доступи", "Хто з ШІ що бачить на цьому телефоні")
        Column(Modifier.padding(16.dp)) {
            Text("Підключи міст", color = Gold, fontWeight = FontWeight.Bold)
            Text(
                "1. Запусти міст у Termux:  ~/start_mcp.sh\n2. В іншій сесії Termux:  python ~/pocket_mcp.py pair\n3. Введи показаний код нижче.\n\n" +
                    "Цей код дає керувати доступами лише з цього телефона. ШІ його не бачать.",
                fontSize = 13.sp, color = Muted, modifier = Modifier.padding(vertical = 8.dp),
            )
            OutlinedTextField(
                code, { code = it.uppercase() }, label = { Text("Код моста") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                enabled = code.isNotBlank() && !checking,
                onClick = {
                    bridge.code = code
                    checking = true
                    scope.launch {
                        try {
                            val s = bridge.status()
                            snack.showSnackbar("Міст v${s.version} підключено")
                            done()
                        } catch (e: Exception) {
                            bridge.code = ""
                            snack.showSnackbar(e.message ?: "Помилка")
                        }
                        checking = false
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
            ) { Text(if (checking) "Перевіряю…" else "Підключити") }
        }
    }
}

/** Коротко для вікна підтверджень: шляхи й назви повністю, вміст файлу — лише розміром і початком. */
fun approvalArgs(args: org.json.JSONObject): String = args.keys().asSequence().joinToString("\n") { k ->
    val v = args.opt(k)?.toString() ?: ""
    when {
        k == "content" && v.length > 300 -> "$k: ${v.length} символів — «${v.take(300)}…»"
        v.length > 500 -> "$k: ${v.take(500)}…"
        else -> "$k: $v"
    }
}

fun expiryText(expires: String): String = runCatching {
    val end = java.time.OffsetDateTime.parse(expires)
    val local = end.atZoneSameInstant(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))
    if (end.toInstant().isBefore(java.time.Instant.now())) "Термін минув $local — посилання не працює" else "Доступ до $local"
}.getOrDefault("Доступ до $expires")
