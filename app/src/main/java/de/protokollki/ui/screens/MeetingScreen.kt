package de.protokollki.ui.screens

import de.protokollki.ui.components.ActionSheet
import de.protokollki.ui.components.SheetItem
import de.protokollki.ui.components.SheetSection
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Check

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.audio.Recorder
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingNote
import de.protokollki.engine.MeetingContext
import de.protokollki.data.MeetingRepository
import de.protokollki.data.MeetingStatus
import de.protokollki.data.ProtocolMode
import de.protokollki.data.ProtocolTemplate
import de.protokollki.data.TemplateChoice
import de.protokollki.ui.components.sameAs
import de.protokollki.export.chairRole
import de.protokollki.export.isFormal
import de.protokollki.ui.components.TemplateChip
import de.protokollki.ui.components.TemplateSheet
import de.protokollki.ui.components.applyTemplate
import de.protokollki.ui.components.templateIcon
import de.protokollki.data.Segment
import de.protokollki.engine.MindMap
import de.protokollki.engine.ModelManager
import de.protokollki.engine.VoiceProfiles
import de.protokollki.export.AudioExport
import de.protokollki.export.ExportFormat
import de.protokollki.export.ExtraFormat
import de.protokollki.export.Exporter
import de.protokollki.service.ProcessingService
import de.protokollki.tts.ReadAloud
import de.protokollki.ui.components.NO_GERMAN_VOICE_MESSAGE
import de.protokollki.ui.components.QuoteCard
import de.protokollki.ui.components.ReadAloudBar
import de.protokollki.ui.components.ReadAloudErrorDialog
import de.protokollki.ui.components.UiScope
import de.protokollki.ui.components.startReadAloud
import de.protokollki.ui.components.MetaItem
import de.protokollki.ui.components.PlayerBar
import de.protokollki.ui.components.SpeakerAvatar
import de.protokollki.ui.components.formatDate
import de.protokollki.ui.components.formatDurationWords
import de.protokollki.ui.components.formatTime
import de.protokollki.ui.components.rememberPlayer
import de.protokollki.ui.components.speakersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAB_SUMMARY = "summary"
private const val TAB_TRANSCRIPT = "transcript"
private const val TAB_TASKS = "tasks"

