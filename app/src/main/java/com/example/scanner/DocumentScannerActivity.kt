package com.example.scanner

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.nativebridge.VaultDocumentHelper
import com.example.nativebridge.VaultMediaVaultStore
import com.example.nativebridge.VaultSecurityBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ScannedPage(
  val sourceBitmap: Bitmap,
  val leftNorm: Float = 0.03f,
  val topNorm: Float = 0.03f,
  val rightNorm: Float = 0.97f,
  val bottomNorm: Float = 0.97f,
  val rotationDeg: Int = 0,
  val filterMode: String = "enhance"
)

class DocumentScannerActivity : ComponentActivity() {

  private lateinit var mediaVaultStore: VaultMediaVaultStore
  private val capturedBitmapsToRecycle = mutableListOf<Bitmap>()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    mediaVaultStore = VaultMediaVaultStore(this)
    if (VaultSecurityBridge(this).isScreenshotProtectionEnabled()) {
      window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
    )

    val profileId = VaultSecurityBridge.sanitizeProfileId(intent.getStringExtra(EXTRA_PROFILE_ID))
    val isBn = intent.getStringExtra(EXTRA_LANG) == "bn"

    val noirColors = darkColorScheme(
      primary = Color(0xFF10B981),
      onPrimary = Color(0xFF03110C),
      secondary = Color(0xFFE3BA58),
      onSecondary = Color(0xFF03110C),
      background = Color(0xFF03110C),
      surface = Color(0xFF071D15),
      onBackground = Color(0xFFF3F7F4),
      onSurface = Color(0xFFF3F7F4),
      surfaceVariant = Color(0xFF0D2B20),
      outline = Color(0xFF285E49)
    )

