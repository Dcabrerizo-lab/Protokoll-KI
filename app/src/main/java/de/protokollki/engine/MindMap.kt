package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.ProtocolMode

/*
 * Mindmap eines fertigen Protokolls – rein aus den vorhandenen Daten, ohne weiteren
 * Sprachmodell-Aufruf. Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar).
 *
 * Mitte = Titel; erster Ring = Themen sowie „Beschlüsse“, „Aufgaben“, „Offene Punkte“
 * (nur wenn vorhanden); Blätter = Stichpunkte, Beschlüsse, Aufgaben (mit Verantwortlichen)
 * und offene Punkte, gekürzt auf etwa 60 Zeichen.
 */

enum class MindKind { ROOT, TOPIC, DECISIONS, TASKS, OPEN, LEAF }

data class MindNode(
    val label: String,
    val kind: MindKind,
    /** Index des Belegsegments in [Meeting.segments], -1 = keiner. */
    val ref: Int = -1,
    val children: List<MindNode> = emptyList(),
)

object MindMap {
    const val LEAF_MAX = 60
    const val BRANCH_MAX = 40
    const val ROOT_MAX = 50

    const val DECISIONS = "Beschlüsse"
    const val TASKS = "Aufgaben"
    const val OPEN = "Offene Punkte"

    /** Kürzt [s] auf höchstens [max] Zeichen, möglichst an einer Wortgrenze, mit „…“. */
    fun shorten(s: String, max: Int = LEAF_MAX): String {
        val t = s.replace(Regex("\\s+"), " ").trim()
        if (t.length <= max) return t
        var cut = t.substring(0, max - 1)
        val space = cut.lastIndexOf(' ')
        if (space >= max * 0.6) cut = cut.substring(0, space)
        return cut.trimEnd(' ', ',', ';', ':', '-', '–', '.') + "…"
    }

    private fun isOpenOwner(owner: String): Boolean =
        owner.isBlank() || owner.trim().equals("offen", ignoreCase = true)

    /** Baut den Baum der Mindmap aus Titel, Themen, Beschlüssen, Aufgaben und offenen Punkten. */
    fun build(m: Meeting): MindNode {
        val s = m.summary
        val branches = mutableListOf<MindNode>()
        s.topics.forEach { t ->
            val leaves = t.points.mapIndexedNotNull { i, p ->
                if (p.isBlank()) null else MindNode(shorten(p), MindKind.LEAF, t.refAt(i))
            }
            if (t.title.isNotBlank() || leaves.isNotEmpty()) {
                branches += MindNode(shorten(t.title.ifBlank { "Thema" }, BRANCH_MAX), MindKind.TOPIC, children = leaves)
            }
        }
        val decisions = s.decisions.mapIndexedNotNull { i, d ->
            if (d.isBlank()) null else MindNode(shorten(d), MindKind.LEAF, s.decisionRefs.getOrElse(i) { -1 })
        }
        if (decisions.isNotEmpty()) branches += MindNode(DECISIONS, MindKind.DECISIONS, children = decisions)
        val tasks = m.tasks.mapNotNull { t ->
            if (t.text.isBlank()) return@mapNotNull null
            val label = if (isOpenOwner(t.owner)) t.text else "${t.owner.trim()}: ${t.text.trim()}"
            MindNode(shorten(label), MindKind.LEAF, t.ref)
        }
        if (tasks.isNotEmpty()) branches += MindNode(TASKS, MindKind.TASKS, children = tasks)
        val open = s.openPoints.mapIndexedNotNull { i, p ->
            if (p.isBlank()) null else MindNode(shorten(p), MindKind.LEAF, s.openPointRefs.getOrElse(i) { -1 })
        }
        if (open.isNotEmpty()) branches += MindNode(OPEN, MindKind.OPEN, children = open)
        return MindNode(shorten(m.title.ifBlank { "Besprechung" }, ROOT_MAX), MindKind.ROOT, children = branches)
    }

    /** Ob sich eine Mindmap lohnt: Ergebnisprotokoll mit mindestens einem Ast. */
    fun available(m: Meeting): Boolean =
        m.mode == ProtocolMode.ERGEBNIS && build(m).children.isNotEmpty()

    /** Text für einen Mermaid-Knoten: Klammern, Anführungszeichen und „::“ würden die Syntax brechen. */
    fun mermaidText(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            when (c) {
                '(', ')', '[', ']', '{', '}', '\n', '\r', '\t' -> sb.append(' ')
                '"', '`' -> sb.append('\'')
                else -> sb.append(c)
            }
        }
        var t = sb.toString()
        while ("::" in t) t = t.replace("::", ":")
        return t.replace(Regex("\\s+"), " ").trim().ifEmpty { "–" }
    }

    /** Mermaid-`mindmap`-Diagramm (ohne Code-Zaun). */
    fun toMermaid(root: MindNode): String {
        val sb = StringBuilder("mindmap\n")
        sb.append("  root((").append(mermaidText(root.label)).append("))\n")
        fun add(n: MindNode, depth: Int) {
            sb.append("  ".repeat(depth + 1)).append(mermaidText(n.label)).append('\n')
            n.children.forEach { add(it, depth + 1) }
        }
        root.children.forEach { add(it, 1) }
        return sb.toString()
    }

    /** Mermaid-Diagramm für den Markdown-Export, oder null (Wortprotokoll / kein Inhalt). */
    fun mermaidOrNull(m: Meeting): String? {
        if (m.mode != ProtocolMode.ERGEBNIS) return null
        val root = build(m)
        return if (root.children.isEmpty()) null else toMermaid(root)
    }
}
