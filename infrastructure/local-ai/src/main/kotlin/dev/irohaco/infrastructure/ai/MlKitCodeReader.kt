package dev.irohaco.infrastructure.ai

import android.graphics.BitmapFactory
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import dev.irohaco.core.contracts.CodeReader
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** ML Kit's bundled barcode scanner, which reads QR codes and the common barcodes. The model ships inside the app. */
class MlKitCodeReader : CodeReader {
    private val client by lazy { BarcodeScanning.getClient() }

    override suspend fun read(image: ByteArray): List<String> {
        val bitmap = BitmapFactory.decodeByteArray(image, 0, image.size) ?: throw IOException("Not an image")
        try {
            return suspendCancellableCoroutine { continuation ->
                client.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { codes -> continuation.resume(codes.mapNotNull { it.rawValue?.takeIf(String::isNotBlank) }) }
                    .addOnFailureListener { continuation.resumeWithException(it) }
            }
        } finally {
            bitmap.recycle()
        }
    }
}