    setContent {
      MaterialTheme(colorScheme = noirColors) {
        DocumentScannerScreen(
          profileId = profileId,
          isBn = isBn,
          mediaStore = mediaVaultStore,
          onTrackBitmap = { bmp -> capturedBitmapsToRecycle.add(bmp) },
          onCancel = {
            setResult(Activity.RESULT_CANCELED)
            finish()
          },
          onSaved = { resultJson ->
            val data = Intent().putExtra(EXTRA_SCAN_RESULT_JSON, resultJson)
            setResult(Activity.RESULT_OK, data)
            finish()
          }
        )
      }
    }
  }

  override fun onDestroy() {
    capturedBitmapsToRecycle.forEach {
      if (!it.isRecycled) it.recycle()
    }
    capturedBitmapsToRecycle.clear()
    super.onDestroy()
  }

  companion object {
    const val EXTRA_PROFILE_ID = "profile_id"
    const val EXTRA_LANG = "lang"
    const val EXTRA_SCAN_RESULT_JSON = "scan_result_json"
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DocumentScannerScreen(
  profileId: String,
  isBn: Boolean,
  mediaStore: VaultMediaVaultStore,
  onTrackBitmap: (Bitmap) -> Unit,
  onCancel: () -> Unit,
  onSaved: (String) -> Unit
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()

  var hasCameraPerm by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    )
  }
  var showCameraMode by remember { mutableStateOf(true) }
  val pages = remember { mutableStateListOf<ScannedPage>() }
  var selectedIdx by remember { mutableIntStateOf(0) }
  var isSaving by remember { mutableStateOf(false) }
  var isCapturing by remember { mutableStateOf(false) }
  var statusError by remember { mutableStateOf("") }
  var previewVersion by remember { mutableIntStateOf(0) }
  var useFrontCamera by remember { mutableStateOf(false) }
  var imageCaptureRef by remember { mutableStateOf<ImageCapture?>(null) }
  var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

  val defaultName = remember {
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    "Scan_$stamp.pdf"
  }
  var docName by remember { mutableStateOf(defaultName) }
  var docCategory by remember { mutableStateOf("Scanned") }

  val camPermLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission()
  ) { granted ->
    hasCameraPerm = granted
    if (!granted) {
      statusError = if (isBn) {
        "ক্যামেরা অনুমতি নেই — গ্যালারি থেকে ছবি আমদানি করতে পারেন।"
      } else {
        "Camera permission denied — you can still import a page image from gallery."
      }
    }
  }

  val galleryPickLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.PickVisualMedia()
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    scope.launch(Dispatchers.IO) {
      val bmp = decodeScaledBitmapFromUri(context, uri, 2000)
      withContext(Dispatchers.Main) {
        if (bmp != null) {
          onTrackBitmap(bmp)
          pages.add(ScannedPage(sourceBitmap = bmp))
          selectedIdx = pages.lastIndex
          showCameraMode = false
          statusError = ""
        } else {
          statusError = if (isBn) "ছবি লোড ব্যর্থ হয়েছে" else "Could not decode image"
        }
      }
    }
  }

  LaunchedEffect(Unit) {
    if (!hasCameraPerm) {
      camPermLauncher.launch(Manifest.permission.CAMERA)
    }
  }

  val currentPage = pages.getOrNull(selectedIdx)
  var filteredPreview by remember { mutableStateOf<Bitmap?>(null) }

  LaunchedEffect(selectedIdx, pages.size, previewVersion, currentPage?.filterMode, currentPage?.rotationDeg) {
    val page = pages.getOrNull(selectedIdx)
    if (page == null) {
      filteredPreview = null
      return@LaunchedEffect
    }
    val bmp = withContext(Dispatchers.Default) {
      VaultDocumentHelper.cropAndFilterBitmap(
        src = page.sourceBitmap,
        leftNorm = page.leftNorm,
        topNorm = page.topNorm,
        rightNorm = page.rightNorm,
        bottomNorm = page.bottomNorm,
        rotationDeg = page.rotationDeg,
        filterMode = page.filterMode
      )
    }
    filteredPreview = bmp
  }

  DisposableEffect(Unit) {
    onDispose {
      cameraProviderRef?.unbindAll()
    }
  }

  val docCategories = listOf("Scanned", "IDs & Passports", "Financial", "Legal", "Work", "Personal")
  val filters = listOf(
    "original" to (if (isBn) "মূল" else "Original"),
    "enhance" to (if (isBn) "উন্নত" else "Enhance"),
    "bw" to (if (isBn) "সাদা-কালো" else "B&W Scan"),
    "grayscale" to (if (isBn) "গ্রেস্কেল" else "Grayscale")
  )

  Scaffold(
    modifier = Modifier
      .fillMaxSize()
      .windowInsetsPadding(WindowInsets.systemBars),
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = if (isBn) "ডকুমেন্ট স্ক্যানার" else "Document Scanner",
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        },
        navigationIcon = {
          TextButton(
            onClick = onCancel,
            modifier = Modifier.testTag("scanner_cancel_btn")
          ) {
            Text(if (isBn) "বন্ধ" else "Close", color = Color(0xFFE3BA58))
          }
        },
        actions = {
          if (showCameraMode && hasCameraPerm) {
            TextButton(
              onClick = { useFrontCamera = !useFrontCamera },
              modifier = Modifier.testTag("scanner_flip_camera_btn")
            ) {
              Text(if (isBn) "ঘোরান" else "Flip", color = Color(0xFF10B981))
            }
          }
          if (pages.isNotEmpty() && !showCameraMode) {
            TextButton(
              onClick = { showCameraMode = true },
              modifier = Modifier.testTag("scanner_add_page_btn")
            ) {
              Text(if (isBn) "+ পৃষ্ঠা" else "+ Page", color = Color(0xFF10B981))
            }
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = Color(0xFF071D15),
          titleContentColor = Color(0xFFF3F7F4)
        )
      )
    },
    containerColor = Color(0xFF03110C)
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      if (statusError.isNotBlank()) {
        Surface(
          color = Color(0xFF3A1215),
          shape = RoundedCornerShape(12.dp),
          border = BorderStroke(1.dp, Color(0xFFFB7185))
        ) {
          Text(
            text = statusError,
            color = Color(0xFFFECDD3),
            fontSize = 13.sp,
            modifier = Modifier
              .fillMaxWidth()
              .padding(12.dp)
          )
        }
      }

      if (showCameraMode || pages.isEmpty()) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF071D15))
            .border(1.dp, Color(0xFF285E49), RoundedCornerShape(20.dp)),
          contentAlignment = Alignment.Center
        ) {
          if (hasCameraPerm) {
            AndroidView(
              modifier = Modifier.fillMaxSize(),
              factory = { ctx ->
                PreviewView(ctx).apply {
                  layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                  )
                  scaleType = PreviewView.ScaleType.FILL_CENTER
                }
              },
              update = { previewView ->
                val future = ProcessCameraProvider.getInstance(context)
                future.addListener({
                  try {
                    val provider = future.get()
                    cameraProviderRef = provider
                    val preview = Preview.Builder().build().also {
                      it.surfaceProvider = previewView.surfaceProvider
                    }
                    val capture = ImageCapture.Builder()
                      .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                      .build()
                    val selector = if (useFrontCamera && provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                      CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                      CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                    imageCaptureRef = capture
                  } catch (t: Throwable) {
                    statusError = t.message ?: "Camera unavailable"
                  }
                }, ContextCompat.getMainExecutor(context))
              }
            )
            // Subtle alignment guide overlay
            Canvas(modifier = Modifier.fillMaxSize()) {
              val padX = size.width * 0.08f
              val padY = size.height * 0.10f
              drawRect(
                color = Color(0x99E3BA58),
                topLeft = Offset(padX, padY),
                size = Size(size.width - padX * 2f, size.height - padY * 2f),
                style = Stroke(width = 3f)
              )
            }
          } else {
            Column(
              modifier = Modifier.padding(24.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              Text(
                text = if (isBn) "ডকুমেন্ট স্ক্যান করতে ক্যামেরা অনুমতি দিন অথবা গ্যালারি ব্যবহার করুন"
                else "Grant camera access to scan documents live or import a photo page.",
                color = Color(0xFFA9BDB3),
                fontSize = 14.sp
              )
              Button(onClick = { camPermLauncher.launch(Manifest.permission.CAMERA) }) {
                Text(if (isBn) "ক্যামেরা অনুমতি দিন" else "Allow Camera")
              }
            }
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          OutlinedButton(
            onClick = {
              galleryPickLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
              )
            },
            modifier = Modifier
              .weight(1f)
              .heightIn(min = 48.dp)
              .testTag("scanner_import_photo_btn")
          ) {
            Text(if (isBn) "ছবি আনুন" else "From Photos")
          }

          Button(
            enabled = hasCameraPerm && !isCapturing,
            onClick = {
              val capture = imageCaptureRef ?: return@Button
              isCapturing = true
              statusError = ""
              capture.takePicture(
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageCapturedCallback() {
                  override fun onCaptureSuccess(image: ImageProxy) {
                    scope.launch(Dispatchers.Default) {
                      val bmp = imageProxyToBitmap(image)
                      image.close()
                      withContext(Dispatchers.Main) {
                        isCapturing = false
                        if (bmp != null) {
                          onTrackBitmap(bmp)
                          pages.add(ScannedPage(sourceBitmap = bmp))
                          selectedIdx = pages.lastIndex
                          showCameraMode = false
                        } else {
                          statusError = if (isBn) "ছবি প্রক্রিয়া ব্যর্থ হয়েছে" else "Failed to capture image"
                        }
                      }
                    }
                  }

                  override fun onError(exception: ImageCaptureException) {
                    isCapturing = false
                    statusError = exception.message ?: "Capture failed"
                  }
                }
              )
            },
            modifier = Modifier
              .weight(1.2f)
              .heightIn(min = 48.dp)
              .testTag("scanner_capture_btn"),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981))
          ) {
            Text(
              text = if (isCapturing) (if (isBn) "তোলা হচ্ছে..." else "Capturing...")
              else (if (isBn) "পৃষ্ঠা স্ক্যান" else "Capture Page"),
              fontWeight = FontWeight.Bold
            )
          }

          if (pages.isNotEmpty()) {
            OutlinedButton(
              onClick = { showCameraMode = false },
              modifier = Modifier.heightIn(min = 48.dp)
            ) {
              Text(if (isBn) "সম্পাদনা (${pages.size})" else "Edit (${pages.size})")
            }
          }
        }
      } else if (currentPage != null) {
        Column(
          modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          // Page preview with visual crop indicator
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .height(270.dp)
              .clip(RoundedCornerShape(16.dp))
              .background(Color(0xFF071D15))
              .border(1.dp, Color(0xFF285E49), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
          ) {
            val previewBmp = filteredPreview
            if (previewBmp != null) {
              Image(
                bitmap = previewBmp.asImageBitmap(),
                contentDescription = "Scanned page preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
              )
            } else {
              CircularProgressIndicator(modifier = Modifier.size(32.dp))
            }
          }

          // Multi-page strip & rotate/remove actions
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = if (isBn) "পৃষ্ঠা ${selectedIdx + 1} / ${pages.size}" else "Page ${selectedIdx + 1} of ${pages.size}",
              color = Color(0xFFE3BA58),
              fontWeight = FontWeight.SemiBold,
              fontSize = 14.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              if (pages.size > 1) {
                OutlinedButton(
                  onClick = { selectedIdx = (selectedIdx - 1).coerceAtLeast(0) },
                  enabled = selectedIdx > 0,
                  modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("<") }
                OutlinedButton(
                  onClick = { selectedIdx = (selectedIdx + 1).coerceAtMost(pages.lastIndex) },
                  enabled = selectedIdx < pages.lastIndex,
                  modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(">") }
              }
              OutlinedButton(
                onClick = {
                  val p = pages[selectedIdx]
                  pages[selectedIdx] = p.copy(rotationDeg = (p.rotationDeg + 90) % 360)
                  previewVersion++
                },
                modifier = Modifier
                  .heightIn(min = 48.dp)
                  .testTag("scanner_rotate_btn")
              ) {
                Text(if (isBn) "ঘোরান ৯০°" else "Rotate 90°")
              }
              OutlinedButton(
                onClick = {
                  pages.removeAt(selectedIdx)
                  if (pages.isEmpty()) {
                    showCameraMode = true
                  } else {
                    selectedIdx = selectedIdx.coerceAtMost(pages.lastIndex)
                  }
                },
                modifier = Modifier.heightIn(min = 48.dp)
              ) {
                Text(if (isBn) "বাদ" else "Drop", color = Color(0xFFFB7185))
              }
            }
          }

          // Filter presets
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            filters.forEach { (id, label) ->
              FilterChip(
                selected = currentPage.filterMode == id,
                onClick = {
                  pages[selectedIdx] = currentPage.copy(filterMode = id)
                  previewVersion++
                },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = Color(0xFF10B981),
                  selectedLabelColor = Color(0xFF03110C)
                )
              )
            }
          }

          // Crop edge controls
          Surface(
            color = Color(0xFF071D15),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, Color(0xFF1F4B3B))
          ) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Text(
                text = if (isBn) "ক্রপ সীমা সমন্বয় করুন" else "Adjust Page Crop Margins",
                color = Color(0xFFF3F7F4),
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp
              )
              CropSliderRow(if (isBn) "বাম" else "Left", currentPage.leftNorm, 0f..0.40f) { v ->
                pages[selectedIdx] = currentPage.copy(leftNorm = v)
              }
              CropSliderRow(if (isBn) "উপর" else "Top", currentPage.topNorm, 0f..0.40f) { v ->
                pages[selectedIdx] = currentPage.copy(topNorm = v)
              }
              CropSliderRow(if (isBn) "ডান" else "Right", currentPage.rightNorm, 0.60f..1f) { v ->
                pages[selectedIdx] = currentPage.copy(rightNorm = v)
              }
              CropSliderRow(if (isBn) "নিচ" else "Bottom", currentPage.bottomNorm, 0.60f..1f) { v ->
                pages[selectedIdx] = currentPage.copy(bottomNorm = v)
              }
            }
          }

          OutlinedTextField(
            value = docName,
            onValueChange = { docName = it },
            label = { Text(if (isBn) "ডকুমেন্টের নাম" else "Document Filename") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("scanner_filename_input"),
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = Color(0xFF10B981),
              unfocusedBorderColor = Color(0xFF285E49)
            )
          )

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            docCategories.take(3).forEach { cat ->
              FilterChip(
                selected = docCategory == cat,
                onClick = { docCategory = cat },
                label = { Text(cat, fontSize = 12.sp, maxLines = 1) }
              )
            }
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            docCategories.drop(3).forEach { cat ->
              FilterChip(
                selected = docCategory == cat,
                onClick = { docCategory = cat },
                label = { Text(cat, fontSize = 12.sp, maxLines = 1) }
              )
            }
          }
        }

        Button(
          enabled = !isSaving && pages.isNotEmpty(),
          onClick = {
            isSaving = true
            statusError = ""
            val snapshot = pages.toList()
            val cleanName = (if (docName.isBlank()) defaultName else docName.trim()).let {
              if (it.lowercase(Locale.US).endsWith(".pdf")) it else "$it.pdf"
            }
            val chosenCat = docCategory
            scope.launch(Dispatchers.Default) {
              val processed = mutableListOf<Bitmap>()
              try {
                snapshot.forEach { pg ->
                  processed.add(
                    VaultDocumentHelper.cropAndFilterBitmap(
                      src = pg.sourceBitmap,
                      leftNorm = pg.leftNorm,
                      topNorm = pg.topNorm,
                      rightNorm = pg.rightNorm,
                      bottomNorm = pg.bottomNorm,
                      rotationDeg = pg.rotationDeg,
                      filterMode = pg.filterMode
                    )
                  )
                }
                val pdfBytes = VaultDocumentHelper.buildMultiPagePdf(processed)
                val meta = mediaStore.encryptAndStoreBytes(
                  rawBytes = pdfBytes,
                  fileName = cleanName,
                  mimeType = "application/pdf",
                  profileId = profileId
                )
                meta.put("isDocument", true)
                meta.put("docCategory", chosenCat)
                meta.put("pageCount", snapshot.size)
                pdfBytes.fill(0)
                withContext(Dispatchers.Main) {
                  isSaving = false
                  onSaved(meta.toString())
                }
              } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                  isSaving = false
                  statusError = t.message ?: "Save failed"
                }
              } finally {
                processed.forEach { if (!it.isRecycled) it.recycle() }
              }
            }
          },
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .testTag("scanner_save_pdf_btn"),
          colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE3BA58), contentColor = Color(0xFF03110C))
        ) {
          Text(
            text = if (isSaving) (if (isBn) "এনক্রিপ্ট ও সংরক্ষণ হচ্ছে..." else "Encrypting & Saving PDF...")
            else (if (isBn) "ভল্টে এনক্রিপ্টেড PDF সংরক্ষণ (${pages.size} পৃষ্ঠা)" else "Save Encrypted PDF (${pages.size} Page${if (pages.size > 1) "s" else ""})"),
            fontWeight = FontWeight.Bold
          )
        }
      }
    }
  }
}

