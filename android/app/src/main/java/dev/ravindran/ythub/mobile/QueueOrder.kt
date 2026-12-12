package dev.ravindran.ythub.mobile

import kotlin.random.Random

/**
 * Pure queue-order math. An "order" lists media-item (timeline) indices in the sequence they play.
 * With shuffle off it is the identity; the queue UI always speaks in order positions.
 */
internal object QueueOrder {
    /** A shuffle order that starts at [current], so enabling shuffle never hides part of the queue. */
    fun startingAt(current: Int, count: Int, random: Random = Random.Default): IntArray {
        if (count <= 0) return IntArray(0)
        val first = current.coerceIn(0, count - 1)
        return intArrayOf(first) + (0 until count).filter { it != first }.shuffled(random).toIntArray()
    }

    /**
     * Order after [added] items were inserted at timeline index [insertAt]: existing entries keep their
     * relative sequence and the new ones play contiguously from order position [position].
     */
    fun insert(order: IntArray, insertAt: Int, added: Int, position: Int): IntArray {
        val shifted = order.map { if (it >= insertAt) it + added else it }.toMutableList()
        shifted.addAll(position.coerceIn(0, shifted.size), (insertAt until insertAt + added).toList())
        return shifted.toIntArray()
    }

    fun move(order: IntArray, from: Int, to: Int): IntArray {
        if (from !in order.indices || to !in order.indices) return order
        return order.toMutableList().apply { add(to, removeAt(from)) }.toIntArray()
    }

    fun shuffleAfter(order: IntArray, position: Int, random: Random = Random.Default): IntArray {
        val keep = (position + 1).coerceIn(0, order.size)
        return (order.take(keep) + order.drop(keep).shuffled(random)).toIntArray()
    }
}
