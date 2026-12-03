package de.protokollki.export

import de.protokollki.data.Meeting
import de.protokollki.i18n.Texts
import kotlin.math.max
import kotlin.math.min

/*
 * Mindmap aus der Zusammenfassung: Mitte = Titel, Äste = Themen, Beschlüsse, offene Punkte,
 * Aufgaben; Blätter = Stichpunkte. Rein aus den vorhandenen Daten (kein Sprachmodell).
 * Modell, Layout und SVG ohne android.* (per JVM-Unit-Test prüfbar); gezeichnet wird in der App
 * mit [MindmapRenderer] (Compose-Ansicht und PNG) – alle nutzen dasselbe Layout.
 */

enum class BranchKind { TOPIC, DECISIONS, OPEN, TASKS }

data class MindmapBranch(val title: String, val kind: BranchKind, val leaves: List<String>)

data class MindmapModel(val title: String, val branches: List<MindmapBranch>) {
    val isEmpty get() = branches.isEmpty()

    companion object {
        /** Höchstzahl Blätter je Ast; der Rest wird als „+ N weitere“ zusammengefasst. */
        const val MAX_LEAVES = 6
        const val MAX_TASK_LEAVES = 8

        fun from(m: Meeting): MindmapModel {
            val s = m.summary
            val branches = mutableListOf<MindmapBranch>()
            s.topics.forEach { t ->
                val pts = t.points.map { it.trim() }.filter { it.isNotEmpty() }
                if (t.title.isNotBlank() || pts.isNotEmpty()) {
                    branches += MindmapBranch(t.title.trim().ifBlank { Texts.t(m.lang, "Thema") }, BranchKind.TOPIC, limit(pts, MAX_LEAVES))
                }
            }
            val dec = s.decisions.map { it.trim() }.filter { it.isNotEmpty() }
            if (dec.isNotEmpty()) branches += MindmapBranch(Texts.t(m.lang, "Beschlüsse"), BranchKind.DECISIONS, limit(dec, MAX_LEAVES))
            val open = s.openPoints.map { it.trim() }.filter { it.isNotEmpty() }
            if (open.isNotEmpty()) branches += MindmapBranch(Texts.t(m.lang, "Offene Punkte"), BranchKind.OPEN, limit(open, MAX_LEAVES))
            val tasks = m.tasks.filter { it.text.isNotBlank() }.map { t ->
                val extra = listOf(t.owner, t.due).map { it.trim() }
                    .filter { it.isNotEmpty() && !it.equals("offen", ignoreCase = true) }
                (if (t.done) "✓ " else "") + t.text.trim() + if (extra.isEmpty()) "" else " (" + extra.joinToString(", ") + ")"
            }
            if (tasks.isNotEmpty()) branches += MindmapBranch(Texts.t(m.lang, "Aufgaben"), BranchKind.TASKS, limit(tasks, MAX_TASK_LEAVES))
            return MindmapModel(m.title.trim().ifBlank { Texts.t(m.lang, "Besprechung") }, branches)
        }

        private fun limit(items: List<String>, max: Int): List<String> =
            if (items.size <= max) items else items.take(max - 1) + "+ ${items.size - max + 1} weitere"
    }
}

/** Gestaltung eines Knotens; Größen in Layout-Einheiten (≈ dp). */
enum class NodeStyle(val textSize: Float, val bold: Boolean, val maxWidth: Float, val maxLines: Int,
                     val padX: Float, val padY: Float, val centered: Boolean, val radius: Float) {
    ROOT(18f, true, 220f, 3, 18f, 14f, true, 18f),
    BRANCH(15f, true, 170f, 2, 14f, 9f, true, 14f),
    LEAF(13f, false, 210f, 3, 10f, 7f, false, 9f),
}

/** Breite eines Textes in Layout-Einheiten. */
fun interface TextMeasure {
    fun width(text: String, size: Float, bold: Boolean): Float
}

data class MNode(
    val x: Float, val y: Float, val w: Float, val h: Float,
    val lines: List<String>, val style: NodeStyle,
    /** Index des Asts (Farbe), -1 = Mitte. */
    val branch: Int,
)

data class MEdge(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val branch: Int, val thick: Boolean)