@Composable
private fun CropSliderRow(
  label: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  onChange: (Float) -> Unit
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    Text(
      text = "$label ${(value * 100).toInt()}%",
      color = Color(0xFFA9BDB3),
      fontSize = 12.sp,
      modifier = Modifier.width(74.dp)
    )
    Slider(
      value = value.coerceIn(range.start, range.endInclusive),
      onValueChange = onChange,
      valueRange = range,
      modifier = Modifier.weight(1f),
      colors = SliderDefaults.colors(
        thumbColor = Color(0xFFE3BA58),
        activeTrackColor = Color(0xFF10B981)
      )
    )
  }
}

private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
  return try {
    val buffer = image.planes[0].buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    val rot = image.imageInfo.rotationDegrees
    if (rot != 0) {
      val m = Matrix().apply { postRotate(rot.toFloat()) }
      val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
      if (rotated !== raw) raw.recycle()
      rotated
    } else {
      raw
    }
  } catch (_: Throwable) {
    null
  }
}

private fun decodeScaledBitmapFromUri(context: android.content.Context, uri: android.net.Uri, maxEdge: Int): Bitmap? {
  return try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { stream: InputStream ->
      BitmapFactory.decodeStream(stream, null, bounds)
    }
    var sample = 1
    while (bounds.outWidth / sample > maxEdge || bounds.outHeight / sample > maxEdge) {
      sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    context.contentResolver.openInputStream(uri)?.use { stream: InputStream ->
      BitmapFactory.decodeStream(stream, null, opts)
    }
  } catch (_: Throwable) {
    null
  }
}
