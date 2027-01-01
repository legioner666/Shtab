package app.shtab

import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import java.io.File

/** Копії відкритих файлів живуть добу: інакше кеш ріс би з кожним переглядом. */
fun sweep(dir: File, now: Long = System.currentTimeMillis()) {
    dir.listFiles()?.forEach { if (now - it.lastModified() > 24 * 3600_000L) it.deleteRecursively() }
}

@Composable
fun FilesScreen(hub: Hub, ui: Ui) {
    val ctx = LocalContext.current
    var dir by rememberSaveable { mutableStateOf("") }
    var folder by remember { mutableStateOf<HubFolder?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableIntStateOf(0) }
    val path = { name: String -> if (dir.isEmpty()) name else "$dir/$name" }
    BackHandler(enabled = dir.isNotEmpty()) { dir = dir.substringBeforeLast('/', "") }
    LaunchedEffect(dir, again) { busy = "Читаю папку…"; error = trouble { folder = hub.files(dir) }; busy = null }
    LaunchedEffect(Unit) { sweep(File(ctx.cacheDir, "shared")) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) ui.scope.launch {
            busy = "Передаю файл…"
            val why = trouble {
                var name = "file"
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0 && c.moveToFirst()) name = c.getString(i).replace('/', '_').trimStart('.').ifBlank { "file" }
                }
                ui.say("Передано: " + hub.upload(ctx, uri, name, dir))
            }
            busy = null; again++
            why?.let(ui::say)
        }
    }
    fun send(f: HubFile, action: String) { ui.scope.launch {
        busy = "Відкриваю ${f.name}…"
        val why = trouble {
            val file = hub.download(path(f.name), File(ctx.cacheDir, "shared/${f.name}"))
            val uri = FileProvider.getUriForFile(ctx, "app.shtab.files", file)
            val type = ctx.contentResolver.getType(uri) ?: "*/*"
            val intent = if (action == Intent.ACTION_SEND)
                Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            else Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(intent, f.name))
        }
        busy = null
        why?.let(ui::say)
    } }

    Column(Modifier.fillMaxSize()) {
        Header("Файли", "Робоча папка ШІ на цьому телефоні") {
            IconButton(onClick = { again++ }) { Icon(Icons.Filled.Refresh, "Оновити", tint = Gold) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ dir = "" }) { Text("Download/AI", color = if (dir.isEmpty()) Bright else Gold) }
            val parts = dir.split('/').filter { it.isNotEmpty() }
            parts.forEachIndexed { i, name ->
                Text("›", color = Muted)
                TextButton({ dir = parts.take(i + 1).joinToString("/") }) { Text(name, color = if (i == parts.lastIndex) Bright else Gold) }
            }
        }
        busy?.let { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold); Text(it, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(16.dp, 4.dp)) }
        error?.let { ErrorBox(it) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val now = folder?.takeIf { it.dir == dir }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 88.dp)) {
                items(now?.dirs.orEmpty(), key = { "d/$it" }) { d ->
                    Row(Modifier.fillMaxWidth().clickable { dir = path(d) }.padding(6.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Pics.folder, null, tint = Gold)
                        Spacer(Modifier.width(14.dp))
                        Text(if (d == "_trash") "Кошик" else d, fontWeight = FontWeight.SemiBold)
                    }
                }
                items(now?.files.orEmpty(), key = { "f/" + it.name }) { f ->
                    Row(Modifier.fillMaxWidth().clickable { send(f, Intent.ACTION_VIEW) }.padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Pics.file, null, tint = Muted)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${human(f.size)} · ${date(f.mtime)}", fontSize = 12.sp, color = Muted)
                        }
                        IconButton(onClick = { send(f, Intent.ACTION_SEND) }) { Icon(Icons.Filled.Share, "Поділитися", tint = Gold) }
                    }
                }
                if (now != null && now.dirs.isEmpty() && now.files.isEmpty()) item { Text("Папка порожня.", color = Muted, modifier = Modifier.padding(8.dp)) }
                if ((now?.more ?: 0) > 0) item { Text("Показано 500 найновіших, ще ${now!!.more} у цій папці.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(8.dp)) }
            }
            ExtendedFloatingActionButton(
                onClick = { picker.launch("*/*") }, containerColor = Gold, contentColor = Ink,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                icon = { Icon(Icons.Filled.Add, "Додати файл сюди") }, text = { Text("Додати сюди") },
            )
        }
    }
}
