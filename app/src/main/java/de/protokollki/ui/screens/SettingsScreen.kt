package de.protokollki.ui.screens

import androidx.compose.runtime.saveable.rememberSaveable

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.AppSettings
import de.protokollki.data.ProtocolMode
import de.protokollki.engine.ModelCatalog
import de.protokollki.engine.ModelManager
import de.protokollki.engine.VoiceProfiles
import de.protokollki.service.DownloadService
import de.protokollki.ui.components.BrancheSheet
import de.protokollki.ui.components.ModelDownloadPanel
import de.protokollki.ui.components.brancheIcon
import de.protokollki.ui.components.brancheSummary
import de.protokollki.ui.components.ModelSetCard
import de.protokollki.ui.components.TemplateChip
import de.protokollki.ui.components.TemplateSheet
import de.protokollki.ui.components.OfflineBadge
import de.protokollki.ui.components.formatGb
import de.protokollki.ui.components.formatRam
import de.protokollki.ui.hasPermission
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.testTag

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenVoices: () -> Unit = {},
    onOpenTemplates: () -> Unit = {},
    onOpenLegal: (LegalDoc) -> Unit = {},
    onOpenTeam: () -> Unit = {},
    /** Bereich, der gleich geöffnet wird (z. B. für Tests/Screenshots), null = Übersicht. */
    initialSection: String? = null,
) {
    val context = LocalContext.current
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val voiceProfiles by VoiceProfiles.profiles.collectAsStateWithLifecycle()
    val ownTemplates by de.protokollki.data.TemplateStore.templates.collectAsStateWithLifecycle()
    val ms by remember { ModelManager.state }.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var refresh by remember { mutableIntStateOf(0) }
    var confirmCleanup by remember { mutableStateOf(false) }
    var showTemplates by remember { mutableStateOf(false) }
    var showBranche by remember { mutableStateOf(false) }
    // Geöffneter Bereich (null = Übersicht); „Zurück“ führt erst zur Übersicht
    var section by rememberSaveable { mutableStateOf(initialSection) }
    androidx.activity.compose.BackHandler(enabled = section != null) { section = null }

    val freeBytes = remember(ms.downloading, ms.installed, ms.set.id, refresh) {
        runCatching { ModelManager.freeBytes() }.getOrDefault(0L)
    }
    val missingBytes = remember(ms.downloading, ms.installed, ms.set.id, refresh) {
        runCatching { ModelManager.missingBytes(ms.set) }.getOrDefault(ms.set.downloadBytes)
    }
    val installedMap = remember(ms.downloading, ms.installed, ms.set.id, refresh) {
        ModelCatalog.sets.associate { it.id to runCatching { ModelManager.isInstalled(it) }.getOrDefault(false) }
    }
    val version = remember {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "–"
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> DownloadService.start(context) }
    val startDownload: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33 && !hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            DownloadService.start(context)
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LargeTopAppBar(
                title = { androidx.compose.runtime.key(section) { Text(section?.let { settingsSectionTitle(it) } ?: tr("Einstellungen")) } },
                navigationIcon = {
                    IconButton(onClick = { if (section != null) section = null else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Zurück"))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 32.dp,
                start = 16.dp + de.protokollki.ui.components.extraSidePadding(),
                end = 16.dp + de.protokollki.ui.components.extraSidePadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (section == null) {
                // Übersicht: Bereiche statt einer langen Seite mit allen Einstellungen
                item(key = "overview") { SettingsOverview(settings, ms, onOpen = { section = it }) }
            }
            if (section == "aufnahme") {
                item(key = "protocol") {
                    SettingsGroup(tr("Protokoll")) {
                        Column(Modifier.padding(16.dp)) {
                            Text(tr("Standard-Protokollart"), style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                tr("Gilt für neue Aufnahmen. Pro Besprechung jederzeit umschaltbar."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            val modes = listOf(ProtocolMode.ERGEBNIS, ProtocolMode.WORT)
                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                modes.forEachIndexed { i, mode ->
                                    SegmentedButton(
                                        selected = settings.defaultMode == mode,
                                        onClick = { AppSettings.update { it.copy(defaultMode = mode) } },
                                        shape = SegmentedButtonDefaults.itemShape(index = i, count = modes.size),
                                    ) { Text(tr(mode.label), maxLines = 1) }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        de.protokollki.ui.components.TextWithTrailing(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showTemplates = true }
                                .padding(16.dp),
                            text = {
                                Column {
                                    Text(tr("Standardvorlage"), style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        tr("Gilt für neue Aufnahmen und Importe. Pro Besprechung änderbar."),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            trailing = {
                                TemplateChip(template = settings.defaultChoice, onClick = { showTemplates = true },
                                    modifier = Modifier.widthIn(max = 180.dp))
                            },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenTemplates)
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(tr("Eigene Vorlagen"), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    when (ownTemplates.size) {
                                        0 -> tr("Eigene Gliederung anlegen, z. B. für Ihre Übergabe oder Teamsitzung")
                                        1 -> tr("1 eigene Vorlage")
                                        else -> trf("{0} eigene Vorlagen", ownTemplates.size)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                Icons.Filled.ChevronRight, contentDescription = tr("Eigene Vorlagen"),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(tr("Vorlage automatisch wählen"), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    tr("Nach der Texterkennung passende Vorlage setzen, wenn das Gespräch eindeutig dazu passt und keine Vorlage ausdrücklich gewählt wurde."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = settings.autoTemplate,
                                onCheckedChange = { v -> AppSettings.update { it.copy(autoTemplate = v) } },
                                modifier = Modifier.testTag("autoTemplateSwitch"),
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        AutoVersionsSetting()
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Column(Modifier.padding(16.dp)) {
                            Text(tr("Einrichtung"), style = MaterialTheme.typography.titleSmall)
                            Text(
                                tr("Erscheint im Kopf formaler Protokolle (alle Vorlagen außer „Allgemein“)."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            OrganizationField(settings.organization)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(tr("Automatisch verarbeiten"), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    tr("Nach dem Beenden der Aufnahme sofort Transkript und Protokoll erstellen."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = settings.autoProcess,
                                onCheckedChange = { v -> AppSettings.update { it.copy(autoProcess = v) } },
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        val liveCapable = remember { de.protokollki.engine.LiveTranscriber.deviceCapable(context) }
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(tr("Live-Mitschrift"), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (liveCapable) tr("Text schon während der Aufnahme erkennen und anzeigen. Danach ist das Protokoll schneller fertig. Pausiert bei schwachem Akku oder Wärme.")
                                    else tr("Auf diesem Gerät nicht verfügbar (zu wenig Arbeitsspeicher)."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = settings.liveTranscript && liveCapable,
                                enabled = liveCapable,
                                onCheckedChange = { v -> AppSettings.update { it.copy(liveTranscript = v) } },
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        val liveOn = settings.liveTranscript && liveCapable
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (de.protokollki.data.LIVE_SPEAKERS_DEFAULT) tr("Sprecher live anzeigen")
                                    else tr("Sprecher live anzeigen (experimentell)"),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    tr("Schon während der Aufnahme zeigen, wer spricht (eingelernte Stimmen mit Namen). Vorläufig – maßgeblich ist die Sprechererkennung nach „Fertig“. Braucht etwas mehr Akku."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = settings.liveSpeakers && liveOn,
                                enabled = liveOn,
                                onCheckedChange = { v -> AppSettings.update { it.copy(liveSpeakers = v) } },
                                modifier = Modifier.testTag("liveSpeakersSwitch"),
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(tr("Aufgaben erkennen"), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    tr("Aufgaben mit Zuständigen und Fristen ins Protokoll schreiben. Ausgeschaltet ist das Protokoll etwas schneller fertig, enthält dann aber keine Aufgabenliste."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = settings.detectTasks,
                                onCheckedChange = { v -> AppSettings.update { it.copy(detectTasks = v) } },
                                modifier = Modifier.testTag("detectTasksSwitch"),
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(tr("Aufgaben nachverfolgen"), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    tr("Offene Aufgaben früherer Besprechungen in der nächsten Besprechung automatisch abgleichen."),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = settings.trackTasks && settings.detectTasks,
                                enabled = settings.detectTasks,
                                onCheckedChange = { v -> AppSettings.update { it.copy(trackTasks = v) } },
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        EvidenceExportRow()
                    }
                }
                item(key = "voices") {
                    SettingsGroup(tr("Teilnehmende erkennen")) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenVoices)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Filled.RecordVoiceOver, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(tr("Stimmprofile"), style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    when (voiceProfiles.size) {
                                        0 -> tr("Bekannte Stimmen automatisch mit Namen erkennen")
                                        1 -> tr("1 Stimme gespeichert")
                                        else -> trf("{0} Stimmen gespeichert", voiceProfiles.size)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                Icons.Filled.ChevronRight, contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (section == "sprache") {
                item(key = "language") { LanguageSettingsGroup(settings) }
            }
            if (section == "fach") {
                item(key = "branche") {
                    SettingsGroup(tr("Arbeitsfeld")) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showBranche = true }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    brancheIcon(settings.branche), contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(trf("Branche: {0}", tr(settings.branche.label)), style = MaterialTheme.typography.bodyMedium)
                                val subs = settings.subareas.sortedBy { it.ordinal }.joinToString(", ") { tr(it.label) }
                                Text(
                                    (if (subs.isNotEmpty()) "$subs · " else "") + brancheSummary(settings.branche, settings.subareas),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                Icons.Filled.ChevronRight, contentDescription = tr("Arbeitsfeld ändern"),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        val fachGuard = de.protokollki.ui.components.rememberWifiGuard(ModelCatalog.fach.bytes)
                        FachPaketRow(settings, ms, onDownload = { fachGuard { DownloadService.startFach(context) } })
                    }
                }
                item(key = "fachsystem") { FachsystemSettingsGroup() }
                item(key = "vocabulary") {
                    SettingsGroup(tr("Eigene Begriffe")) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.Spellcheck, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(tr("Wörterbuch"), style = MaterialTheme.typography.titleSmall)
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                tr("Namen und Fachbegriffe, die richtig geschrieben werden sollen – z. B. Kolleginnen, Einrichtungen oder Abkürzungen. Namen aus den Stimmprofilen gelten automatisch. Ergänzt den Fachwortschatz des Arbeitsfelds und hat Vorrang."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            TermChipsEditor(
                                terms = settings.vocabulary,
                                onChange = { list -> AppSettings.update { it.copy(vocabulary = list) } },
                                placeholder = tr("Begriff hinzufügen (mehrere mit Komma)"),
                            )
                        }
                    }
                }
            }
            if (section == "komfort") {
                item(key = "comfort") { ComfortSettingsGroup() }
                item(key = "assistant") { AssistantSettingsGroup() }
            }
            if (section == "datenschutz") {
                item(key = "security") { PrivacySecurityGroup() }
                item(key = "privacy") {
                    SettingsGroup(tr("So schützt Protokoll KI Ihre Daten")) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    tr("Ihre Daten bleiben bei Ihnen"),
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f),
                                )
                                OfflineBadge()
                            }
                            Spacer(Modifier.height(12.dp))
                            PrivacyPoint(
                                Icons.Filled.Lock,
                                tr("Aufnahmen, Transkripte und Protokolle werden ausschließlich im privaten Speicher dieser App abgelegt."),
                            )
                            PrivacyPoint(
                                Icons.Filled.AutoAwesome,
                                tr("Spracherkennung, Sprechererkennung und Protokoll-KI laufen vollständig auf diesem Gerät."),
                            )
                            PrivacyPoint(
                                Icons.Filled.WifiOff,
                                tr("Internet wird nur einmal für den Download der KI-Modelle genutzt. Danach funktioniert die App auch im Flugmodus."),
                            )
                            PrivacyPoint(
                                Icons.Filled.Info,
                                tr("Kein Konto, keine Cloud, keine Analyse- oder Werbedienste. Kein Backup in die Cloud."),
                            )
                        }
                    }
                }
            }
            if (section == "modelle") {
                item(key = "models") {
                    SettingsGroup("KI-Modellpaket", plain = true) {
                        Text(
                            tr("Größere Pakete liefern genauere Transkripte und bessere Protokolle, brauchen aber mehr Arbeitsspeicher und Zeit."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            ModelCatalog.sets.forEach { set ->
                                ModelSetCard(
                                    set = set,
                                    selected = set.id == ms.set.id,
                                    recommended = set.id == ms.recommended.id,
                                    installed = installedMap[set.id] == true,
                                    enabled = !ms.downloading,
                                    onClick = { if (!ms.downloading) ModelManager.selectSet(set.id) },
                                )
                            }
                        }
                        if (!ms.installed || ms.downloading || ms.error != null) {
                            Spacer(Modifier.height(14.dp))
                            ModelDownloadPanel(
                                state = ms,
                                freeBytes = freeBytes,
                                missingBytes = missingBytes,
                                onStart = startDownload,
                                onCancel = { DownloadService.cancel(context) },
                            )
                        }
                    }
                }
                item(key = "device") {
                    SettingsGroup(tr("Speicher & Gerät")) {
                        InfoRow(Icons.Filled.Memory, tr("Arbeitsspeicher"), formatRam(ms.ramGb))
                        InfoRow(Icons.Filled.Smartphone, tr("Empfohlenes Paket"), "${tr(ms.recommended.label)} (${tr(ms.recommended.fitsFor)})")
                        InfoRow(Icons.Filled.SdStorage, tr("Freier Speicher"), formatGb(freeBytes))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Column(Modifier.padding(16.dp)) {
                            OutlinedButton(
                                onClick = { confirmCleanup = true },
                                enabled = !ms.downloading,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Filled.CleaningServices, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(tr("Nicht benötigte Modelle löschen"))
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                trf("Entfernt Modelle anderer Pakete. Das gewählte Paket „{0}“ bleibt erhalten.", tr(ms.set.label)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (section == "server") {
                item(key = "houseServer") { HouseServerGroup() }
                item(key = "team") { TeamSettingsGroup(onOpenTeam) }
                item(key = "houseConnect") { HouseConnectGroup() }
            }
            if (section == "ueber") {
                item(key = "about") {
                    SettingsGroup(tr("Über")) {
                        InfoRow(Icons.Filled.Info, tr("Protokoll KI"), trf("Version {0}", version))
                        LinkRow(Icons.Filled.Lock, tr("Datenschutzerklärung")) { onOpenLegal(LegalDoc.PRIVACY) }
                        LinkRow(Icons.Filled.Description, tr("Open-Source-Lizenzen")) { onOpenLegal(LegalDoc.LICENSES) }
                        LinkRow(Icons.Filled.Business, tr("Impressum")) { onOpenLegal(LegalDoc.IMPRINT) }
                        LinkRow(Icons.Filled.BugReport, tr("Absturzbericht senden")) {
                            de.protokollki.CrashReporter.shareLatest(context)
                        }
                    }
                }
            }
        }
    }

    if (showTemplates) {
        TemplateSheet(
            selected = settings.defaultChoice,
            onSelect = { t ->
                showTemplates = false
                AppSettings.update { it.withDefault(t) }
            },
            onManage = { showTemplates = false; onOpenTemplates() },
            onDismiss = { showTemplates = false },
            title = tr("Standardvorlage"),
            subtitle = tr("Wird für neue Aufnahmen und importierte Dateien verwendet."),
        )
    }

    if (showBranche) {
        BrancheSheet(
            selected = settings.branche,
            subareas = settings.subareas,
            onSelect = { b -> AppSettings.update { it.withBranche(b) } },
            onSubareas = { subs -> AppSettings.update { it.withBranche(it.branche, subs) } },
            onDismiss = { showBranche = false },
        )
    }

    if (confirmCleanup) {
        AlertDialog(
            onDismissRequest = { confirmCleanup = false },
            icon = { Icon(Icons.Filled.CleaningServices, contentDescription = null) },
            title = { Text(tr("Nicht benötigte Modelle löschen?")) },
            text = {
                Text(
                    trf("Modelle, die nicht zum gewählten Paket „{0}“ gehören, werden gelöscht. Ein späterer Wechsel erfordert einen erneuten Download.", tr(ms.set.label))
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmCleanup = false
                    val before = runCatching { ModelManager.freeBytes() }.getOrDefault(0L)
                    runCatching { ModelManager.deleteUnused() }
                    val after = runCatching { ModelManager.freeBytes() }.getOrDefault(0L)
                    refresh++
                    val freed = (after - before).coerceAtLeast(0L)
                    Toast.makeText(context, trf("{0} freigegeben", formatGb(freed)), Toast.LENGTH_SHORT).show()
                }) { Text(tr("Löschen")) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCleanup = false }) { Text(tr("Abbrechen")) }
            },
        )
    }
}

@Composable
internal fun SettingsGroup(
    title: String,
    plain: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
        )
        if (plain) {
            Column(content = content)
        } else {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(content = content)
            }
        }
    }
}

/**
 * Zusatzpaket „Fachbegriffe genauer“: an/aus, Download (375 MB) mit Fortschritt. Wirkt nur bei gewählter Branche
 * und deutscher Sprache; auf Geräten mit wenig Arbeitsspeicher nicht verfügbar.
 */
@Composable
private fun FachPaketRow(
    settings: de.protokollki.data.SettingsState,
    ms: de.protokollki.engine.ModelState,
    onDownload: () -> Unit,
) {
    val capable = remember(ms.ramGb) { ModelManager.fachGeeignet() }
    val mb = (ModelCatalog.fach.bytes / 1_000_000L).toInt()
    Column(Modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(trf("Fachbegriffe genauer (+{0} MB)", mb), style = MaterialTheme.typography.titleSmall)
                Text(
                    when {
                        !capable -> tr("Auf diesem Gerät nicht verfügbar (zu wenig Arbeitsspeicher).")
                        settings.branche == de.protokollki.data.Branche.ALLGEMEIN ->
                            tr("Prüft unsichere Fachbegriffe ein zweites Mal anhand der Aufnahme. Wirkt erst, wenn oben ein Arbeitsfeld gewählt ist.")
                        settings.language != "de" -> tr("Prüft unsichere Fachbegriffe nach – nur bei deutscher Sprache.")
                        else -> tr("Prüft unsichere Fachbegriffe ein zweites Mal anhand der Aufnahme (zweite Spracherkennung). Weniger falsch geschriebene Fachwörter, die Verarbeitung dauert etwas länger.")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = capable && ms.fachInstalled && settings.fachGenauer,
                enabled = capable && !ms.fachDownloading,
                onCheckedChange = { v ->
                    AppSettings.update { it.copy(fachGenauer = v) }
                    if (v && !ms.fachInstalled) onDownload()
                },
                modifier = Modifier.testTag("fachSwitch"),
            )
        }
        if (ms.fachDownloading) {
            Spacer(Modifier.height(10.dp))
            androidx.compose.material3.LinearProgressIndicator(
                progress = { ms.fachProgress },
                modifier = Modifier.fillMaxWidth().height(8.dp),
            )
            Text(
                trf("Lade Fachbegriff-Paket … {0} %", (ms.fachProgress * 100).toInt()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (capable && !ms.fachInstalled) {
            ms.fachError?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                AppSettings.update { it.copy(fachGenauer = true) }
                onDownload()
            }, modifier = Modifier.fillMaxWidth().testTag("fachDownload")) {
                Text(trf("Paket laden ({0} MB, einmalig, WLAN empfohlen)", mb))
            }
        }
    }
}

/** Name der Einrichtung; wird beim Tippen gespeichert. */
@Composable
private fun OrganizationField(value: String) {
    var text by remember { mutableStateOf(value) }
    OutlinedTextField(
        value = text,
        onValueChange = { v ->
            text = v.replace('\n', ' ')
            AppSettings.update { it.copy(organization = text.trim()) }
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(tr("z. B. Jugendhilfe Musterstadt e. V.")) },
        leadingIcon = { Icon(Icons.Filled.Business, contentDescription = null) },
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Done,
        ),
    )
}

@Composable
private fun InfoRow(icon: ImageVector, label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon, contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                value,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PrivacyPoint(icon: ImageVector, text: String) {
    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Icon(
            icon, contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp).padding(top = 2.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun LinkRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Icon(
            Icons.Filled.ChevronRight, contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
