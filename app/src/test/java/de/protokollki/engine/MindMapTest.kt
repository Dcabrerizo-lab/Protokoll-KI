package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.ProtocolMode
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MindMapTest {

    private val longPoint =
        "Die Fahrzeugflotte wird bis zum Sommer schrittweise auf Elektroantrieb umgestellt und geprüft"

    private fun meeting(mode: ProtocolMode = ProtocolMode.ERGEBNIS) = Meeting(
        id = "m",
        title = "Teamsitzung (Dezember)",
        createdAt = 0L,
        audioFile = "/dev/null",
        mode = mode,
        summary = Summary(
            overview = "Kurz.",
            topics = listOf(
                Topic("Budget", listOf("Freigabe erteilt", " ", "Q3 prüfen"), listOf(4, -1, 7)),
                Topic("Fuhrpark", listOf(longPoint)),
                Topic("", emptyList()),
            ),
            decisions = listOf("Budget steht [final]"),
            openPoints = listOf("Raumfrage"),
            decisionRefs = listOf(2),
        ),
        tasks = listOf(
            TaskItem("Bericht schreiben", "Anna", ref = 3),
            TaskItem("Termin finden", "offen"),
            TaskItem(" "),
        ),
    )

    @Test
    fun shortenCutsAtWordBoundary() {
        assertEquals("kurz", MindMap.shorten("  kurz  "))
        val s = MindMap.shorten(longPoint)
        assertTrue(s.length <= MindMap.LEAF_MAX)
        assertTrue(s.endsWith("…"))
        assertTrue(longPoint.startsWith(s.removeSuffix("…")))
        // ohne Leerzeichen hart abschneiden
        assertEquals(10, MindMap.shorten("x".repeat(50), 10).length)
    }

    @Test
    fun treeContainsAllItems() {
        val root = MindMap.build(meeting())
        assertEquals("Teamsitzung (Dezember)", root.label)
        assertEquals(
            listOf("Budget", "Fuhrpark", MindMap.DECISIONS, MindMap.TASKS, MindMap.OPEN),
            root.children.map { it.label },
        )
        val budget = root.children[0]
        assertEquals(listOf("Freigabe erteilt", "Q3 prüfen"), budget.children.map { it.label })
        // Belege bleiben trotz übersprungener Leerzeile richtig zugeordnet
        assertEquals(listOf(4, 7), budget.children.map { it.ref })
        assertTrue(root.children[1].children.single().label.length <= MindMap.LEAF_MAX)
        assertEquals(2, root.children[2].children.single().ref)
        val tasks = root.children[3].children
        assertEquals(listOf("Anna: Bericht schreiben", "Termin finden"), tasks.map { it.label })
        assertEquals(listOf(3, -1), tasks.map { it.ref })
        assertEquals(listOf("Raumfrage"), root.children[4].children.map { it.label })
    }

    @Test
    fun emptySectionsAreLeftOut() {
        val m = meeting().copy(
            summary = Summary(overview = "x", topics = listOf(Topic("A", listOf("p")))),
            tasks = emptyList(),
        )
        assertEquals(listOf("A"), MindMap.build(m).children.map { it.label })
        assertFalse(MindMap.available(m.copy(summary = Summary(overview = "nur Text"))))
        assertFalse(MindMap.available(meeting(ProtocolMode.WORT)))
        assertNull(MindMap.mermaidOrNull(meeting(ProtocolMode.WORT)))
    }

    @Test
    fun mermaidIsWellFormed() {
        val mm = MindMap.mermaidOrNull(meeting())
        assertNotNull(mm)
        val lines = mm!!.trimEnd().lines()
        assertEquals("mindmap", lines[0])
        assertEquals("  root((Teamsitzung Dezember))", lines[1])
        assertTrue("    Budget" in lines)
        assertTrue("      Freigabe erteilt" in lines)
        assertTrue("      Budget steht final" in lines)
        assertTrue("      Anna: Bericht schreiben" in lines)
        // keine Klammern außerhalb der Wurzel, Einrückung immer in Zweierschritten
        lines.drop(2).forEach { l ->
            assertFalse(l, l.any { it in "()[]{}\"`" })
            assertEquals(0, (l.length - l.trimStart().length) % 2)
        }
        assertEquals("a:b", MindMap.mermaidText("a::b"))
        assertEquals("–", MindMap.mermaidText("()"))
    }

    @Test
    fun layoutPlacesAllNodesWithoutOverlap() {
        val root = MindMap.build(meeting())
        val layout = MindMapLayouter.layout(root)
        val total = 1 + root.children.size + root.children.sumOf { it.children.size }
        assertEquals(total, layout.nodes.size)
        assertEquals(total - 1, layout.edges.size)
        // jeder Knoten des Baums ist genau einmal platziert
        val labels = layout.nodes.map { it.node.label }
        root.children.forEach { b ->
            assertTrue(b.label in labels)
            b.children.forEach { assertTrue(it.label in labels) }
        }
        val center = layout.nodes[0]
        assertEquals(0, center.depth)
        assertEquals(0f, center.cx, 0.001f)

        val ring = layout.nodes.filter { it.depth == 1 }
        for (i in ring.indices) for (j in i + 1 until ring.size) {
            assertFalse("Äste ${ring[i].node.label} / ${ring[j].node.label} überlappen", ring[i].overlaps(ring[j]))
        }
        // Kein Knoten überlappt einen anderen
        val all = layout.nodes
        for (i in all.indices) for (j in i + 1 until all.size) {
            assertFalse("${all[i].node.label} / ${all[j].node.label}", all[i].overlaps(all[j]))
        }
        // Äste auf beiden Seiten, Blätter auf der Seite ihres Astes
        assertTrue(ring.any { it.side == 1 } && ring.any { it.side == -1 })
        layout.nodes.filter { it.depth == 2 }.forEach { leaf ->
            val branch = ring.first { it.branch == leaf.branch }
            assertEquals(branch.side, leaf.side)
            if (leaf.side > 0) assertTrue(leaf.left > branch.right) else assertTrue(leaf.right < branch.left)
        }
    }

    @Test
    fun layoutHitTestFindsLeaf() {
        val layout = MindMapLayouter.layout(MindMap.build(meeting()))
        val leaf = layout.nodes.first { it.node.label == "Anna: Bericht schreiben" }
        assertEquals(leaf, layout.hit(leaf.cx, leaf.cy))
        assertEquals(layout.nodes[0], layout.hit(0f, 0f))
        assertNull(layout.hit(layout.maxX + 100f, 0f))
    }

    @Test
    fun layoutWithManyBranchesStaysSeparate() {
        val m = meeting().copy(
            summary = Summary(
                overview = "x",
                topics = (1..12).map { i -> Topic("Thema $i mit etwas längerem Titel", (1..i % 4).map { "Punkt $it" }) },
            ),
        )
        val layout = MindMapLayouter.layout(MindMap.build(m))
        val ring = layout.nodes.filter { it.depth == 1 }
        assertEquals(13, ring.size)   // 12 Themen + Aufgaben
        for (i in ring.indices) for (j in i + 1 until ring.size) assertFalse(ring[i].overlaps(ring[j]))
        // beide Seiten etwa gleich hoch
        val right = ring.filter { it.side == 1 }
        val left = ring.filter { it.side == -1 }
        assertTrue(right.isNotEmpty() && left.isNotEmpty())
    }

    @Test
    fun emptyTreeLayout() {
        val layout = MindMapLayouter.layout(MindNode("Nur Titel", MindKind.ROOT))
        assertEquals(1, layout.nodes.size)
        assertTrue(layout.edges.isEmpty())
    }
}
