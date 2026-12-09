package com.echo.offlinecommunications.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.echo.offlinecommunications.core.network.QrCodeGenerator
import com.echo.offlinecommunications.ui.theme.EchoColors
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live in-app Camera2 viewfinder dialog that continuously scans YUV frames for QR codes
 * via ZXing without launching an external camera app or requiring a shutter tap.
 */
@SuppressLint("MissingPermission")
@Composable
fun LiveQrScannerDialog(
    title: String = "SCAN HOST HOTSPOT QR",
    subtitle: String = "Point camera at the host phone's QR code",
    onQrDecoded: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val latestOnQrDecoded by rememberUpdatedState(onQrDecoded)
    var cameraError by remember { mutableStateOf<String?>(null) }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val decodedOnce = remember { AtomicBoolean(false) }
    val isDisposed = remember { AtomicBoolean(false) }

    var cameraDeviceRef by remember { mutableStateOf<CameraDevice?>(null) }
    var captureSessionRef by remember { mutableStateOf<CameraCaptureSession?>(null) }
    var imageReaderRef by remember { mutableStateOf<ImageReader?>(null) }
    var previewSurfaceRef by remember { mutableStateOf<Surface?>(null) }
    var backgroundThread by remember { mutableStateOf<HandlerThread?>(null) }

    DisposableEffect(Unit) {
        val thread = HandlerThread("echo_qr_camera").apply { start() }
        backgroundThread = thread
        onDispose {
            isDisposed.set(true)
            runCatching { captureSessionRef?.close() }
            captureSessionRef = null
            runCatching { cameraDeviceRef?.close() }
            cameraDeviceRef = null
            runCatching { previewSurfaceRef?.release() }
            previewSurfaceRef = null
            runCatching { imageReaderRef?.close() }
            imageReaderRef = null
            runCatching { thread.quitSafely() }
            backgroundThread = null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EchoColors.BgSecondary,
        title = {
            Text(
                text = title,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = EchoColors.TextPrimary,
                fontSize = 14.sp
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = subtitle,
                    color = EchoColors.TextSecondary,
                    fontSize = 11.sp
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(EchoColors.BgMain)
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(
                                        surfaceTexture: SurfaceTexture,
                                        width: Int,
                                        height: Int
                                    ) {
                                        val bgHandler = backgroundThread?.looper?.let { Handler(it) }
                                            ?: return
                                        startCameraScanner(
                                            context = ctx,
                                            textureView = this@apply,
                                            surfaceTexture = surfaceTexture,
                                            viewWidth = width,
                                            viewHeight = height,
                                            bgHandler = bgHandler,
                                            mainHandler = mainHandler,
                                            decodedOnce = decodedOnce,
                                            onOpened = { cam, session, reader, surf ->
                                                if (isDisposed.get()) {
                                                    runCatching { session?.close() }
                                                    runCatching { cam.close() }
                                                    runCatching { surf.release() }
                                                    runCatching { reader.close() }
                                                } else {
                                                    cameraDeviceRef = cam
                                                    captureSessionRef = session
                                                    imageReaderRef = reader
                                                    previewSurfaceRef = surf
                                                }
                                            },
                                            onDecoded = { raw -> latestOnQrDecoded(raw) },
                                            onError = { msg -> cameraError = msg }
                                        )
                                    }

                                    override fun onSurfaceTextureSizeChanged(
                                        surfaceTexture: SurfaceTexture,
                                        width: Int,
                                        height: Int
                                    ) = Unit

                                    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean = true

                                    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit
                                }
                            }
                        }
                    )

                    // Tactical corner reticle brackets
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val inset = 28.dp.toPx()
                        val bracket = 26.dp.toPx()
                        val stroke = 3.dp.toPx()
                        val left = inset
                        val top = inset
                        val right = size.width - inset
                        val bottom = size.height - inset

                        // Top-left
                        drawLine(EchoColors.Accent, Offset(left, top), Offset(left + bracket, top), stroke)
                        drawLine(EchoColors.Accent, Offset(left, top), Offset(left, top + bracket), stroke)
                        // Top-right
                        drawLine(EchoColors.Accent, Offset(right, top), Offset(right - bracket, top), stroke)
                        drawLine(EchoColors.Accent, Offset(right, top), Offset(right, top + bracket), stroke)
                        // Bottom-left
                        drawLine(EchoColors.Accent, Offset(left, bottom), Offset(left + bracket, bottom), stroke)
                        drawLine(EchoColors.Accent, Offset(left, bottom), Offset(left, bottom - bracket), stroke)
                        // Bottom-right
                        drawLine(EchoColors.Accent, Offset(right, bottom), Offset(right - bracket, bottom), stroke)
                        drawLine(EchoColors.Accent, Offset(right, bottom), Offset(right, bottom - bracket), stroke)
                    }
                }
                if (cameraError != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = cameraError!!,
                        color = EchoColors.Warning,
                        fontSize = 11.sp
                    )
                }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("CANCEL", fontFamily = FontFamily.Monospace)
            }
        }
    )
}

