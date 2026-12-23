package org.olliefms.cab.ui

import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors

/** The camera, calling [found] on the main thread with each QR code it reads. */
@Composable
fun Scanner(modifier: Modifier, found: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val tell by rememberUpdatedState(found)
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    DisposableEffect(owner) {
        val worker = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val coming = ProcessCameraProvider.getInstance(context)
        var closed = false
        var camera: ProcessCameraProvider? = null
        coming.addListener({
            if (closed) return@addListener
            try {
                val provider = coming.get().also { camera = it }
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val reading = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                reading.setAnalyzer(worker) { image -> image.use(::read)?.let { text -> main.execute { if (!closed) tell(text) } } }
                // A tablet in its mount may be able to use only the camera that faces the driver.
                val facing = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).firstOrNull(provider::hasCamera)
                if (facing != null) provider.bindToLifecycle(owner, facing, preview, reading)
            } catch (e: Exception) {
                // The code can still be typed.
                Log.w("Cab", "The camera cannot start", e)
            }
        }, main)
        onDispose {
            closed = true
            camera?.unbindAll()
            worker.shutdown()
        }
    }
    AndroidView({ view }, modifier)
}

private fun read(image: ImageProxy): String? {
    val plane = image.planes[0]
    val bytes = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
    return readCode(bytes, plane.rowStride, image.width, image.height)
}

/** Reads a QR code out of an image's brightness plane. The last row may be shorter than [stride]. */
internal fun readCode(bytes: ByteArray, stride: Int, width: Int, height: Int): String? {
    val whole = if (bytes.size >= stride * height) bytes else bytes.copyOf(stride * height)
    val source = PlanarYUVLuminanceSource(whole, stride, height, 0, 0, width, height, false)
    return try {
        QRCodeReader().decode(
            BinaryBitmap(HybridBinarizer(source)),
            mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)),
        ).text
    } catch (_: ReaderException) {
        null
    }
}
