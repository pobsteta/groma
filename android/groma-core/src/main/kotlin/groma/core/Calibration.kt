package groma.core

import kotlin.math.sqrt

/**
 * LiDAR calibration plots (schema 1.8.0, mission 136): borderline trees, tape sub-sample, closing
 * check and video/tape diameter report. Port of `groma/calibration.py` (Python), line for line;
 * the shared cases are in `fixtures/calibration`.
 */
data class ArbreCalibration(
    val uuid: String,
    /** `tree_id`, else `num_provisoire`; null when neither is set. */
    val numero: String?,
    val dbhCm: Double?,
    /** Estimate of the video, preferred to [dbhCm] to decide whether the tree is borderline. */
    val dbhEstimeCm: Double? = null,
    val distanceM: Double? = null,
    val dbhMesure: Boolean = false,
    val origine: String? = null,
    val cepeeId: String? = null,
    val sousPlacette: String? = null,
    val etatDetection: String? = null,
)

/** Result of [Calibration.controler]: [manques] block the closing, [avertissements] do not. */
data class ControleCalibration(
    val applicable: Boolean,
    val manques: List<String> = emptyList(),
    val avertissements: List<String> = emptyList(),
    val limites: List<String> = emptyList(),
    val sousEchantillon: List<String> = emptyList(),
    /** Numbers (`tree_id`, else `num_provisoire`) of [sousEchantillon], same order: what the operator reads on the plan. */
    val sousEchantillonNumeros: List<String> = emptyList(),
) {
    val complet: Boolean get() = manques.isEmpty()
}

/** Video minus tape (cm) on the trees measured with the tape that the video also saw. */
data class RapportDiametres(val n: Int, val biaisCm: Double?, val ecartTypeCm: Double?, val ecartsCm: List<Double>, val sansVideo: Int)

/** What the plot screen shows of a calibration plot: covers (tenths, null = not given), recent cut, closing date, check, report. */
data class EtatCalibration(
    val applicable: Boolean,
    val couverts: List<Int?>,
    val coupeRecente: String?,
    val clotureeLe: String?,
    val controle: ControleCalibration,
    val rapport: RapportDiametres,
    /** `h_pot_m` (m), null when empty; the strata are its quarters. */
    val hPotM: Double? = null,
    /** `strate_bornes_m` as stored (« a;b;c »), null when empty; used when [hPotM] is empty. */
    val strateBornesM: String? = null,
    val perchesRelevees: Int? = null,
    val rayonPerchesM: Double? = null,
    val seuilPerchesCm: Double? = null,
) {
    /** The four strata with their bounds (m), null when neither [hPotM] nor [strateBornesM] says. */
    val intervallesStrates: List<IntervalleStrate>? get() = Calibration.intervallesStrates(hPotM, strateBornesM)
}

/** Bounds of a stratum in metres: [hautM] null for the open top stratum (bounds typed by hand). */
data class IntervalleStrate(val basM: Double, val hautM: Double?)

object Calibration {
    /** Wider values of the brief ("seuil + 2 à 3 cm", "moins de 0,5 m du rayon"), confirmed by Pascal on 2026-12-02. */
    const val MARGE_SEUIL_CM = 3.0
    const val MARGE_BORD_M = 0.5
    const val PAS_SOUS_ECHANTILLON = 5
    const val MAX_CITES = 10
    val ORIGINES_DONNEES = setOf("franc_pied", "rejet")
    val ORIGINES = listOf("franc_pied", "rejet", "inconnue")
    val COUPES = listOf("non", "oui", "inconnu")
    const val PERCHES = "perches"

    /**
     * Bounds of the four strata (brief 2026-11-30, § 3.2): the quarters of [hPotM] when it is given (> 0), else the
     * three bounds typed as « a;b;c » ([SaisiePlacette.bornes]); null when neither gives them. Stratum 1 is the lowest.
     */
    fun intervallesStrates(hPotM: Double?, strateBornesM: String?): List<IntervalleStrate>? {
        if (hPotM != null && hPotM.isFinite() && hPotM > 0) {
            val q = hPotM / 4
            return (0..3).map { IntervalleStrate(q * it, q * (it + 1)) }
        }
        val b = strateBornesM?.let { SaisiePlacette.bornes(it) } ?: return null
        return listOf(IntervalleStrate(0.0, b[0]), IntervalleStrate(b[0], b[1]), IntervalleStrate(b[1], b[2]), IntervalleStrate(b[2], null))
    }

