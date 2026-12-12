package dev.kirk.bbqwatch.protocol

/**
 * Decoders for Combustion Inc BLE advertisements (manufacturer-specific data,
 * vendor ID 0x09C7). Sources: combustion-inc/combustion-documentation
 * probe_ble_specification.rst, meatnet_node_ble_specification.rst and
 * gauge_ble_specification.rst, cross-checked against combustion-android-ble.
 *
 * Every byte offset below is relative to the payload with the 2-byte vendor ID
 * already removed, which is what Android's ScanRecord.getManufacturerSpecificData
 * returns.
 */
const val COMBUSTION_VENDOR_ID = 0x09C7

enum class ProductType(val code: Int) {
    UNKNOWN(0),
    PROBE(1),

    /** Probe data repeated by a MeatNet node (Display, Booster, Giant Grill Gauge). */
    REPEATED_PROBE(2),
    GIANT_GRILL_GAUGE(3),
    DISPLAY(4),
    BOOSTER(5),
    ENGINE(6);

    companion object {
        fun of(code: Int): ProductType = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

enum class ProbeMode { NORMAL, INSTANT_READ, RESERVED, ERROR }

sealed interface CombustionAdvertisement

/** A probe's temperatures, heard directly from the probe or repeated by a MeatNet node. */
data class ProbeAdvertisement(
    /** Little-endian uint32 serial number, stored unsigned in a Long. */
    val serial: Long,
    val repeated: Boolean,
    /** T1 (tip) .. T8 (handle) in Celsius. */
    val temperaturesC: List<Double>,
    val mode: ProbeMode,
    val colorId: Int,
    /** Probe ID 1..8 (factory default 1; can be changed from the Combustion app). */
    val probeId: Int,
    val batteryLow: Boolean,
    /** 0-based indexes into [temperaturesC] the probe currently treats as core/surface/ambient. */
    val coreIndex: Int,
    val surfaceIndex: Int,
    val ambientIndex: Int,
) : CombustionAdvertisement {
    val serialText: String get() = "%08X".format(serial)

    /** Core (food) temperature. Instant-read mode only carries T1, which is what it shows. */
    val coreC: Double?
        get() = when (mode) {
            ProbeMode.NORMAL -> temperaturesC[coreIndex]
            ProbeMode.INSTANT_READ -> temperaturesC[0]
            else -> null
        }

    /** Ambient (cooker air near the handle). Not meaningful in instant-read mode. */
    val ambientC: Double?
        get() = if (mode == ProbeMode.NORMAL) temperaturesC[ambientIndex] else null

    val surfaceC: Double?
        get() = if (mode == ProbeMode.NORMAL) temperaturesC[surfaceIndex] else null
}

data class AlarmStatus(val set: Boolean, val tripped: Boolean, val alarming: Boolean, val temperatureC: Double)

/** A Giant Grill Gauge's own reading (product type 3). */
data class GaugeAdvertisement(
    /** 10-character alphanumeric serial. */
    val serial: String,
    /** Null when no thermistor is plugged into the gauge (the firmware then sends 0). */
    val temperatureC: Double?,
    val sensorPresent: Boolean,
    val overheating: Boolean,
    val batteryLow: Boolean,
    val highAlarm: AlarmStatus,
    val lowAlarm: AlarmStatus,
    /** User-assigned gauge ID byte (0 = "ID 1"); null on firmware that doesn't send it. */
    val gaugeId: Int?,
) : CombustionAdvertisement

object CombustionParser {

    /** Probe / repeated-probe payload: type, serial(4), temps(13), mode/id, battery/virtual sensors. */
    private const val PROBE_MIN_LENGTH = 20

    /** Gauge payload through the high/low alarm field. */
    private const val GAUGE_MIN_LENGTH = 19

    /** Parse manufacturer data with the vendor ID already stripped. Returns null for anything we don't use. */
    fun parse(data: ByteArray): CombustionAdvertisement? {
        if (data.isEmpty()) return null
        return when (ProductType.of(data.u8(0))) {
            ProductType.PROBE -> parseProbe(data, repeated = false)
            ProductType.REPEATED_PROBE -> parseProbe(data, repeated = true)
            ProductType.GIANT_GRILL_GAUGE -> parseGauge(data)
            else -> null // Display/Booster device-info ads and Engine carry no temperatures we show.
        }
    }

    private fun parseProbe(data: ByteArray, repeated: Boolean): ProbeAdvertisement? {
        if (data.size < PROBE_MIN_LENGTH) return null

        val serial = data.u8(1).toLong() or
            (data.u8(2).toLong() shl 8) or
            (data.u8(3).toLong() shl 16) or
            (data.u8(4).toLong() shl 24)
        // MeatNet nodes advertise an all-zero probe record when they have no probe.
        if (serial == 0L) return null

        val modeId = data.u8(18)
        val status = data.u8(19)
        val virtual = status shr 1

        return ProbeAdvertisement(
            serial = serial,
            repeated = repeated,
            temperaturesC = RawTemperatures.unpackCelsius(data, offset = 5),
            mode = ProbeMode.entries[modeId and 0x03],
            colorId = (modeId shr 2) and 0x07,
            probeId = ((modeId shr 5) and 0x07) + 1,
            batteryLow = (status and 0x01) != 0,
            coreIndex = (virtual and 0x07).coerceAtMost(5),   // T1..T6
            surfaceIndex = ((virtual shr 3) and 0x03) + 3,    // T4..T7
            ambientIndex = ((virtual shr 5) and 0x03) + 4,    // T5..T8
        )
    }

    private fun parseGauge(data: ByteArray): GaugeAdvertisement? {
        if (data.size < GAUGE_MIN_LENGTH) return null

        val serial = String(data, 1, 10, Charsets.UTF_8).trim('\u0000', ' ').uppercase()
        if (serial.isEmpty()) return null

        val flags = data.u8(13)
        val sensorPresent = (flags and 0x01) != 0
        val rawTemp = (data.u8(11) or (data.u8(12) shl 8)) and 0x1FFF

        return GaugeAdvertisement(
            serial = serial,
            temperatureC = if (sensorPresent) rawTemp * 0.1 - 20.0 else null,
            sensorPresent = sensorPresent,
            overheating = (flags and 0x02) != 0,
            batteryLow = (flags and 0x04) != 0,
            highAlarm = parseAlarm(data, 15),
            lowAlarm = parseAlarm(data, 17),
            gaugeId = if (data.size > 20) data.u8(20) else null,
        )
    }

    private fun parseAlarm(data: ByteArray, offset: Int): AlarmStatus {
        val raw = data.u8(offset) or (data.u8(offset + 1) shl 8)
        return AlarmStatus(
            set = (raw and 0x01) != 0,
            tripped = (raw and 0x02) != 0,
            alarming = (raw and 0x04) != 0,
            temperatureC = ((raw shr 3) and 0x1FFF) * 0.1 - 20.0,
        )
    }

    private fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xFF
}

/**
 * The probe's 13-byte temperature field: a little-endian 104-bit integer holding
 * eight 13-bit readings, T1 in the least-significant bits. Celsius = raw * 0.05 - 20.
 */
object RawTemperatures {
    const val FIELD_LENGTH = 13
    private const val SENSORS = 8
    private const val BITS = 13
    private const val MASK = 0x1FFF

    fun unpackRaw(data: ByteArray, offset: Int = 0): IntArray {
        require(data.size >= offset + FIELD_LENGTH) { "need $FIELD_LENGTH bytes at $offset" }
        return IntArray(SENSORS) { sensor ->
            val bit = sensor * BITS
            val byte = bit / 8
            var window = (data[offset + byte].toInt() and 0xFF) or
                ((data[offset + byte + 1].toInt() and 0xFF) shl 8)
            if (byte + 2 < FIELD_LENGTH) window = window or ((data[offset + byte + 2].toInt() and 0xFF) shl 16)
            (window shr (bit % 8)) and MASK
        }
    }

    fun unpackCelsius(data: ByteArray, offset: Int = 0): List<Double> =
        unpackRaw(data, offset).map { it * 0.05 - 20.0 }

    /** Inverse of [unpackRaw]; used by tests and the demo feed. */
    fun pack(raw: IntArray): ByteArray {
        require(raw.size == SENSORS)
        val out = ByteArray(FIELD_LENGTH)
        raw.forEachIndexed { sensor, value ->
            require(value in 0..MASK)
            val bit = sensor * BITS
            val byte = bit / 8
            val window = value shl (bit % 8)
            out[byte] = (out[byte].toInt() or (window and 0xFF)).toByte()
            out[byte + 1] = (out[byte + 1].toInt() or ((window shr 8) and 0xFF)).toByte()
            if (byte + 2 < FIELD_LENGTH) out[byte + 2] = (out[byte + 2].toInt() or ((window shr 16) and 0xFF)).toByte()
        }
        return out
    }

    fun celsiusToRaw(celsius: Double): Int = Math.round((celsius + 20.0) / 0.05).toInt().coerceIn(0, MASK)
}
