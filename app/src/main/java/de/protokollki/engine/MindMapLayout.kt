package de.protokollki.engine

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/*
 * Anordnung der Mindmap-Knoten als reine Funktion (ohne Compose, per JVM-Test prüfbar).
 *
 * Der Titel liegt in der Mitte (0, 0); die Äste strahlen nach rechts und links aus und werden
 * so verteilt, dass beide Seiten etwa gleich hoch sind. Die Blätter eines Astes stehen
 * untereinander in einer gemeinsamen Spalte je Seite. Dadurch überlappen weder Äste noch
 * Blätter – unabhängig von der Textlänge.
 */

/** Größe eines Knotens (Breite, Höhe) in beliebiger Einheit (dp, px …). */
data class NodeSize(val width: Float, val height: Float)

data class PlacedNode(
    val node: MindNode,
    /** 0 = Mitte, 1 = Ast, 2 = Blatt */
    val depth: Int,
    /** Index des Astes (für Farben), -1 für die Mitte. */
    val branch: Int,
    /** -1 = links, 1 = rechts, 0 = Mitte */
    val side: Int,
    val cx: Float,
    val cy: Float,
    val width: Float,
    val height: Float,
) {
    val left get() = cx - width / 2
    val right get() = cx + width / 2
    val top get() = cy - height / 2
    val bottom get() = cy + height / 2

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    fun overlaps(o: PlacedNode): Boolean =
        left < o.right && o.left < right && top < o.bottom && o.top < bottom
}

/** Verbindung von [from] zu [to] (Indizes in [MindMapLayout.nodes]). */
data class MindEdge(val from: Int, val to: Int)

class MindMapLayout(val nodes: List<PlacedNode>, val edges: List<MindEdge>) {
    val minX: Float = nodes.minOfOrNull { it.left } ?: 0f
    val maxX: Float = nodes.maxOfOrNull { it.right } ?: 0f
    val minY: Float = nodes.minOfOrNull { it.top } ?: 0f
    val maxY: Float = nodes.maxOfOrNull { it.bottom } ?: 0f
    val width get() = maxX - minX
    val height get() = maxY - minY

    /** Oberster Knoten an der Stelle (Blätter vor Ästen vor der Mitte). */
    fun hit(x: Float, y: Float): PlacedNode? =
        nodes.filter { it.contains(x, y) }.maxByOrNull { it.depth }
}

object MindMapLayouter {
    /**
     * Grobe Größenschätzung ohne Textvermessung (für Tests und als Rückfall):
     * Zeichenbreite [charW], Zeilenhöhe [lineH], umbrochen auf [maxW].
     */
    fun estimate(
        node: MindNode,
        depth: Int,
        charW: Float = 7.5f,
        lineH: Float = 18f,
        pad: Float = 12f,
    ): NodeSize {
        val maxW = when (depth) { 0 -> 180f; 1 -> 150f; else -> 200f }
        val textW = max(1, node.label.length) * charW
        val lines = ceil(textW / maxW).toInt().coerceAtLeast(1)
        return NodeSize(min(textW, maxW) + 2 * pad, lines * lineH + pad)
    }

    fun layout(
        root: MindNode,
        hGap: Float = 40f,
        leafGap: Float = 8f,
        branchGap: Float = 20f,
        size: (MindNode, Int) -> NodeSize = { n, d -> estimate(n, d) },
    ): MindMapLayout {
        val rootSize = size(root, 0)
        val branches = root.children
        val branchSizes = branches.map { size(it, 1) }
        val leafSizes = branches.map { b -> b.children.map { size(it, 2) } }
        val leavesHeight = leafSizes.map { ls ->
            if (ls.isEmpty()) 0f else ls.sumOf { it.height.toDouble() }.toFloat() + leafGap * (ls.size - 1)
        }
        val blockHeight = branches.indices.map { max(branchSizes[it].height, leavesHeight[it]) }

        // Seiten verteilen: der Reihe nach auf die niedrigere Seite (bei Gleichstand rechts)
        val sides = IntArray(branches.size)
        var hRight = 0f
        var hLeft = 0f
        for (i in branches.indices) {
            if (hRight <= hLeft) { sides[i] = 1; hRight += blockHeight[i] + branchGap }
            else { sides[i] = -1; hLeft += blockHeight[i] + branchGap }
        }

        val nodes = mutableListOf(
            PlacedNode(root, 0, -1, 0, 0f, 0f, rootSize.width, rootSize.height),
        )
        val edges = mutableListOf<MindEdge>()
        for (side in intArrayOf(1, -1)) {
            val idx = branches.indices.filter { sides[it] == side }
            if (idx.isEmpty()) continue
            val total = idx.sumOf { blockHeight[it].toDouble() }.toFloat() + branchGap * (idx.size - 1)
            val branchStart = rootSize.width / 2 + hGap
            val maxBranchW = idx.maxOf { branchSizes[it].width }
            val leafStart = branchStart + maxBranchW + hGap
            var y = -total / 2
            for (i in idx) {
                val bs = branchSizes[i]
                val cy = y + blockHeight[i] / 2
                val branchIndex = nodes.size
                nodes += PlacedNode(branches[i], 1, i, side, side * (branchStart + bs.width / 2), cy, bs.width, bs.height)
                edges += MindEdge(0, branchIndex)
                var ly = cy - leavesHeight[i] / 2
                branches[i].children.forEachIndexed { j, leaf ->
                    val ls = leafSizes[i][j]
                    nodes += PlacedNode(leaf, 2, i, side, side * (leafStart + ls.width / 2), ly + ls.height / 2, ls.width, ls.height)
                    edges += MindEdge(branchIndex, nodes.size - 1)
                    ly += ls.height + leafGap
                }
                y += blockHeight[i] + branchGap
            }
        }
        return MindMapLayout(nodes, edges)
    }
}
