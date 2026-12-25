package de.protokollki.ui.screens

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import android.Manifest
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.PhotoCamera
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.TemplateChoice
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.HowToReg
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.audio.Recorder
import de.protokollki.data.AppSettings
import de.protokollki.engine.LiveState
import de.protokollki.engine.LiveTranscriber
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.export.isFormal
import de.protokollki.ui.components.TemplateSheet
import de.protokollki.ui.components.applyTemplate
import de.protokollki.ui.components.templateIcon
import de.protokollki.ui.components.formatClock
import de.protokollki.ui.hasPermission
import de.protokollki.ui.openAppSettings
import de.protokollki.ui.theme.RecordRed
import de.protokollki.ui.theme.RecordingBgBottom
import de.protokollki.ui.theme.RecordingBgTop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow

@Composable
fun RecordingScreen(
    onFinished: (meetingId: String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val rec by Recorder.state.collectAsStateWithLifecycle()
    val live by LiveTranscriber.state.collectAsStateWithLifecycle()

    // Bildschirm während der Aufnahme anlassen
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    var meetingId by rememberSaveable { mutableStateOf(Recorder.state.value.meetingId) }
    var permissionDenied by remember { mutableStateOf(false) }
    var startError by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var sawActive by remember { mutableStateOf(false) }
    var showAgenda by remember { mutableStateOf(false) }
    var showParticipants by remember { mutableStateOf(false) }
    var showTemplates by remember { mutableStateOf(false) }
    var showConsent by remember { mutableStateOf(false) }
    remember { ConsentCapture.install() }   // „Einwilligung erfassen“ im Aufnahme-Hinweis (DatenschutzUi.kt)
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val current = meetings.firstOrNull { it.id == (rec.meetingId ?: meetingId) }
    val agenda = current?.agenda.orEmpty()
    val template = current?.templateChoice ?: AppSettings.state.value.defaultChoice

    // Live-Hinweis „TOP noch offen“: Tagesordnung mit der Live-Mitschrift abgleichen (AgendaCoverage, abschaltbar)
    val assistant by de.protokollki.assistent.AssistantSettings.state.collectAsStateWithLifecycle()
    val coverage by de.protokollki.assistent.AgendaCoverage.state.collectAsStateWithLifecycle()
    val coverageId = rec.meetingId ?: meetingId
    LaunchedEffect(live.text, agenda, coverageId, assistant.liveAgenda) {
        val id = coverageId
        if (assistant.liveAgenda && id != null && agenda.isNotEmpty() && live.meetingId == id && live.text.isNotBlank()) {
            withContext(Dispatchers.Default) { de.protokollki.assistent.AgendaCoverage.update(id, agenda, live.text) }
        }
    }

    fun startRecording() {
        try {
            val phone = Recorder.requestPhoneCall
            val id = Recorder.start(context)
            meetingId = id
            ConsentNotice.onRecordingStarted(id)
            // Neue Besprechung: Standardvorlage übernehmen (pro Aufnahme über „Vorlage“ änderbar); Telefonat: eigene Vorlage
            runCatching {
                applyTemplate(context, id, if (phone) TemplateChoice(ProtocolTemplate.TELEFONAT)
                    else AppSettings.state.value.defaultChoice, chosen = phone)
            }
            // „Aufnahme mit dieser Tagesordnung starten“ aus der Vorbereitung (AssistantUi)
            de.protokollki.ui.screens.AssistantUi.pendingAgenda.value?.let { (title, items) ->
                de.protokollki.ui.screens.AssistantUi.pendingAgenda.value = null
                MeetingRepository.update(id) { m -> m.copy(agenda = items, title = title.trim().ifEmpty { m.title }) }
            }
            permissionDenied = false
            startError = if (Recorder.state.value.active) null
            else MeetingRepository.get(id)?.error ?: tr("Die Aufnahme konnte nicht gestartet werden.")
        } catch (e: Exception) {
            startError = e.message ?: tr("Die Aufnahme konnte nicht gestartet werden.")
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) startRecording() else permissionDenied = true }

    // Einwilligungs-Hinweis vor dem Start (abschaltbar); bis dahin wird nichts aufgenommen
    var consentOk by rememberSaveable { mutableStateOf(!ConsentNotice.needed(Recorder.state.value.active)) }
    LaunchedEffect(consentOk) {
        if (!consentOk) return@LaunchedEffect
        val s = Recorder.state.value
        if (s.active) {
            meetingId = s.meetingId
        } else if (hasPermission(context, Manifest.permission.RECORD_AUDIO)) {
            startRecording()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Aufnahme wurde von außen beendet (z. B. über die Benachrichtigung)
    LaunchedEffect(rec.active) {
        if (rec.active) {
            sawActive = true
            if (rec.meetingId != null) meetingId = rec.meetingId
        } else if (sawActive && !leaving) {
            leaving = true
            val id = meetingId
            if (id != null) onFinished(id) else onBack()
        }
    }

    val stop: () -> Unit = {
        if (!leaving) {
            leaving = true
            val id = rec.meetingId ?: meetingId
            runCatching { Recorder.stop(context) }
            if (id != null) onFinished(id) else onBack()
        }
    }

    val discard: () -> Unit = {
        if (!leaving) {
            leaving = true
            val id = rec.meetingId ?: meetingId
            val autoBefore = AppSettings.state.value.autoProcess
            // Verwerfen soll keine Verarbeitung auslösen
            if (autoBefore) AppSettings.update { it.copy(autoProcess = false) }
            Recorder.discardRequested = true
            runCatching { Recorder.stop(context) }
            CoroutineScope(Dispatchers.Main).launch {
                // Warten, bis der Aufnahme-Thread die Datei abgeschlossen hat
                var waited = 0
                while (id != null && waited < 6000 &&
                    MeetingRepository.get(id)?.status == MeetingStatus.RECORDING
                ) {
                    delay(100); waited += 100
                }
                delay(300)
                if (id != null) runCatching { MeetingRepository.delete(id) }
                if (autoBefore) AppSettings.update { it.copy(autoProcess = true) }
                Recorder.discardRequested = false
            }
            onBack()
        }
    }

    val markMoment: () -> Unit = {
        val sec = Recorder.mark()
        if (sec != null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            Toast.makeText(context, trf("Stelle markiert ({0})", formatClock((sec * 1000).toLong())), Toast.LENGTH_SHORT).show()
        }
    }
    val noteCtrl = remember { NoteController() }

    BackHandler { onBack() }   // Aufnahme läuft im Hintergrund weiter

    val bigFont = LocalDensity.current.fontScale >= 1.5f
    // Querformat/niedrige Fenster: kleinere Uhr und weniger Abstand, damit Uhr und Knöpfe sich nicht überdecken
    val lowHeight = LocalConfiguration.current.screenHeightDp < 480
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(RecordingBgTop, RecordingBgBottom)))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Kopfzeile
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.Filled.KeyboardArrowDown,
                        contentDescription = tr("Minimieren"),
                        tint = Color.White,
                    )
                }
                Text(
                    tr("Neue Aufnahme"),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                RecordingBriefingButton(current)   // Vorbereitung „Für die nächste Sitzung“ (AssistantUi.kt)
                Row(
                    modifier = Modifier
                        .padding(end = 12.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.10f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.Lock, contentDescription = if (bigFont) tr("Nur auf diesem Gerät") else null,
                        tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(12.dp),
                    )
                    // Ab 150 % Schrift nur das Schloss: sonst verdrängte das Etikett den Titel
                    // (ein Buchstabe pro Zeile) und schob „Fertig“ aus dem Bild
                    if (!bigFont) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            tr("Nur auf diesem Gerät"),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (permissionDenied || startError != null) {
                PermissionOrErrorView(
                    error = startError,
                    onRetry = {
                        if (hasPermission(context, Manifest.permission.RECORD_AUDIO)) startRecording()
                        else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onOpenSettings = { openAppSettings(context) },
                    onBack = onBack,
                    modifier = Modifier.weight(1f),
                )
            } else {
                // Mittelteil scrollbar: auf kleinen Handys wurden Etiketten und Tipp sonst oben/unten abgeschnitten
                // bzw. lagen unter den Knöpfen „Markieren/Notiz/Foto“
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val minH = maxHeight
                val narrow = maxWidth < 360.dp
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .heightIn(min = minH)
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    StatusPill(active = rec.active, paused = rec.paused)
                    Spacer(Modifier.height(if (lowHeight) 8.dp else 20.dp))
                    // Uhr wächst höchstens bis 130 % mit der Systemschrift (bei 200 % brach „00:10:04“ sonst um)
                    val fs = LocalDensity.current.fontScale.coerceAtLeast(0.5f)
                    val clockBase = if (lowHeight) 44f else if (narrow) 52f else 64f
                    Text(
                        formatClock(rec.elapsedMs),
                        color = Color.White,
                        fontSize = (clockBase * fs.coerceAtMost(1.3f) / fs).sp,
                        maxLines = 1,
                        softWrap = false,
                        fontWeight = FontWeight.Light,
                        style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
                    )
                    val liveId = rec.meetingId ?: meetingId
                    val showLive = liveId != null && live.meetingId == liveId && (live.running || live.text.isNotEmpty())
                    // K15: bei großer Schrift kleinere Wellenform, damit die Etiketten ohne Scrollen sichtbar bleiben
                    val bigFont = fs > 1.3f
                    val compact = showLive || bigFont
                    Spacer(Modifier.height(if (bigFont) 12.dp else if (compact) 24.dp else 40.dp))
                    Waveform(
                        levels = rec.levels,
                        paused = rec.paused || !rec.active,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (bigFont) 40.dp else if (compact) 100.dp else 150.dp)
                            .padding(horizontal = 24.dp),
                    )
                    Spacer(Modifier.height(if (bigFont) 12.dp else 24.dp))
                    // Einstellungen dieser Aufnahme als Etiketten nebeneinander (vorher vier Zeilen untereinander)
                    androidx.compose.foundation.layout.FlowRow(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                    // S1 (Laienprüfung 13.12.): Teilnehmende gleich hier, nicht erst nach der Aufnahme.
                    // K15 (Fable 20.12.): als erstes Etikett, bei großer Schrift lag es sonst unter dem sichtbaren Bereich
                    ParticipantsPill(
                        participants = current?.participants.orEmpty(),
                        enabled = current != null,
                        onClick = { showParticipants = true },
                    )
                    TemplatePill(
                        template = template,
                        enabled = (rec.meetingId ?: meetingId) != null,
                        onClick = { showTemplates = true },
                    )
                    // Besprechungssprache: antippen wechselt Deutsch → Englisch → (Standardsprache) → automatisch
                    val langCode = current?.language ?: AppSettings.state.value.language
                    LanguagePill(
                        code = langCode,
                        enabled = current != null,
                        onClick = {
                            val opts = quickLanguageCycle(AppSettings.state.value.language).let { if (langCode in it) it else it + langCode }
                            val next = opts[(opts.indexOf(langCode) + 1).mod(opts.size)]
                            current?.let { c -> MeetingRepository.update(c.id) { it.copy(language = next) } }
                        },
                    )
                    AgendaPill(
                        agenda = agenda,
                        formal = template.isFormal,
                        enabled = (rec.meetingId ?: meetingId) != null,
                        onClick = { showAgenda = true },
                    )
                    ConsentPill(
                        consent = current?.consent,
                        enabled = current != null,
                        onClick = { showConsent = true },
                    )
                    }
                    if (showLive && assistant.liveAgenda && agenda.isNotEmpty()) {
                        LiveAgendaHint(agenda, coverage.indices(liveId, agenda))
                    }
                    OpenDecisionsPill(current)
                    RecordingComfortRow(meetingId = rec.meetingId ?: meetingId)
                    Spacer(Modifier.height(20.dp))
                    if (showLive) {
                        LiveTranscriptPanel(live)
                        CaptionsEntry()   // Vollbild-Untertitel (CaptionsScreen.kt)
                    } else if (rec.elapsedMs < 60_000) {
                        // Tipp nur in der ersten Minute: danach lief er auf dem S23+ unten aus dem Bild (P2026-12-59)
                        Text(
                            tr("Tipp: Legen Sie das Handy mittig zwischen die Teilnehmenden.") + "\n" +
                                tr("Sprechen Sie sich mit Namen an („Frau Meier, …“). So erkennt die App, wer spricht."),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.6f),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 40.dp),
                        )
                    }
                }
                }

                if (rec.phoneCall) PhoneModeBanner(rec.callOnDevice)
                else if (rec.micSilenced && !rec.paused) MicSilencedBanner()
                else if (rec.tooQuiet && !rec.paused) QuietBanner()
                // Markieren (lang drücken: mit Notiz), Notiz und Foto zur aktuellen Stelle
                // FlowRow: bei großer Schrift auf schmalen Handys lag „Foto“ sonst außerhalb des Bildes
                androidx.compose.foundation.layout.FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MarkButton(
                        count = rec.highlights.size,
                        enabled = rec.active,
                        onClick = markMoment,
                        onLongClick = { noteCtrl.markWithText(rec.elapsedMs / 1000f) },
                    )
                    ContextChip(Icons.AutoMirrored.Filled.StickyNote2, tr("Notiz"), rec.active,
                        { noteCtrl.addText(rec.elapsedMs / 1000f) }, "recNote")
                    ContextChip(Icons.Filled.PhotoCamera, tr("Foto"), rec.active,
                        { noteCtrl.addPhoto(rec.elapsedMs / 1000f) }, "recPhoto")
                }

                // Bedienelemente
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, bottom = if (lowHeight) 8.dp else 36.dp, top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.Top,
                ) {
                    RoundControl(
                        icon = Icons.Filled.Delete,
                        label = tr("Verwerfen"),
                        enabled = rec.active,
                        onClick = { confirmDiscard = true },
                    )
                    StopControl(enabled = rec.active, onClick = stop)
                    AnimatedContent(targetState = rec.paused, label = "pauseResume") { paused ->
                        RoundControl(
                            icon = if (paused) Icons.Filled.Mic else Icons.Filled.Pause,
                            label = if (paused) tr("Fortsetzen") else tr("Pause"),
                            enabled = rec.active,
                            onClick = { if (paused) Recorder.resume() else Recorder.pause() },
                        )
                    }
                }
            }
        }
    }

    if (!consentOk) ConsentDialog(onAccept = { consentOk = true }, onCancel = onBack)

    val agendaMeetingId = rec.meetingId ?: meetingId
    // Im Aufnahme-Hinweis „Einwilligung erfassen“ gewählt: nach dem Start das Blatt öffnen (gesprochen braucht die Aufnahme)
    LaunchedEffect(rec.active, agendaMeetingId) {
        if (rec.active && agendaMeetingId != null && ConsentCapture.takePending()) showConsent = true
    }
    if (showConsent && agendaMeetingId != null) {
        ConsentSheet(meetingId = agendaMeetingId, onDismiss = { showConsent = false })
    }
    NoteDialogs(noteCtrl, agendaMeetingId, onMark = { at ->
        Recorder.mark(at)?.let { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
    })
    if (showParticipants && agendaMeetingId != null) {
        ParticipantsSheet(meetingId = agendaMeetingId, onDismiss = { showParticipants = false })
    }
    if (showAgenda && agendaMeetingId != null) {
        AgendaSheet(meetingId = agendaMeetingId, onDismiss = { showAgenda = false })
    }
    if (showTemplates && agendaMeetingId != null) {
        TemplateSheet(
            selected = template,
            onSelect = { t ->
                showTemplates = false
                applyTemplate(context, agendaMeetingId, t)
            },
            onDismiss = { showTemplates = false },
        )
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
            title = { Text(tr("Aufnahme verwerfen?")) },
            text = { Text(tr("Die bisherige Aufnahme wird gelöscht und kann nicht wiederhergestellt werden.")) },
            confirmButton = {
                TextButton(
                    onClick = { confirmDiscard = false; discard() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(tr("Verwerfen")) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text(tr("Weiter aufnehmen")) }
            },
        )
    }
}

