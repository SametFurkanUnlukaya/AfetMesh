package com.afet.mesh.ui.rescuer

import com.afet.mesh.model.DiscoveredNode
import com.afet.mesh.model.MeshEdge
import com.afet.mesh.model.MeshPacket
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Normalize [-1f, 1f] koordinat uzayında (merkez `(0, 0)` = Görevli) bir düğümün
 * yay-kuvvet (Force-Directed Graph) konum ve hız vektörü.
 */
data class GraphNodePosition(
    var x: Float,
    var y: Float,
    var vx: Float = 0f,
    var vy: Float = 0f,
    val pinned: Boolean = false,
)

/**
 * İşbirlikçi BLE Topoloji Haritası için sönümlü Yay-Kuvvet (Damped Force-Directed Graph)
 * yerleşim motoru ve BFS bağlantı yolu bulucusu.
 */
class TopologyLayoutEngine {

    private val positions = LinkedHashMap<String, GraphNodePosition>()

    fun snapshotPositions(): Map<String, GraphNodePosition> =
        positions.mapValues { (_, p) -> p.copy() }

    /**
     * Görevli merkez düğümünü `(0, 0)` noktasına sabitler, yeni keşfedilen düğümleri ve
     * kenar uçlarını deterministik açıyla (`deviceId.hashCode()`) yerleştirir ve artık aktif
     * listede/kenarlarda bulunmayan düğümleri temizler.
     */
    fun syncNodes(
        rescuerNodeId: String,
        discoveredNodes: List<DiscoveredNode>,
        edges: List<MeshEdge>,
    ) {
        val activeIds = LinkedHashSet<String>()
        activeIds.add(rescuerNodeId)
        for (node in discoveredNodes) {
            activeIds.add(node.deviceId)
        }
        for (edge in edges) {
            if (edge.nodeA != MeshPacket.NO_RELAY_ID) activeIds.add(edge.nodeA)
            if (edge.nodeB != MeshPacket.NO_RELAY_ID) activeIds.add(edge.nodeB)
        }

        val iterator = positions.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().key !in activeIds) {
                iterator.remove()
            }
        }

        val rescuerPos = positions[rescuerNodeId]
        if (rescuerPos == null) {
            positions[rescuerNodeId] = GraphNodePosition(x = 0f, y = 0f, pinned = true)
        } else {
            rescuerPos.x = 0f
            rescuerPos.y = 0f
            rescuerPos.vx = 0f
            rescuerPos.vy = 0f
        }

        val nodeLookup = discoveredNodes.associateBy { it.deviceId }
        for (id in activeIds) {
            if (id == rescuerNodeId || positions.containsKey(id)) continue
            val angleDeg = ((id.hashCode() and 0x7FFFFFFF) % 360).toDouble()
            val angleRad = angleDeg * PI / 180.0
            val info = nodeLookup[id]
            val initialRadius = if (info != null) {
                val rssiNorm = ((-info.rssi - 45).coerceIn(0, 55) / 55f)
                (0.26f + rssiNorm * 0.50f)
            } else {
                0.42f
            }
            positions[id] = GraphNodePosition(
                x = (initialRadius * cos(angleRad)).toFloat(),
                y = (initialRadius * sin(angleRad)).toFloat(),
            )
        }
    }

    /**
     * Bir fizik adımı çalıştırır:
     * - Bağlı olmayanlar dahil tüm düğümler birbirini Coulomb itme kuvvetiyle iter.
     * - Her `MeshEdge`, `estimatedDistanceMeters` değerine orantılı hedef uzunluğa doğru yay
     *   kuvvetiyle uçlarını çeker.
     * - Sönümleme (`DAMPING = 0.82f`), hız limiti ve dairesel sınır kilidi (`MAX_RADIUS = 0.86f`)
     *   sayesinde titreme ve taşma engellenir.
     */
    fun step(edges: List<MeshEdge>) {
        if (positions.size <= 1) return

        val keys = positions.keys.toList()
        val fx = FloatArray(keys.size)
        val fy = FloatArray(keys.size)
        val indexById = HashMap<String, Int>(keys.size)
        for (i in keys.indices) {
            indexById[keys[i]] = i
        }

        // 1. Tüm düğüm çiftleri arasında Coulomb itmesi
        for (i in keys.indices) {
            val posA = positions[keys[i]] ?: continue
            for (j in i + 1 until keys.size) {
                val posB = positions[keys[j]] ?: continue
                var dx = posB.x - posA.x
                var dy = posB.y - posA.y
                var distSq = dx * dx + dy * dy
                if (distSq < MIN_DIST_SQ) {
                    val fallbackAngle = ((keys[j].hashCode() and 0xFF) / 255.0) * 2.0 * PI
                    dx = (0.02 * cos(fallbackAngle)).toFloat()
                    dy = (0.02 * sin(fallbackAngle)).toFloat()
                    distSq = dx * dx + dy * dy
                }
                val dist = sqrt(distSq)
                val force = REPULSION_K / distSq.coerceAtLeast(MIN_DIST_SQ)
                val ux = dx / dist
                val uy = dy / dist
                fx[i] -= ux * force
                fy[i] -= uy * force
                fx[j] += ux * force
                fy[j] += uy * force
            }
        }

        // 2. Kenarlar boyunca Hooke yay kuvveti (hedef uzunluk estimatedDistanceMeters ile orantılı)
        for (edge in edges) {
            val idxA = indexById[edge.nodeA] ?: continue
            val idxB = indexById[edge.nodeB] ?: continue
            val posA = positions[edge.nodeA] ?: continue
            val posB = positions[edge.nodeB] ?: continue

            val dx = posB.x - posA.x
            val dy = posB.y - posA.y
            val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(0.001f)
            val restLength = targetRestLength(edge.estimatedDistanceMeters)
            val stiffness = if (edge.isStale) STALE_SPRING_K else ACTIVE_SPRING_K
            val displacement = dist - restLength
            val springForce = displacement * stiffness
            val ux = dx / dist
            val uy = dy / dist

            fx[idxA] += ux * springForce
            fy[idxA] += uy * springForce
            fx[idxB] -= ux * springForce
            fy[idxB] -= uy * springForce
        }

        // 3. Hız entegrasyonu, sönümleme (0.82f) ve radar çemberi sınır kilidi
        for (i in keys.indices) {
            val pos = positions[keys[i]] ?: continue
            if (pos.pinned) {
                pos.x = 0f
                pos.y = 0f
                pos.vx = 0f
                pos.vy = 0f
                continue
            }

            pos.vx = (pos.vx + fx[i]) * DAMPING
            pos.vy = (pos.vy + fy[i]) * DAMPING

            val speed = sqrt(pos.vx * pos.vx + pos.vy * pos.vy)
            if (speed > MAX_SPEED) {
                val scale = MAX_SPEED / speed
                pos.vx *= scale
                pos.vy *= scale
            }

            pos.x += pos.vx
            pos.y += pos.vy

            val radius = sqrt(pos.x * pos.x + pos.y * pos.y)
            if (radius > MAX_RADIUS) {
                val clampScale = MAX_RADIUS / radius
                pos.x *= clampScale
                pos.y *= clampScale
                pos.vx *= 0.5f
                pos.vy *= 0.5f
            } else if (radius < MIN_NON_PINNED_RADIUS && radius > 0.0001f) {
                val pushScale = MIN_NON_PINNED_RADIUS / radius
                pos.x *= pushScale
                pos.y *= pushScale
            }
        }
    }

    /**
     * Seçilen düğümden (`targetNodeId`) görevli düğümüne (`rescuerNodeId`) uzanan en kısa
     * aktif bağlantı yolunu BFS ile bulur (`[targetNodeId, ..., rescuerNodeId]`).
     */
    fun findPathToRescuer(
        targetNodeId: String,
        rescuerNodeId: String,
        edges: List<MeshEdge>,
        fallbackNode: DiscoveredNode? = null,
    ): List<String> {
        if (targetNodeId == rescuerNodeId) return listOf(rescuerNodeId)

        val activePath = bfsPath(
            start = targetNodeId,
            goal = rescuerNodeId,
            edges = edges.filter { !it.isStale },
        )
        if (activePath.isNotEmpty()) return activePath

        val anyPath = bfsPath(
            start = targetNodeId,
            goal = rescuerNodeId,
            edges = edges,
        )
        if (anyPath.isNotEmpty()) return anyPath

        // Henüz grafik kenarı oluşmamışsa paket üzerindeki hop zincirini fallback olarak kullan
        if (fallbackNode != null) {
            val packet = fallbackNode.packet
            val chain = ArrayList<String>(4)
            chain.add(targetNodeId)
            val firstRelay = packet.firstHopRelayId
            val lastRelay = packet.lastHopRelayId
            if (packet.hopCount >= 1 && firstRelay != MeshPacket.NO_RELAY_ID && firstRelay != targetNodeId) {
                chain.add(firstRelay)
            }
            if (packet.hopCount >= 2 && lastRelay != MeshPacket.NO_RELAY_ID && lastRelay != firstRelay && lastRelay != targetNodeId) {
                chain.add(lastRelay)
            }
            chain.add(rescuerNodeId)
            return chain
        }
        return listOf(targetNodeId)
    }

    private fun bfsPath(
        start: String,
        goal: String,
        edges: List<MeshEdge>,
    ): List<String> {
        if (edges.isEmpty()) return emptyList()
        val adjacency = HashMap<String, MutableList<String>>()
        for (edge in edges) {
            adjacency.getOrPut(edge.nodeA) { ArrayList() }.add(edge.nodeB)
            adjacency.getOrPut(edge.nodeB) { ArrayList() }.add(edge.nodeA)
        }

        val queue = ArrayDeque<String>()
        val parent = HashMap<String, String?>()
        queue.addLast(start)
        parent[start] = null

        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current == goal) {
                val path = ArrayList<String>()
                var cursor: String? = goal
                while (cursor != null) {
                    path.add(cursor)
                    cursor = parent[cursor]
                }
                path.reverse()
                return path
            }
            val neighbors = adjacency[current].orEmpty().sorted()
            for (next in neighbors) {
                if (!parent.containsKey(next)) {
                    parent[next] = current
                    queue.addLast(next)
                }
            }
        }
        return emptyList()
    }

    companion object {
        const val DAMPING: Float = 0.82f
        const val MAX_SPEED: Float = 0.055f
        const val MAX_RADIUS: Float = 0.86f
        const val MIN_NON_PINNED_RADIUS: Float = 0.16f

        private const val REPULSION_K: Float = 0.0042f
        private const val ACTIVE_SPRING_K: Float = 0.085f
        private const val STALE_SPRING_K: Float = 0.025f
        private const val MIN_DIST_SQ: Float = 0.008f

        fun targetRestLength(estimatedDistanceMeters: Double): Float {
            // Logaritmik ölçekle 0.1m..100m -> 0.22..0.72 normalize yay uzunluğu
            val clamped = estimatedDistanceMeters.coerceIn(0.1, 100.0)
            val logNorm = (ln(clamped + 1.0) / ln(101.0)).toFloat()
            return 0.22f + logNorm * 0.50f
        }

        fun pathEdgeKeys(path: List<String>): Set<String> {
            if (path.size < 2) return emptySet()
            val keys = HashSet<String>(path.size - 1)
            for (i in 0 until path.size - 1) {
                keys.add(MeshEdge.keyOf(path[i], path[i + 1]))
            }
            return keys
        }
    }
}
