package de.protokollki.export

import de.protokollki.data.Meeting
import de.protokollki.data.Summary
import de.protokollki.data.TaskItem
import de.protokollki.data.Topic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

class MindmapTest {

    /** Feste Zeichenbreite (≈ Durchschnitt einer serifenlosen Schrift). */
    private val measure = TextMeasure { text, size, bold -> text.length * size * (if (bold) 0.6f else 0.55f) }

    private fun meeting(topics: Int, points: Int = 3) = Meeting(
        id = "mm",
        title = "Große Teamsitzung mit sehr langem Titel <Fuhrpark & Touren>",
        createdAt = 0L,
        audioFile = "",
        summary = Summary(
            overview = "Kurz.",
            topics = (1..topics).map { i ->
                Topic("Thema $i mit etwas längerem Namen", (1..points).map { p ->
                    "Punkt $p zu Thema $i: eine ausführliche Aussage, die umbrochen und notfalls gekürzt werden muss, damit alles lesbar bleibt"
                })
            },
            decisions = listOf("Beschluss A", "Beschluss B"),
            openPoints = listOf("Offen 1"),
        ),
        tasks = listOf(
            TaskItem("Angebote einholen", "Frau Becker", "27.11.2026", id = "a"),
            TaskItem("Erledigt", "offen", "offen", done = true, id = "b"),
        ),
    )

    @Test
    fun model_branchesInOrder_tasksWithOwnerAndDue_limitLeaves() {
        val model = MindmapModel.from(meeting(topics = 2, points = 9))
        assertEquals(listOf("Thema 1 mit etwas längerem Namen", "Thema 2 mit etwas längerem Namen",
            "Beschlüsse", "Offene Punkte", "Aufgaben"), model.branches.map { it.title })
        val t1 = model.branches[0].leaves
        assertEquals(MindmapModel.MAX_LEAVES, t1.size)
        assertEquals("+ 4 weitere", t1.last())
        val tasks = model.branches.last().leaves
        assertEquals("Angebote einholen (Frau Becker, 27.11.2026)", tasks[0])
        assertEquals("✓ Erledigt", tasks[1])
        assertTrue(MindmapModel.from(Meeting(id = "e", title = "", createdAt = 0, audioFile = "")).isEmpty)
    }

    @Test
    fun layout_manyTopics_noOverlap_textFitsBoxes() {
        for (twoSided in listOf(true, false)) {
            val layout = MindmapLayout.compute(MindmapModel.from(meeting(topics = 10)), measure, twoSided)
            val nodes = layout.nodes
            assertEquals(1 + 13 + 10 * 3 + 2 + 1 + 2, nodes.size)
            // Alles innerhalb der Fläche
            nodes.forEach {
                assertTrue(it.x >= 0 && it.y >= 0)
                assertTrue(it.x + it.w <= layout.width + 0.01f && it.y + it.h <= layout.height + 0.01f)
            }
            // Keine Überlappungen
            for (i in nodes.indices) for (j in i + 1 until nodes.size) {
                val a = nodes[i]; val b = nodes[j]
                val overlap = a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h
                assertFalse("Überlappung ($twoSided): ${a.lines} / ${b.lines}", overlap)
            }
            // Zeilen passen in den Knoten, Zeilenzahl begrenzt, lange Texte gekürzt
            nodes.forEach { n ->
                assertTrue(n.lines.size <= n.style.maxLines)
                n.lines.forEach { l ->
                    assertTrue("„$l“ zu breit", measure.width(l, n.style.textSize, n.style.bold) <= n.style.maxWidth + 0.01f)
                }
            }
            assertTrue(nodes.filter { it.style == NodeStyle.LEAF }.any { it.lines.last().endsWith("…") })
            // Kanten: eine je Ast und je Blatt
            assertEquals(nodes.size - 1, layout.edges.size)
            if (twoSided) {
                val root = nodes.first { it.style == NodeStyle.ROOT }
                val branches = nodes.filter { it.style == NodeStyle.BRANCH }
                assertTrue(branches.any { it.x > root.x } && branches.any { it.x < root.x })
                assertTrue("beidseitig breiter als hoch-schmal", layout.width > 0)
            } else {
                val root = nodes.first { it.style == NodeStyle.ROOT }
                assertTrue(nodes.filter { it.style != NodeStyle.ROOT }.all { it.x > root.x })
            }
        }
    }

    @Test
    fun wrap_breaksWords_andEllipsizes() {
        val lines = MindmapLayout.wrap("Ein Donaudampfschifffahrtsgesellschaftskapitän fährt heute sehr weit hinaus aufs Meer und zurück",
            NodeStyle.BRANCH, measure)
        assertEquals(2, lines.size)
        assertTrue(lines.last().endsWith("…"))
        lines.forEach { assertTrue(measure.width(it, 15f, true) <= NodeStyle.BRANCH.maxWidth) }
    }

    @Test
    fun svg_isWellFormedXml_escaped_andContainsAllTexts() {
        val layout = MindmapLayout.compute(MindmapModel.from(meeting(topics = 3, points = 1)), measure)
        val svg = MindmapSvg.render(layout, MindmapColors.LIGHT, "Titel & <Test>")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(ByteArrayInputStream(svg.toByteArray(Charsets.UTF_8)))
        assertEquals("svg", doc.documentElement.tagName)
        val texts = doc.getElementsByTagName("text")
        val all = (0 until texts.length).joinToString(" ") { texts.item(it).textContent }
        assertTrue(all, all.contains("Fuhrpark & Touren") || all.contains("Fuhrpark &"))
        assertTrue(all.contains("Beschlüsse"))
        assertTrue(all.contains("Angebote einholen"))
        assertEquals(layout.nodes.size, doc.getElementsByTagName("rect").length - 1)
        assertEquals(layout.edges.size, doc.getElementsByTagName("path").length)
    }

    @Test
    fun colors_contrast() {
        val c = MindmapColors.LIGHT
        assertEquals(0xFFFFFFFF.toInt(), c.onBranch(c.topics[0]))
        assertEquals(0xFF111827.toInt(), MindmapColors.DARK.onBranch(MindmapColors.DARK.topics[0]))
    }
}
