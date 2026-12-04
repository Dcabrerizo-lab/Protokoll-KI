package de.protokollki.ui.screens

import android.app.Presentation
import android.content.Context
import android.content.pm.ActivityInfo
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.engine.LiveState
import de.protokollki.engine.LiveTranscriber
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.ui.components.findActivity

/*
 * Live-Untertitel für hörgeschädigte Teilnehmende: die Live-Mitschrift bildschirmfüllend, große und
 * einstellbare Schrift, hoher Kontrast, läuft automatisch mit; auf Wunsch quer oder auf einem zweiten
 * Bildschirm (Presentation, z. B. per Kabel oder Bildschirmübertragung). Offen ist zusätzlich die
 * Vorschau des laufenden Fensters aktiv ([LiveTranscriber.previewWanted]) – die Verzögerung sinkt
 * von bis zu einer halben Minute auf wenige Sekunden. Mit Live-Sprechern ([LiveState.lines]) steht vor
 * jedem Abschnitt der vorläufige Sprecher (Stimmprofil-Name oder „Person N“); die endgültige
 * Sprechererkennung läuft nach der Aufnahme.
 */

/** Abschnitte der Live-Sprecher: „Name: Text“, Name fett, jeder Sprecherwechsel in neuer Zeile. */
internal fun liveSpeakerText(lines: List<de.protokollki.engine.LiveSpeakers.Line>, nameColor: Color) = buildAnnotatedString {
    for ((i, l) in lines.withIndex()) {
        if (i > 0) append("\n")
        if (l.speaker.isNotEmpty()) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = nameColor)) { append(l.speaker) }
            append(": ")
        }
        append(l.text)
    }
}

/** Farbschemata mit hohem Kontrast: Text, Hintergrund, Vorschau. */
internal data class CaptionColors(val name: String, val text: Color, val background: Color)

internal val CAPTION_SCHEMES = listOf(
    CaptionColors("Weiß auf Schwarz", Color.White, Color.Black),
    CaptionColors("Gelb auf Schwarz", Color(0xFFFFEB3B), Color.Black),
    CaptionColors("Schwarz auf Weiß", Color.Black, Color.White),
)

/** Einstellungen der Untertitel (nur auf diesem Gerät). */
internal object CaptionPrefs {
    const val MIN_SIZE = 20f
    const val MAX_SIZE = 96f
    const val DEFAULT_SIZE = 40f
    private fun prefs(c: Context) = c.getSharedPreferences("untertitel", Context.MODE_PRIVATE)
    fun size(c: Context) = prefs(c).getFloat("size", DEFAULT_SIZE).coerceIn(MIN_SIZE, MAX_SIZE)
    fun scheme(c: Context) = prefs(c).getInt("scheme", 0).coerceIn(0, CAPTION_SCHEMES.size - 1)
    fun save(c: Context, size: Float, scheme: Int) {
        prefs(c).edit().putFloat("size", size).putInt("scheme", scheme).apply()
    }
}

/** Knopf unter der Live-Mitschrift, öffnet die Vollbild-Untertitel. */
@Composable
fun CaptionsEntry(modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { open = true },
        modifier = modifier.padding(top = 8.dp).testTag("openCaptions"),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
    ) {
        Icon(Icons.Filled.Subtitles, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(tr("Untertitel (Vollbild)"))
    }
    if (open) CaptionsDialog(onDismiss = { open = false })
}

/** Vollbild-Untertitel der laufenden Aufnahme. */
@Composable
fun CaptionsDialog(onDismiss: () -> Unit) {
    val state by LiveTranscriber.state.collectAsStateWithLifecycle()
    DisposableEffect(Unit) {
        LiveTranscriber.previewWanted = true
        onDispose { LiveTranscriber.previewWanted = false }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        CaptionsView(state = state, onClose = onDismiss)
    }
}