    /**
     * Why the package of a plot must not leave the phone, or null when it may (decision of Pascal, 2026-12-02): a
     * `calibration_lidar` plot that is not closed ([clotureeLe] blank). The message names the plot.
     */
    fun refusEnvoi(plotId: String, objet: String?, clotureeLe: String?): String? =
        if (objet == "calibration_lidar" && clotureeLe.isNullOrBlank())
            "Placette $plotId : calibration du LiDAR non close, envoi refusé. Clore la placette (écran de la placette) avant l'envoi."
        else null

    /** Numbering order: numeric when numeric, numbers before text ("2" before "10"); same as [ArbrePlacette.ORDRE_NUMEROS]. */
    val ORDRE_NUMEROS: Comparator<String> = ArbrePlacette.ORDRE_NUMEROS

    private fun estPerche(a: ArbreCalibration) = a.sousPlacette == PERCHES

    /** Trees of the main inventory in numbering order: no false positive, none still to verify, no pole, with a number. */
    fun arbresInventaire(arbres: List<ArbreCalibration>): List<ArbreCalibration> =
        arbres.filter { it.etatDetection != "faux_positif" && it.etatDetection != "a_verifier" && !estPerche(it) && !it.numero.isNullOrBlank() }
            .sortedWith(compareBy(ORDRE_NUMEROS) { it.numero!! })

    fun estLimite(a: ArbreCalibration, seuilDiamCm: Double, rayonM: Double): Boolean {
        val d = a.dbhEstimeCm ?: a.dbhCm
        if (d != null && d >= seuilDiamCm && d <= seuilDiamCm + MARGE_SEUIL_CM) return true
        return a.distanceM != null && a.distanceM >= rayonM - MARGE_BORD_M
    }

    fun arbresLimites(arbres: List<ArbreCalibration>, seuilDiamCm: Double = 7.5, rayonM: Double = 15.0): List<String> =
        arbresInventaire(arbres).filter { estLimite(it, seuilDiamCm, rayonM) }.map { it.uuid }

    /** Uuids to measure with the tape, in numbering order: borderline trees + one in five (indices 0, 5, 10...). */
    fun sousEchantillonCompas(arbres: List<ArbreCalibration>, seuilDiamCm: Double = 7.5, rayonM: Double = 15.0): List<String> {
        val inv = arbresInventaire(arbres)
        return inv.filterIndexed { i, a -> i % PAS_SOUS_ECHANTILLON == 0 || estLimite(a, seuilDiamCm, rayonM) }.map { it.uuid }
    }

    private fun liste(noms: List<String>): String =
        noms.take(MAX_CITES).joinToString(", ") + if (noms.size > MAX_CITES) " (+ ${noms.size - MAX_CITES})" else ""

    private fun nom(a: ArbreCalibration) = a.numero?.takeIf { it.isNotBlank() } ?: a.uuid

