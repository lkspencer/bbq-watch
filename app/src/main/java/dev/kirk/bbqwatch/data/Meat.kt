package dev.kirk.bbqwatch.data

/**
 * What's on a probe, so saved cooks can be compared like with like
 * ("your 14–16 lb briskets at 250° stalled 3–5 hours"). Picking a cut also
 * sets the probe's done temp.
 */
enum class Cut(val label: String, val doneF: Int?, val defaultLb: Int) {
    BRISKET("Brisket", 203, 14),
    PORK_BUTT("Pork butt", 203, 9),
    RIBS("Ribs", 198, 3),
    CHICKEN("Chicken", 165, 5),
    OTHER("Other", null, 5),
}

/** A cut and, if known, its raw weight in whole pounds. */
data class Meat(val cut: Cut, val weightLb: Int? = null) {
    /** "Brisket · 14 lb", "Ribs" */
    val label: String get() = cut.label + (weightLb?.let { " · $it lb" } ?: "")

    companion object {
        val WEIGHT_RANGE = 1..40

        /**
         * The done temp after [old] becomes [new]: a new cut brings its own done
         * temp, and so does a cut picked when none is set. Re-picking the same cut
         * (to fix the weight) keeps a temp you've changed by hand.
         */
        fun doneTempAfter(old: Meat?, new: Meat?, currentDoneC: Double?): Double? {
            val doneF = new?.cut?.doneF ?: return currentDoneC
            return if (currentDoneC == null || old?.cut != new.cut) TempUnit.FAHRENHEIT.toCelsius(doneF.toDouble()) else currentDoneC
        }

        /** "1=BRISKET:14,2=RIBS:" */
        fun encode(meats: Map<Int, Meat>): String =
            meats.entries.sortedBy { it.key }.joinToString(",") { (slot, m) -> "$slot=${m.cut.name}:${m.weightLb ?: ""}" }

        fun decode(text: String?): Map<Int, Meat> =
            text.orEmpty().split(',').mapNotNull { entry ->
                val (slot, value) = entry.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
                val (cut, weight) = value.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
                val s = slot.toIntOrNull()?.takeIf { it in 1..PROBE_SLOTS } ?: return@mapNotNull null
                val c = Cut.entries.firstOrNull { it.name == cut } ?: return@mapNotNull null
                s to Meat(c, weight.toIntOrNull()?.takeIf { it in WEIGHT_RANGE })
            }.toMap()
    }
}

/**
 * When each probe's meat was wrapped (wall clock), newest last, a few per
 * probe. A wrap counts for the cook it falls inside, so moving the probe to
 * the next brisket starts that one unwrapped.
 */
object Wraps {
    private const val KEEP = 8

    fun add(wraps: Map<Int, List<Long>>, slot: Int, wallMs: Long): Map<Int, List<Long>> =
        wraps + (slot to (wraps[slot].orEmpty() + wallMs).takeLast(KEEP))

    fun removeLast(wraps: Map<Int, List<Long>>, slot: Int): Map<Int, List<Long>> =
        wraps + (slot to wraps[slot].orEmpty().dropLast(1))

    /** The wrap inside [fromMs]..[toMs], if there is one. */
    fun within(wraps: List<Long>?, fromMs: Long, toMs: Long): Long? = wraps?.lastOrNull { it in fromMs..toMs }

    /** "1=1765000000000;1765000300000,2=" */
    fun encode(wraps: Map<Int, List<Long>>): String =
        wraps.entries.filter { it.value.isNotEmpty() }.sortedBy { it.key }
            .joinToString(",") { (slot, times) -> "$slot=" + times.joinToString(";") }

    fun decode(text: String?): Map<Int, List<Long>> =
        text.orEmpty().split(',').mapNotNull { entry ->
            val (slot, times) = entry.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            val s = slot.toIntOrNull()?.takeIf { it in 1..PROBE_SLOTS } ?: return@mapNotNull null
            s to times.split(';').mapNotNull { it.toLongOrNull() }
        }.toMap()
}
