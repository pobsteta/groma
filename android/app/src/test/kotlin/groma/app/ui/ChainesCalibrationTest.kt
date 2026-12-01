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
            val utilisees = Regex("R\\.string\\.((?:calib|fiche_origine|fiche_cepee)[a-z0-9_]*)").findAll(File(app, s).readText()).map { it.groupValues[1] }.toSet()
            assertTrue(utilisees.isNotEmpty(), s)
            for (u in utilisees) assertTrue(u in d, "R.string.$u absente de strings.xml ($s)")
        }
    }

    @Test
    fun nombreDArgumentsDesPhrasesAFormats() {
        val d = definies()
        assertEquals(1, Regex("%[0-9]+\\$").findAll(d.getValue("calib_strate")).count())
        assertEquals(1, Regex("%[0-9]+\\$").findAll(d.getValue("calib_sous_echantillon")).count())
        assertEquals(3, Regex("%[0-9]+\\$").findAll(d.getValue("calib_rapport")).count())
        assertEquals(1, Regex("%[0-9]+\\$").findAll(d.getValue("calib_close_le")).count())
    }

    @Test
    fun lesTroisValeursDeCoupeEtLesDeuxOriginesOntUnLibelle() {
        val d = definies()
        for (k in listOf("calib_coupe_non", "calib_coupe_oui", "calib_coupe_inconnu", "fiche_origine_franc_pied", "fiche_origine_rejet")) assertTrue(d.getValue(k).isNotBlank(), k)
    }
}