@Composable
fun MeetingScreen(
    meetingId: String,
    onBack: () -> Unit,
    onOpenRecording: () -> Unit,
    onOpenSettings: () -> Unit = {},
    initialTab: String? = null,
    onOpenMeeting: (String) -> Unit = {},
    initialSegment: Int = -1,
) {
    val meetings by MeetingRepository.meetings.collectAsStateWithLifecycle()
    val meeting = meetings.firstOrNull { it.id == meetingId }
    var left by remember { mutableStateOf(false) }
    var seen by remember { mutableStateOf(false) }
    val leave: () -> Unit = {
        if (!left) {
            left = true
            onBack()
        }
    }

    // Besprechung fehlt (gelöscht oder ungültige ID) -> zurück
    LaunchedEffect(meeting == null) {
        if (meeting == null) {
            delay(if (seen) 0L else 1500L)
            if (MeetingRepository.get(meetingId) == null) leave()
        } else {
            seen = true
        }
    }

    if (meeting == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    MeetingContent(
        m = meeting,
        onBack = leave,
        onOpenRecording = onOpenRecording,
        onOpenSettings = onOpenSettings,
        initialTab = if (initialSegment >= 0) TAB_TRANSCRIPT else initialTab,
        onOpenMeeting = onOpenMeeting,
        initialSegment = initialSegment,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun MeetingContent(
    m: Meeting,
    onBack: () -> Unit,
    onOpenRecording: () -> Unit,
    onOpenSettings: () -> Unit,
    initialTab: String?,
    onOpenMeeting: (String) -> Unit,
    initialSegment: Int = -1,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val ms by remember { ModelManager.state }.collectAsStateWithLifecycle()
    val rec by Recorder.state.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var showTitleDialog by remember { mutableStateOf(false) }
    var speakerToEdit by remember { mutableStateOf<Int?>(null) }
    var segmentToReassign by remember { mutableStateOf<Int?>(null) }
    var showCountDialog by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var exportMenu by remember { mutableStateOf(false) }
    var anonymized by rememberSaveable { mutableStateOf(false) }
    var showAgenda by remember { mutableStateOf(false) }
    var showSensitive by remember { mutableStateOf(false) }
    var showConsent by remember { mutableStateOf(false) }     // DatenschutzUi.kt
    var showRedact by remember { mutableStateOf(false) }
    var showLanguage by remember { mutableStateOf(false) }
    var showTemplates by remember { mutableStateOf(false) }
    var showSendToPc by remember { mutableStateOf(false) }
    var showSendToTeam by remember { mutableStateOf(false) }
    var showVersionSheet by remember { mutableStateOf(false) }
    var showFachsystem by remember { mutableStateOf(false) }
    var showMindmap by rememberSaveable { mutableStateOf(false) }
    var showAudioShare by remember { mutableStateOf(false) }
    var showFreigabe by rememberSaveable(m.id) { mutableStateOf(false) }   // FreigabeScreen.kt
    var showHistory by rememberSaveable(m.id) { mutableStateOf(false) }    // HistoryScreen.kt
    var leichteMissing by remember { mutableStateOf(false) }
    var segmentHandled by rememberSaveable(m.id) { mutableStateOf(false) }
    var quoteRef by remember { mutableStateOf<Int?>(null) }
    var lastQuote by remember { mutableIntStateOf(-1) }
    var highlightRef by remember { mutableIntStateOf(-1) }
    var ttsError by remember { mutableStateOf<String?>(null) }
    var ttsAttempt by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    val ra by ReadAloud.state.collectAsStateWithLifecycle()
    // Bearbeiten von Hand (EditSheets.kt)
    var editRequest by remember { mutableStateOf<EditRequest?>(null) }
    val edits = remember(m.id) { EditController(m.id, snackbar, scope) }

    val busy = m.isBusy
    val recordingThis = rec.active && rec.meetingId == m.id
    val locked = m.isLocked   // freigegeben: Bearbeiten gesperrt
    val canRegenerate = m.segments.isNotEmpty() && !busy && ms.installed &&
        m.status != MeetingStatus.RECORDING && !locked
    val canReadAloud = !m.summary.isEmpty || m.tasks.isNotEmpty()
    val canEditAgenda = !busy && !locked && (m.status == MeetingStatus.RECORDED || m.status == MeetingStatus.DONE ||
        m.status == MeetingStatus.ERROR)
    val canEdit = !busy && m.status != MeetingStatus.RECORDING && !locked
    val onEdit: ((EditRequest) -> Unit)? = if (canEdit) ({ r -> editRequest = r }) else null
    // Weitere Fassungen (VersionsSection.kt): nur aus einem fertigen Protokoll
    val canCreateVersion = !busy && m.status == MeetingStatus.DONE && m.segments.isNotEmpty() &&
        (!m.summary.isEmpty || m.mode == ProtocolMode.WORT)

    // Fehler beim Vorlesen (z. B. keine deutsche Stimme) anzeigen
    val raError = ra.error?.takeIf { it.isNotBlank() }
    LaunchedEffect(raError, ttsAttempt) { if (raError != null && ttsAttempt > 0) ttsError = raError }
    // Zitat-Karte blendet sich nach einigen Sekunden aus
    LaunchedEffect(quoteRef) {
        if (quoteRef != null) {
            delay(9000)
            quoteRef = null
        }
    }
    LaunchedEffect(highlightRef) {
        if (highlightRef >= 0) {
            delay(2500)
            highlightRef = -1
        }
    }

    // ---------------------------------------------------------------- Player
    val player = rememberPlayer(m.audioFile, enabled = m.status != MeetingStatus.RECORDING && !m.audioDeleted)
    val segments by rememberUpdatedState(m.segments)
    val activeIndex by remember(player) {
        derivedStateOf {
            val p = player ?: return@derivedStateOf -1
            if (!p.playing && p.positionMs == 0) -1 else findSegment(segments, p.positionMs)
        }
    }

    // ---------------------------------------------------------------- Aktionen
    fun regenerate() {
        // Handänderungen im Protokoll: erst fragen, ob sie erhalten bleiben sollen
        if (MeetingRepository.get(m.id)?.hasProtocolEdits == true) editRequest = EditRequest.Regenerate
        else ProcessingService.regenerate(context, m.id)
    }

    fun offerRegenerate(message: String) {
        val hasProtocol = !m.summary.isEmpty || m.tasks.isNotEmpty()
        if (!hasProtocol || !ms.installed || m.isBusy) {
            scope.launch { snackbar.showSnackbar(message) }
            return
        }
        scope.launch {
            val r = snackbar.showSnackbar(
                message = trf("{0} Protokoll mit den neuen Namen aktualisieren?", message),
                actionLabel = tr("Neu erstellen"),
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (r == SnackbarResult.ActionPerformed) regenerate()
        }
    }

    fun changeTemplate(t: TemplateChoice) {
        if (t.sameAs(m.templateChoice)) return
        val hasProtocol = !m.summary.isEmpty || m.tasks.isNotEmpty()
        val offer = hasProtocol && canRegenerate
        applyTemplate(context, m.id, t)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (offer) {
                val r = snackbar.showSnackbar(
                    message = trf("Vorlage „{0}“ gewählt. Protokoll danach neu gliedern?", tr(t.label)),
                    actionLabel = tr("Protokoll neu erstellen"),
                    withDismissAction = true,
                    duration = SnackbarDuration.Long,
                )
                if (r == SnackbarResult.ActionPerformed) regenerate()
            } else {
                snackbar.showSnackbar(trf("Vorlage „{0}“ gewählt.", tr(t.label)))
            }
        }
    }

    fun changeLanguage(code: String) {
        if (code == m.language) return
        val hasProtocol = !m.summary.isEmpty || m.tasks.isNotEmpty()
        val offer = hasProtocol && canRegenerate && m.segments.isNotEmpty()
        // Protokollsprache fremdsprachiger Besprechungen nach der Einstellung (Deutsch oder Originalsprache)
        val protocol = de.protokollki.engine.Lang.known(code)?.let {
            de.protokollki.engine.ProtocolLanguage.decide(it, de.protokollki.data.AppSettings.state.value.protocolOriginal)
        } ?: ""
        MeetingRepository.update(m.id) { it.copy(language = code, protocolLanguage = protocol) }
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (offer) {
                val r = snackbar.showSnackbar(
                    message = tr("Besprechungssprache geändert. Protokoll in der neuen Sprache neu erstellen?"),
                    actionLabel = tr("Protokoll neu erstellen"),
                    withDismissAction = true,
                    duration = SnackbarDuration.Long,
                )
                if (r == SnackbarResult.ActionPerformed) regenerate()
            } else {
                snackbar.showSnackbar(trf("Besprechungssprache: {0}", meetingLanguageLabel(code)))
            }
        }
    }

    fun process(count: Int) {
        MeetingRepository.update(m.id) { it.copy(expectedSpeakers = count, error = null) }
        ProcessingService.process(context, m.id)
    }

    fun changeMode(mode: ProtocolMode) {
        if (mode == m.mode) return
        MeetingRepository.update(m.id) { it.copy(mode = mode) }
        if (mode == ProtocolMode.ERGEBNIS && m.summary.isEmpty && canRegenerate) regenerate()
    }

    /** Quellenbeleg: Stelle abspielen (ohne Tabwechsel) und das Zitat kurz einblenden. */
    fun cite(ref: Int) {
        val seg = m.segments.getOrNull(ref) ?: return
        if (player != null && player.ready) {
            if (ra.active && !ra.paused) ReadAloud.pause()
            player.playFrom(seg.start)
        }
        lastQuote = ref
        quoteRef = ref
    }

    fun toggleReadAloud() {
        if (ra.active) {
            ReadAloud.stop()
        } else {
            player?.pause()
            ttsAttempt++
            try {
                startReadAloud(context, m)
            } catch (e: Exception) {
                ttsError = e.message ?: NO_GERMAN_VOICE_MESSAGE
            }
        }
    }

    fun shareNow(f: ExportFormat, anon: Boolean) {
        share(context, m, f, anon)
    }

    // ---------------------------------------------------------------- Tabs
    val tabs = if (m.mode == ProtocolMode.WORT) listOf(TAB_TRANSCRIPT, TAB_TASKS)
    else listOf(TAB_SUMMARY, TAB_TRANSCRIPT, TAB_TASKS)
    var selectedTabKey by rememberSaveable(m.id) {
        mutableStateOf(if (initialTab != null && initialTab in tabs) initialTab else tabs.first())
    }
    var lastMode by rememberSaveable(m.id) { mutableStateOf(m.mode) }
    LaunchedEffect(m.mode) {
        if (m.mode != lastMode) {
            lastMode = m.mode
            selectedTabKey = tabs.first()
        }
    }

    fun showInTranscript(ref: Int) {
        quoteRef = null
        highlightRef = ref
        selectedTabKey = TAB_TRANSCRIPT
        scope.launch {
            delay(60)
            // Elemente vor dem Transkript: Kopf, Modus, Status, Reiter, Abstand, Hinweis (= 6).
            // Ein Element früher ansteuern, damit der Beitrag nicht unter den Reitern liegt.
            runCatching { listState.animateScrollToItem((6 + ref - 1).coerceAtLeast(0)) }
        }
    }
    val selectedTab = if (selectedTabKey in tabs) selectedTabKey else tabs.first()

    // Sprung aus „Fragen an alle Besprechungen“: Transkript an der Fundstelle öffnen und abspielen
    val currentPlayer by rememberUpdatedState(player)
    LaunchedEffect(m.id, initialSegment) {
        if (segmentHandled || initialSegment < 0) return@LaunchedEffect
        val seg = m.segments.getOrNull(initialSegment) ?: return@LaunchedEffect
        segmentHandled = true
        delay(250)
        showInTranscript(initialSegment)
        if (!m.audioDeleted) {
            val ready = withTimeoutOrNull(4000) {
                snapshotFlow { currentPlayer?.ready == true }.first { it }
            }
            val p = currentPlayer
            if (ready == true && p != null) {
                if (ReadAloud.state.value.active) ReadAloud.pause()
                p.playFrom(seg.start)
            }
        }
    }
    val openTasks = m.tasks.count { !it.done }
    // Belege je Satz (gespeichert oder frisch berechnet), einmal je Stand der Besprechung
    val evidence = de.protokollki.ui.components.rememberEvidence(m)
    val hasContent = m.segments.isNotEmpty() || m.status == MeetingStatus.DONE
    val noteCtrl = remember { NoteController() }
    // Zeitpunkt neuer Notizen: Stelle im Player, sonst Ende der Aufnahme
    val noteAt: () -> Float = {
        val pos = player?.positionMs ?: 0
        if (pos > 0) pos / 1000f else m.durationSec
    }
    val jumpToNote: (MeetingNote) -> Unit = { n ->
        val ref = MeetingContext.segmentAt(m.segments, n.atSec)
        if (ref >= 0) showInTranscript(ref)
    }
    // Mindmap als Alternative zur Listenansicht der Zusammenfassung (ohne weiteren KI-Aufruf)
    val mindMapAvailable = remember(m.mode, m.title, m.summary, m.tasks) { MindMap.available(m) }
    var showMindMap by rememberSaveable(m.id) { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            MediumTopAppBar(
                title = {
                    Row(
                        modifier = Modifier.clickable { showTitleDialog = true },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // L1 (Laienprüfung 13.12.): ausgeklappt bis zu zwei Zeilen statt „Teambesprechung Wohngrup…“,
                        // eingeklappt (beim Scrollen) eine Zeile
                        Text(
                            m.title.ifBlank { tr("Besprechung") },
                            maxLines = if (scrollBehavior.state.collapsedFraction > 0.5f) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Filled.Edit, contentDescription = tr("Titel ändern"),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Zurück"))
                    }
                },
                actions = {
                    if (canReadAloud) {
                        IconButton(onClick = { toggleReadAloud() }) {
                            Icon(
                                if (ra.active) Icons.Filled.StopCircle else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = if (ra.active) tr("Vorlesen beenden") else tr("Vorlesen"),
                                tint = if (ra.active) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                            )
                        }
                    }
                    IconButton(
                        onClick = { exportMenu = true; menuOpen = true },
                        enabled = m.status != MeetingStatus.RECORDING,
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = tr("Teilen"))
                    }
                    Box {
                        IconButton(onClick = { exportMenu = false; menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = tr("Mehr"))
                        }
                        if (menuOpen) ActionSheet(
                            title = if (exportMenu) tr("Exportieren & teilen") else m.title.ifBlank { tr("Besprechung") },
                            onDismiss = { menuOpen = false },
                        ) {
                            if (exportMenu) {
                                // M3 (Laienprüfung 13.12.): ein klarer Schalter fürs Schwärzen, darunter die genaue Auswahl;
                                // oben die Formate, die Laien brauchen, Fachformate eingeklappt
                                var techFormats by remember { mutableStateOf(false) }
                                SheetItem(
                                    text = {
                                        Column {
                                            Text(tr("Namen schwärzen"))
                                            Text(
                                                tr("Namen und Klientendaten in allen Formaten unten unkenntlich machen"),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Filled.VisibilityOff, contentDescription = null) },
                                    trailingIcon = {
                                        Switch(
                                            checked = anonymized,
                                            onCheckedChange = { anonymized = it },
                                            modifier = Modifier.padding(start = 8.dp),
                                        )
                                    },
                                    onClick = { anonymized = !anonymized },
                                )
                                SheetItem(
                                    text = { Text(tr("Genau auswählen, was geschwärzt wird …")) },
                                    leadingIcon = { Icon(Icons.Filled.Tune, contentDescription = null) },
                                    onClick = { menuOpen = false; showRedact = true },
                                    modifier = Modifier.testTag("shareRedacted"),
                                )
                                SheetSection(tr("Als Datei"))
                                ExportFormat.entries.filter { it != ExportFormat.MARKDOWN }.forEach { f ->
                                    SheetItem(
                                        text = { Text(if (anonymized) trf("{0} (anonymisiert)", tr(f.label)) else tr(f.label)) },
                                        leadingIcon = { Icon(exportIcon(f), contentDescription = null) },
                                        onClick = {
                                            menuOpen = false
                                            shareNow(f, anonymized)
                                        },
                                    )
                                }
                                val extras = ExtraFormat.entries.filter { it.available(m) }
                                val technical = setOf(ExtraFormat.SRT, ExtraFormat.VTT, ExtraFormat.MINDMAP_SVG)
                                SheetSection(tr("Weitere Formate"))
                                extras.filter { it !in technical }.forEach { f ->
                                    SheetItem(
                                        text = { Text(if (anonymized) trf("{0} (anonymisiert)", tr(f.label)) else tr(f.label)) },
                                        leadingIcon = { Icon(extraIcon(f), contentDescription = null) },
                                        onClick = {
                                            menuOpen = false
                                            shareExtraAsync(context, scope, m, f, anonymized)
                                        },
                                    )
                                }
                                if (!m.summary.isEmpty) {
                                    SheetItem(
                                        text = { Text(tr("In Leichter Sprache")) },
                                        leadingIcon = { Icon(Icons.Filled.Accessibility, contentDescription = null) },
                                        onClick = {
                                            menuOpen = false
                                            val v = LeichteSprache.version(m)
                                            if (v != null) LeichteSprache.share(context, scope, m, v) else leichteMissing = true
                                        },
                                        modifier = Modifier.testTag("shareEasyLanguage"),
                                    )
                                }
                                ServiceShareMenuItem(m) { menuOpen = false }
                                if (AudioExport.available(m)) {
                                    SheetItem(
                                        text = {
                                            Column {
                                                Text(tr("Aufnahme (Audio)"))
                                                Text(
                                                    tr("enthält Stimmen – nicht anonymisierbar"),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        },
                                        leadingIcon = { Icon(Icons.Filled.AudioFile, contentDescription = null) },
                                        onClick = {
                                            menuOpen = false
                                            player?.pause()
                                            showAudioShare = true
                                        },
                                    )
                                }
                                SheetItem(
                                    text = { Text(tr("Fachformate (Markdown, Untertitel, SVG)")) },
                                    leadingIcon = { Icon(Icons.Filled.Code, contentDescription = null) },
                                    trailingIcon = {
                                        Icon(if (techFormats) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
                                    },
                                    onClick = { techFormats = !techFormats },
                                    modifier = Modifier.testTag("shareTechFormats"),
                                )
                                if (techFormats) {
                                    SheetItem(
                                        text = { Text(if (anonymized) trf("{0} (anonymisiert)", tr(ExportFormat.MARKDOWN.label)) else tr(ExportFormat.MARKDOWN.label)) },
                                        leadingIcon = { Icon(exportIcon(ExportFormat.MARKDOWN), contentDescription = null) },
                                        onClick = {
                                            menuOpen = false
                                            shareNow(ExportFormat.MARKDOWN, anonymized)
                                        },
                                    )
                                    ExtraFormat.entries.filter { it.available(m) && it in setOf(ExtraFormat.SRT, ExtraFormat.VTT, ExtraFormat.MINDMAP_SVG) }.forEach { f ->
                                        SheetItem(
                                            text = { Text(if (anonymized) trf("{0} (anonymisiert)", tr(f.label)) else tr(f.label)) },
                                            leadingIcon = { Icon(extraIcon(f), contentDescription = null) },
                                            onClick = {
                                                menuOpen = false
                                                shareExtraAsync(context, scope, m, f, anonymized)
                                            },
                                        )
                                    }
                                }
                            } else {
                                // M4 (Laienprüfung 13.12.): nur das Häufige sichtbar, Seltenes unter „Weitere Aktionen“ (vorher rund 20 Einträge)
                                var moreActions by remember { mutableStateOf(false) }
                                SheetItem(
                                    text = { Text(tr("Exportieren / Teilen")) },
                                    leadingIcon = { Icon(Icons.Filled.Share, contentDescription = null) },
                                    trailingIcon = { Icon(Icons.Filled.ChevronRight, contentDescription = null) },
                                    enabled = m.status != MeetingStatus.RECORDING,
                                    onClick = { exportMenu = true },
                                )
                                SheetItem(
                                    text = { Text(tr("Text kopieren")) },
                                    leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        copyText(context, m)
                                    },
                                )
                                SheetSection(tr("Weiterverarbeiten"))
                                SheetItem(
                                    text = { Text(tr("Weitere Fassung erstellen")) },
                                    leadingIcon = { Icon(Icons.Filled.Layers, contentDescription = null) },
                                    enabled = canCreateVersion,
                                    onClick = { menuOpen = false; showVersionSheet = true },
                                    modifier = Modifier.testTag("versionsMenu"),
                                )
                                SheetItem(
                                    text = { Text(tr("Ins Fachsystem")) },
                                    leadingIcon = { Icon(Icons.Filled.LocalHospital, contentDescription = null) },
                                    enabled = m.status != MeetingStatus.RECORDING,
                                    onClick = { menuOpen = false; showFachsystem = true },
                                    modifier = Modifier.testTag("menuFachsystem"),
                                )
                                SheetItem(
                                    text = { Text(tr("Ins Team geben")) },
                                    leadingIcon = { Icon(Icons.Filled.Groups, contentDescription = null) },
                                    enabled = m.status == MeetingStatus.DONE && !busy,
                                    onClick = { menuOpen = false; showSendToTeam = true },
                                )
                                SheetItem(
                                    text = { Text(tr("Am PC auswerten")) },
                                    leadingIcon = { Icon(Icons.Filled.Computer, contentDescription = null) },
                                    enabled = m.status != MeetingStatus.RECORDING && !busy,
                                    onClick = { menuOpen = false; showSendToPc = true },
                                )
                                SheetSection(tr("Bearbeiten"))
                                SheetItem(
                                    text = { Text(tr("Titel ändern")) },
                                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                    enabled = !locked,
                                    onClick = { menuOpen = false; showTitleDialog = true },
                                )
                                SheetItem(
                                    text = { Text(tr("Notiz hinzufügen")) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.StickyNote2, contentDescription = null) },
                                    enabled = m.status != MeetingStatus.RECORDING,
                                    onClick = { menuOpen = false; noteCtrl.addText(noteAt()) },
                                )
                                SheetItem(
                                    text = { Text(tr("Foto anhängen")) },
                                    leadingIcon = { Icon(Icons.Filled.PhotoCamera, contentDescription = null) },
                                    enabled = m.status != MeetingStatus.RECORDING,
                                    onClick = { menuOpen = false; noteCtrl.addPhoto(noteAt()) },
                                )
                                SheetItem(
                                    text = { Text(tr("Freigabe & Unterschrift")) },
                                    leadingIcon = { Icon(Icons.Filled.Verified, contentDescription = null) },
                                    trailingIcon = {
                                        Text(
                                            approvalStatusLabel(m.approval.status),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    enabled = m.status != MeetingStatus.RECORDING,
                                    onClick = { menuOpen = false; showFreigabe = true },
                                )
                                SheetItem(
                                    text = { Text(tr("Weitere Aktionen")) },
                                    leadingIcon = { Icon(Icons.Filled.MoreHoriz, contentDescription = null) },
                                    trailingIcon = { Icon(if (moreActions) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null) },
                                    onClick = { moreActions = !moreActions },
                                    modifier = Modifier.testTag("moreActions"),
                                )
                                if (moreActions) {
                                    if (ExtraFormat.MINDMAP_PNG.available(m)) {
                                        SheetItem(
                                            text = { Text(tr("Mindmap anzeigen")) },
                                            leadingIcon = { Icon(Icons.Filled.AccountTree, contentDescription = null) },
                                            onClick = { menuOpen = false; showMindmap = true },
                                        )
                                    }
                                    SheetItem(
                                        text = { Text(tr("Vorlage ändern")) },
                                        leadingIcon = { Icon(templateIcon(m.templateChoice), contentDescription = null) },
                                        trailingIcon = {
                                            Text(
                                                tr(m.templateChoice.label),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        enabled = !busy,
                                        onClick = { menuOpen = false; showTemplates = true },
                                    )
                                    if (canEditAgenda) {
                                        SheetItem(
                                            text = {
                                                Text(
                                                    if (m.templateChoice.isFormal) tr("Sitzungsdaten & Tagesordnung")
                                                    else tr("Tagesordnung bearbeiten")
                                                )
                                            },
                                            leadingIcon = { Icon(Icons.Filled.FormatListNumbered, contentDescription = null) },
                                            onClick = { menuOpen = false; showAgenda = true },
                                        )
                                    }
                                    SheetItem(
                                        text = { Text(trf("Besprechungssprache: {0}", meetingLanguagesLabel(m))) },
                                        leadingIcon = { Icon(Icons.Filled.Translate, contentDescription = null) },
                                        enabled = !busy && m.status != MeetingStatus.RECORDING,
                                        onClick = { menuOpen = false; showLanguage = true },
                                        modifier = Modifier.testTag("meetingLanguageMenu"),
                                    )
                                    if (canEdit && m.segments.isNotEmpty()) {
                                        SheetItem(
                                            text = { Text(tr("Überall ersetzen")) },
                                            leadingIcon = { Icon(Icons.Filled.FindReplace, contentDescription = null) },
                                            onClick = { menuOpen = false; editRequest = EditRequest.Replace() },
                                        )
                                    }
                                    SheetItem(
                                        text = { Text(tr("Sensible Daten")) },
                                        leadingIcon = { Icon(Icons.Filled.VisibilityOff, contentDescription = null) },
                                        enabled = m.status != MeetingStatus.RECORDING,
                                        onClick = { menuOpen = false; showSensitive = true },
                                    )
                                    SheetItem(
                                        text = { Text(tr("Verlauf")) },
                                        leadingIcon = { Icon(Icons.Filled.History, contentDescription = null) },
                                        onClick = { menuOpen = false; showHistory = true },
                                    )
                                    SheetItem(
                                        text = { Text(tr("Protokoll neu erstellen")) },
                                        leadingIcon = { Icon(Icons.Filled.AutoAwesome, contentDescription = null) },
                                        enabled = canRegenerate,
                                        onClick = { menuOpen = false; regenerate() },
                                    )
                                    SheetItem(
                                        text = { Text(tr("Neu transkribieren")) },
                                        leadingIcon = { Icon(Icons.Filled.GraphicEq, contentDescription = null) },
                                        enabled = !busy && ms.installed && m.status != MeetingStatus.RECORDING &&
                                            m.importedFrom == null && !m.audioDeleted && !locked,
                                        onClick = {
                                            menuOpen = false
                                            if (m.hasTranscriptEdits || m.hasProtocolEdits) {
                                                editRequest = EditRequest.Retranscribe { showCountDialog = true }
                                            } else showCountDialog = true
                                        },
                                    )
                                }
                                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                                SheetItem(
                                    text = { Text(tr("Löschen"), color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Filled.Delete, contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    onClick = { menuOpen = false; confirmDelete = true },
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
                expandedHeight = 136.dp,
            )
        },
        bottomBar = {
            Column {
                ReadAloudBar(navigationPadding = player == null)
                if (player != null) PlayerBar(player)
            }
        },
    ) { padding ->
      Box(Modifier.fillMaxSize()) {
        // Tablet/quer: Lesebreite begrenzen, sonst laufen Zeilen über die ganze Breite
        val side = de.protokollki.ui.components.extraSidePadding()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 24.dp,
                start = side,
                end = side,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                // Kopf kompakt: Datum, eine Zeile Etiketten (Vorlage, Protokollart, Einwilligung), Teilnehmende
                MeetingHeader(
                    m = m,
                    onSpeakerClick = { speakerToEdit = it },
                    onTemplateClick = if (busy) null else ({ showTemplates = true }),
                    onDetailsClick = { showAgenda = true },
                    modeEnabled = m.status != MeetingStatus.RECORDING && !locked,
                    onModeChange = { changeMode(it) },
                    onConsent = if (m.importedFrom == null) ({ showConsent = true }) else null,
                )
            }
            item(key = "status") {
                AnimatedVisibility(
                    visible = m.status != MeetingStatus.DONE,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    StatusSection(
                        m = m,
                        modelsInstalled = ms.installed,
                        recordingThis = recordingThis,
                        onOpenRecording = onOpenRecording,
                        onProcess = { process(it) },
                        onCancel = { ProcessingService.cancel(context, m.id) },
                        onRetry = {
                            if (m.segments.isEmpty()) process(m.expectedSpeakers) else regenerate()
                        },
                        onOpenModels = onOpenSettings,
                        onSendToPc = { showSendToPc = true },
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }

            if (m.approval.status != de.protokollki.data.ApprovalStatus.ENTWURF) {
                item(key = "approval") {
                    FreigabeBanner(m = m, onOpen = { showFreigabe = true }, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }

            // Noch ohne Transkript: Notizen und Fotos gleich hier (mit Transkript in der Zusammenfassung)
            if (!hasContent && m.status != MeetingStatus.RECORDING) {
                item(key = "notesEarly") {
                    NotesSection(m, noteCtrl, noteAt, onJump = null, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }

            if (hasContent) {
                stickyHeader(key = "tabs") {
                    Surface(color = MaterialTheme.colorScheme.background) {
                        // S3: bei großer Systemschrift dürfen die Reiter bis auf normale Größe schrumpfen (vorher „Proto… Trans…“),
                        // alle drei gleich groß
                        val tabFs = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
                        val tabSize = remember(tabFs, tabs) { mutableStateOf(androidx.compose.ui.unit.TextUnit.Unspecified) }
                        PrimaryTabRow(
                            selectedTabIndex = tabs.indexOf(selectedTab).coerceAtLeast(0),
                            containerColor = MaterialTheme.colorScheme.background,
                        ) {
                            tabs.forEach { key ->
                                Tab(
                                    selected = key == selectedTab,
                                    onClick = { selectedTabKey = key },
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            // verkleinert sich auf schmalen Handys / großer Schrift statt „Zusammenfas…“
                                            de.protokollki.ui.components.AutoShrinkText(
                                                when (key) {
                                                    // kurz, damit drei Reiter auch auf schmalen Handys lesbar bleiben
                                                    TAB_SUMMARY -> tr("Protokoll")
                                                    TAB_TRANSCRIPT -> when {
                                                        m.importedFrom != null -> tr("Originaltext")
                                                        m.mode == ProtocolMode.WORT -> tr("Wortprotokoll")
                                                        else -> tr("Transkript")
                                                    }
                                                    else -> tr("Aufgaben")
                                                },
                                                style = MaterialTheme.typography.titleSmall,
                                                minSize = (12f / tabFs).sp,
                                                sharedSize = tabSize,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            if (key == TAB_TASKS && openTasks > 0) {
                                                Spacer(Modifier.width(6.dp))
                                                Badge { Text("$openTasks") }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                item(key = "tabSpacer") { Spacer(Modifier.height(4.dp)) }

                when (selectedTab) {
                    TAB_SUMMARY -> {
                        if (mindMapAvailable) {
                            item(key = "summaryView") {
                                SummaryViewToggle(mindMap = showMindMap, onChange = { showMindMap = it })
                            }
                        }
                        if (mindMapAvailable && showMindMap) {
                            item(key = "mindmap") {
                                MindMapView(m = m, onJump = { cite(it) })
                            }
                        } else {
                            summaryItems(
                                m = m,
                                canGenerate = canRegenerate,
                                onGenerate = { regenerate() },
                                onCite = { cite(it) },
                                onEditAgenda = if (canEditAgenda) ({ showAgenda = true }) else null,
                                onOpenMindmap = { showMindmap = true },
                                onEdit = onEdit,
                                evidence = evidence,
                            )
                            if (!m.summary.isEmpty) versionsItems(m, canCreateVersion, { showVersionSheet = true }, evidence) { cite(it) }
                            if (m.highlights.isNotEmpty()) {
                                item(key = "marked") {
                                    MarkedSection(m, onCite = { cite(it) }, modifier = Modifier.padding(horizontal = 16.dp))
                                }
                            }
                            item(key = "notes") {
                                NotesSection(m, noteCtrl, noteAt, onJump = jumpToNote, modifier = Modifier.padding(horizontal = 16.dp))
                            }
                        }
                    }
                    TAB_TRANSCRIPT -> transcriptItems(
                        m = m,
                        activeIndex = if (highlightRef >= 0) highlightRef else activeIndex,
                        verbatim = m.mode == ProtocolMode.WORT,
                        onSeek = { seg -> player?.playFrom(seg.start) },
                        onLongPress = { idx -> if (canEdit) editRequest = EditRequest.SegmentActions(idx) },
                        onReplace = if (canEdit) ({ editRequest = EditRequest.Replace() }) else null,
                        notes = notesBySegment(m),
                        noteCtrl = noteCtrl,
                    )
                    else -> taskItems(
                        m = m,
                        onToggle = { idx ->
                            MeetingRepository.update(m.id) { cur ->
                                cur.copy(tasks = cur.tasks.mapIndexed { i, t ->
                                    if (i == idx) t.copy(done = !t.done) else t
                                })
                            }
                        },
                        onCite = { cite(it) },
                        onOpenMeeting = onOpenMeeting,
                        onEdit = onEdit,
                        evidence = evidence,
                    )
                }
                // Wortprotokoll hat keine Zusammenfassung: weitere Fassungen unter den Aufgaben
                if (selectedTab == TAB_TASKS && m.mode == ProtocolMode.WORT && m.segments.isNotEmpty()) {
                    versionsItems(m, canCreateVersion, { showVersionSheet = true }, evidence) { cite(it) }
                }
            }
        }

        // Zitat zum Quellenbeleg
        AnimatedVisibility(
            visible = quoteRef != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = padding.calculateBottomPadding() + 12.dp, start = 12.dp, end = 12.dp),
        ) {
            val shown = lastQuote
            if (shown >= 0) {
                QuoteCard(
                    m = m,
                    ref = shown,
                    onShowInTranscript = { showInTranscript(shown) },
                    onClose = { quoteRef = null },
                )
            }
        }
      }
    }

    // ---------------------------------------------------------------- Dialoge

    NoteDialogs(noteCtrl, m.id)
    EditHost(
        m = m,
        request = editRequest,
        edits = edits,
        onClose = { editRequest = null },
        onRequest = { editRequest = it },
        onReassign = { segmentToReassign = it },
    )

    if (showTitleDialog) {
        TitleDialog(
            current = m.title,
            onDismiss = { showTitleDialog = false },
            onSave = { t ->
                showTitleDialog = false
                if (t.isNotBlank()) MeetingRepository.update(m.id) { it.copy(title = t) }
            },
        )
    }

    speakerToEdit?.let { sid ->
        val canRemember = remember(m.id, sid) {
            runCatching { VoiceProfiles.canEnrollFromMeeting(m.id, sid) }.getOrDefault(false)
        }
        SpeakerDialog(
            meeting = m,
            speakerId = sid,
            canRememberVoice = canRemember,
            onDismiss = { speakerToEdit = null },
            onRename = { name, rememberVoice ->
                speakerToEdit = null
                MeetingRepository.update(m.id) { renameSpeaker(it, sid, name) }
                if (rememberVoice) {
                    val app = context.applicationContext
                    val meetingId = m.id
                    UiScope.launch {
                        val result = try {
                            withContext(Dispatchers.Default) {
                                VoiceProfiles.enrollFromMeeting(app, meetingId, sid, name)
                            }
                            null
                        } catch (e: Exception) {
                            e.message ?: tr("Unbekannter Fehler")
                        }
                        scope.launch {
                            if (result == null) offerRegenerate(trf("{0} wird künftig automatisch erkannt.", name))
                            else snackbar.showSnackbar(trf("Stimme konnte nicht gespeichert werden: {0}", result))
                        }
                    }
                } else {
                    offerRegenerate(tr("Sprecher umbenannt."))
                }
            },
            onMerge = { into ->
                speakerToEdit = null
                MeetingRepository.update(m.id) { mergeSpeakers(it, sid, into) }
                offerRegenerate(tr("Sprecher zusammengeführt."))
            },
        )
    }

    segmentToReassign?.let { idx ->
        ReassignSegmentDialog(
            meeting = m,
            index = idx,
            onDismiss = { segmentToReassign = null },
            onAssign = { sid, newName ->
                segmentToReassign = null
                MeetingRepository.update(m.id) { reassignSegment(it, idx, sid, newName) }
                offerRegenerate(tr("Sprecher geändert."))
            },
        )
    }

    if (showCountDialog) {
        SpeakerCountDialog(
            initial = m.expectedSpeakers,
            retranscribe = m.segments.isNotEmpty() || m.status == MeetingStatus.DONE,
            onDismiss = { showCountDialog = false },
            onConfirm = { n ->
                showCountDialog = false
                player?.pause()
                process(n)
            },
        )
    }

    if (showAgenda) {
        AgendaSheet(
            meetingId = m.id,
            onDismiss = { changed ->
                showAgenda = false
                val cur = MeetingRepository.get(m.id)
                if (changed && cur != null && cur.status == MeetingStatus.DONE && cur.segments.isNotEmpty() &&
                    ms.installed && !cur.isBusy
                ) {
                    scope.launch {
                        val r = snackbar.showSnackbar(
                            message = tr("Tagesordnung gespeichert. Protokoll danach neu gliedern?"),
                            actionLabel = tr("Protokoll neu erstellen"),
                            withDismissAction = true,
                            duration = SnackbarDuration.Long,
                        )
                        if (r == SnackbarResult.ActionPerformed) regenerate()
                    }
                }
            },
        )
    }

    if (showLanguage) {
        AlertDialog(
            onDismissRequest = { showLanguage = false },
            title = { Text(tr("Besprechungssprache")) },
            text = {
                Column {
                    Text(
                        tr("Sprache der Gespräche: bestimmt Spracherkennung, Protokoll und Export. Pro Besprechung änderbar."),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(16.dp))
                    MeetingLanguageSelector(
                        current = m.language,
                        withAuto = m.segments.isEmpty(),
                        onSelect = { code -> showLanguage = false; changeLanguage(code) },
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showLanguage = false }) { Text(tr("Schließen")) } },
        )
    }

    if (showMindmap) {
        MindmapDialog(m = m, onDismiss = { showMindmap = false })
    }

    if (showAudioShare) {
        AudioShareDialog(m = m, onDismiss = { showAudioShare = false })
    }

    if (showFachsystem) {
        FachsystemDialog(m = m, onDismiss = { showFachsystem = false })
    }
    if (showFreigabe) {
        FreigabeDialog(m = m, onDismiss = { showFreigabe = false }, onOpenHistory = { showFreigabe = false; showHistory = true })
    }
    if (showHistory) {
        HistoryDialog(m = m, onDismiss = { showHistory = false })
    }
    if (leichteMissing) {
        val create = LeichteSprache.creator
        LeichteSpracheMissingDialog(
            onCreate = if (create != null && !busy) ({
                leichteMissing = false
                if (!create(context, m.id)) scope.launch { snackbar.showSnackbar(tr("Fassung konnte nicht gestartet werden.")) }
                else scope.launch { snackbar.showSnackbar(tr("Fassung in Leichter Sprache wird erstellt …")) }
            }) else null,
            onDismiss = { leichteMissing = false },
        )
    }

    if (showSendToTeam) SendToTeamDialog(m) { showSendToTeam = false }
    ServiceShareHost(m)

    if (showSendToPc) {
        SendToPcDialog(
            m = m,
            onDismiss = { showSendToPc = false },
            onResult = { msg -> scope.launch { snackbar.showSnackbar(msg, duration = SnackbarDuration.Long) } },
        )
    }

    if (showVersionSheet) {
        VersionCreateSheet(
            m = m,
            onDismiss = { showVersionSheet = false },
            onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg, duration = SnackbarDuration.Long) } },
        )
    }

    if (showTemplates) {
        TemplateSheet(
            selected = m.templateChoice,
            onSelect = { t ->
                showTemplates = false
                changeTemplate(t)
            },
            onDismiss = { showTemplates = false },
        )
    }

    if (showConsent) {
        ConsentSheet(meetingId = m.id, onDismiss = { showConsent = false })
    }

    if (showRedact) {
        RedactExportSheet(
            m = m,
            onDismiss = { showRedact = false },
            onShare = { f, choice ->
                showRedact = false
                shareRedactedAsync(context, m, f, choice)
            },
        )
    }

    if (showSensitive) {
        SensitiveTermsSheet(
            meetingId = m.id,
            onDismiss = { showSensitive = false },
            onShareAnonymized = {
                showSensitive = false
                shareNow(ExportFormat.PDF, true)
            },
        )
    }

    ttsError?.let { msg ->
        ReadAloudErrorDialog(message = msg, onDismiss = { ttsError = null }, context = context)
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
            title = { Text(tr("Besprechung löschen?")) },
            text = {
                Text(
                    if (recordingThis) tr("Diese Besprechung wird gerade aufgenommen. Beenden Sie zuerst die Aufnahme.")
                    else tr("Aufnahme, Transkript und Protokoll werden endgültig von diesem Gerät gelöscht.")
                )
            },
            confirmButton = {
                if (!recordingThis) {
                    TextButton(
                        onClick = {
                            confirmDelete = false
                            player?.pause()
                            if (busy) ProcessingService.cancel(context, m.id)
                            de.protokollki.privacy.Retention.deleteByHand(context.applicationContext, m.id)
                            onBack()
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(tr("Löschen")) }
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(if (recordingThis) "OK" else tr("Abbrechen"))
                }
            },
        )
    }
}

// ================================================================ Kopfbereich

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeetingHeader(
    m: Meeting,
    onSpeakerClick: (Int) -> Unit,
    onTemplateClick: (() -> Unit)?,
    onDetailsClick: () -> Unit,
    modeEnabled: Boolean = true,
    onModeChange: (ProtocolMode) -> Unit = {},
    onConsent: (() -> Unit)? = null,
) {
    val speakers = remember(m.speakers, m.segments) { speakersOf(m) }
    val recognized = remember(m.speakers) { m.speakers.filter { it.profileId != null }.map { it.id }.toSet() }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            MetaItem(Icons.Filled.CalendarToday, formatDate(m.createdAt))
            MetaItem(Icons.Filled.Schedule, formatTime(m.createdAt))
            if (m.importedFrom == null && m.durationSec > 0f) {
                MetaItem(Icons.Filled.Timer, formatDurationWords(m.durationSec))
            }
        }
        if (m.importedFrom != null) {
            Spacer(Modifier.height(6.dp))
            MetaItem(Icons.Filled.UploadFile, trf("Importiert · {0}", m.importedFrom))
        } else if (m.audioDeleted) {
            Spacer(Modifier.height(6.dp))
            MetaItem(Icons.Filled.DeleteSweep, tr("Audio per Löschfrist entfernt – Transkript bleibt erhalten"))
        }
        if (m.redacted) {
            Spacer(Modifier.height(6.dp))
            MetaItem(Icons.Filled.VisibilityOff, tr("Geschwärzt gespeichert"))
        }
        Spacer(Modifier.height(10.dp))
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TemplateChip(template = m.templateChoice, onClick = onTemplateClick, auto = m.templateAuto)
            ModePill(mode = m.mode, enabled = modeEnabled, onChange = onModeChange)
            if (onConsent != null) MeetingPrivacyPills(m, onConsent)
            // S3 (Laienprüfung 13.12.): fehlende Sitzungsdaten als Etikett in derselben Zeile statt einer eigenen Zeile
            if (m.templateChoice.isFormal && formalDetails(m).isEmpty()) {
                de.protokollki.ui.components.HeaderPill(
                    icon = Icons.Filled.EditNote,
                    label = tr("Ort & Leitung"),
                    onClick = onDetailsClick,
                    modifier = Modifier.testTag("headerDetails"),
                )
            }
        }
        if (m.templateChoice.isFormal) {
            val details = formalDetails(m)
            if (details.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDetailsClick)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MetaItem(Icons.Filled.Place, details.joinToString(" · "))
                }
            }
        }
        // Importierte Protokolle haben keine echten Sprecher (nur „Protokoll“): nichts umzubenennen
        if (speakers.isNotEmpty() && m.importedFrom == null) {
            // S3: Hinweis nur, solange noch Sprecher ohne Namen da sind (spart sonst eine Zeile)
            val unnamed = speakers.any { (_, n) -> n.startsWith("Person ") || n.startsWith("Sprecher ") }
            Spacer(Modifier.height(10.dp))
            if (unnamed) {
                Text(
                    tr("Teilnehmende · zum Umbenennen antippen"),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                speakers.forEach { (id, name) ->
                    Surface(
                        onClick = { onSpeakerClick(id) },
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SpeakerAvatar(name = name, id = id, size = 28.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            if (id in recognized) {
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    Icons.Filled.Verified,
                                    contentDescription = tr("An der Stimme erkannt"),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            // L2 (Laienprüfung 13.12.): kein „32 %“ mehr (Redeanteil war für Laien unverständlich)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

private fun formalDetails(m: Meeting): List<String> = listOfNotNull(
    m.location.trim().takeIf { it.isNotEmpty() },
    m.chair.trim().takeIf { it.isNotEmpty() }?.let { "${chairRole(m.templateChoice)}: $it" },
    m.minuteTaker.trim().takeIf { it.isNotEmpty() }?.let { trf("Protokoll: {0}", it) },
)

/** Protokollart als Etikett mit Auswahl (statt eines Umschalters über die volle Breite). */
@Composable
private fun ModePill(mode: ProtocolMode, enabled: Boolean, onChange: (ProtocolMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        de.protokollki.ui.components.HeaderPill(
            icon = if (mode == ProtocolMode.WORT) Icons.Filled.Forum else Icons.Filled.Description,
            label = tr(mode.label),
            onClick = { open = true },
            dropdown = true,
            enabled = enabled,
            modifier = Modifier.testTag("modePill"),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(ProtocolMode.ERGEBNIS, ProtocolMode.WORT).forEach { pm ->
                DropdownMenuItem(
                    text = { Text(tr(pm.label)) },
                    leadingIcon = {
                        Icon(if (pm == ProtocolMode.WORT) Icons.Filled.Forum else Icons.Filled.Description, contentDescription = null)
                    },
                    trailingIcon = { if (pm == mode) Icon(Icons.Filled.Check, contentDescription = tr("Ausgewählt")) },
                    onClick = { open = false; onChange(pm) },
                )
            }
        }
    }
}

@Suppress("unused")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSelector(mode: ProtocolMode, enabled: Boolean, onChange: (ProtocolMode) -> Unit) {
    val modes = listOf(ProtocolMode.ERGEBNIS, ProtocolMode.WORT)
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        modes.forEachIndexed { i, pm ->
            SegmentedButton(
                selected = mode == pm,
                onClick = { onChange(pm) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = modes.size),
                enabled = enabled,
            ) {
                Text(tr(pm.label), maxLines = 1)
            }
        }
    }
}

// ================================================================ Hilfsfunktionen

private fun findSegment(segments: List<Segment>, posMs: Int): Int {
    val sec = posMs / 1000f
    var idx = -1
    for (i in segments.indices) {
        if (segments[i].start <= sec) idx = i else break
    }
    if (idx >= 0 && sec > segments[idx].end + 1.5f) return -1
    return idx
}

private fun exportIcon(f: ExportFormat): ImageVector = when (f) {
    ExportFormat.PDF -> Icons.Filled.PictureAsPdf
    ExportFormat.DOCX -> Icons.Filled.Description
    ExportFormat.MARKDOWN -> Icons.Filled.Code
    else -> Icons.Filled.TextFields
}

private fun extraIcon(f: ExtraFormat): ImageVector = when (f) {
    ExtraFormat.SRT, ExtraFormat.VTT -> Icons.Filled.Subtitles
    ExtraFormat.ICS -> Icons.Filled.Event
    ExtraFormat.MINDMAP_PNG, ExtraFormat.MINDMAP_SVG -> Icons.Filled.Image
}

private fun share(context: Context, m: Meeting, f: ExportFormat, anonymized: Boolean) {
    try {
        Exporter.share(context, m, f, anonymized)
    } catch (e: Exception) {
        Toast.makeText(context, de.protokollki.ui.components.exportFailedText(e), Toast.LENGTH_LONG).show()
    }
}

private fun copyText(context: Context, m: Meeting) {
    try {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(m.title, Exporter.plainText(m)))
        Toast.makeText(context, tr("In die Zwischenablage kopiert"), Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Toast.makeText(context, tr("Kopieren fehlgeschlagen"), Toast.LENGTH_SHORT).show()
    }
}
