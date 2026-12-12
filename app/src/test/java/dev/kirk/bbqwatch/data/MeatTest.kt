package dev.kirk.bbqwatch.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MeatTest {
    private fun f(v: Double) = TempUnit.FAHRENHEIT.toCelsius(v)

    @Test fun labels() {
        assertEquals("Brisket · 14 lb", Meat(Cut.BRISKET, 14).label)
        assertEquals("Ribs", Meat(Cut.RIBS).label)
    }

    @Test fun storageRoundTripAndJunk() {
        val meats = mapOf(1 to Meat(Cut.BRISKET, 14), 3 to Meat(Cut.CHICKEN))
        assertEquals("1=BRISKET:14,3=CHICKEN:", Meat.encode(meats))
        assertEquals(meats, Meat.decode(Meat.encode(meats)))
        assertEquals(
            mapOf(2 to Meat(Cut.RIBS)),
            Meat.decode("2=RIBS:999,9=BRISKET:14,1=TOFU:3,x=BRISKET:1,,4"),
        )
        assertEquals(emptyMap<Int, Meat>(), Meat.decode(null))
    }

    @Test fun pickingACutSetsItsDoneTemp() {
        // Nothing set yet: the cut's temp.
        assertEquals(f(203.0), Meat.doneTempAfter(null, Meat(Cut.BRISKET, 14), null)!!, 1e-9)
        // A different cut replaces whatever was there.
        assertEquals(f(165.0), Meat.doneTempAfter(Meat(Cut.BRISKET), Meat(Cut.CHICKEN), f(203.0))!!, 1e-9)
        // Same cut again (fixing the weight) keeps a temp changed by hand.
        assertEquals(f(205.0), Meat.doneTempAfter(Meat(Cut.BRISKET, 14), Meat(Cut.BRISKET, 15), f(205.0))!!, 1e-9)
        // "Other" and clearing leave the done temp alone.
        assertEquals(f(150.0), Meat.doneTempAfter(Meat(Cut.BRISKET), Meat(Cut.OTHER), f(150.0))!!, 1e-9)
        assertEquals(f(203.0), Meat.doneTempAfter(Meat(Cut.BRISKET), null, f(203.0))!!, 1e-9)
        assertNull(Meat.doneTempAfter(null, Meat(Cut.OTHER), null))
    }

    @Test fun wrapsBelongToTheCookTheyFallIn() {
        var w = Wraps.add(emptyMap(), 2, 1_000L)
        w = Wraps.add(w, 2, 50_000L)
        assertEquals(mapOf(2 to listOf(1_000L, 50_000L)), Wraps.decode(Wraps.encode(w)))
        assertEquals(1_000L, Wraps.within(w[2], 0, 10_000))
        assertEquals(50_000L, Wraps.within(w[2], 20_000, Long.MAX_VALUE))
        assertNull("a probe moved to the next brisket starts unwrapped", Wraps.within(w[2], 60_000, Long.MAX_VALUE))
        assertEquals(listOf(1_000L), Wraps.removeLast(w, 2)[2])
        assertEquals(8, (1..20).fold(emptyMap<Int, List<Long>>()) { m, i -> Wraps.add(m, 1, i.toLong()) }[1]!!.size)
    }

    @Test fun savedCookKeepsMeatAndWrap() {
        val record = sampleRecord().copy(meat = Meat(Cut.PORK_BUTT, 9), wrapMs = 5_000L)
        val log = CookLog(sinceMs = 0).apply { add(record) }
        val bytes = ByteArrayOutputStream().also { log.write(DataOutputStream(it)) }.toByteArray()
        val back = CookLog().apply { read(DataInputStream(ByteArrayInputStream(bytes))) }.records.single()
        assertEquals(record, back)
        assertEquals(70.0, back.wrapCoreC!!, 1e-6)

        log.setMeat(record.id, Meat(Cut.BRISKET, 12))
        assertEquals(Meat(Cut.BRISKET, 12), log.records.single().meat)
    }

    /** Cooks saved by v1.11 (log format 1, before meat and wrap) still load. */
    @Test fun readsVersion1Logs() {
        val r = sampleRecord()
        val bytes = ByteArrayOutputStream().also { buf ->
            DataOutputStream(buf).apply {
                writeInt(0x42425143); writeInt(1); writeInt(1)
                writeLong(r.probeSerial); writeInt(r.slot); writeLong(r.startMs); writeLong(r.endMs)
                writeDouble(r.startCoreC); writeDouble(r.peakC); writeLong(r.peakAtMs)
                writeBoolean(true); writeDouble(r.doneC!!)
                writeBoolean(false) // doneAt
                writeBoolean(false); writeBoolean(false) // stall start / end
                writeBoolean(false) // stall temp
                writeBoolean(true); writeDouble(r.smokerAvgC!!)
                writeInt(r.samples.size)
                r.samples.forEach { writeLong(it.timeMs); writeFloat(it.coreC); writeFloat(it.surfaceC); writeFloat(it.ambientC) }
            }
        }.toByteArray()
        val back = CookLog().apply { read(DataInputStream(ByteArrayInputStream(bytes))) }.records.single()
        assertEquals(r, back)
        assertNull(back.meat)
    }

    private fun sampleRecord() = CookRecord(
        probeSerial = 0x1000EC49, slot = 2, startMs = 0L, endMs = 10_000L, startCoreC = 3.0, peakC = 95.0, peakAtMs = 9_000L,
        doneC = 95.0, doneAtMs = null, stallStartMs = null, stallEndMs = null, stallTempC = null, smokerAvgC = 120.0,
        samples = listOf(CookSample(0L, 3f, Float.NaN, 110f), CookSample(5_000L, 70f, 72f, 120f), CookSample(10_000L, 95f, 97f, 121f)),
    )
}