data class MindmapLayout(
    val nodes: List<MNode>, val edges: List<MEdge>,
    val width: Float, val height: Float,
    /** Art je Ast (für die Farbwahl). */
    val kinds: List<BranchKind>,
) {
    companion object {
        const val MARGIN = 24f
        private const val GAP_ROOT = 56f
        private const val GAP_LEAF = 36f
        private const val LEAF_SPACING = 8f
        private const val BRANCH_SPACING = 22f

        fun lineHeight(style: NodeStyle) = style.textSize * 1.3f

        /**
         * Ordnet die Äste an: [twoSided] = rechts und links der Mitte (breit, für Exporte und
         * Querformat), sonst nur rechts (schmal, für das Hochformat).
         */
        fun compute(model: MindmapModel, measure: TextMeasure, twoSided: Boolean = true): MindmapLayout {
            fun box(text: String, style: NodeStyle): Triple<List<String>, Float, Float> {
                val lines = wrap(text, style, measure)
                val tw = lines.maxOfOrNull { measure.width(it, style.textSize, style.bold) } ?: 0f
                val w = min(tw, style.maxWidth) + 2 * style.padX
                val h = lines.size * lineHeight(style) + 2 * style.padY
                return Triple(lines, w, h)
            }

            val root = box(model.title, NodeStyle.ROOT)
            class Sub(val idx: Int, val head: Triple<List<String>, Float, Float>,
                      val leaves: List<Triple<List<String>, Float, Float>>) {
                val leavesH = leaves.sumOf { it.third.toDouble() }.toFloat() + LEAF_SPACING * max(0, leaves.size - 1)
                val height = max(head.third, leavesH)
                val leafW = leaves.maxOfOrNull { it.second } ?: 0f
            }
            val subs = model.branches.mapIndexed { i, b ->
                Sub(i, box(b.title, NodeStyle.BRANCH), b.leaves.map { box(it, NodeStyle.LEAF) })
            }

            // Aufteilung rechts/links: rechts so viele Äste, bis etwa die Hälfte der Höhe erreicht ist
            val total = subs.sumOf { it.height.toDouble() }.toFloat()
            val right = mutableListOf<Sub>()
            val left = mutableListOf<Sub>()
            var acc = 0f
            for (s in subs) {
                val toRight = left.isEmpty() && (!twoSided || right.isEmpty() || acc + s.height / 2 <= total / 2)
                if (toRight) { right += s; acc += s.height } else left += s
            }

            val nodes = mutableListOf<MNode>()
            val edges = mutableListOf<MEdge>()
            val rw = root.second
            val rh = root.third
            nodes += MNode(-rw / 2, -rh / 2, rw, rh, root.first, NodeStyle.ROOT, -1)

            fun place(side: List<Sub>, dir: Int) {
                if (side.isEmpty()) return
                val colH = side.sumOf { it.height.toDouble() }.toFloat() + BRANCH_SPACING * (side.size - 1)
                var top = -colH / 2
                val headW = side.maxOf { it.head.second }
                for (s in side) {
                    val cy = top + s.height / 2
                    val (hl, hw, hh) = s.head
                    // Äste einer Seite bündig an der Mitte ausrichten
                    val hx = if (dir > 0) rw / 2 + GAP_ROOT else -rw / 2 - GAP_ROOT - hw
                    nodes += MNode(hx, cy - hh / 2, hw, hh, hl, NodeStyle.BRANCH, s.idx)
                    edges += MEdge(dir * rw / 2, 0f, if (dir > 0) hx else hx + hw, cy, s.idx, true)
                    val leafX0 = if (dir > 0) rw / 2 + GAP_ROOT + headW + GAP_LEAF
                    else -rw / 2 - GAP_ROOT - headW - GAP_LEAF
                    var ly = cy - s.leavesH / 2
                    for ((ll, lw, lh) in s.leaves) {
                        val lx = if (dir > 0) leafX0 else leafX0 - lw
                        nodes += MNode(lx, ly, lw, lh, ll, NodeStyle.LEAF, s.idx)
                        edges += MEdge(if (dir > 0) hx + hw else hx, cy, if (dir > 0) lx else lx + lw, ly + lh / 2, s.idx, false)
                        ly += lh + LEAF_SPACING
                    }
                    top += s.height + BRANCH_SPACING
                }
            }
            place(right, 1)
            place(left, -1)

            // In positive Koordinaten verschieben (Rand [MARGIN])
            val minX = nodes.minOf { it.x }
            val minY = nodes.minOf { it.y }
            val maxX = nodes.maxOf { it.x + it.w }
            val maxY = nodes.maxOf { it.y + it.h }
            val dx = MARGIN - minX
            val dy = MARGIN - minY
            return MindmapLayout(
                nodes = nodes.map { it.copy(x = it.x + dx, y = it.y + dy) },
                edges = edges.map { it.copy(x1 = it.x1 + dx, y1 = it.y1 + dy, x2 = it.x2 + dx, y2 = it.y2 + dy) },
                width = maxX - minX + 2 * MARGIN,
                height = maxY - minY + 2 * MARGIN,
                kinds = model.branches.map { it.kind },
            )
        }

        /**
         * Bricht [text] wortweise auf die Knotenbreite um; mehr als [NodeStyle.maxLines] Zeilen
         * werden mit „…“ gekürzt, überlange Wörter hart geteilt.
         */
        fun wrap(text: String, style: NodeStyle, measure: TextMeasure): List<String> {
            val maxW = style.maxWidth
            fun w(s: String) = measure.width(s, style.textSize, style.bold)
            val words = text.replace(Regex("\\s+"), " ").trim().split(' ').filter { it.isNotEmpty() }
            val lines = mutableListOf<String>()
            var cur = ""
            for (word in words) {
                val cand = if (cur.isEmpty()) word else "$cur $word"
                if (w(cand) <= maxW) { cur = cand; continue }
                if (cur.isNotEmpty()) lines += cur
                // Überlanges Wort zerteilen
                var rest = word
                while (w(rest) > maxW && rest.length > 1) {
                    var n = rest.length - 1
                    while (n > 1 && w(rest.substring(0, n) + "-") > maxW) n--
                    lines += rest.substring(0, n) + "-"
                    rest = rest.substring(n)
                }
                cur = rest
            }
            if (cur.isNotEmpty()) lines += cur
            if (lines.isEmpty()) return listOf("")
            if (lines.size <= style.maxLines) return lines
            val kept = lines.take(style.maxLines).toMutableList()
            var last = kept.last()
            while (last.isNotEmpty() && w("$last…") > maxW) last = last.dropLast(1)
            kept[kept.lastIndex] = last.trimEnd(' ', ',', ';', ':', '-') + "…"
            return kept
        }
    }
}

