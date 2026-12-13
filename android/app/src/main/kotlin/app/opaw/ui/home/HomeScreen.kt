package app.opaw.ui.home

import android.content.Intent
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import app.opaw.ui.care.PendingLog
import app.opaw.ui.care.RepeatLogConfirmation
import app.opaw.services.avatarDemo
import app.opaw.ui.life.HostedPet
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import app.opaw.ui.components.PawsFx
import kotlinx.coroutines.delay
import app.opaw.ui.onboarding.OrangeButton
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.style.TextOverflow
import app.opaw.core.CareNeed
import app.opaw.core.CareReport
import app.opaw.data.CareEvent
import app.opaw.services.CareRecorder
import app.opaw.ui.AppTab
import app.opaw.ui.LocalSelectTab
import app.opaw.ui.welcome.WelcomeOfferBar
import java.time.Instant
import java.time.ZoneId
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.opaw.ui.profile.JoinCodeDialog
import app.opaw.core.CareKind
import app.opaw.core.CareTier
import app.opaw.core.MoodEngine
import app.opaw.data.Dog
import app.opaw.data.DogData
import app.opaw.services.Premium
import app.opaw.ui.LocalNavigator
import app.opaw.ui.Route
import app.opaw.ui.care.rememberNow
import app.opaw.ui.components.DesignIcon
import app.opaw.ui.components.GhostCycle
import app.opaw.ui.components.Icon
import app.opaw.ui.components.Action
import app.opaw.ui.components.Ink
import app.opaw.ui.components.LoopMotion
import app.opaw.ui.components.MiniFace
import app.opaw.ui.components.floatingShadow
import app.opaw.ui.components.pressable
import app.opaw.ui.components.rememberHaptics
import app.opaw.ui.components.rememberPetImage
import app.opaw.ui.components.rememberPhoto
import app.opaw.ui.profile.AddDogSheet
import app.opaw.ui.rememberApp
import app.opaw.ui.theme.Opaw
import app.opaw.ui.theme.opaw
import app.opaw.ui.theme.whiteCard
import kotlinx.coroutines.launch
import java.io.File

/** How the avatar moves: a bouncy bob, a slow breath, or a droop. */
val CareTier.motion: LoopMotion
    get() = when (this) {
        CareTier.THRIVING -> LoopMotion.BOB
        CareTier.OKAY -> LoopMotion.BREATHE
        CareTier.NEEDS_YOU -> LoopMotion.DROOP
    }

/** One portrait per pet, followed by the add-pet page. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen() {
    val app = rememberApp()
    val navigator = LocalNavigator.current
    val selectTab = LocalSelectTab.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val loaded by app.pets.collectAsStateWithLifecycle()
    // Wait for the saved selection before creating the pager, including when returning from another tab.
    val selection = remember(app) { app.settings.activeDogId.map { it.orEmpty() } }
    val activeId by selection.collectAsStateWithLifecycle(null)
    val latestId by rememberUpdatedState(activeId)
    var addSource by remember { mutableStateOf<PhotoSource?>(null) }
    var showJoin by remember { mutableStateOf(false) }
    val all = loaded ?: return
    if (all.isEmpty()) {
        AddPetPage(
            first = true, locked = false,
            onAdd = { scope.launch { app.settings.setAddingPet(true) } },
            onJoin = { showJoin = true },
        ) { navigator.push(Route.Paywall) }
        if (showJoin) JoinCodeDialog(app) { showJoin = false }
        return
    }

    if (activeId == null) return
    val pager = rememberPagerState(initialPage = all.indexOfFirst { it.dog.id == activeId }.coerceAtLeast(0)) { all.size + 1 }
    val addPage = all.size
    val previewId = rememberSaveable {
        all.firstOrNull { it.dog.name.equals("Hela", ignoreCase = true) }?.dog?.id
            ?: all[pager.currentPage.coerceIn(0, all.lastIndex)].dog.id
    }
    LaunchedEffect(pager, all.map { it.dog.id }) {
        snapshotFlow { pager.settledPage }.collect { page ->
            val dog = all.getOrNull(page)?.dog ?: return@collect
            if (dog.id != latestId) {
                app.settings.setActiveDog(dog.id)
                haptics.select()
            }
        }
    }
    val current = all.getOrNull(pager.currentPage) ?: all.firstOrNull { it.dog.id == activeId } ?: all.first()

    Box(Modifier.fillMaxSize()) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
            val data = all.getOrNull(page)
            if (data != null) {
                PortraitPage(
                    data,
                    openToday = { navigator.push(Route.Today(data.dog.id)) },
                    openDecorate = { navigator.push(Route.Decorate(data.dog.id)) },
                    openWalk = { selectTab(AppTab.ACTIVITY) },
                    previewByDefault = data.dog.id == previewId,
                    openStudio = { navigator.push(Route.Studio(data.dog.id)) },
                )
            } else {
                AddPetPage(first = false, locked = !Premium.isPremium, onAdd = { addSource = PhotoSource.CAMERA }, onJoin = null) { navigator.push(Route.Paywall) }
            }
        }
        // Top bar.
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp).padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                FamilyChip(all.map { it.dog }, current) { navigator.push(Route.FamilyTree(current.dog.id)) }
            }
            if (pager.currentPage != addPage) {
                ShareAvatarButton(current.dog)
                TopCircle("Settings", onClick = { navigator.push(Route.Profile(current.dog.id)) }) { Icon(DesignIcon.SETTINGS, size = 23.dp) }
            }
        }
        // A new level unlocks pieces in the shop (16d).
        if (pager.currentPage != addPage) LevelUpCard(current.dog.id) { navigator.push(Route.Decorate(current.dog.id)) }
    }

    addSource?.let { source -> AddDogSheet(source, onDismiss = { addSource = null }) }
}

/** Night is from nine in the evening until six, and always in dark mode. */
@Composable
private fun isNight(now: Instant): Boolean {
    val hour = now.atZone(ZoneId.systemDefault()).hour
    return hour >= 21 || hour < 6 || Opaw.colors.surface != Color.White
}

