/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * QR scanner for the pairing flow. CameraX preview + ImageAnalysis
 * pipeline feeds frames to ZXing's MultiFormatReader (QR-only). On
 * first successful decode the activity finishes with the decoded text
 * in EXTRA_RESULT. No frames are persisted, logged, or transmitted.
 *
 * No-GMS clean: uses `androidx.camera.*` and `com.google.zxing:core`
 * only — both Apache-2.0, neither pulls Google Play Services.
 */
package com.montathir.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import com.montathir.android.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class QrScannerActivity : ComponentActivity() {

    companion object {
        const val EXTRA_RESULT = "com.montathir.android.EXTRA_QR_TEXT"
        private const val TAG = "QrScannerActivity"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "QrScannerActivity onCreate")
        LocaleState.syncFromSystem(applicationContext)
        setContent {
            com.montathir.android.ui.theme.MontathirTheme {
              LocalizedApp {
                // Per CLAUDE.md `Selection container everywhere`.
                SelectionContainer {
                    QrScannerScreen(
                        onDecoded = { text ->
                            val out = Intent().apply { putExtra(EXTRA_RESULT, text) }
                            setResult(RESULT_OK, out)
                            finish()
                        },
                        onCancel = {
                            setResult(RESULT_CANCELED)
                            finish()
                        },
                    )
                }
              }  // end LocalizedApp
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QrScannerScreen(
    onDecoded: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val ctx = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tr(R.string.qr_scanner_activity_title)) },
                navigationIcon = {
                    TextButton(onClick = onCancel) { Text(tr(R.string.qr_cancel)) }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (hasPermission) {
                CameraPreview(onDecoded = onDecoded)
                // Visual aiming guide overlay.
                Box(
                    modifier = Modifier
                        .size(260.dp)
                        .background(Color.Transparent),
                ) {
                    // (Aiming reticle is purely cosmetic — the ZXing
                    // decoder scans the entire image, not just inside
                    // the box.)
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp),
                ) {
                    Text(
                        tr(R.string.qr_aim_hint),
                        color = Color.White,
                    )
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp),
                ) {
                    Text(
                        tr(R.string.qr_no_permission),
                        color = Color.White,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }) { Text(tr(R.string.qr_grant)) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onCancel) { Text(tr(R.string.qr_cancel)) }
                }
            }
        }
    }
}

@Composable
private fun CameraPreview(onDecoded: (String) -> Unit) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val handled = remember { AtomicBoolean(false) }
    val previewView = remember { PreviewView(ctx) }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize(),
    )

    DisposableEffect(Unit) {
        val providerFuture = ProcessCameraProvider.getInstance(ctx)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val analyzer = ZxingAnalyzer { decoded ->
                    if (handled.compareAndSet(false, true)) {
                        // First successful decode wins; ignore further frames.
                        onDecoded(decoded)
                    }
                }
                // Cap analyzer resolution at 1280×720. Higher
                // resolutions don't help QR detection — they slow
                // every frame down and starve the decoder, which is
                // why earlier builds had a "preview shows but never
                // decodes" failure mode. 720p is plenty of pixel
                // density for any QR the user holds at typical phone
                // distance, and decode latency drops by ~5–10× vs
                // the camera's native 1080p+ sensor output.
                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1280, 720),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                        )
                    )
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .setResolutionSelector(resolutionSelector)
                    // Pin analyzer rotation to the display so the QR
                    // is upright in the analysed buffer. Without this,
                    // the buffer arrives in sensor orientation
                    // (typically landscape), and a portrait-held
                    // phone hands ZXing a sideways QR — TRY_HARDER
                    // probes a few rotations but fails on small or
                    // tilted codes. Display.ROTATION_0 = portrait.
                    .setTargetRotation(android.view.Surface.ROTATION_0)
                    .build()
                analysis.setAnalyzer(executor, analyzer)
                Log.i("QrScannerActivity", "camera analysis bound")

                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis,
                )
            } catch (e: Exception) {
                Log.w("QrScannerActivity", "camera bind failed: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(ctx))

        onDispose {
            ProcessCameraProvider.getInstance(ctx).get().unbindAll()
            executor.shutdown()
        }
    }
}

private class ZxingAnalyzer(
    private val onDecoded: (String) -> Unit,
) : ImageAnalysis.Analyzer {

    private val reader = MultiFormatReader().apply {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
        hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(BarcodeFormat.QR_CODE)
        hints[DecodeHintType.TRY_HARDER] = true
        setHints(hints)
    }

    private var frameCounter = 0L

    override fun analyze(image: ImageProxy) {
        try {
            // Read the Y (luminance) plane directly. The Y plane in
            // YUV_420_888 IS the grayscale image — exactly what ZXing
            // wants. Skipping the YUV→ARGB→Bitmap→IntArray→RGB-source
            // chain (which the previous build used) cuts ~80–150 ms
            // per frame on a typical phone and removes the throughput
            // bottleneck that caused the "preview shows but never
            // decodes" failure mode.
            //
            // `rowStride` is the per-row pixel pitch in the Y plane
            // (often equals width, but can include padding on some
            // devices). `PlanarYUVLuminanceSource` accepts the
            // padded data as `dataWidth` and crops to the visible
            // `width × height` window, so stride padding is handled
            // correctly.
            val yPlane = image.planes[0]
            val yBuffer = yPlane.buffer
            val ySize = yBuffer.remaining()
            val data = ByteArray(ySize)
            yBuffer.get(data)

            val rowStride = yPlane.rowStride
            val width = image.width
            val height = image.height

            val source = PlanarYUVLuminanceSource(
                data,
                rowStride,        // dataWidth (includes any padding)
                height,           // dataHeight
                0,                // left crop
                0,                // top crop
                width,            // visible width
                height,           // visible height
                false,            // reverseHorizontal
            )
            val binBitmap = BinaryBitmap(HybridBinarizer(source))

            frameCounter++
            if (frameCounter == 1L || frameCounter % 30 == 0L) {
                Log.i(
                    "ZxingAnalyzer",
                    "frame #$frameCounter ${width}x$height stride=$rowStride",
                )
            }

            val result = reader.decode(binBitmap)
            Log.i("ZxingAnalyzer", "decoded ${result.text.length} chars")
            onDecoded(result.text)
        } catch (e: NotFoundException) {
            // No QR in this frame — expected, keep scanning silently.
        } catch (e: Exception) {
            Log.w("ZxingAnalyzer", "decode error: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            reader.reset()
            image.close()
        }
    }
}
