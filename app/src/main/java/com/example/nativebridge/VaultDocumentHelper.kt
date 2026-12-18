package com.example.nativebridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Base64
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.min

object VaultDocumentHelper {

  private const val MAX_PREVIEW_CHARS = 120_000
  private const val MAX_DOCX_XML_BYTES = 2 * 1024 * 1024

  fun renderPdfPagePreview(
    context: Context,
    pdfBytes: ByteArray,
    requestedPage: Int,
    maxDim: Int = 1280
  ): JSONObject {
    if (pdfBytes.isEmpty()) {
      return JSONObject().put("ok", false).put("error", "EMPTY_PDF")
    }
    var tmpFile: File? = null
    var pfd: ParcelFileDescriptor? = null
    var renderer: PdfRenderer? = null
    return try {
      val previewDir = File(context.cacheDir, "doc_preview").apply { mkdirs() }
      tmpFile = File.createTempFile("nv_pdf_", ".pdf", previewDir)
      FileOutputStream(tmpFile, false).use { it.write(pdfBytes) }
      pfd = ParcelFileDescriptor.open(tmpFile, ParcelFileDescriptor.MODE_READ_ONLY)
      renderer = PdfRenderer(pfd)
      val pageCount = renderer.pageCount
      if (pageCount <= 0) {
        return JSONObject().put("ok", false).put("error", "PDF_NO_PAGES")
      }
      val safePage = requestedPage.coerceIn(0, pageCount - 1)
      val page = renderer.openPage(safePage)
      val srcW = max(1, page.width)
      val srcH = max(1, page.height)
      val scale = min(2.0f, maxDim.toFloat() / max(srcW, srcH).toFloat()).coerceAtLeast(0.5f)
      val outW = (srcW * scale).toInt().coerceAtLeast(1)
      val outH = (srcH * scale).toInt().coerceAtLeast(1)
      val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
      bmp.eraseColor(Color.WHITE)
      try {
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
      } finally {
        page.close()
      }
      val baos = ByteArrayOutputStream()
      bmp.compress(Bitmap.CompressFormat.JPEG, 86, baos)
      bmp.recycle()
      val dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
      JSONObject().apply {
        put("ok", true)
        put("kind", "pdf")
        put("pageCount", pageCount)
        put("pageIndex", safePage)
        put("width", outW)
        put("height", outH)
        put("imageDataUrl", dataUrl)
      }
    } catch (t: Throwable) {
      JSONObject().put("ok", false).put("error", t.message ?: "PDF_PREVIEW_FAILED")
    } finally {
      try {
        renderer?.close()
      } catch (_: Throwable) {
      }
      try {
        pfd?.close()
      } catch (_: Throwable) {
      }
      try {
        tmpFile?.delete()
      } catch (_: Throwable) {
      }
    }
  }

