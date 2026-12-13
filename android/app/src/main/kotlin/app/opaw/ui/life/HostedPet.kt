package app.opaw.ui.life

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.util.Log
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.opaw.services.*
import app.opaw.ui.rememberApp
import app.opaw.ui.home.RoomPose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The app's own origin for the 3D pet page; nothing on it reaches the network. */
private const val PET_HOST = "appassets.androidplatform.net"

/**
 * The 3D pet, alive: the rig from opaw-avatar-service (assets/pet-view) in a WebView, with the
 * pet's model served from this phone. [demo] shows the debug build's bundled pet instead.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun HostedPet(
    dogId: String,
    modifier: Modifier,
    demo: Boolean = false,
    portrait: Boolean = false,
    pose: RoomPose? = null,
    scale: Float = 1f,
    night: Boolean = false,
    toy: Boolean = false,
    water: Boolean = true,
    fallback: @Composable () -> Unit = {},
) {
    val app = rememberApp()
    val context = LocalContext.current
    val state = app.petModels.state(dogId)
    val owner = state.avatarOwner
    key(dogId, owner, state.jobId, app.pack.userId, demo, portrait) {
        var model by remember { mutableStateOf<File?>(null) }
        var problem by remember { mutableStateOf<String?>(null) }
        val useDemo = demo && avatarDemo
        LaunchedEffect(Unit) {
            if (useDemo || owner == null || owner != app.pack.userId || state.jobId == null) return@LaunchedEffect
            try {
                model = app.pack.avatarModel(context, owner, dogId, state.jobId)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                problem = e.message ?: "Couldn’t download the 3D pet."
            }
        }
        // What the page needs to live in the room: the care pose, the pet's size and what's in the room.
        val room = if (portrait) "{portrait:true,night:$night}" else pose?.let { "{pose:'${it.name}',scale:${scale.coerceIn(0.3f, 1f)},night:$night,toy:$toy,water:$water}" }
        val latestRoom by rememberUpdatedState(room)
        fun applyPose(view: WebView) {
            val shown = latestRoom ?: return
            view.evaluateJavascript("window.opawRoom = $shown", null)
        }
        val source: (() -> java.io.InputStream)? = when {
            useDemo -> { { context.assets.open("pet-view/demo.glb") } }
            else -> model?.let { file -> { file.inputStream() } }
        }
        if (source == null) {
            val shown = problem
            if (shown == null) fallback()
            else Box(modifier) { ProblemText(shown, Modifier.align(Alignment.Center)) }
        } else Box(modifier) {
            var petView by remember { mutableStateOf<WebView?>(null) }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PetWebView(ctx).apply {
                        // Match the Compose box. Left as wrap-content, the page's viewport has no
                        // height and the 3D pet is drawn into a canvas 0 pixels tall.
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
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
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                                petAsset(ctx, request, source)
                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) problem = "3D view didn’t load: ${error.description}"
                            }
                        }
                        if (portrait) petView = this
                        loadUrl("https://$PET_HOST/pet-view/index.html" + if (portrait) "#portrait" else "")
                    }
                },
                update = { view -> applyPose(view) },
                onReset = null,
                onRelease = { petView = null; it.destroy() },
            )
            if (portrait) {
                Box(Modifier.matchParentSize().semantics { contentDescription = "Pet your dog" }
                    .clickable(interactionSource = null, indication = null) {
                        petView?.evaluateJavascript("window.lovedUntil = performance.now() + 1900", null)
                    })
            }
            problem?.let { ProblemText(it, Modifier.align(Alignment.Center)) }
        }
    }
}

/** The pet's WebView covers the room but takes no touches: they go to the room's spots and the pet pager. */
private class PetWebView(context: android.content.Context) : WebView(context) {
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = false
    override fun dispatchTouchEvent(event: MotionEvent) = false
}

@Composable
private fun ProblemText(text: String, modifier: Modifier) =
    Text(text, modifier.padding(8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

/** The page and script from assets/pet-view, the pet's model as model.glb; anything else is refused. */
private fun petAsset(context: android.content.Context, request: WebResourceRequest, model: () -> java.io.InputStream): WebResourceResponse {
    val url = request.url
    val refuse = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), "".byteInputStream())
    if (url.scheme != "https" || url.host != PET_HOST || request.method != "GET") return refuse
    return when (url.path) {
        "/pet-view/index.html" -> WebResourceResponse("text/html", "utf-8", context.assets.open("pet-view/index.html"))
        "/pet-view/view.js" -> WebResourceResponse("text/javascript", "utf-8", context.assets.open("pet-view/view.js"))
        "/pet-view/model.glb" -> WebResourceResponse("model/gltf-binary", null, model())
        else -> refuse
    }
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
