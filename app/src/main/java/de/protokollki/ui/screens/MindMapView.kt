package de.protokollki.ui.screens

import de.protokollki.i18n.tr

import androidx.compose.foundation.layout.widthIn

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.protokollki.data.Meeting
import de.protokollki.engine.MindKind
import de.protokollki.engine.MindMap
import de.protokollki.engine.MindMapLayouter
import de.protokollki.engine.MindNode
import de.protokollki.engine.NodeSize
import kotlin.math.min

private const val MIN_SCALE = 0.25f
private const val MAX_SCALE = 3f

/** Farben eines Astes: Füllung, Schrift, Linie. */
private data class BranchColors(val container: Color, val onContainer: Color, val accent: Color)

/**
 * Mindmap des Protokolls: verschieben mit einem Finger, zoomen mit zwei Fingern.
 * Tippen auf einen Punkt mit Quellenbeleg (▶) ruft [onJump] mit dem Segmentindex auf.
 */
@Composable
fun MindMapView(
    m: Meeting,
    onJump: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val typo = MaterialTheme.typography
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val tree = remember(m.title, m.summary, m.tasks) { MindMap.build(m) }

    val rootStyle = typo.titleSmall.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    val branchStyle = typo.labelLarge.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    val leafStyle = typo.bodySmall

    val padH = with(density) { 12.dp.toPx() }
    val padV = with(density) { 8.dp.toPx() }
    val maxRoot = with(density) { 200.dp.toPx() }.toInt()
    val maxBranch = with(density) { 160.dp.toPx() }.toInt()
    val maxLeaf = with(density) { 220.dp.toPx() }.toInt()

    fun hasRef(n: MindNode) = n.ref >= 0 && n.ref < m.segments.size
    fun display(n: MindNode) = if (n.kind == MindKind.LEAF && hasRef(n)) "▶ ${n.label}" else n.label

    // Text vermessen und anordnen (in px, Mitte = 0/0)
    val texts = remember(tree, density, typo) { HashMap<MindNode, TextLayoutResult>() }
    val layout = remember(tree, density, typo, m.segments.size) {
        texts.clear()
        MindMapLayouter.layout(
            tree,
            hGap = with(density) { 36.dp.toPx() },
            leafGap = with(density) { 8.dp.toPx() },
            branchGap = with(density) { 18.dp.toPx() },
        ) { node, depth ->
            val (style, maxW) = when (depth) {
                0 -> rootStyle to maxRoot
                1 -> branchStyle to maxBranch
                else -> leafStyle to maxLeaf
            }
            val r = measurer.measure(display(node), style, constraints = Constraints(maxWidth = maxW))
            texts[node] = r
            NodeSize(r.size.width + 2 * padH, r.size.height + 2 * padV)
        }
    }

    val palette = listOf(
        BranchColors(cs.secondaryContainer, cs.onSecondaryContainer, cs.secondary),
        BranchColors(cs.tertiaryContainer, cs.onTertiaryContainer, cs.tertiary),
        BranchColors(cs.primaryContainer, cs.onPrimaryContainer, cs.primary),
    )
    fun colorsFor(n: MindNode, branch: Int): BranchColors = when (n.kind) {
        MindKind.DECISIONS -> BranchColors(cs.primaryContainer, cs.onPrimaryContainer, cs.primary)
        MindKind.TASKS -> BranchColors(cs.secondaryContainer, cs.onSecondaryContainer, cs.secondary)
        MindKind.OPEN -> BranchColors(cs.errorContainer, cs.onErrorContainer, cs.error)
        else -> palette[branch.coerceAtLeast(0) % palette.size]
    }
    val branchColors = layout.nodes.filter { it.depth == 1 }.associate { it.branch to colorsFor(it.node, it.branch) }

    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var mapScale by remember(layout) { mutableFloatStateOf(1f) }
    var offset by remember(layout) { mutableStateOf(Offset.Zero) }
    var fitted by remember(layout) { mutableStateOf(false) }

    // Mittelpunkt der Karte (Welt) – damit die Karte zentriert startet
    val worldCenter = Offset((layout.minX + layout.maxX) / 2, (layout.minY + layout.maxY) / 2)

    fun fit() {
        if (viewport.width == 0 || layout.width <= 0f) return
        val margin = with(density) { 24.dp.toPx() }
        val s = min((viewport.width - margin) / layout.width, (viewport.height - margin) / layout.height)
        // Nicht unleserlich klein starten: lieber verschieben lassen
        mapScale = s.coerceIn(0.55f, 1.2f)
        offset = Offset.Zero
    }

    fun zoomBy(factor: Float, centroid: Offset) {
        val newScale = (mapScale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        val f = newScale / mapScale
        // Punkt unter dem Zoom-Mittelpunkt bleibt stehen (Koordinaten relativ zur Ansichtsmitte)
        val c = centroid - Offset(viewport.width / 2f, viewport.height / 2f)
        offset = c - (c - offset) * f
        mapScale = newScale
    }

    fun toWorld(p: Offset): Offset {
        val c = Offset(viewport.width / 2f, viewport.height / 2f)
        return (p - c - offset) / mapScale + worldCenter
    }

    Column(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(520.dp)
                .padding(horizontal = 16.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxSize(),
            ) {
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .semantics { contentDescription = "Mindmap des Protokolls" }
                        .onSizeChanged {
                            viewport = it
                            if (!fitted) { fit(); fitted = true }
                        }
                        .pointerInput(layout) {
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                if (zoom != 1f) zoomBy(zoom, centroid)
                                offset += pan
                            }
                        }
                        .pointerInput(layout, m.segments.size) {
                            detectTapGestures(
                                onDoubleTap = { p -> zoomBy(1.6f, p) },
                                onTap = { p ->
                                    val w = toWorld(p)
                                    val hit = layout.hit(w.x, w.y)
                                    if (hit != null && hit.depth == 2 && hasRef(hit.node)) onJump(hit.node.ref)
                                },
                            )
                        },
                ) {
                    val stroke = 2.dp.toPx()
                    val radius = CornerRadius(12.dp.toPx())
                    withTransform({
                        translate(size.width / 2 + offset.x, size.height / 2 + offset.y)
                        scale(mapScale, mapScale, pivot = Offset.Zero)
                        translate(-worldCenter.x, -worldCenter.y)
                    }) {
                        // Verbindungen
                        layout.edges.forEach { e ->
                            val a = layout.nodes[e.from]
                            val b = layout.nodes[e.to]
                            val side = b.side.toFloat()
                            val start = Offset(a.cx + side * a.width / 2, a.cy)
                            val end = Offset(b.cx - side * b.width / 2, b.cy)
                            val mid = (start.x + end.x) / 2
                            val path = Path().apply {
                                moveTo(start.x, start.y)
                                cubicTo(mid, start.y, mid, end.y, end.x, end.y)
                            }
                            val color = branchColors[b.branch]?.accent ?: cs.outline
                            drawPath(path, color.copy(alpha = if (b.depth == 1) 0.8f else 0.5f), style = Stroke(width = stroke))
                        }
                        // Knoten
                        layout.nodes.forEach { p ->
                            val topLeft = Offset(p.left, p.top)
                            val sz = Size(p.width, p.height)
                            val textColor: Color
                            when (p.depth) {
                                0 -> {
                                    drawRoundRect(cs.primary, topLeft, sz, CornerRadius(p.height / 2))
                                    textColor = cs.onPrimary
                                }
                                1 -> {
                                    val c = branchColors[p.branch] ?: palette[0]
                                    drawRoundRect(c.container, topLeft, sz, radius)
                                    textColor = c.onContainer
                                }
                                else -> {
                                    val c = branchColors[p.branch] ?: palette[0]
                                    drawRoundRect(cs.surfaceContainerHighest, topLeft, sz, radius)
                                    drawRoundRect(
                                        c.accent.copy(alpha = if (hasRef(p.node)) 0.9f else 0.4f),
                                        topLeft, sz, radius, style = Stroke(width = stroke * 0.6f),
                                    )
                                    textColor = cs.onSurface
                                }
                            }
                            val t = texts[p.node]
                            if (t != null) {
                                drawText(
                                    t,
                                    color = textColor,
                                    topLeft = Offset(
                                        p.cx - t.size.width / 2f,
                                        p.cy - t.size.height / 2f,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            // Zoom-Knöpfe
            Surface(
                shape = RoundedCornerShape(50),
                color = cs.surfaceContainerHigh,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(onClick = {
                        zoomBy(1.3f, Offset(viewport.width / 2f, viewport.height / 2f))
                    }) { Icon(Icons.Filled.Add, contentDescription = "Vergrößern") }
                    IconButton(onClick = {
                        zoomBy(1 / 1.3f, Offset(viewport.width / 2f, viewport.height / 2f))
                    }) { Icon(Icons.Filled.Remove, contentDescription = "Verkleinern") }
                    IconButton(onClick = { fit() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Ansicht zurücksetzen")
                    }
                }
            }
        }
        Text(
            "Verschieben mit einem Finger, zoomen mit zwei Fingern oder Doppeltippen. " +
                "Punkte mit ▶ springen zur Stelle in der Aufnahme.",
            style = typo.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }
}

/** Umschalter über der Zusammenfassung: Liste oder Mindmap. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SummaryViewToggle(mindMap: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    // kompakt rechtsbündig statt über die volle Breite: die Zusammenfassung beginnt weiter oben
    val options = listOf(false to tr("Liste"), true to "Mindmap")
    androidx.compose.foundation.layout.Box(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
        contentAlignment = androidx.compose.ui.Alignment.CenterEnd,
    ) {
        SingleChoiceSegmentedButtonRow(Modifier.widthIn(max = 240.dp).height(36.dp)) {
            options.forEachIndexed { i, (value, label) ->
                SegmentedButton(
                    selected = mindMap == value,
                    onClick = { onChange(value) },
                    shape = SegmentedButtonDefaults.itemShape(index = i, count = options.size),
                    icon = {},
                ) {
                    Text(label, maxLines = 1, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
