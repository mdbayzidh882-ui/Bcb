package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.launch

private const val LOCAL_ORIGIN_HOST = "autocaption.local"
private const val START_URL = "https://$LOCAL_ORIGIN_HOST/index.html"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AutoCaptionScreen(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val activity = context as? Activity
  val scope = rememberCoroutineScope()
  val snackbarHostState = remember { SnackbarHostState() }

  var loadProgress by remember { mutableIntStateOf(0) }
  var isPageLoading by remember { mutableStateOf(true) }
  var webViewRef by remember { mutableStateOf<WebView?>(null) }
  var filePathCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
  var legacySavePending by remember { mutableStateOf<Triple<File, String, String>?>(null) }

  val videoPickerLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val callback = filePathCallback
      filePathCallback = null
      if (callback == null) return@rememberLauncherForActivityResult

      if (result.resultCode == Activity.RESULT_OK) {
        val data = result.data
        val uris =
          when {
            data?.data != null -> arrayOf(data.data!!)
            data?.clipData != null && data.clipData!!.itemCount > 0 ->
              Array(data.clipData!!.itemCount) { idx -> data.clipData!!.getItemAt(idx).uri }
            else -> null
          }
        callback.onReceiveValue(uris)
      } else {
        callback.onReceiveValue(null)
      }
    }

  val fileSaver =
    remember(context) {
      WebFileSaver(
        context = context,
        onKeepScreenOn = { keepOn ->
          activity?.runOnUiThread {
            if (keepOn) {
              activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
              activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
          }
        },
        onFileSaved = { savedPath ->
          scope.launch {
            snackbarHostState.showSnackbar("সেভ হয়েছে: $savedPath")
          }
        },
        onSaveError = { errorMsg ->
          scope.launch {
            snackbarHostState.showSnackbar("সমস্যা: $errorMsg")
          }
        },
        onRequestLegacySave = { tempFile, fileName, mimeType ->
          scope.launch {
            legacySavePending = Triple(tempFile, fileName, mimeType)
          }
        },
      )
    }

  val legacyCreateDocLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val pending = legacySavePending
      legacySavePending = null
      if (pending == null) return@rememberLauncherForActivityResult
      val (tempFile, fileName, _) = pending
      val uri = result.data?.data
      if (result.resultCode == Activity.RESULT_OK && uri != null) {
        fileSaver.copyTempToUri(tempFile, uri, fileName)
      } else {
        tempFile.delete()
      }
    }

  DisposableEffect(legacySavePending) {
    val pending = legacySavePending
    if (pending != null) {
      val (_, fileName, mimeType) = pending
      val intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
          addCategory(Intent.CATEGORY_OPENABLE)
          type = mimeType
          putExtra(Intent.EXTRA_TITLE, fileName)
        }
      legacyCreateDocLauncher.launch(intent)
    }
    onDispose {}
  }

  DisposableEffect(Unit) {
    onDispose {
      filePathCallback?.onReceiveValue(null)
      filePathCallback = null
      fileSaver.cleanup()
      webViewRef?.apply {
        stopLoading()
        removeJavascriptInterface("AndroidBridge")
        destroy()
      }
      webViewRef = null
    }
  }

  BackHandler(enabled = webViewRef?.canGoBack() == true) {
    webViewRef?.goBack()
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
    contentWindowInsets = WindowInsets.safeDrawing,
    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
  ) { innerPadding ->
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .padding(innerPadding)
          .background(MaterialTheme.colorScheme.background),
    ) {
      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .background(
              Brush.horizontalGradient(
                listOf(
                  MaterialTheme.colorScheme.background,
                  MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                  MaterialTheme.colorScheme.background,
                ),
              ),
            )
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Image(
          painter = painterResource(R.drawable.img_studio_logo),
          contentDescription = stringResource(R.string.app_name),
          contentScale = ContentScale.Crop,
          modifier =
            Modifier
              .size(30.dp)
              .clip(RoundedCornerShape(9.dp))
              .border(
                width = 1.dp,
                brush =
                  Brush.linearGradient(
                    listOf(
                      MaterialTheme.colorScheme.secondary.copy(alpha = 0.85f),
                      MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                    ),
                  ),
                shape = RoundedCornerShape(9.dp),
              ),
        )
        Text(
          text = stringResource(R.string.app_name),
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onBackground,
          modifier = Modifier.weight(1f).padding(start = 10.dp),
        )
        IconButton(
          onClick = { webViewRef?.reload() },
          modifier = Modifier.testTag("reload_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = stringResource(R.string.action_reload),
            tint = MaterialTheme.colorScheme.primary,
          )
        }
      }

      AnimatedVisibility(visible = isPageLoading && loadProgress < 100) {
        LinearProgressIndicator(
          progress = { (loadProgress / 100f).coerceIn(0.05f, 1f) },
          modifier = Modifier.fillMaxWidth(),
          color = MaterialTheme.colorScheme.primary,
          trackColor = MaterialTheme.colorScheme.surface,
        )
      }

      Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
          modifier = Modifier.fillMaxSize().testTag("caption_webview"),
          factory = { ctx ->
            WebView(ctx).apply {
              layoutParams =
                ViewGroup.LayoutParams(
                  ViewGroup.LayoutParams.MATCH_PARENT,
                  ViewGroup.LayoutParams.MATCH_PARENT,
                )
              setBackgroundColor(android.graphics.Color.parseColor("#0B0C14"))

              settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                @Suppress("DEPRECATION")
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                allowFileAccess = false
                allowContentAccess = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = false
                displayZoomControls = false
              }

              addJavascriptInterface(fileSaver, "AndroidBridge")

              webViewClient =
                object : WebViewClient() {
                  override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                  ): WebResourceResponse? {
                    val uri = request?.url ?: return null
                    if (uri.scheme == "https" && uri.host == LOCAL_ORIGIN_HOST) {
                      return serveLocalAsset(ctx, uri.path ?: "/index.html")
                    }
                    return null
                  }

                  override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    isPageLoading = false
                    loadProgress = 100
                  }
                }

              webChromeClient =
                object : WebChromeClient() {
                  override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    loadProgress = newProgress
                    isPageLoading = newProgress < 100
                  }

                  override fun onShowFileChooser(
                    webView: WebView?,
                    callback: ValueCallback<Array<Uri>>?,
                    params: FileChooserParams?,
                  ): Boolean {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = callback
                    val pickIntent =
                      Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "video/*"
                        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*"))
                      }
                    return try {
                      videoPickerLauncher.launch(pickIntent)
                      true
                    } catch (_: Exception) {
                      filePathCallback?.onReceiveValue(null)
                      filePathCallback = null
                      false
                    }
                  }
                }

              loadUrl(START_URL)
              webViewRef = this
            }
          },
        )
      }
    }
  }
}