/** "breakfast", "lunch" or "dinner", by the time of day. */
private fun mealName(hour: Int) = when {
    hour < 11 -> "breakfast"
    hour < 16 -> "lunch"
    else -> "dinner"
}

/** How the pet is, in a few words, and the colour of its dot: "Happy · fed and walked". */
private fun moodLine(report: CareReport, night: Boolean, meal: String): Pair<String, Color> = when (report.needs.firstOrNull()) {
    null -> if (night) "Settled · all done today" to Color(0xFF34C759) else "Happy · fed and walked" to Action
    CareNeed.MEAL -> "Hungry · $meal is due" to Color(0xFFEC3013)
    CareNeed.MEDS -> "Waiting · meds are late" to Color(0xFFEC3013)
    CareNeed.WATER -> "Time for fresh water" to Color(0xFFEC3013)
    CareNeed.POTTY -> "Restless · needs to go out" to Color(0xFFEC3013)
    CareNeed.WALK -> "Bored · no walk yet today" to Color(0xFFF5B300)
}

/** A continuous backdrop keeps the silhouette legible in both themes. */
@Composable
private fun Modifier.portraitLight(night: Boolean): Modifier = background(
    Brush.verticalGradient(
        if (night) listOf(Color(0xFF242236), Color(0xFF534357), Color(0xFF241F29))
        else listOf(Color(0xFFFFF8EE), Color(0xFFFFE4C6), Color(0xFFFFF7EF))
    )
)

