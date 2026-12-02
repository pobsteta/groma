package groma.app.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Mission 136: every string the calibration screens ask for exists in `strings.xml`, with the number
 * of format arguments the call site gives (a missing resource only fails on the device, at the touch).
 */
class ChainesCalibrationTest {
    private val racine = File(System.getProperty("groma.racine") ?: "../..")
    private val app = File(racine, "android/app/src/main")
    private val xml = File(app, "res/values/strings.xml").readText()

    private fun definies(): Map<String, String> =
        Regex("<string name=\"([a-z0-9_]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }

    private val sources = listOf("kotlin/groma/app/ui/SectionCalibration.kt", "kotlin/groma/app/ui/FicheArbre.kt")

    @Test
    fun chaquePhraseDemandeeExiste() {
        val d = definies()
        for (s in sources) {
            val utilisees = Regex("R\\.string\\.((?:calib|fiche_origine|fiche_cepee|fiche_perche|fiche_a_mesurer)[a-z0-9_]*)").findAll(File(app, s).readText()).map { it.groupValues[1] }.toSet()
            assertTrue(utilisees.isNotEmpty(), s)
            for (u in utilisees) assertTrue(u in d, "R.string.$u absente de strings.xml ($s)")
        }
    }

    @Test
    fun nombreDArgumentsDesPhrasesAFormats() {
        val d = definies()
        assertEquals(1, Regex("%[0-9]+\\$").findAll(d.getValue("calib_strate")).count())
        assertEquals(2, Regex("%[0-9]+\\$").findAll(d.getValue("calib_sous_echantillon")).count())
        assertEquals(2, Regex("%[0-9]+\\$").findAll(d.getValue("calib_strate_borne")).count())
        assertEquals(1, Regex("%[0-9]+\\$").findAll(d.getValue("calib_strate_borne_ouverte")).count())
        assertEquals(1, Regex("%[0-9]+\\$").findAll(d.getValue("calib_bornes_h_pot")).count())
        assertEquals(1, Regex("%[0-9]+\\$").findAll(d.getValue("calib_erreur")).count())
        assertEquals(3, Regex("%[0-9]+\\$").findAll(d.getValue("calib_rapport")).count())
        assertEquals(1, Regex("%[0-9]+\\$").findAll(d.getValue("calib_close_le")).count())
    }

    @Test
    fun lesTroisValeursDeCoupeEtLesDeuxOriginesOntUnLibelle() {
        val d = definies()
        for (k in listOf("calib_coupe_non", "calib_coupe_oui", "calib_coupe_inconnu", "fiche_origine_franc_pied", "fiche_origine_rejet")) assertTrue(d.getValue(k).isNotBlank(), k)
    }

    @Test
    fun aucuneChaineMorte() {
        // calib_moins and calib_plus describe the stepper buttons to screen readers: they must stay used.
        val section = File(app, "kotlin/groma/app/ui/SectionCalibration.kt").readText()
        for (k in definies().keys.filter { it.startsWith("calib_") }) assertTrue("R.string.$k" in section, "calib: $k n'est utilisée nulle part")
        for (k in listOf("fiche_perche", "fiche_a_mesurer", "fiche_origine_aide_creation")) assertTrue("R.string.$k" in File(app, "kotlin/groma/app/ui/FicheArbre.kt").readText(), k)
    }

    @Test
    fun laCaptureEtLaClotureGardentLeColisDeLaPlacetteNonClose() {
        // The package of a calibration plot not closed is held back at the end of the capture and sent by the closing.
        val capture = File(app, "kotlin/groma/app/CaptureActivity.kt").readText()
        assertTrue("projet.refusEnvoi(plotId)" in capture && "attendreCloture" in capture)
        val main = File(app, "kotlin/groma/app/MainActivity.kt").readText()
        assertTrue(Regex("clorePlacette\\(plot\\);\\s*Preferences\\.envoiPaquetEnAttente").containsMatchIn(main))
    }
}