/**
 * Live-Mitschrift während der Aufnahme: dezent, scrollt mit dem neuesten Text mit. Mit Live-Sprechern
 * ([LiveState.lines]) je Abschnitt der vorläufige Sprecher. Der endgültige Text (mit Sprechern)
 * entsteht bei der Verarbeitung.
 */
@Composable
fun LiveTranscriptPanel(state: LiveState, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    // Neuer Text: ans Ende scrollen
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.maxValue }.collect { scroll.animateScrollTo(it) }
    }
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (state.speakersOn) tr("Live-Mitschrift · vorläufig, Sprecher geschätzt")
                else tr("Live-Mitschrift · vorläufig, ohne Sprecher"),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.5f),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            state.pausedReason?.let {
                Text(
                    trf("pausiert: {0}", it),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.5f),
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = 0.05f))
                // Oben weich ausblenden: älterer Text verschwindet nach oben
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        Brush.verticalGradient(0f to Color.Transparent, 0.35f to Color.Black),
                        blendMode = BlendMode.DstIn,
                    )
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                if (state.lines.isNotEmpty()) liveSpeakerText(state.lines, Color.White.copy(alpha = 0.95f))
                else androidx.compose.ui.text.AnnotatedString(state.text.ifEmpty { tr("Der Text erscheint nach etwa einer halben Minute …") }),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = if (state.text.isEmpty()) 0.45f else 0.72f),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .testTag("liveText"),
            )
        }
    }
}