@Composable
private fun PortraitPage(data: DogData, previewByDefault: Boolean, openToday: () -> Unit, openDecorate: () -> Unit, openWalk: () -> Unit, openStudio: () -> Unit) {
    val app = rememberApp()
    val colors = Opaw.colors
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val now = rememberNow()
    val dog = data.dog
    val report = data.careReport(now)
    val mood = MoodEngine.mood(data.careSnapshot(now), now)
    val image = rememberPetImage(dog)
    val model = app.petModels.state(dog.id)
    val hasModel = model.isReady && model.avatarOwner != null && model.avatarOwner == app.pack.userId
    var showHela by rememberSaveable(dog.id, hasModel) { mutableStateOf(previewByDefault && !hasModel) }
    val preview = avatarDemo && showHela && !hasModel
    val live = preview || hasModel
    val night = isNight(now)
    val hour = now.atZone(ZoneId.systemDefault()).hour
    val meal = mealName(hour)

    var pending by remember(dog.id) { mutableStateOf<PendingLog?>(null) }
    fun log(kind: CareKind) {
        val save: () -> Unit = {
            haptics.tap()
            app.scope.launch { app.toasts.show(CareRecorder.log(app, CareEvent(dogId = dog.id, kindRaw = kind.raw))) }
        }
        val warning = CareRecorder.repeatWarning(kind, title = kind.title, data = data)
        if (warning == null) save() else pending = PendingLog(warning, save)
    }
    RepeatLogConfirmation(pending) { pending = null }
    val room = app.paws.state(dog.id)
    val ink = if (night) Color.White else colors.ink
    val (line, dot) = moodLine(report, night, meal)
    BoxWithConstraints(Modifier.fillMaxSize().portraitLight(night).statusBarsPadding().navigationBarsPadding()
        .padding(top = 70.dp, bottom = 98.dp)) {
        val available = maxHeight.coerceAtLeast(410.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = available),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).pressable(onClick = openToday)) {
                    Text(dog.name, style = opaw(36.sp, FontWeight.Black), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(8.dp).background(dot, CircleShape))
                        Text(line, style = opaw(14.sp, FontWeight.Bold), color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                var shownPaws by remember(dog.id) { mutableIntStateOf(PawsFx.shown[dog.id] ?: room.paws) }
                val bump = remember(dog.id) { Animatable(1f) }
                val density = LocalDensity.current.density
                LaunchedEffect(dog.id, room.paws) {
                    try {
                        if (room.paws > shownPaws) {
                            // Let the toast slide in first, so the coins leave from its "+5".
                            delay(380)
                            val gained = room.paws - shownPaws
                            var first = true
                            PawsFx.burst(dog.id, gained, density) { share ->
                                shownPaws += share
                                if (first) haptics.select()
                                first = false
                                scope.launch { bump.snapTo(1.22f); bump.animateTo(1f, spring(dampingRatio = 0.4f, stiffness = 500f)) }
                            }
                        }
                    } finally {
                        shownPaws = room.paws
                        PawsFx.shown[dog.id] = room.paws
                    }
                }
                DisposableEffect(dog.id) { onDispose { PawsFx.targets.remove(dog.id) } }
                PawsChip(
                    shownPaws, night,
                    Modifier.semantics { contentDescription = "Paws and room decorations" }
                        .pressable(onClick = openDecorate).graphicsLayer { scaleX = bump.value; scaleY = bump.value },
                    coin = Modifier.onGloballyPositioned { PawsFx.targets[dog.id] = it.boundsInRoot().center },
                )
            }
            Box(Modifier.fillMaxWidth().height((available - 154.dp).coerceAtLeast(220.dp)).drawBehind {
                val center = Offset(size.width / 2, size.height * 0.9f)
                val radius = size.minDimension * 0.39f
                scale(1f, 0.16f, center) {
                    drawCircle(Brush.radialGradient(listOf(Color(0x49361C12), Color.Transparent), center, radius), radius, center)
                }
            }, contentAlignment = Alignment.Center) {
                if (live) {
                    HostedPet(dog.id, Modifier.fillMaxSize(), demo = preview, portrait = true, night = night) {
                        LivingPhoto(image, mood, Modifier.fillMaxSize())
                    }
                } else PetAvatar(dog, image, mood, Modifier.fillMaxSize().padding(12.dp))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).whiteCard().padding(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                @Composable
                fun Shortcut(title: String, icon: DesignIcon, action: () -> Unit) {
                    Column(Modifier.weight(1f).pressable(onClick = action).padding(vertical = 9.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(icon, size = 22.dp, tint = colors.brandText)
                        Text(title, style = opaw(13.sp, FontWeight.ExtraBold), color = colors.ink)
                    }
                }
                Shortcut("Meal", DesignIcon.MEAL) { log(CareKind.MEAL) }
                Shortcut("Water", DesignIcon.WATER) { log(CareKind.WATER) }
                Shortcut("Walk", DesignIcon.ACTIVITY, openWalk)
                Shortcut("Today", DesignIcon.CALENDAR, openToday)
            }
            if (avatarDemo) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fun chip(action: () -> Unit) = Modifier.pressable(onClick = action).padding(12.dp)
                    Text("3D Studio", chip(openStudio), color = ink, style = opaw(14.sp))
                    if (!hasModel) Text(if (preview) "Show my pet" else "Preview Hela", chip { showHela = !showHela }, color = ink, style = opaw(14.sp))
                }
            } else WelcomeOfferBar(Modifier.padding(horizontal = 20.dp).padding(top = 12.dp))
        }
    }
}

