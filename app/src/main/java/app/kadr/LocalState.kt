package app.kadr

import android.app.Application
import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Pairing(val code:String,val legacy:Boolean)
class PairVault(context:Context,private val testKey:SecretKey?=null, name:String="hub-v2") {
    private val prefs=context.getSharedPreferences(name,Context.MODE_PRIVATE)
    private val alias="app.kadr.hub.v2"
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
    private fun key(create:Boolean):SecretKey {
        testKey?.let { return it }
        (store().getKey(alias,null) as? SecretKey)?.let {return it}
        check(create) { "Введіть код спарювання повторно" }
        val gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setKeySize(256)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }
    fun save(pair:Pairing) {
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE,key(true))
        val data=c.iv+c.doFinal(((if(pair.legacy) "1" else "2")+pair.code).toByteArray())
        check(prefs.edit().putString("value",Base64.encodeToString(data,Base64.NO_WRAP)).commit()) { "Не вдалося зберегти спарювання" }
    }
    fun load():Pairing? {
        val value=prefs.getString("value",null) ?: return null
        val b=Base64.decode(value,Base64.NO_WRAP)
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,b.copyOfRange(0,12)))
        val text=c.doFinal(b.copyOfRange(12,b.size)).toString(Charsets.UTF_8)
        return Pairing(text.drop(1),text.startsWith("1"))
    }
    fun clear() {
        val ok=prefs.edit().clear().commit()
        if(testKey==null) store().deleteEntry(alias)
        check(ok) { "Не вдалося очистити спарювання" }
    }
}

object Diagnostics {
    private fun log(c:Context)=File(c.filesDir,"crash-history.txt")
    // Exception messages, request bodies, URIs and user text are deliberately excluded.
    @Synchronized fun capture(c:Context,t:Throwable) {
        // Справжня причина часто загорнута в іншу помилку; місця в нашому коді — насамперед, без них — де впала система.
        val root=generateSequence(t) { it.cause }.take(10).last()
        val frames=root.stackTrace.asList()+t.stackTrace
        val point=frames.filter { it.className.startsWith("app.kadr.")||it.className.startsWith("app.shtab.") }.ifEmpty { frames }.distinct().take(8)
            .joinToString(" > ") { "${it.className}.${it.methodName}(${it.lineNumber})" }
        val f=log(c)
        val lines=if(f.exists()) f.readLines().takeLast(19) else emptyList()
        f.writeText((lines+"${java.time.Instant.now()} · ${root.javaClass.name} · $point").joinToString("\n"))
    }
    fun last(c:Context):String?=runCatching { log(c).readLines().last { it.isNotBlank() } }.getOrNull()
    fun report(c:Context):String {
        val f=log(c)
        return "Кадр 0.3.0 · Android API ${android.os.Build.VERSION.SDK_INT}\n"+
            if(f.exists()) f.readText() else "Локальних збоїв не зафіксовано"
    }
    fun export(c:Context,u:Uri) {
        c.contentResolver.openOutputStream(u,"wt")?.use { it.write(report(c).toByteArray()) }
            ?: error("Не вдалося записати діагностику")
    }
}
class KadrApp:Application() {
    override fun onCreate() {
        super.onCreate()
        val previous=Thread.getDefaultUncaughtExceptionHandler() ?: return
        Thread.setDefaultUncaughtExceptionHandler { thread,err ->
            try { runCatching { Diagnostics.capture(this,err) } }
            finally { previous.uncaughtException(thread,err) }
        }
    }
}
