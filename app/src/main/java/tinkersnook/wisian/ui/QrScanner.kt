package tinkersnook.wisian.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import android.util.Size
import android.view.MotionEvent
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors

private fun Context.activity(): ComponentActivity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is ComponentActivity) return c; c = c.baseContext }
    return null
}

/** The back camera with a QR code reader: [onCode] gets the text of each code seen. Needs the camera permission already granted. */
@Composable
fun QrScanner(modifier: Modifier = Modifier, onCode: (String) -> Unit) {
    val latest = rememberUpdatedState(onCode)
    val executor = Executors.newSingleThreadExecutor()
    var provider: ProcessCameraProvider? = null
    DisposableEffect(Unit) { onDispose { provider?.unbindAll(); executor.shutdown() } }
    AndroidView(modifier = modifier, factory = { c ->
        PreviewView(c).also { view ->
            val owner = c.activity() ?: return@also
            val future = ProcessCameraProvider.getInstance(c)
            future.addListener({
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                // A dense code shown on another phone's screen needs more than the default 640x480 frame to read reliably.
                val selector = ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build()
                val analysis = ImageAnalysis.Builder().setResolutionSelector(selector).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                val reader = QRCodeReader()
                val hints = mapOf(DecodeHintType.TRY_HARDER to true)
                analysis.setAnalyzer(executor) { image: ImageProxy ->
                    try {
                        val plane = image.planes[0]
                        val bytes = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
                        val source = PlanarYUVLuminanceSource(bytes, plane.rowStride, image.height, 0, 0, image.width, image.height, false)
                        val text = try {
                            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
                        } catch (e: NotFoundException) {
                            // A light code on a dark background reads only when inverted.
                            reader.reset()
                            reader.decode(BinaryBitmap(HybridBinarizer(source.invert())), hints).text
                        }
                        ContextCompat.getMainExecutor(c).execute { latest.value(text) }
                    } catch (e: NotFoundException) {
                        // no code in this frame
                    } catch (e: Exception) {
                        // an unreadable frame is skipped
                    } finally {
                        reader.reset()
                        image.close()
                    }
                }
                p.unbindAll()
                val camera = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                // Tapping the picture focuses there.
                view.setOnTouchListener { v, e ->
                    if (e.action == MotionEvent.ACTION_UP) {
                        val point = view.meteringPointFactory.createPoint(e.x, e.y)
                        runCatching { camera.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build()) }
                        v.performClick()
                    }
                    true
                }
            }, ContextCompat.getMainExecutor(c))
        }
    })
}
