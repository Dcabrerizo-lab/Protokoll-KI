package de.protokollki.ui.screens

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.protokollki.data.Meeting
import de.protokollki.export.AudioFormat
import de.protokollki.export.Exporter
import de.protokollki.export.ExtraFormat
import de.protokollki.export.MindmapColors
import de.protokollki.export.MindmapModel
import de.protokollki.export.MindmapRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CancellationException
import kotlin.math.min

/** Hinweis im Teilen-Dialog der Aufnahme (Audio lässt sich nicht schwärzen). */
val AUDIO_PRIVACY_HINT get() =
    tr("Die Aufnahme enthält die Stimmen aller Beteiligten und lässt sich nicht anonymisieren. Teilen Sie sie nur, wenn alle einverstanden sind und es datenschutzrechtlich zulässig ist.")

/**
 * Exportiert im Hintergrund und öffnet danach das Teilen-Menü; Fehler als Toast.
 * Betreff = Dateiname (bei anonymisierten Exporten aus dem geschwärzten Titel).
 */
fun shareExtraAsync(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    m: Meeting,
    f: ExtraFormat,
    anonymized: Boolean,
) {
    scope.launch {
        try {
            val file = withContext(Dispatchers.IO) { Exporter.exportExtra(context, m, f, anonymized) }
            Exporter.shareFile(context, file, f.mime, file.nameWithoutExtension, tr("Teilen"))
        } catch (e: Exception) {
            Toast.makeText(context, trf("Export fehlgeschlagen: {0}", e.message ?: tr("unbekannter Fehler")), Toast.LENGTH_LONG).show()
        }
    }
}

// ================================================================ Mindmap

/**
 * Bildschirmfüllende Mindmap der Zusammenfassung: verschieben und zoomen mit zwei Fingern,
 * Doppeltippen vergrößert, Schaltflächen für Zoom und „Einpassen“. Teilen als PNG oder SVG.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MindmapDialog(m: Meeting, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shareMenu by remember { mutableStateOf(false) }
    var anonymized by rememberSaveable { mutableStateOf(false) }
    val model = remember(m.title, m.summary, m.tasks) { MindmapModel.from(m) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    TopAppBar(
                        title = { Text(tr("Mindmap")) },
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.Close, contentDescription = tr("Schließen"))
                            }
                        },
                        actions = {
                            Box {
                                IconButton(onClick = { shareMenu = true }, enabled = !model.isEmpty) {
                                    Icon(Icons.Filled.Share, contentDescription = tr("Mindmap teilen"))
                                }
                                DropdownMenu(expanded = shareMenu, onDismissRequest = { shareMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text(tr("Anonymisiert")) },
                                        leadingIcon = { Icon(Icons.Filled.VisibilityOff, contentDescription = null) },
                                        trailingIcon = {
                                            Switch(checked = anonymized, onCheckedChange = { anonymized = it },
                                                modifier = Modifier.padding(start = 8.dp))
                                        },
                                        onClick = { anonymized = !anonymized },
                                    )
                                    HorizontalDivider()
                                    for (f in listOf(ExtraFormat.MINDMAP_PNG, ExtraFormat.MINDMAP_SVG)) {
                                        DropdownMenuItem(
                                            text = { Text(if (anonymized) trf("{0} (anonymisiert)", tr(f.label)) else tr(f.label)) },
                                            leadingIcon = { Icon(Icons.Filled.Image, contentDescription = null) },
                                            onClick = {
                                                shareMenu = false
                                                shareExtraAsync(context, scope, m, f, anonymized)
                                            },
                                        )
                                    }
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    )
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    if (model.isEmpty) {
                        Text(
                            tr("Für eine Mindmap fehlen noch Themen, Beschlüsse oder Aufgaben."),
                            modifier = Modifier.align(Alignment.Center).padding(24.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    } else {
                        MindmapCanvas(m, model)
                    }
                }
            }
        }
    }
}

@Composable
private fun MindmapCanvas(m: Meeting, model: MindmapModel) {
    val density = LocalDensity.current.density
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val colors = if (dark) MindmapColors.DARK else MindmapColors.LIGHT
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        // Hochformat: alle Äste rechts (schmaler); Querformat: beidseitig
        val twoSided = wPx > hPx
        val layout = remember(model, twoSided) {
            de.protokollki.export.MindmapLayout.compute(model, MindmapRenderer.measure, twoSided)
        }
        var scale by remember(layout) { mutableFloatStateOf(1f) }
        var offset by remember(layout) { mutableStateOf(Offset.Zero) }

        fun clamp(o: Offset, s: Float): Offset {
            val cw = layout.width * density * s
            val ch = layout.height * density * s
            return Offset(
                o.x.coerceIn(min(wPx * 0.25f - cw, 0f), wPx * 0.75f),
                o.y.coerceIn(min(hPx * 0.25f - ch, 0f), hPx * 0.75f),
            )
        }

        fun fit() {
            val lw = layout.width * density
            val lh = layout.height * density
            val whole = min(wPx / lw, hPx / lh)
            // Ganz einpassen, solange die Schrift lesbar bleibt; sonst Breite einpassen und oben beginnen
            if (whole >= 0.55f) {
                scale = min(whole, 1.6f)
                offset = Offset((wPx - lw * scale) / 2, (hPx - lh * scale) / 2)
            } else {
                scale = min(wPx / lw, 1f)
                offset = Offset(((wPx - lw * scale) / 2).coerceAtLeast(0f), 0f)
            }
        }

        fun zoomBy(factor: Float, center: Offset = Offset(wPx / 2, hPx / 2)) {
            val s = (scale * factor).coerceIn(0.15f, 5f)
            offset = clamp((offset - center) * (s / scale) + center, s)
            scale = s
        }

        DisposableEffect(layout, wPx, hPx) {
            fit()
            onDispose { }
        }

        val description = trf("Mindmap „{0}“ mit {1} Ästen: ", model.title, model.branches.size) +
            model.branches.joinToString(", ") { it.title }
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .pointerInput(layout) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val s = (scale * zoom).coerceIn(0.15f, 5f)
                        offset = clamp((offset - centroid) * (s / scale) + centroid + pan, s)
                        scale = s
                    }
                }
                .pointerInput(layout) {
                    detectTapGestures(onDoubleTap = { p -> zoomBy(2f, p) })
                },
        ) {
            drawRect(Color(colors.background))
            drawIntoCanvas { c ->
                val nc = c.nativeCanvas
                nc.save()
                nc.translate(offset.x, offset.y)
                nc.scale(scale * density, scale * density)
                MindmapRenderer.draw(nc, layout, colors)
                nc.restore()
            }
        }

        Column(
            Modifier.align(Alignment.BottomEnd).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SmallFloatingActionButton(onClick = { zoomBy(1.4f) }) {
                Icon(Icons.Filled.Add, contentDescription = tr("Vergrößern"))
            }
            SmallFloatingActionButton(onClick = { zoomBy(1 / 1.4f) }) {
                Icon(Icons.Filled.Remove, contentDescription = tr("Verkleinern"))
            }
            SmallFloatingActionButton(onClick = { fit() }) {
                Icon(Icons.Filled.FitScreen, contentDescription = tr("Einpassen"))
            }
        }
    }
}

// ================================================================ Aufnahme teilen

/**
 * Aufnahme teilen: Format wählen (M4A komprimiert oder WAV), Hinweis auf die enthaltenen Stimmen,
 * Umwandlung im Hintergrund mit Fortschritt und Abbrechen.
 */
