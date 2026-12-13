package fr.preludedash.data

import java.util.Locale

/**
 * Format des datalogs CSV : une ligne par trame reçue de l'ECU.
 * Séparateur virgule, décimales avec un point (lisible par Excel, Google Sheets, Python).
 * Une case vide = valeur inconnue (AFR hors plage, éthanol pas réglé).
 */
object LogFormat {
    val HEADER: String = listOf(
        "time_s", "rpm", "tps_pct", "map_mbar", "afr", "ect_c", "iat_c", "ign_deg",
        "inj_ms", "duty_pct", "ethanol_pct", "vss_kmh", "stft_pct", "ltft_pct",
        "o2_v", "batt_v", "baro_mbar", "vtec", "fan", "mil",
    ).joinToString(",")

    /** [tSec] = secondes depuis le début de l'enregistrement. */
    fun line(tSec: Double, d: EngineData): String = buildString(160) {
        append(f(tSec, 3)).append(',')
        append(d.rpm).append(',')
        append(d.tpsPct).append(',')
        append(d.mapMbar).append(',')
        d.afr?.let { append(f(it.toDouble(), 2)) }
        append(',')
        append(f(d.ectC.toDouble(), 1)).append(',')
        append(f(d.iatC.toDouble(), 1)).append(',')
        append(f(d.ignDeg.toDouble(), 2)).append(',')
        append(f(d.injMs.toDouble(), 3)).append(',')
        append(f(d.dutyPct.toDouble(), 1)).append(',')
        d.ethanolPct?.let { append(f(it.toDouble(), 1)) }
        append(',')
        append(d.vssKmh).append(',')
        append(f(d.stftPct.toDouble(), 1)).append(',')
        append(f(d.ltftPct.toDouble(), 1)).append(',')
        append(f(d.o2Volt.toDouble(), 3)).append(',')
        append(f(d.batteryV.toDouble(), 2)).append(',')
        append(d.baroMbar).append(',')
        append(if (d.vtec) 1 else 0).append(',')
        append(if (d.fan) 1 else 0).append(',')
        append(if (d.mil) 1 else 0)
    }

    private fun f(v: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", v)
}