/** Farben einer Mindmap (ARGB). Hell für Exporte, hell/dunkel in der App. */
data class MindmapColors(
    val background: Int,
    val rootFill: Int,
    val rootText: Int,
    val leafFill: Int,
    val leafText: Int,
    /** Astfarben für Themen (rotierend) und die festen Äste. */
    val topics: List<Int>,
    val decisions: Int,
    val open: Int,
    val tasks: Int,
    val dark: Boolean,
) {
    fun branchColor(layout: MindmapLayout, branch: Int): Int {
        val kind = layout.kinds.getOrElse(branch) { BranchKind.TOPIC }
        return when (kind) {
            BranchKind.DECISIONS -> decisions
            BranchKind.OPEN -> open
            BranchKind.TASKS -> tasks
            BranchKind.TOPIC -> {
                val topicIndex = layout.kinds.take(branch).count { it == BranchKind.TOPIC }
                topics[topicIndex % topics.size]
            }
        }
    }

    /** Schriftfarbe auf einer Astfarbe: weiß oder fast schwarz, je nach Helligkeit. */
    fun onBranch(color: Int): Int = if (luminance(color) > 0.45) 0xFF111827.toInt() else 0xFFFFFFFF.toInt()

    /** Blattfüllung: Astfarbe leicht über den Blatthintergrund gelegt. */
    fun leafTint(color: Int): Int = blend(leafFill, color, if (dark) 0.22f else 0.12f)

    companion object {
        val LIGHT = MindmapColors(
            background = 0xFFFFFFFF.toInt(),
            rootFill = 0xFF221A8F.toInt(),
            rootText = 0xFFFFFFFF.toInt(),
            leafFill = 0xFFFFFFFF.toInt(),
            leafText = 0xFF1F2937.toInt(),
            topics = listOf(0xFF4F46E5, 0xFF0F766E, 0xFFC2410C, 0xFFBE185D, 0xFF0369A1, 0xFF7E22CE, 0xFFA16207, 0xFF4D7C0F)
                .map { it.toInt() },
            decisions = 0xFF15803D.toInt(),
            open = 0xFFD97706.toInt(),
            tasks = 0xFF334155.toInt(),
            dark = false,
        )
        val DARK = MindmapColors(
            background = 0xFF121218.toInt(),
            rootFill = 0xFFC3C0FF.toInt(),
            rootText = 0xFF110C4A.toInt(),
            leafFill = 0xFF1E1E26.toInt(),
            leafText = 0xFFE5E7EB.toInt(),
            topics = listOf(0xFFA5B4FC, 0xFF5EEAD4, 0xFFFDBA74, 0xFFF9A8D4, 0xFF7DD3FC, 0xFFD8B4FE, 0xFFFCD34D, 0xFFBEF264)
                .map { it.toInt() },
            decisions = 0xFF86EFAC.toInt(),
            open = 0xFFFCD34D.toInt(),
            tasks = 0xFFCBD5E1.toInt(),
            dark = true,
        )

        internal fun luminance(c: Int): Double {
            fun ch(v: Int): Double {
                val s = v / 255.0
                return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * ch((c shr 16) and 0xFF) + 0.7152 * ch((c shr 8) and 0xFF) + 0.0722 * ch(c and 0xFF)
        }

        internal fun blend(base: Int, over: Int, a: Float): Int {
            fun mix(s: Int) = (((base shr s) and 0xFF) * (1 - a) + ((over shr s) and 0xFF) * a).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
        }
    }
}

/** Grundlinie der Zeile [i] eines Knotens (gemeinsam für Canvas und SVG). */
internal fun baselineOf(n: MNode, i: Int): Float {
    val lh = MindmapLayout.lineHeight(n.style)
    return n.y + n.style.padY + i * lh + (lh - n.style.textSize) / 2 + n.style.textSize * 0.8f
}

/** Waagerechte, sanft geschwungene Verbindung (kubische Bézierkurve): Kontrollpunkte. */
internal fun edgeControls(e: MEdge): FloatArray {
    val mx = (e.x1 + e.x2) / 2
    return floatArrayOf(mx, e.y1, mx, e.y2)
}

/** SVG der Mindmap (eigenständig, ohne Schriftdateien; Schrift „sans-serif“ des Betrachters). */
object MindmapSvg {
    fun render(layout: MindmapLayout, colors: MindmapColors = MindmapColors.LIGHT, title: String = ""): String {
        val sb = StringBuilder()
        val w = fmt(layout.width)
        val h = fmt(layout.height)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"$w\" height=\"$h\" viewBox=\"0 0 $w $h\" ")
            .append("font-family=\"Roboto, 'Segoe UI', Arial, Helvetica, sans-serif\">\n")
        if (title.isNotBlank()) sb.append("<title>").append(xml(title)).append("</title>\n")
        sb.append("<rect width=\"100%\" height=\"100%\" fill=\"").append(hex(colors.background)).append("\"/>\n")
        for (e in layout.edges) {
            val c = edgeControls(e)
            sb.append("<path d=\"M").append(fmt(e.x1)).append(' ').append(fmt(e.y1))
                .append(" C").append(fmt(c[0])).append(' ').append(fmt(c[1])).append(' ')
                .append(fmt(c[2])).append(' ').append(fmt(c[3])).append(' ')
                .append(fmt(e.x2)).append(' ').append(fmt(e.y2))
                .append("\" fill=\"none\" stroke=\"").append(hex(colors.branchColor(layout, e.branch)))
                .append("\" stroke-width=\"").append(if (e.thick) "3" else "1.6")
                .append("\" stroke-linecap=\"round\"/>\n")
        }
        for (n in layout.nodes) {
            val (fill, stroke, text) = nodeColors(layout, colors, n)
            sb.append("<rect x=\"").append(fmt(n.x)).append("\" y=\"").append(fmt(n.y))
                .append("\" width=\"").append(fmt(n.w)).append("\" height=\"").append(fmt(n.h))
                .append("\" rx=\"").append(fmt(n.style.radius)).append("\" fill=\"").append(hex(fill)).append('"')
            if (stroke != null) sb.append(" stroke=\"").append(hex(stroke)).append("\" stroke-width=\"1.2\"")
            sb.append("/>\n")
            val anchor = if (n.style.centered) "middle" else "start"
            val tx = if (n.style.centered) n.x + n.w / 2 else n.x + n.style.padX
            n.lines.forEachIndexed { i, line ->
                sb.append("<text x=\"").append(fmt(tx)).append("\" y=\"").append(fmt(baselineOf(n, i)))
                    .append("\" font-size=\"").append(fmt(n.style.textSize)).append('"')
                    .append(" text-anchor=\"").append(anchor).append('"')
                if (n.style.bold) sb.append(" font-weight=\"bold\"")
                sb.append(" fill=\"").append(hex(text)).append("\">").append(xml(line)).append("</text>\n")
            }
        }
        sb.append("</svg>\n")
        return sb.toString()
    }

    /** (Füllung, Rahmen oder null, Schrift) eines Knotens. */
    internal fun nodeColors(layout: MindmapLayout, c: MindmapColors, n: MNode): Triple<Int, Int?, Int> = when (n.style) {
        NodeStyle.ROOT -> Triple(c.rootFill, null, c.rootText)
        NodeStyle.BRANCH -> {
            val b = c.branchColor(layout, n.branch)
            Triple(b, null, c.onBranch(b))
        }
        NodeStyle.LEAF -> {
            val b = c.branchColor(layout, n.branch)
            Triple(c.leafTint(b), b, c.leafText)
        }
    }

    private fun fmt(v: Float): String {
        val r = Math.round(v * 10) / 10.0
        return if (r == Math.floor(r)) r.toLong().toString() else r.toString()
    }

    private fun hex(c: Int) = String.format(java.util.Locale.ROOT, "#%06X", c and 0xFFFFFF)

    internal fun xml(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                else -> if (ch < ' ' && ch != '\t') sb.append(' ') else sb.append(ch)
            }
        }
        return sb.toString()
    }
}