@Composable
private fun StatusPill(active: Boolean, paused: Boolean) {
    val pulse = rememberInfiniteTransition(label = "dot")
    val a by pulse.animateFloat(
        initialValue = 1f, targetValue = 0.2f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "dotAlpha",
    )
    val live = active && !paused
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(10.dp)
                .scale(if (live) 0.8f + 0.2f * a else 1f)
                .clip(CircleShape)
                .background(
                    if (live) RecordRed.copy(alpha = a.coerceAtLeast(0.35f))
                    else Color.White.copy(alpha = 0.5f)
                )
        )
        Spacer(Modifier.width(8.dp))
        Text(
            when {
                !active -> tr("Wird gestartet …")
                paused -> tr("Pausiert")
                else -> tr("Aufnahme läuft")
            },
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
        )
    }
}

/** Live-Wellenform: neueste Pegel rechts, ältere verblassen nach links. */
@Composable
private fun Waveform(levels: List<Float>, paused: Boolean, modifier: Modifier = Modifier) {
    val barColor = if (paused) Color.White.copy(alpha = 0.35f) else Color(0xFFB4B0FF)
    val accent = if (paused) Color.White.copy(alpha = 0.35f) else Color.White
    Canvas(modifier = modifier) {
        val barW = 4.dp.toPx()
        val gap = 3.dp.toPx()
        val step = barW + gap
        val count = (size.width / step).toInt().coerceAtLeast(1)
        val data = if (levels.size >= count) levels.takeLast(count)
        else List(count - levels.size) { 0f } + levels
        val midY = size.height / 2f
        val minH = 3.dp.toPx()
        data.forEachIndexed { i, raw ->
            val lvl = raw.coerceIn(0f, 1f).toDouble().pow(0.6).toFloat()
            val h = (lvl * size.height * 0.95f).coerceAtLeast(minH)
            val age = i.toFloat() / count            // 0 = alt, 1 = neu
            val alpha = 0.25f + 0.75f * age
            val color = if (i >= count - 3) accent else barColor
            drawRoundRect(
                color = color.copy(alpha = color.alpha * alpha),
                topLeft = Offset(i * step, midY - h / 2f),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

/** Beschriftung der Bedienknöpfe wächst höchstens bis 130 % mit (bei 200 % brach „Pause“ sonst in „Paus/e“ um). */
@Composable
private fun cappedLabel(style: androidx.compose.ui.text.TextStyle): androidx.compose.ui.text.TextStyle {
    val fs = LocalDensity.current.fontScale.coerceAtLeast(0.5f)
    val cap = fs.coerceAtMost(1.3f) / fs
    return style.copy(
        fontSize = if (style.fontSize.isUnspecified) style.fontSize else style.fontSize * cap,
        lineHeight = if (style.lineHeight.isUnspecified) style.lineHeight else style.lineHeight * cap,
    )
}

@Composable
private fun RoundControl(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .padding(top = 12.dp)
                .size(64.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (enabled) 0.12f else 0.05f))
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon, contentDescription = label,
                tint = Color.White.copy(alpha = if (enabled) 1f else 0.4f),
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = cappedLabel(MaterialTheme.typography.labelMedium), color = Color.White.copy(alpha = 0.75f),
            maxLines = 1, softWrap = false)
    }
}

/** „Markieren“: wichtige Stelle während der Aufnahme kennzeichnen (fließt ins Protokoll ein). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MarkButton(count: Int, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
                       onLongClick: (() -> Unit)? = null) {
    Row(
        modifier = modifier
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(50))
            .background(Color(0xFFFFC857).copy(alpha = if (enabled) 0.95f else 0.35f))
            .combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onLongClick,
                onLongClickLabel = tr("Markieren mit Notiz"))
            .testTag("markButton")
            .padding(horizontal = 22.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.Bookmark, contentDescription = null,
            tint = Color(0xFF2B2100), modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            if (count == 0) tr("Markieren") else tr("Markieren") + " · $count",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF2B2100),
        )
    }
}

/** Kleiner Knopf neben „Markieren“ (Notiz, Foto). */
@Composable
private fun ContextChip(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit, tag: String) {
    Row(
        modifier = Modifier
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = if (enabled) 0.14f else 0.06f))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = Color.White)
    }
}