@Composable
private fun AddPetPage(first: Boolean, locked: Boolean, onAdd: () -> Unit, onJoin: (() -> Unit)?, onPremium: () -> Unit) {
    val night = Opaw.colors.surface != Color.White
    val ink = Opaw.colors.ink
    val add = if (locked) onPremium else onAdd
    Column(Modifier.fillMaxSize().portraitLight(night).statusBarsPadding().navigationBarsPadding()
        .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(top = if (first) 48.dp else 90.dp, bottom = 112.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        GhostCycle(Modifier.size(210.dp))
        Text(if (first) "Meet your first pet" else "Add another pet", style = opaw(30.sp, FontWeight.Black), color = ink, textAlign = TextAlign.Center)
        Text(if (locked) "Premium lets you care for more than one pet." else "Start with a photo. Track care, walks and memories together.",
            style = opaw(16.sp), color = ink, textAlign = TextAlign.Center)
        if (first) PawsChip(50, night)
        WelcomeOfferBar()
        OrangeButton(
            when {
                locked -> "Try Premium free for 7 days"
                first -> "Add your first pet"
                else -> "Add a pet"
            },
            onClick = add,
        )
        if (onJoin != null) {
            Text(
                "Have an invite code?", style = opaw(15.sp, FontWeight.ExtraBold), color = ink, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().pressable(onClick = onJoin).padding(8.dp),
            )
        }
    }
}

enum class PhotoSource { CAMERA, LIBRARY }

/** A 48pt circle used in the Home top bar. */
@Composable
private fun TopCircle(label: String, size: Int = 48, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(size.dp).semantics { contentDescription = label }.pressable(onClick = onClick).floatingShadow().background(Opaw.colors.surface, CircleShape), contentAlignment = Alignment.Center) { content() }
}

/** Shares the pet's sticker image. */
@Composable
private fun ShareAvatarButton(dog: Dog) {
    val context = LocalContext.current
    TopCircle("Share pet", onClick = {
        val path = dog.cutoutPath ?: dog.photoPath
        val send = Intent(Intent.ACTION_SEND)
        if (path != null) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(context.filesDir, path))
            send.setType(if (path.endsWith(".png")) "image/png" else "image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            send.setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Meet ${dog.name} on Opaw.")
        }
        context.startActivity(Intent.createChooser(send, null))
    }) { Icon(DesignIcon.SHARE, size = 22.dp) }
}

/** The design's family chip: two faces, "Family" and a chevron. */
@Composable
private fun FamilyChip(dogs: List<Dog>, current: DogData, onClick: () -> Unit) {
    val colors = Opaw.colors
    val paths = dogs.take(2).map { it.cutoutPath ?: it.photoPath }.toMutableList()
    if (paths.size < 2) current.dog.relatives.firstOrNull()?.let { paths += it.photoPath }
    while (paths.size < 2) paths += null
    Row(
        Modifier.height(48.dp).pressable(onClick = onClick).floatingShadow().background(colors.surface, CircleShape).padding(start = 8.dp, end = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy((-16).dp)) {
            paths.forEachIndexed { index, path -> MiniFace(rememberPhoto(path, 200), size = 34.dp, fill = if (index == 0) colors.chip else colors.track) }
        }
        Text("Family", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false), style = opaw(15.sp, FontWeight.ExtraBold), color = colors.ink)
        Icon(DesignIcon.CHEVRON_RIGHT, size = 16.dp)
    }
}

/** Text with a thick white outline, like a sticker label. */
@Composable
fun OutlinedText(text: String, modifier: Modifier = Modifier, size: Int = 28) {
    val style = opaw(size.sp, FontWeight.Black)
    Box(modifier) {
        for ((dx, dy) in listOf(3 to 0, -3 to 0, 0 to 3, 0 to -3, 2 to 2, -2 to -2, 2 to -2, -2 to 2)) {
            Text(text, style = style, color = Color.White, modifier = Modifier.padding(start = (3 + dx).dp, top = (3 + dy).dp))
        }
        Text(text, style = style.copy(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.15f), androidx.compose.ui.geometry.Offset(0f, 12f), 10f)),
            color = Ink, modifier = Modifier.padding(start = 3.dp, top = 3.dp))
    }
}

