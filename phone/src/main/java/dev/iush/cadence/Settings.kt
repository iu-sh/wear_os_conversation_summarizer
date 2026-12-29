package dev.iush.cadence

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Mode { MANUAL, GEMINI, GEMMA }

object Settings {
    private const val ALIAS = "cadence.gemini"
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun mode(context: Context) = Mode.valueOf(prefs(context).getString("mode", null) ?: Mode.MANUAL.name)
    fun setMode(context: Context, mode: Mode) {
        val editor = prefs(context).edit().putString("mode", mode.name)
        if (mode == Mode.GEMINI) editor.putLong("cloudSince", System.currentTimeMillis())
        check(editor.commit()) { "Can't save settings." }
    }
    fun allowAutomaticCloud(context: Context, started: Long): Boolean =
        mode(context) == Mode.GEMINI && started >= prefs(context).getLong("cloudSince", Long.MAX_VALUE)
    fun hasKey(context: Context) = prefs(context).contains("api")

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    @Synchronized fun saveKey(context: Context, key: String) {
        val edit = prefs(context).edit()
        if (key.isBlank()) {
            edit.remove("api")
            if (mode(context) == Mode.GEMINI) edit.putString("mode", Mode.MANUAL.name)
        } else {
            require(key.trim().all { it.code in 33..126 }) { "Check the key for spaces or invalid characters." }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secret())
            val data = cipher.iv + cipher.doFinal(key.trim().toByteArray())
            edit.putString("api", Base64.encodeToString(data, Base64.NO_WRAP))
        }
        check(edit.commit()) { "Couldn't save the API key." }
    }

    @Synchronized internal fun key(context: Context): String = try {
        val bytes = Base64.decode(requireNotNull(prefs(context).getString("api", null)), Base64.NO_WRAP)
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 0, 12))
            String(doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
        }
    } catch (_: Exception) {
        throw ProcessingError("Enter your Gemini API key in Settings and try again.")
    }

    fun model(context: Context) = File(context.noBackupFilesDir, "gemma.litertlm")
    private val modelLock = Any()
    fun importModel(context: Context, uri: Uri) = synchronized(modelLock) {
        val target = model(context)
        val tmp = File(target.parentFile, "model.import")
        try {
            val input = context.contentResolver.openInputStream(uri) ?: error("Could not open the model.")
            input.use { source ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = source.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (tmp.length() > 8L * 1024 * 1024 * 1024) error("Model exceeds 8 GiB.")
                    }
                    out.fd.sync()
                }
            }
            val header = ByteArray(8)
            DataInputStream(tmp.inputStream()).use { it.readFully(header) }
            check(tmp.length() > 100_000_000L && String(header) == "LITERTLM") {
                "Choose an audio-capable Gemma .litertlm file, not a ZIP or download page."
            }
            check(tmp.renameTo(target)) { "Not enough space to install the model." }
        } finally { tmp.delete() }
    }
    fun removeModel(context: Context) = synchronized(modelLock) {
        val file = model(context)
        check(!file.exists() || file.delete()) { "Couldn't remove this model." }
        if (mode(context) == Mode.GEMMA) setMode(context, Mode.MANUAL)
    }
}
