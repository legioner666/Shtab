package app.shtab

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(live: Live, ui: Ui, done: () -> Unit) {
    val ctx = LocalContext.current
    val hub = live.hub
    var code by remember { mutableStateOf(hub.token) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Header("Налаштування", "Штаб ${appVersion()}")
        Column(Modifier.padding(16.dp)) {
            Text("Спарювання з Pocket AGI", color = Gold, fontWeight = FontWeight.Bold)
            Text(
                "1. У Termux виконай:  agi hub-pair\n2. Введи показаний код нижче.\n\n" +
                    "Код дає доступ лише цьому додатку на цьому телефоні. Ключ Notion лишається в Termux.",
                fontSize = 13.sp, color = Muted, modifier = Modifier.padding(vertical = 8.dp),
            )
            OutlinedTextField(
                code, { code = it.uppercase() }, label = { Text("Код спарювання") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let { ErrorBox(it) }
            Button(
                enabled = code.isNotBlank() && !checking,
                onClick = {
                    val before = hub.token
                    hub.token = code
                    checking = true
                    ui.scope.launch {
                        var notion = false
                        error = trouble { notion = hub.ping() }
                        checking = false
                        if (error == null) {
                            live.refresh()
                            ui.say(if (notion) "З'єднано з Pocket AGI і Notion" else "З'єднано. Notion ще не налаштовано: agi notion-setup")
                            done()
                        } else if (before.isNotBlank()) hub.token = before   // невдалий код не ламає робоче спарювання
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp), colors = goldButton(),
            ) { Text(if (checking) "Перевіряю…" else "Зберегти й перевірити") }

            Text("Сповіщення", color = Gold, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 24.dp))
            Text(
                "Рішення, повідомлення, готові задачі й безпека — окремі категорії: зайве можна вимкнути. " +
                    "Щоб рішення приходили одразу, а не раз на 15 хвилин, дозволь «Штабу» автозапуск.",
                fontSize = 13.sp, color = Muted, modifier = Modifier.padding(vertical = 6.dp),
            )
            Row {
                OutlinedButton({ runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                } }) { Text("Категорії") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton({ runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
                } }) { Text("Автозапуск") }
            }

            Text("Як це працює", color = Gold, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 24.dp))
            Text(
                "• «Від мене» — усе, що чекає твого рішення: питання ШІ, плани Pocket AGI, дозволи на захищені дії, задачі «Потрібен власник».\n" +
                    "• Задачі зберігаються в Notion («Завдання ШІ»). Записи в задачі лише додаються, нічиї слова не затираються.\n" +
                    "• Pocket AGI бере свої задачі сам і чекає, доки ти підтвердиш план.\n" +
                    "• Claude і GPT беруть свої задачі, коли ти відкриваєш їхні чати або за розкладом, і можуть передавати роботу одне одному.\n" +
                    "• «Розмова» — спільний чат у Notion; дошка й особисті чати — лише на телефоні.\n" +
                    "• «Доступи» — які ШІ бачать телефон через міст, які папки, екран, і журнал їхніх дій.\n" +
                    "• Додаток працює лише з цим телефоном (127.0.0.1), сам в інтернет нічого не надсилає.",
                fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}