/** Telefonat-Modus: Hinweis zur Lautsprecher-Aufnahme bzw. Warnung bei Anruf auf diesem Handy. */
@Composable
private fun PhoneModeBanner(callOnDevice: Boolean) {
    Row(
        modifier = Modifier
            .padding(horizontal = 24.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background((if (callOnDevice) Color(0xFFB91C1C) else Color.White).copy(alpha = if (callOnDevice) 0.85f else 0.10f))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("phoneBanner"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Call, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            if (callOnDevice) tr("Auf diesem Handy läuft ein Anruf: Android lässt dabei keine Aufnahme zu. Bitte das Gespräch auf einem anderen Gerät über Lautsprecher führen oder die Anrufaufnahme der Telefon-App importieren.")
            else tr("Telefonat (Lautsprecher): Gespräch auf einem anderen Gerät laut stellen und dieses Handy daneben legen."),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
        )
    }
}

/** Android liefert nur Stille (Anruf angenommen, andere App nutzt das Mikrofon). Verschwindet, sobald es wieder frei ist. */
@Composable
private fun MicSilencedBanner() {
    Row(
        modifier = Modifier
            .padding(horizontal = 24.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFFB91C1C).copy(alpha = 0.85f))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("micSilencedBanner"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Call, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            tr("Das Mikrofon wird gerade von einem Anruf oder einer anderen App benutzt. So lange nimmt Android nur Stille auf. Die Aufnahme läuft danach von selbst weiter."),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
        )
    }
}