    /**
     * Closing check of a plot. [placette]: row of `placettes`; [qualiteCentre]: `qualite_gnss` of the latest
     * measured centre, null when there is none.
     */
    fun controler(placette: Map<String, Any?>, qualiteCentre: String?, centreMesure: Boolean, arbres: List<ArbreCalibration>): ControleCalibration {
        if (placette["objet"] != "calibration_lidar") return ControleCalibration(applicable = false)
        val manques = ArrayList<String>()
        val avert = ArrayList<String>()
        val seuil = (placette["seuil_diam_cm"] as? Number)?.toDouble() ?: 7.5
        val rayon = (placette["rayon_m"] as? Number)?.toDouble() ?: 15.0

        if (!centreMesure) manques += "Centre non mesuré : le centre doit être mesuré au RTK (fix)."
        else if (qualiteCentre != "fix") manques += "Centre non mesuré au RTK fixe (qualité : ${qualiteCentre?.takeIf { it.isNotBlank() } ?: "inconnue"}) : refaire la mesure en fix."

        val tiges = arbres.filter { it.etatDetection != "faux_positif" }
        val sansOrigine = tiges.filter { it.origine !in ORIGINES_DONNEES }.map(::nom)
        if (sansOrigine.isNotEmpty()) manques += "Origine non donnée pour ${sansOrigine.size} tige(s) : ${liste(sansOrigine)}."
        val rejets = tiges.filter { it.origine == "rejet" && it.cepeeId.isNullOrBlank() }.map(::nom)
        if (rejets.isNotEmpty()) avert += "Rejet sans cépée renseignée : ${liste(rejets)}."

        val absents = ArrayList<String>()
        val hors = ArrayList<String>()
        for (k in 1..4) {
            val v = entier(placette["couvert_strate_$k"])
            if (v == null) absents += "strate $k" else if (v !in 0..10) hors += "strate $k"
        }
        if (absents.isNotEmpty()) manques += "Couvert non donné : ${absents.joinToString(", ")} (dixièmes, de 0 à 10)."
        if (hors.isNotEmpty()) manques += "Couvert hors de 0 à 10 : ${hors.joinToString(", ")}."
        if (vide(placette["h_pot_m"]) && vide(placette["strate_bornes_m"])) avert += "Bornes des strates inconnues : h_pot_m vide, strate_bornes_m non notées."

        if (entier(placette["perches_relevees"]) == 1) {
            for ((col, libelle) in listOf("rayon_perches_m" to "rayon des perches", "seuil_perches_cm" to "seuil des perches")) {
                if (vide(placette[col])) manques += "Perches relevées mais $libelle non donné ($col)."
            }
        }

        val limites = arbresLimites(arbres, seuil, rayon)
        val echantillon = sousEchantillonCompas(arbres, seuil, rayon)
        val parUuid = arbres.associateBy { it.uuid }
        val nonMesures = echantillon.map { parUuid.getValue(it) }.filter { !it.dbhMesure }.map(::nom)
        if (nonMesures.isNotEmpty()) {
            manques += "Diamètre au compas manquant pour ${nonMesures.size} arbre(s) du sous-échantillon (arbres limites + un sur cinq) : ${liste(nonMesures)}."
        }

        when (val coupe = placette["coupe_recente"]) {
            "oui" -> avert += "Coupe constatée depuis le vol LiDAR : placette exclue de la calibration."
            else -> if (vide(coupe) || coupe == "inconnu") avert += "Coupe récente non renseignée (coupe_recente)."
        }
        return ControleCalibration(true, manques, avert, limites, echantillon, echantillon.map { nom(parUuid.getValue(it)) })
    }

    private fun vide(v: Any?) = v == null || (v is String && v.isBlank()) || (v is Double && v.isNaN())
    private fun entier(v: Any?): Int? = if (vide(v)) null else (v as? Number)?.toInt() ?: v.toString().trim().toIntOrNull()

    /**
     * Bias (mean of video − tape) and standard deviation (n − 1) of the diameters. Tape = `dbhCm` of a tree
     * with [ArbreCalibration.dbhMesure]; video = [videoParUuid] (`detections.dbh_cm`). A tree with no video
     * estimate (added by hand) is counted in `sansVideo`. The deviation needs two trees, the bias one.
     */
    fun rapportDiametres(arbres: List<ArbreCalibration>, videoParUuid: Map<String, Double?>): RapportDiametres {
        val ecarts = ArrayList<Double>()
        var sans = 0
        for (a in arbres) {
            if (!a.dbhMesure || a.dbhCm == null || a.etatDetection == "faux_positif") continue
            val v = videoParUuid[a.uuid]
            if (v != null) ecarts += v - a.dbhCm else sans++
        }
        val n = ecarts.size
        val biais = if (n > 0) ecarts.sum() / n else null
        val ecartType = if (n >= 2) sqrt(ecarts.sumOf { (it - biais!!) * (it - biais) } / (n - 1)) else null
        return RapportDiametres(n, biais, ecartType, ecarts, sans)
    }
}
