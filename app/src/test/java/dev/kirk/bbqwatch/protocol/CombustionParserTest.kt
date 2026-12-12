package dev.kirk.bbqwatch.protocol

import dev.kirk.bbqwatch.data.DemoFeed
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CombustionParserTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `13-bit temperatures unpack LSB-first`() {
        val field = ByteArray(13)
        field[0] = 0x01          // T1 raw = 1 (bit 0)
        field[1] = 0x20          // T2 raw = 1 (bit 13 = byte 1, bit 5)
        field[12] = 0x80.toByte() // T8 top bit (bit 103) -> raw 0x1000
        val raw = RawTemperatures.unpackRaw(field)
        assertArrayEquals(intArrayOf(1, 1, 0, 0, 0, 0, 0, 0x1000), raw)
    }

    @Test
    fun `all-ones field is max on every sensor`() {
        val raw = RawTemperatures.unpackRaw(ByteArray(13) { 0xFF.toByte() })
        assertTrue(raw.all { it == 0x1FFF })
    }

    @Test
    fun `pack and unpack round-trip`() {
        val values = intArrayOf(0, 1, 0x1FFF, 1234, 4321, 2000, 77, 8000)
        assertArrayEquals(values, RawTemperatures.unpackRaw(RawTemperatures.pack(values)))
    }

    @Test
    fun `repeated probe packet decodes serial, id, virtual sensors`() {
        val packet = DemoFeed.probe(0x1000EC49, probeId = 3, coreF = 165.0, ambientF = 225.0)
        val ad = CombustionParser.parse(packet) as ProbeAdvertisement
        assertEquals(0x1000EC49L, ad.serial)
        assertEquals("1000EC49", ad.serialText)
        assertTrue(ad.repeated)
        assertEquals(3, ad.probeId)
        assertEquals(ProbeMode.NORMAL, ad.mode)
        assertEquals(1, ad.coreIndex)
        assertEquals(7, ad.ambientIndex)
        assertEquals((165.0 - 32) * 5 / 9, ad.coreC!!, 0.05)
        assertEquals((225.0 - 32) * 5 / 9, ad.ambientC!!, 0.05)
    }

    @Test
    fun `direct probe packet is not marked repeated and high serial bit survives`() {
        val packet = DemoFeed.probe(0xF0000001, probeId = 1, coreF = 70.0, ambientF = 70.0, productType = 1)
        val ad = CombustionParser.parse(packet) as ProbeAdvertisement
        assertFalse(ad.repeated)
        assertEquals(0xF0000001L, ad.serial)
    }

    @Test
    fun `instant read uses T1 for core and has no ambient`() {
        val packet = DemoFeed.probe(0x12345678, probeId = 1, coreF = 140.0, ambientF = 140.0, mode = 1)
        val ad = CombustionParser.parse(packet) as ProbeAdvertisement
        assertEquals(ProbeMode.INSTANT_READ, ad.mode)
        assertEquals(ad.temperaturesC[0], ad.coreC!!, 0.0)
        assertNull(ad.ambientC)
    }

    @Test
    fun `empty repeater record and short or foreign packets are ignored`() {
        assertNull(CombustionParser.parse(DemoFeed.probe(0, probeId = 1, coreF = 0.0, ambientF = 0.0)))
        assertNull(CombustionParser.parse(ByteArray(10) { 1 }))
        assertNull(CombustionParser.parse(ByteArray(0)))
        assertNull(CombustionParser.parse(ByteArray(22).also { it[0] = 4 })) // Display device-info ad
    }

    @Test
    fun `gauge packet decodes serial, temperature and flags`() {
        // raw 1272 = 0x04F8 -> 1272 * 0.1 - 20 = 107.2 °C
        val packet = bytes(
            3,
            'A'.code, 'B'.code, 'C'.code, '1'.code, '2'.code, '3'.code, '4'.code, 0, 0, 0,
            0xF8, 0x04,
            0x01 or 0x04, // sensor present, low battery
            100,
            0, 0, 0, 0,
            0,
            2,
            0,
        )
        val ad = CombustionParser.parse(packet) as GaugeAdvertisement
        assertEquals("ABC1234", ad.serial)
        assertEquals(107.2, ad.temperatureC!!, 1e-9)
        assertTrue(ad.sensorPresent)
        assertTrue(ad.batteryLow)
        assertFalse(ad.overheating)
        assertEquals(2, ad.gaugeId)
    }

    @Test
    fun `gauge temperature ignores the three padding bits`() {
        val packet = DemoFeed.gauge("GAUGE00001", 107.2)
        packet[12] = (packet[12].toInt() or 0xE0).toByte()
        val ad = CombustionParser.parse(packet) as GaugeAdvertisement
        assertEquals(107.2, ad.temperatureC!!, 1e-9)
    }

    @Test
    fun `gauge without a sensor has no temperature`() {
        val ad = CombustionParser.parse(DemoFeed.gauge("GAUGE00001", null)) as GaugeAdvertisement
        assertFalse(ad.sensorPresent)
        assertNull(ad.temperatureC)
    }

    @Test
    fun `gauge high alarm field decodes flags and shifted temperature`() {
        val packet = DemoFeed.gauge("GAUGE00001", 100.0)
        val alarm = (2000 shl 3) or 0x01 or 0x04 // set + alarming, 180.0 °C
        packet[15] = (alarm and 0xFF).toByte()
        packet[16] = (alarm shr 8).toByte()
        val ad = CombustionParser.parse(packet) as GaugeAdvertisement
        assertTrue(ad.highAlarm.set)
        assertFalse(ad.highAlarm.tripped)
        assertTrue(ad.highAlarm.alarming)
        assertEquals(180.0, ad.highAlarm.temperatureC, 1e-9)
        assertFalse(ad.lowAlarm.set)
    }

    @Test
    fun `old gauge firmware without the id byte still parses`() {
        val ad = CombustionParser.parse(DemoFeed.gauge("GAUGE00001", 50.0).copyOf(19)) as GaugeAdvertisement
        assertNull(ad.gaugeId)
        assertEquals(50.0, ad.temperatureC!!, 1e-9)
    }
}