/** Sprache dauerhaft sehr leise (QuietDetector): Handy näher legen. Verschwindet von selbst, sobald es lauter ist. */
@Composable
private fun QuietBanner() {
    Row(
        modifier = Modifier
            .padding(horizontal = 24.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFFB45309).copy(alpha = 0.85f))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("quietBanner"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Filled.VolumeDown, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            tr("Die Aufnahme ist sehr leise. Bitte das Handy näher an die Sprechenden legen."),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
        )
    }
}

@Composable
private fun StopControl(enabled: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.12f))
                .padding(6.dp)
                .clip(CircleShape)
                .background(if (enabled) RecordRed else RecordRed.copy(alpha = 0.4f))
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color.White)
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(tr("Fertig"), style = cappedLabel(MaterialTheme.typography.labelLarge), color = Color.White,
            maxLines = 1, softWrap = false)
    }
}

@Composable
private fun PermissionOrErrorView(
    error: String?,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.MicOff, contentDescription = null, tint = Color.White, modifier = Modifier.size(44.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text(
            if (error != null) tr("Aufnahme nicht möglich") else tr("Mikrofon-Zugriff benötigt"),
            style = MaterialTheme.typography.headlineSmall,
            color = Color.White,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            error ?: (tr("Um Besprechungen aufzunehmen, braucht Protokoll KI Zugriff auf das Mikrofon. Die Aufnahme wird ausschließlich auf diesem Gerät gespeichert und verarbeitet.")),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text(tr("Erneut versuchen")) }
        Spacer(Modifier.height(8.dp))
        if (error == null) {
            OutlinedButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                Text(tr("App-Einstellungen öffnen"), color = Color.White)
            }
        }
        TextButton(onClick = onBack) { Text(tr("Zurück"), color = Color.White.copy(alpha = 0.8f)) }
    }
}