/** Die Ansicht selbst (auch für Oberflächentests). */
@Composable
fun CaptionsView(state: LiveState, onClose: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    var size by remember { mutableFloatStateOf(CaptionPrefs.size(context)) }
    var scheme by remember { mutableIntStateOf(CaptionPrefs.scheme(context)) }
    var follow by remember { mutableStateOf(true) }
    var landscape by remember { mutableStateOf(false) }
    val colors = CAPTION_SCHEMES[scheme]
    val scroll = rememberScrollState()

    // Bildschirm bleibt an; Ausrichtung beim Schließen zurück
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        val activity = context.findActivity()
        val before = activity?.requestedOrientation
        onDispose {
            view.keepScreenOn = false
            if (activity != null && before != null) activity.requestedOrientation = before
        }
    }
    LaunchedEffect(landscape) {
        context.findActivity()?.requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    LaunchedEffect(size, scheme) { CaptionPrefs.save(context, size, scheme) }
    // Automatisch mitlaufen
    LaunchedEffect(scroll, follow) {
        if (follow) snapshotFlow { scroll.maxValue }.collect { scroll.animateScrollTo(it) }
    }

    val text = buildAnnotatedString {
        if (state.lines.isNotEmpty()) append(liveSpeakerText(state.lines, colors.text)) else append(state.text)
        if (state.preview.isNotBlank()) {
            if (state.text.isNotEmpty()) append(" ")
            withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = colors.text.copy(alpha = 0.75f))) { append(state.preview) }
        }
    }

    // Zweiter Bildschirm (falls angeschlossen)
    val presentation = rememberPresentation(context)
    LaunchedEffect(text, size, scheme) { presentation.value?.show(text.text, size, colors) }

    Box(Modifier.fillMaxSize().background(colors.background).testTag("captionsView")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val tint = IconButtonDefaults.iconButtonColors(contentColor = colors.text)
                IconButton(onClick = onClose, colors = tint) { Icon(Icons.Filled.Close, contentDescription = tr("Untertitel schließen")) }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { size = (size - 6f).coerceAtLeast(CaptionPrefs.MIN_SIZE) }, colors = tint) {
                    Icon(Icons.Filled.TextDecrease, contentDescription = tr("Schrift kleiner"))
                }
                IconButton(onClick = { size = (size + 6f).coerceAtMost(CaptionPrefs.MAX_SIZE) }, colors = tint) {
                    Icon(Icons.Filled.TextIncrease, contentDescription = tr("Schrift größer"))
                }
                IconButton(onClick = { scheme = (scheme + 1) % CAPTION_SCHEMES.size }, colors = tint) {
                    Icon(Icons.Filled.Contrast, contentDescription = tr("Farben wechseln"))
                }
                IconButton(onClick = { landscape = !landscape }, colors = tint) {
                    Icon(Icons.Filled.ScreenRotation, contentDescription = tr("Querformat"))
                }
                IconButton(onClick = { follow = !follow }, colors = tint) {
                    Icon(Icons.Filled.VerticalAlignBottom,
                        contentDescription = if (follow) tr("Mitlaufen anhalten") else tr("Wieder mitlaufen"),
                        tint = if (follow) colors.text else colors.text.copy(alpha = 0.4f))
                }
                if (presentation.available) {
                    IconButton(onClick = { presentation.toggle() }, colors = tint) {
                        Icon(Icons.Filled.Cast, contentDescription = tr("Auf zweitem Bildschirm zeigen"),
                            tint = if (presentation.value != null) colors.text else colors.text.copy(alpha = 0.5f))
                    }
                }
            }
            Text(
                when {
                    state.pausedReason != null -> trf("Live-Mitschrift pausiert: {0}", state.pausedReason)
                    !state.running && state.text.isEmpty() -> tr("Live-Mitschrift ist für diese Aufnahme nicht aktiv.")
                    state.speakersOn -> tr("Automatisch erkannt, Sprecher geschätzt. Verzögerung einige Sekunden; kursiver Text ist vorläufig.")
                    else -> tr("Automatisch erkannt, ohne Sprecher. Verzögerung einige Sekunden; kursiver Text ist vorläufig.")
                },
                color = colors.text.copy(alpha = 0.7f),
                fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 20.dp).testTag("captionsHint"),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (text.isEmpty()) buildAnnotatedString { append(tr("Warte auf Sprache …")) } else text,
                color = colors.text,
                fontSize = size.sp,
                lineHeight = (size * 1.25f).sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .testTag("captionsText"),
            )
        }
    }
}

// ================================================================ Zweiter Bildschirm

internal class PresentationHolder(private val context: Context) {
    var value: CaptionPresentation? by mutableStateOf(null)
        private set

    val available: Boolean get() = display() != null

    private fun display(): Display? = runCatching {
        context.getSystemService(DisplayManager::class.java)
            ?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.firstOrNull()
    }.getOrNull()

    fun toggle() {
        val cur = value
        if (cur != null) { runCatching { cur.dismiss() }; value = null; return }
        val d = display() ?: return
        value = runCatching { CaptionPresentation(context, d).also { it.show() } }.getOrNull()
    }

    fun close() { runCatching { value?.dismiss() }; value = null }
}

@Composable
private fun rememberPresentation(context: Context): PresentationHolder {
    val holder = remember { PresentationHolder(context) }
    DisposableEffect(Unit) { onDispose { holder.close() } }
    return holder
}

/** Untertitel auf einem externen Bildschirm (ohne Compose: einfache Textansicht, läuft mit). */
internal class CaptionPresentation(context: Context, display: Display) : Presentation(context, display) {
    private lateinit var scroll: ScrollView
    private lateinit var text: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        text = TextView(context).apply { setPadding(48, 32, 48, 32); gravity = Gravity.START }
        scroll = ScrollView(context).apply { addView(text) }
        setContentView(scroll)
    }

    fun show(t: String, sizeSp: Float, colors: CaptionColors) {
        if (!::text.isInitialized) return
        text.text = t
        text.textSize = sizeSp * 1.3f
        text.setTextColor(colors.text.toArgb())
        scroll.setBackgroundColor(colors.background.toArgb())
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }
}
