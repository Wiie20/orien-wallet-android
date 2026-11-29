package id.wiie.orienwallet

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Minimal QR scanner for the Send screen's recipient address, built on
 * Camera2 + the ZXing core the app already carries for QR generation —
 * no new libraries. The camera is only ever opened from this screen,
 * which the user reaches by tapping "Scan QR" (and granting the CAMERA
 * permission at that point). Frames are decoded in memory and dropped;
 * nothing is recorded or stored. The first decoded text is returned to
 * the caller as the "text" extra.
 */
class ScanActivity : Activity() {

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private val decoding = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val qrReader = QRCodeReader()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // §24: the scanner's chrome follows the app's theme —
        // the same plain-prefs choice MainActivity reads (the
        // camera preview itself is the camera's, not a colour).
        val theme = Themes.byId(
            getSharedPreferences("cache", Context.MODE_PRIVATE)
                .getString(Themes.PREF_KEY, null)
        )
        // §27: the scanner's two strings follow the app's language —
        // the same plain-prefs choice MainActivity reads.
        Strings.current = Strings.byId(
            getSharedPreferences("cache", Context.MODE_PRIVATE)
                .getString(Strings.PREF_KEY, null)
        )
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bgMid)
            setPadding(40, 40, 40, 40)
        }
        column.addView(TextView(this).apply {
            text = Strings.t("scan_hint")
            textSize = 18f
            setTextColor(theme.primary)
            setPadding(0, 0, 0, 24)
        })
        val preview = TextureView(this)
        column.addView(preview, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val cancel = TextView(this).apply {
            text = Strings.t("cancel")
            textSize = 18f
            setTextColor(theme.accent)
            setPadding(0, 32, 0, 0)
            setOnClickListener { finish() }
        }
        column.addView(cancel)
        setContentView(column)

        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                openCamera(surface, width, height)
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
    }

    private fun openCamera(texture: SurfaceTexture, width: Int, height: Int) {
        cameraThread = HandlerThread("orien-scan").apply { start() }
        cameraHandler = Handler(cameraThread!!.looper)
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        try {
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull() ?: return
            reader = ImageReader.newInstance(1280, 720, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ onFrame(it) }, cameraHandler)
            }
            texture.setDefaultBufferSize(1280, 720)
            val previewSurface = Surface(texture)
            @Suppress("MissingPermission") // checked by the caller before starting this screen
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    val surfaces = listOf(previewSurface, reader!!.surface)
                    device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            session = s
                            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(previewSurface)
                                addTarget(reader!!.surface)
                            }
                            s.setRepeatingRequest(request.build(), null, cameraHandler)
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) { finish() }
                    }, cameraHandler)
                }
                override fun onDisconnected(device: CameraDevice) { device.close() }
                override fun onError(device: CameraDevice, error: Int) { device.close(); finish() }
            }, cameraHandler)
        } catch (_: Exception) {
            finish()
        }
    }

    private fun onFrame(imageReader: ImageReader) {
        val image = imageReader.acquireLatestImage() ?: return
        try {
            if (finished.get() || !decoding.compareAndSet(false, true)) return
            val plane = image.planes[0]
            val buffer = plane.buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val rowStride = plane.rowStride
            val width = image.width
            val height = image.height
            // PlanarYUVLuminanceSource wants tightly packed rows; copy
            // row by row when the plane is strided.
            val packed = if (rowStride == width) {
                bytes
            } else {
                val out = ByteArray(width * height)
                for (row in 0 until height) {
                    System.arraycopy(bytes, row * rowStride, out, row * width, width)
                }
                out
            }
            val source = PlanarYUVLuminanceSource(packed, width, height, 0, 0, width, height, false)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val text = try {
                qrReader.decode(bitmap).text
            } catch (_: Exception) {
                null
            } finally {
                decoding.set(false)
            }
            if (text != null && finished.compareAndSet(false, true)) {
                setResult(RESULT_OK, Intent().putExtra("text", text))
                runOnUiThread { finish() }
            }
        } catch (_: Exception) {
            decoding.set(false)
        } finally {
            image.close()
        }
    }

    override fun onDestroy() {
        try { session?.close() } catch (_: Exception) {}
        try { cameraDevice?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        cameraThread?.quitSafely()
        super.onDestroy()
    }
}
