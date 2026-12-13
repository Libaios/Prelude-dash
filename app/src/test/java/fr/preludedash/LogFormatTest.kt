package fr.preludedash

import fr.preludedash.data.EngineData
import fr.preludedash.data.LogFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class LogFormatTest {

    private val columns = LogFormat.HEADER.split(",")

    private fun cells(line: String) = line.split(",")

    @Test
    fun same_number_of_cells_as_header() {
        val d = EngineData(rpm = 2500, afr = 13.25f, ethanolPct = 78f)
        assertEquals(columns.size, cells(LogFormat.line(1.5, d)).size)
    }

    @Test
    fun unknown_values_stay_empty() {
        val c = cells(LogFormat.line(0.0, EngineData(afr = null, ethanolPct = null)))
        assertEquals(columns.size, c.size)
        assertEquals("", c[columns.indexOf("afr")])
        assertEquals("", c[columns.indexOf("ethanol_pct")])
    }

    @Test
    fun values_and_dot_decimals_even_in_french() {
        val saved = Locale.getDefault()
        Locale.setDefault(Locale.FRANCE)
        try {
            val d = EngineData(rpm = 3000, tpsPct = 42, mapMbar = 650, afr = 12.456f, ectC = 41.26f, vtec = true)
            val c = cells(LogFormat.line(12.3456, d))
            assertEquals("12.346", c[columns.indexOf("time_s")])
            assertEquals("3000", c[columns.indexOf("rpm")])
            assertEquals("42", c[columns.indexOf("tps_pct")])
            assertEquals("650", c[columns.indexOf("map_mbar")])
            assertEquals("12.46", c[columns.indexOf("afr")])
            assertEquals("41.3", c[columns.indexOf("ect_c")])
            assertEquals("1", c[columns.indexOf("vtec")])
            assertEquals("0", c[columns.indexOf("mil")])
        } finally {
            Locale.setDefault(saved)
        }
    }
}