private fun serveLocalAsset(
  context: android.content.Context,
  rawPath: String,
): WebResourceResponse {
  val assetPath = rawPath.removePrefix("/").ifBlank { "index.html" }
  if (assetPath == "favicon.ico") {
    return WebResourceResponse(
      "image/x-icon",
      null,
      204,
      "No Content",
      emptyMap(),
      ByteArrayInputStream(ByteArray(0)),
    )
  }

  val safePath =
    when (assetPath) {
      "index.html", "whisper-worker.js", "app-logo.png" -> assetPath
      else -> {
        return WebResourceResponse(
          "text/plain",
          "utf-8",
          404,
          "Not Found",
          emptyMap(),
          ByteArrayInputStream(ByteArray(0)),
        )
      }
    }

  val mime =
    when {
      safePath.endsWith(".html") -> "text/html"
      safePath.endsWith(".js") -> "text/javascript"
      safePath.endsWith(".png") -> "image/png"
      safePath.endsWith(".wasm") -> "application/wasm"
      safePath.endsWith(".css") -> "text/css"
      safePath.endsWith(".json") -> "application/json"
      else -> "application/octet-stream"
    }

  val encoding = if (mime.startsWith("image/") || mime == "application/wasm") null else "utf-8"

  return try {
    val stream = context.assets.open(safePath)
    WebResourceResponse(
      mime,
      encoding,
      200,
      "OK",
      mapOf("Cache-Control" to "no-cache"),
      stream,
    )
  } catch (_: Exception) {
    WebResourceResponse(
      "text/plain",
      "utf-8",
      404,
      "Not Found",
      emptyMap(),
      ByteArrayInputStream(ByteArray(0)),
    )
  }
}
