package app.kadr

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream

class LocalFiles(private val resolver: ContentResolver) {
    fun read(uri:Uri, video:Boolean):Clip {
        require(uri.scheme=="content" && resolver.getType(uri)?.startsWith(if(video) "video/" else "image/")==true) {
            if(video) "Оберіть відеофайл" else "Оберіть зображення"
        }
        var name = if(video) "Відео" else "Обкладинка"
        var length = -1L
        var changed = 0L
        resolver.query(uri,null,null,null,null)?.use { c ->
            if(c.moveToFirst()) {
                fun column(key:String) = c.getColumnIndex(key).takeIf { it>=0 && !c.isNull(it) }
                column(OpenableColumns.DISPLAY_NAME)?.let { name = c.getString(it).take(250) }
                column(OpenableColumns.SIZE)?.let { length = c.getLong(it) }
                column(DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.let { changed = c.getLong(it) }
            }
        }
        resolver.openFileDescriptor(uri,"r")?.use { if(length<0) length = it.statSize }
            ?: error("Не вдалося прочитати файл")
        require(length!=0L) { "Файл порожній" }
        return Clip(uri.toString(),name,length,changed)
    }

    fun choose(uri:Uri, video:Boolean):Clip {
        val clip = read(uri,video)
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // An explicit replacement is a new revision even when the provider
        // reports the same URI, size and timestamp.
        return clip.copy(selection=java.util.UUID.randomUUID().toString())
    }

    fun verify(e:Episode) {
        for ((clip,video) in listOf(e.cover to false,e.video to true)) {
            val current = runCatching { read(Uri.parse(clip.uri),video) }.getOrNull()
            check(current!=null && current==clip.copy(selection="")) {
                "Файл «${clip.name}» змінено або він недоступний. Виберіть його заново й повторіть перевірку"
            }
        }
    }

    fun releaseUnused(keep:Set<String>) {
        // Only this app's read grants, never the originals in the user's storage.
        runCatching {
            resolver.persistedUriPermissions.filter { it.isReadPermission && it.uri.toString() !in keep }.forEach {
                runCatching { resolver.releasePersistableUriPermission(it.uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
    }

    fun preview(uri:String, target:Int):Bitmap? = runCatching {
        val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        fun decode() = resolver.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it,null,options) }
        decode()
        if(options.outWidth<=0 || options.outHeight<=0) return@runCatching null
        var sample=1
        while(maxOf(options.outWidth,options.outHeight)/sample>target) sample*=2
        options.inJustDecodeBounds=false
        options.inSampleSize=sample
        decode()
    }.getOrNull()

    fun writeBackup(uri:Uri, text:String) {
        val bytes=text.toByteArray(Charsets.UTF_8)
        require(bytes.size<=MAX_BACKUP) { "Архів більший за 16 МБ" }
        resolver.openOutputStream(uri,"wt")?.use { it.write(bytes) } ?: error("Не вдалося записати копію")
    }
    fun readBackup(uri:Uri): String {
        val result=ByteArrayOutputStream()
        val block=ByteArray(8192)
        resolver.openInputStream(uri)?.use { stream ->
            while(true) {
                val n=stream.read(block)
                if (n<0) break
                require(result.size()+n<=MAX_BACKUP) { "Архів більший за 16 МБ" }
                result.write(block,0,n)
            }
        } ?: error("Не вдалося прочитати копію")
        return result.toString("UTF-8")
    }
    companion object { const val MAX_BACKUP = 16*1024*1024 }
}