@Composable
fun AudioShareDialog(m: Meeting, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var format by rememberSaveable { mutableStateOf(AudioFormat.M4A) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    val cancel = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    DisposableEffect(Unit) { onDispose { cancel.set(true) } }

    fun start() {
        cancel.set(false)
        running = true
        progress = 0f
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    Exporter.exportAudio(context, m, format, progress = { p -> progress = p }, cancelled = { cancel.get() })
                }
                Exporter.shareFile(context, file, format.mime, m.title.ifBlank { tr("Aufnahme") }, tr("Aufnahme teilen"))
                onDismiss()
            } catch (e: CancellationException) {
                running = false
            } catch (e: Exception) {
                running = false
                Toast.makeText(context, e.message ?: tr("Audio-Export fehlgeschlagen"), Toast.LENGTH_LONG).show()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        icon = { Icon(Icons.Filled.AudioFile, contentDescription = null) },
        title = { Text(tr("Aufnahme teilen")) },
        text = {
            Column {
                Text(
                    AUDIO_PRIVACY_HINT,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(12.dp))
                Column(Modifier.selectableGroup()) {
                    AudioFormat.entries.forEach { f ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = format == f, enabled = !running, role = Role.RadioButton,
                                    onClick = { format = f })
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = format == f, onClick = null, enabled = !running)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(tr(f.label), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    f.hint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (running) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (format == AudioFormat.M4A) trf("Wird umgewandelt … {0} %", (progress * 100).toInt())
                        else trf("Wird vorbereitet … {0} %", (progress * 100).toInt()),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { start() }, enabled = !running) { Text(tr("Teilen")) }
        },
        dismissButton = {
            TextButton(onClick = {
                if (running) cancel.set(true) else onDismiss()
            }) { Text(tr("Abbrechen")) }
        },
    )
}