  fun extractDocxTextPreview(docxBytes: ByteArray): JSONObject {
    if (docxBytes.isEmpty()) {
      return JSONObject().put("ok", false).put("error", "EMPTY_DOCX")
    }
    return try {
      var documentXmlBytes: ByteArray? = null
      ZipInputStream(ByteArrayInputStream(docxBytes)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null) {
          if (!entry.isDirectory && entry.name.equals("word/document.xml", ignoreCase = true)) {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
              val read = zis.read(buf)
              if (read <= 0) break
              total += read
              if (total > MAX_DOCX_XML_BYTES) {
                throw IllegalStateException("DOCX_XML_TOO_LARGE")
              }
              out.write(buf, 0, read)
            }
            documentXmlBytes = out.toByteArray()
            break
          }
          zis.closeEntry()
          entry = zis.nextEntry
        }
      }
      val xmlBytes = documentXmlBytes
        ?: return JSONObject().put("ok", false).put("error", "DOCX_DOCUMENT_XML_NOT_FOUND")
      val text = parseWordDocumentXml(xmlBytes)
      JSONObject().apply {
        put("ok", true)
        put("kind", "text")
        put("text", text)
        put("truncated", text.length >= MAX_PREVIEW_CHARS)
      }
    } catch (t: Throwable) {
      JSONObject().put("ok", false).put("error", t.message ?: "DOCX_PREVIEW_FAILED")
    }
  }

  fun parseWordDocumentXml(xmlBytes: ByteArray): String {
    val factory = XmlPullParserFactory.newInstance().apply {
      isNamespaceAware = false
      try {
        setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
      } catch (_: Throwable) {
      }
    }
    val parser = factory.newPullParser()
    parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

    val sb = StringBuilder()
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT && sb.length < MAX_PREVIEW_CHARS) {
      val name = parser.name ?: ""
      when (event) {
        XmlPullParser.START_TAG -> {
          when {
            name == "w:t" || name.endsWith(":t") || name == "t" -> {
              val chunk = parser.nextText()
              if (!chunk.isNullOrEmpty()) {
                val remaining = MAX_PREVIEW_CHARS - sb.length
                if (remaining > 0) {
                  sb.append(if (chunk.length <= remaining) chunk else chunk.substring(0, remaining))
                }
              }
            }
            name == "w:tab" || name.endsWith(":tab") -> sb.append('\t')
            name == "w:br" || name.endsWith(":br") -> sb.append('\n')
          }
        }
        XmlPullParser.END_TAG -> {
          if (name == "w:p" || name.endsWith(":p")) {
            if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
              sb.append('\n')
            }
          }
        }
      }
      event = parser.next()
    }
    return sb.toString().trimEnd()
  }

  fun extractPlainTextPreview(bytes: ByteArray): JSONObject {
    return try {
      val raw = bytes.toString(Charsets.UTF_8)
      val clipped = if (raw.length > MAX_PREVIEW_CHARS) raw.substring(0, MAX_PREVIEW_CHARS) else raw
      JSONObject().apply {
        put("ok", true)
        put("kind", "text")
        put("text", clipped)
        put("truncated", raw.length > MAX_PREVIEW_CHARS)
      }
    } catch (t: Throwable) {
      JSONObject().put("ok", false).put("error", t.message ?: "TEXT_PREVIEW_FAILED")
    }
  }

  fun clampCropRect(left: Float, top: Float, right: Float, bottom: Float): FloatArray {
    val l = left.coerceIn(0f, 0.85f)
    val t = top.coerceIn(0f, 0.85f)
    val r = right.coerceIn(l + 0.10f, 1.0f)
    val b = bottom.coerceIn(t + 0.10f, 1.0f)
    return floatArrayOf(l, t, r, b)
  }

  fun cropAndFilterBitmap(
    src: Bitmap,
    leftNorm: Float,
    topNorm: Float,
    rightNorm: Float,
    bottomNorm: Float,
    rotationDeg: Int,
    filterMode: String
  ): Bitmap {
    val rotated = if (rotationDeg % 360 != 0) {
      val m = Matrix().apply { postRotate((rotationDeg % 360).toFloat()) }
      Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    } else {
      src
    }

    val rect = clampCropRect(leftNorm, topNorm, rightNorm, bottomNorm)
    val x = (rect[0] * rotated.width).toInt().coerceIn(0, max(0, rotated.width - 2))
    val y = (rect[1] * rotated.height).toInt().coerceIn(0, max(0, rotated.height - 2))
    val w = ((rect[2] - rect[0]) * rotated.width).toInt().coerceIn(2, rotated.width - x)
    val h = ((rect[3] - rect[1]) * rotated.height).toInt().coerceIn(2, rotated.height - y)

    val cropped = Bitmap.createBitmap(rotated, x, y, w, h)
    if (rotated !== src) rotated.recycle()

    val matrix = when (filterMode) {
      "grayscale" -> ColorMatrix().apply { setSaturation(0f) }
      "enhance" -> ColorMatrix(
        floatArrayOf(
          1.25f, 0f, 0f, 0f, -20f,
          0f, 1.25f, 0f, 0f, -20f,
          0f, 0f, 1.25f, 0f, -20f,
          0f, 0f, 0f, 1f, 0f
        )
      )
      "bw" -> {
        val sat = ColorMatrix().apply { setSaturation(0f) }
        val contrast = ColorMatrix(
          floatArrayOf(
            2.1f, 0f, 0f, 0f, -135f,
            0f, 2.1f, 0f, 0f, -135f,
            0f, 0f, 2.1f, 0f, -135f,
            0f, 0f, 0f, 1f, 0f
          )
        )
        sat.postConcat(contrast)
        sat
      }
      else -> null
    }

    if (matrix == null) return cropped

    val out = Bitmap.createBitmap(cropped.width, cropped.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      colorFilter = ColorMatrixColorFilter(matrix)
    }
    canvas.drawBitmap(cropped, 0f, 0f, paint)
    cropped.recycle()
    return out
  }

  fun buildMultiPagePdf(bitmaps: List<Bitmap>): ByteArray {
    if (bitmaps.isEmpty()) throw IllegalArgumentException("NO_PAGES")
    val doc = PdfDocument()
    return try {
      bitmaps.forEachIndexed { idx, rawBmp ->
        val maxPageEdge = 1654
        val scale = if (max(rawBmp.width, rawBmp.height) > maxPageEdge) {
          maxPageEdge.toFloat() / max(rawBmp.width, rawBmp.height).toFloat()
        } else {
          1f
        }
        val pw = (rawBmp.width * scale).toInt().coerceAtLeast(1)
        val ph = (rawBmp.height * scale).toInt().coerceAtLeast(1)
        val pageInfo = PdfDocument.PageInfo.Builder(pw, ph, idx + 1).create()
        val page = doc.startPage(pageInfo)
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(rawBmp, pw, ph, true) else rawBmp
        page.canvas.drawColor(Color.WHITE)
        page.canvas.drawBitmap(scaled, 0f, 0f, null)
        if (scaled !== rawBmp) scaled.recycle()
        doc.finishPage(page)
      }
      val baos = ByteArrayOutputStream()
      doc.writeTo(baos)
      baos.toByteArray()
    } finally {
      doc.close()
    }
  }
}