/** Vorlage der laufenden Aufnahme: „Vorlage: Allgemein ▾“, antippen öffnet die Auswahl. */
@Composable
private fun TemplatePill(template: TemplateChoice, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.10f))
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)   // K14: Tippfläche ≥ 48 dp wie „Wer ist dabei?“
            .padding(start = 16.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(templateIcon(template), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            trf("Vorlage: {0}", tr(template.label)),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
        )
        Icon(
            Icons.Filled.ArrowDropDown, contentDescription = tr("Vorlage ändern"),
            tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(20.dp),
        )
    }
}

/** Besprechungssprache der laufenden Aufnahme: „Besprechungssprache: Deutsch“. */
@Composable
private fun LanguagePill(code: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.10f))
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)   // K14: Tippfläche ≥ 48 dp wie „Wer ist dabei?“
            .padding(horizontal = 16.dp, vertical = 9.dp)
            .testTag("recordingLanguage"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Translate, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            trf("Besprechungssprache: {0}", meetingLanguageLabel(code)),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
        )
    }
}

/** Tagesordnung während der Aufnahme: Knopf + kompakte Liste der TOPs. */
/** Einwilligung während der Aufnahme erfassen (DatenschutzUi.kt). */
@Composable
private fun ConsentPill(consent: de.protokollki.data.MeetingConsent?, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.10f))
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)   // K14: Tippfläche ≥ 48 dp wie „Wer ist dabei?“
            .padding(horizontal = 16.dp, vertical = 9.dp)
            .testTag("recConsent"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (consent == null) Icons.Filled.Add else Icons.Filled.HowToReg,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(consentChipLabel(consent), style = MaterialTheme.typography.labelLarge, color = Color.White,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AgendaPill(agenda: List<String>, formal: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.10f))
                .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
                .heightIn(min = 48.dp)   // K14: Tippfläche ≥ 48 dp wie „Wer ist dabei?“
                .padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (agenda.isEmpty()) Icons.Filled.Add else Icons.Filled.FormatListNumbered,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                when (agenda.size) {
                    0 -> if (formal) tr("Sitzungsdaten & Tagesordnung") else tr("Tagesordnung hinzufügen")
                    1 -> tr("Tagesordnung · 1 TOP")
                    else -> trf("Tagesordnung · {0} TOPs", agenda.size)
                },
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
            )
        }
        if (agenda.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            agenda.take(3).forEachIndexed { i, top ->
                Text(
                    "${i + 1}. $top",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 48.dp, vertical = 1.dp),
                )
            }
            if (agenda.size > 3) {
                Text(
                    trf("… und {0} weitere", agenda.size - 3),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.5f),
                )
            }
        }
    }
}
