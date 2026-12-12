package com.vrtime.mobile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val device = AndroidDevice(this)
        setContent { VRTime(device) }
    }
}

private class AndroidDevice(private val activity: MainActivity) : Device {
    override val allowLoopback = BuildConfig.DEBUG

    override suspend fun send(url: String, method: String, token: String, body: String): Reply =
        withContext(Dispatchers.IO) {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.apply {
                    requestMethod = method
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    useCaches = false
                    if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
                    if (body.isNotEmpty()) {
                        setRequestProperty("Content-Type", "application/json")
                        doOutput = true
                        outputStream.use { it.write(body.encodeToByteArray()) }
                    }
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                Reply(code, stream?.use { it.readBytes() } ?: byteArrayOf())
            } finally {
                connection.disconnect()
            }
        }

    override fun copyLink(link: String) {
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("VRTime", link))
    }

    override fun decodeQr(bytes: ByteArray) =
        requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).asImageBitmap()

    override suspend fun shareCard(image: ImageBitmap) {
        val file = withContext(Dispatchers.IO) {
            val cards = File(activity.cacheDir, "cards").apply { mkdirs() }
            val cutoff = System.currentTimeMillis() - 24 * 3600_000
            cards.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
            val file = File.createTempFile("VRTime-", ".png", cards)
            file.outputStream().use { check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)) }
            file
        }
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".cards", file)
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("VRTime", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(share, "分享我的 VR 时光"))
    }

    private val prefs = activity.getSharedPreferences("private_session", 0)
    private val key: SecretKey get() {
        val name = "vrtimeMobile"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(name, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    override fun readSession(): String {
        val encrypted = prefs.getString("session", null) ?: return ""
        val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }

    override fun storeSession(value: String): Boolean = runCatching {
        if (value.isEmpty()) return prefs.edit().clear().commit()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val bytes = cipher.iv + cipher.doFinal(value.encodeToByteArray())
        prefs.edit().putString("session", Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()
    }.getOrDefault(false)
}
