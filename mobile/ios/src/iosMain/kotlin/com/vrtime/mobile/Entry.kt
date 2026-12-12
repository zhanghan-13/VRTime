package com.vrtime.mobile

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import platform.UIKit.UIViewController
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64

// Swift owns the native keychain and URLSession. Avoid exporting UI and model types.
interface MobileHost {
    fun request(url: String, method: String, token: String, body: String, callback: NetworkCallback)
    fun readSession(): String
    fun writeSession(value: String): Boolean
    fun putLink(value: String)
    fun presentCard(png: String): Boolean
}

interface NetworkCallback {
    fun finish(status: Int, base64: String)
}

private class AppleDevice(private val host: MobileHost) : Device {
    override val allowLoopback = false

    override suspend fun send(url: String, method: String, token: String, body: String): Reply =
        suspendCancellableCoroutine { continuation ->
            host.request(url, method, token, body, object : NetworkCallback {
                override fun finish(status: Int, base64: String) {
                    if (continuation.isActive) continuation.resume(Reply(status, Base64.decode(base64)))
                }
            })
        }

    override fun decodeQr(bytes: ByteArray): ImageBitmap =
        Image.makeFromEncoded(bytes).toComposeImageBitmap()

    override suspend fun shareCard(image: ImageBitmap) {
        val encoded = Image.makeFromBitmap(image.asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)
        check(host.presentCard(Base64.encode(checkNotNull(encoded).bytes)))
    }

    override fun copyLink(link: String) = host.putLink(link)
    override fun readSession() = host.readSession()
    override fun storeSession(value: String) = host.writeSession(value)
}

fun makeController(host: MobileHost): UIViewController {
    val device = AppleDevice(host)
    return ComposeUIViewController { VRTime(device) }
}