@SuppressLint("MissingPermission")
private fun startCameraScanner(
    context: Context,
    textureView: TextureView,
    surfaceTexture: SurfaceTexture,
    viewWidth: Int,
    viewHeight: Int,
    bgHandler: Handler,
    mainHandler: Handler,
    decodedOnce: AtomicBoolean,
    onOpened: (CameraDevice, CameraCaptureSession?, ImageReader, Surface) -> Unit,
    onDecoded: (String) -> Unit,
    onError: (String) -> Unit
) {
    val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    if (cm == null) {
        mainHandler.post { onError("Camera service unavailable.") }
        return
    }
    val cameraId = selectScannerCameraId(cm)
    if (cameraId == null) {
        mainHandler.post { onError("No rear camera found on device.") }
        return
    }

    val chars = cm.getCameraCharacteristics(cameraId)
    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    val previewSize = chooseOptimalSize(
        map?.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
    )
    val analyzeSize = chooseOptimalSize(
        map?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
    )

    mainHandler.post {
        applyCenterCropTransform(context, textureView, viewWidth, viewHeight, previewSize, sensorOrientation)
    }

    surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
    val previewSurface = Surface(surfaceTexture)
    val reader = ImageReader.newInstance(analyzeSize.width, analyzeSize.height, ImageFormat.YUV_420_888, 2)

    var lastAnalyzeAtMs = 0L
    reader.setOnImageAvailableListener({ r ->
        val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
        try {
            if (decodedOnce.get()) return@setOnImageAvailableListener
            val now = System.currentTimeMillis()
            if (now - lastAnalyzeAtMs < 180L) return@setOnImageAvailableListener
            lastAnalyzeAtMs = now

            val yBytes = extractTightYPlane(img) ?: return@setOnImageAvailableListener
            val text = QrCodeGenerator.decodeQrFromYuv(yBytes, img.width, img.height)
            if (text != null && decodedOnce.compareAndSet(false, true)) {
                mainHandler.post { onDecoded(text) }
            }
        } finally {
            img.close()
        }
    }, bgHandler)

    val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
    val supportsContinuousAf = afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)

    runCatching {
        cm.openCamera(
            cameraId,
            object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    val outputs = listOf(previewSurface, reader.surface)
                    @Suppress("DEPRECATION")
                    camera.createCaptureSession(
                        outputs,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                runCatching {
                                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(previewSurface)
                                        addTarget(reader.surface)
                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                        if (supportsContinuousAf) {
                                            set(
                                                CaptureRequest.CONTROL_AF_MODE,
                                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                                            )
                                        }
                                    }.build()
                                    session.setRepeatingRequest(req, null, bgHandler)
                                    mainHandler.post { onOpened(camera, session, reader, previewSurface) }
                                }.onFailure { ex ->
                                    mainHandler.post { onError("Preview start failed: ${ex.message}") }
                                }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                mainHandler.post { onError("Camera preview configuration failed.") }
                            }
                        },
                        bgHandler
                    )
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    mainHandler.post { onError("Camera error (code=$error).") }
                }
            },
            bgHandler
        )
    }.onFailure { ex ->
        mainHandler.post { onError("Unable to open camera: ${ex.message}") }
    }
}

private fun selectScannerCameraId(cm: CameraManager): String? {
    val ids = cm.cameraIdList
    return ids.firstOrNull { id ->
        cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
            CameraCharacteristics.LENS_FACING_BACK
    } ?: ids.firstOrNull()
}

private fun chooseOptimalSize(choices: Array<Size>): Size {
    val candidates = choices.filter { it.width in 480..1280 && it.height in 360..960 }
    return candidates.maxByOrNull { it.width * it.height }
        ?: choices.minByOrNull { kotlin.math.abs(it.width * it.height - 921600) }
        ?: Size(640, 480)
}

private fun applyCenterCropTransform(
    context: Context,
    textureView: TextureView,
    viewWidth: Int,
    viewHeight: Int,
    bufferSize: Size,
    sensorOrientation: Int
) {
    if (viewWidth <= 0 || viewHeight <= 0 || bufferSize.width <= 0 || bufferSize.height <= 0) return
    val displayRotation = @Suppress("DEPRECATION") (
        (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation
            ?: Surface.ROTATION_0
        )
    val swapped = when (displayRotation) {
        Surface.ROTATION_0, Surface.ROTATION_180 -> sensorOrientation == 90 || sensorOrientation == 270
        else -> sensorOrientation == 0 || sensorOrientation == 180
    }
    val effectiveW = if (swapped) bufferSize.height.toFloat() else bufferSize.width.toFloat()
    val effectiveH = if (swapped) bufferSize.width.toFloat() else bufferSize.height.toFloat()
    val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
    val bufferAspect = effectiveW / effectiveH

    val scaleX: Float
    val scaleY: Float
    if (bufferAspect > viewAspect) {
        scaleX = bufferAspect / viewAspect
        scaleY = 1f
    } else {
        scaleX = 1f
        scaleY = viewAspect / bufferAspect
    }

    val matrix = Matrix()
    val cx = viewWidth / 2f
    val cy = viewHeight / 2f
    if (displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270) {
        matrix.postRotate((90 * (displayRotation - 2)).toFloat(), cx, cy)
    } else if (displayRotation == Surface.ROTATION_180) {
        matrix.postRotate(180f, cx, cy)
    }
    matrix.postScale(scaleX, scaleY, cx, cy)
    textureView.setTransform(matrix)
}

private fun extractTightYPlane(image: Image): ByteArray? {
    val plane = image.planes.firstOrNull() ?: return null
    val w = image.width
    val h = image.height
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val buffer: ByteBuffer = plane.buffer.apply { rewind() }
    val out = ByteArray(w * h)
    if (pixelStride == 1 && rowStride == w && buffer.remaining() >= w * h) {
        buffer.get(out, 0, w * h)
        return out
    }
    val row = ByteArray(rowStride)
    var dstOffset = 0
    for (y in 0 until h) {
        val toRead = minOf(rowStride, buffer.remaining())
        if (toRead <= 0) break
        buffer.get(row, 0, toRead)
        if (pixelStride == 1) {
            System.arraycopy(row, 0, out, dstOffset, minOf(w, toRead))
            dstOffset += w
        } else {
            for (x in 0 until w) {
                val srcIdx = x * pixelStride
                out[dstOffset++] = if (srcIdx < toRead) row[srcIdx] else 0
            }
        }
    }
    return out
}
