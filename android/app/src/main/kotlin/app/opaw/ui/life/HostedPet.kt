package app.opaw.ui.life

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.opaw.BuildConfig
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.opaw.services.*
import app.opaw.ui.rememberApp
import app.opaw.ui.home.RoomPose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun HostedPet(dogId: String, modifier: Modifier, demo: Boolean = false, pose: RoomPose? = null, fallback: @Composable () -> Unit = {}) {
    val app = rememberApp()
    val owner = app.petModels.state(dogId).avatarOwner
    key(dogId, owner, app.pack.userId, demo) {
        var url by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            if (demo && localAvatarDemo) {
                url = "$avatarBase/demo"
            } else if (owner != null && owner == app.pack.userId) {
                url = runCatching {
                    val data = app.pack.avatarRequest(owner, dogId, "/view", "POST")
                    val ticket = JSONObject(String(data)).getString("ticket")
                    "$avatarBase/view#$ticket"
                }.getOrNull()
            }
        }
        val latestPose by rememberUpdatedState(pose)
        fun applyPose(view: WebView) {
            val action = latestPose?.name ?: return
            view.evaluateJavascript("window.opawRoomPose = '$action'", null)
        }
        var problem by remember { mutableStateOf<String?>(null) }
        val target = url
        if (target == null) fallback() else Box(modifier) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.javaScriptEnabled = true
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                Log.i("OpawPet", "${message.messageLevel()} ${message.message()} @${message.sourceId()}:${message.lineNumber()}")
                                return true
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String) = applyPose(view)
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                                // Debug builds trust the Mac's own certificate, and only that exact one.
                                if (isDebugMacCertificate(context, error.certificate)) handler.proceed()
                                else { handler.cancel(); problem = "Certificate rejected (error ${error.primaryError})" }
                            }
                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) problem = "Can’t reach the 3D service: ${error.description}"
                            }
                            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                                if (request.isForMainFrame) problem = "3D service answered ${response.statusCode}"
                            }
                        }
                        loadUrl(target)
                    }
                },
                update = { view -> applyPose(view) },
                onReset = null,
                onRelease = { it.destroy() },
            )
            problem?.let { Text(it, Modifier.align(androidx.compose.ui.Alignment.Center).padding(8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** True only in debug builds, for the Mac's certificate bundled as res/raw/opaw_mac (the release build has none). */
private fun isDebugMacCertificate(context: android.content.Context, certificate: SslCertificate?): Boolean {
    if (!BuildConfig.DEBUG || certificate == null) return false
    val id = context.resources.getIdentifier("opaw_mac", "raw", context.packageName)
    if (id == 0) return false
    val served = if (Build.VERSION.SDK_INT >= 29) certificate.x509Certificate?.encoded
        else SslCertificate.saveState(certificate).getByteArray("x509-certificate")
    val bundled = context.resources.openRawResource(id).use {
        java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(it).encoded
    }
    return served != null && served.contentEquals(bundled)
}

@Composable
internal fun AvatarReview(dogId: String, name: String, state: PetModelState, modifier: Modifier, leave: () -> Unit) {
    val app = rememberApp()
    val owner = state.avatarOwner ?: return
    if (owner != app.pack.userId) {
        TextButton(onClick = leave, modifier = modifier) { Text("Sign in as this pet’s owner to continue") }
        return
    }
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    val changes = remember(dogId, state.drawsLeft) { mutableStateMapOf<String, String>() }
    val images by produceState<List<android.graphics.Bitmap>>(emptyList(), dogId, state.drawsLeft, attempt) {
        failed = false
        try {
            value = listOf("/drawing", "/front").map { part ->
                val bytes = app.pack.avatarRequest(owner, dogId, part)
                withContext(Dispatchers.Default) { requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) }
            }
        } catch (e: java.io.IOException) { failed = true }
          catch (e: IllegalArgumentException) { failed = true }
    }
    Column(modifier.padding(horizontal = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = leave) { Text("Back") }
        Text("Does this look like $name?", style = MaterialTheme.typography.headlineSmall)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (failed) TextButton(onClick = { attempt++ }) { Text("Reload drawings") }
            else if (images.isEmpty()) CircularProgressIndicator()
            Row {
                images.forEachIndexed { i, image ->
                    Image(image.asImageBitmap(), if (i == 0) "Side view" else "Front view", Modifier.weight(1f).height(190.dp))
                }
            }
            state.issues.forEach { Text(it) }
            if (state.drawsLeft > 0) {
                Text("Edit any details, then draw again to apply them.")
                for (field in listOf("eyes", "coat", "markings", "fur", "ears", "tail", "nose", "tongue", "build")) {
                    OutlinedTextField(changes[field] ?: state.features[field].orEmpty(),
                        { changes[field] = it.take(400) }, Modifier.fillMaxWidth(), label = { Text(field.replaceFirstChar { it.uppercase() }) })
                }
            }
        }
        val edits = changes.filter { (key, value) -> value.isNotBlank() && value != state.features[key] }
        Button(onClick = { app.petModels.answerAvatar(dogId) }, enabled = images.size == 2 && edits.isEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text("Build 3D pet")
        }
        if (state.drawsLeft > 0) OutlinedButton(onClick = { app.petModels.answerAvatar(dogId, edits) },
            enabled = images.size == 2, modifier = Modifier.fillMaxWidth()) { Text("Draw again · ${state.drawsLeft} left") }
    }
}
