package com.example

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Safe chunked download bridge so blob exports (video & SRT) from WebView
 * save directly into the user's Downloads folder without broad storage permissions.
 */
class WebFileSaver(
  private val context: Context,
  private val onKeepScreenOn: (Boolean) -> Unit,
  private val onFileSaved: (String) -> Unit,
  private val onSaveError: (String) -> Unit,
  private val onRequestLegacySave: (tempFile: File, fileName: String, mimeType: String) -> Unit,
) {
  private data class PendingSave(
    val file: File,
    val fileName: String,
    val mimeType: String,
  )

  private val pendingSaves = ConcurrentHashMap<String, PendingSave>()

  @JavascriptInterface
  fun setKeepScreenOn(enabled: Boolean) {
    onKeepScreenOn(enabled)
  }

  @JavascriptInterface
  fun beginSave(rawFileName: String, rawMimeType: String): String {
    return try {
      val safeName = sanitizeFileName(rawFileName)
      val safeMime = rawMimeType.ifBlank { "application/octet-stream" }
      val token = UUID.randomUUID().toString()
      val dir = File(context.cacheDir, "exports").apply { mkdirs() }
      val tempFile = File(dir, "$token-$safeName")
      if (tempFile.exists()) tempFile.delete()
      tempFile.createNewFile()
      pendingSaves[token] = PendingSave(tempFile, safeName, safeMime)
      token
    } catch (e: Exception) {
      onSaveError(e.message ?: "Failed to initialize file save")
      ""
    }
  }

  @JavascriptInterface
  fun appendSaveChunk(token: String, base64Chunk: String) {
    val pending = pendingSaves[token] ?: return
    try {
      val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
      FileOutputStream(pending.file, true).use { out -> out.write(bytes) }
    } catch (e: Exception) {
      pending.file.delete()
      pendingSaves.remove(token)
      onSaveError(e.message ?: "Failed to write file chunk")
    }
  }

  @JavascriptInterface
  fun finishSave(token: String) {
    val pending = pendingSaves.remove(token) ?: return
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        saveViaMediaStore(pending.file, pending.fileName, pending.mimeType)
        pending.file.delete()
        onFileSaved("Downloads/${pending.fileName}")
      } else {
        onRequestLegacySave(pending.file, pending.fileName, pending.mimeType)
      }
    } catch (e: Exception) {
      pending.file.delete()
      onSaveError(e.message ?: "Failed to save file")
    }
  }

  fun copyTempToUri(tempFile: File, targetUri: Uri, fileName: String) {
    try {
      context.contentResolver.openOutputStream(targetUri)?.use { out ->
        tempFile.inputStream().use { input -> input.copyTo(out) }
      } ?: error("Could not open destination file")
      onFileSaved(fileName)
    } catch (e: Exception) {
      onSaveError(e.message ?: "Failed to write destination file")
    } finally {
      tempFile.delete()
    }
  }

  private fun saveViaMediaStore(source: File, fileName: String, mimeType: String) {
    val values =
      ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
        put(MediaStore.Downloads.MIME_TYPE, mimeType)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.Downloads.IS_PENDING, 1)
      }
    val resolver = context.contentResolver
    val uri =
      resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: error("Unable to create Downloads entry")
    try {
      resolver.openOutputStream(uri)?.use { out ->
        source.inputStream().use { input -> input.copyTo(out) }
      } ?: error("Unable to open Downloads output stream")
      values.clear()
      values.put(MediaStore.Downloads.IS_PENDING, 0)
      resolver.update(uri, values, null, null)
    } catch (e: Exception) {
      resolver.delete(uri, null, null)
      throw e
    }
  }

  private fun sanitizeFileName(raw: String): String {
    val cleaned = raw.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('.')
    return cleaned.ifBlank { "auto-caption.bin" }.take(80)
  }

  fun cleanup() {
    pendingSaves.values.forEach { it.file.delete() }
    pendingSaves.clear()
  }
}
