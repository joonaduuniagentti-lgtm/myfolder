package io.github.joonaduuniagentti.myfolder.core.notes

/**
 * Joins two changed versions of a text when the version both started from is known.
 * Changes to different lines are both kept. Where both changed the same lines, both
 * versions of those lines are kept, and lines the two have in common are not repeated:
 * nothing the user wrote is lost.
 */
object NoteMerge {
    fun merge(base: String, mine: String, theirs: String): String {
        if (mine == theirs || theirs == base) return mine
        if (mine == base) return theirs
        val b = base.split('\n')
        val m = mine.split('\n')
        val t = theirs.split('\n')
        val toMine = matches(b, m)
        val toTheirs = matches(b, t)
        val out = ArrayList<String>()
        var atB = 0
        var atM = 0
        var atT = 0
        while (true) {
            // The next line that all three have.
            var next = atB
            while (next < b.size && (toMine[next] < 0 || toTheirs[next] < 0)) next++
            val endM = if (next < b.size) toMine[next] else m.size
            val endT = if (next < b.size) toTheirs[next] else t.size
            val partB = b.subList(atB, next)
            val partM = m.subList(atM, endM)
            val partT = t.subList(atT, endT)
            when {
                partM == partT -> out += partM
                partM == partB -> out += partT
                partT == partB -> out += partM
                else -> union(partT, partM, out)
            }
            if (next >= b.size) break
            out += b[next]
            atB = next + 1
            atM = endM + 1
            atT = endT + 1
        }
        return out.joinToString("\n")
    }

    private fun union(theirs: List<String>, mine: List<String>, out: MutableList<String>) {
        val common = matches(theirs, mine)
        var atM = 0
        for ((index, line) in theirs.withIndex()) {
            if (common[index] >= 0) {
                out += mine.subList(atM, common[index])
                atM = common[index] + 1
            }
            out += line
        }
        out += mine.subList(atM, mine.size)
    }

    /** For each line of [a], the line of [b] it corresponds to, or -1. Always increasing. */
    private fun matches(a: List<String>, b: List<String>): IntArray {
        val result = IntArray(a.size) { -1 }
        var head = 0
        while (head < a.size && head < b.size && a[head] == b[head]) {
            result[head] = head
            head++
        }
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) {
            result[a.size - 1 - tail] = b.size - 1 - tail
            tail++
        }
        compare(a, head, a.size - tail, b, head, b.size - tail, result)
        return result
    }

    private fun compare(a: List<String>, head: Int, endA: Int, b: List<String>, headB: Int, endB: Int, result: IntArray) {
        val n = endA - head
        val m = endB - headB
        if (n <= 0 || m <= 0) return
        if (n.toLong() * m > MAX_CELLS) {
            // Too long to compare every line with every other. Lines that are in both texts exactly
            // once are found first, and only what is between them is compared.
            var atA = head
            var atB = headB
            for ((i, j) in sameOnce(a, head, endA, b, headB, endB)) {
                result[i] = j
                compare(a, atA, i, b, atB, j, result)
                atA = i + 1
                atB = j + 1
            }
            if (atA > head) compare(a, atA, endA, b, atB, endB, result)
            return
        }
        val length = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                length[i][j] = if (a[head + i] == b[headB + j]) length[i + 1][j + 1] + 1 else maxOf(length[i + 1][j], length[i][j + 1])
            }
        }
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[head + i] == b[headB + j] -> {
                    result[head + i] = headB + j
                    i++
                    j++
                }
                length[i + 1][j] >= length[i][j + 1] -> i++
                else -> j++
            }
        }
    }

    /** Pairs of places of the lines that both have exactly once, as many as can be had with both in order. */
    private fun sameOnce(a: List<String>, fromA: Int, toA: Int, b: List<String>, fromB: Int, toB: Int): List<Pair<Int, Int>> {
        fun once(text: List<String>, from: Int, to: Int): Map<String, Int> {
            val places = HashMap<String, Int>()
            for (i in from until to) places[text[i]] = if (text[i] in places) -1 else i
            return places
        }
        val inB = once(b, fromB, toB)
        val pairs = once(a, fromA, toA).filter { (line, at) -> at >= 0 && (inB[line] ?: -1) >= 0 }
            .map { (line, at) -> at to inB.getValue(line) }.sortedBy { it.first }
        // The longest run of pairs that also goes forward in b.
        val ends = ArrayList<Int>() // index of the pair that ends the best run of each length
        val before = IntArray(pairs.size)
        for ((index, pair) in pairs.withIndex()) {
            var low = 0
            var high = ends.size
            while (low < high) {
                val middle = (low + high) / 2
                if (pairs[ends[middle]].second < pair.second) low = middle + 1 else high = middle
            }
            before[index] = if (low > 0) ends[low - 1] else -1
            if (low == ends.size) ends += index else ends[low] = index
        }
        val run = ArrayList<Pair<Int, Int>>()
        var at = ends.lastOrNull() ?: -1
        while (at >= 0) {
            run += pairs[at]
            at = before[at]
        }
        return run.asReversed()
    }

    private const val MAX_CELLS = 4_000_000L
}
