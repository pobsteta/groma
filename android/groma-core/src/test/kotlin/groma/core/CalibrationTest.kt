package groma.core

import groma.core.Fixtures.d
import groma.core.Fixtures.s
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mission 136: borderline trees, tape sub-sample, closing check, video/tape report (schema 1.8.0).
 * The expected values of the fixtures the JSON files of `fixtures/calibration` are written by hand and shared with
 * `core/tests/test_calibration.py`.
 */
class CalibrationTest {
    private fun cas(fichier: String): List<JsonObject> =
        (Fixtures.lire(Fixtures.dossier("calibration").resolve(fichier))["cas"] as JsonArray).map { it.jsonObject }

    private fun arbre(o: JsonObject) = ArbreCalibration(
        uuid = o["uuid"].s()!!, numero = o["tree_id"].s(), dbhCm = o["dbh_cm"].d(), dbhEstimeCm = o["dbh_estime_cm"].d(),
        distanceM = o["distance_m"].d(), dbhMesure = o["dbh_source"].s() == "mesure", origine = o["origine"].s(),
        cepeeId = o["cepee_id"].s(), sousPlacette = o["sous_placette"].s(), etatDetection = o["etat_detection"].s(),
    )

    @Test
    fun limitesEtSousEchantillonDesFixtures() {
        for (c in cas("01_sous_echantillon.json")) {
            val arbres = c["arbres"]!!.jsonArray.map { arbre(it.jsonObject) }
            val seuil = c["seuil_diam_cm"].d()!!
            val rayon = c["rayon_m"].d()!!
            val nom = c["nom"].s()
            assertEquals(c["limites"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet(), Calibration.arbresLimites(arbres, seuil, rayon).toSet(), "limites : $nom")
            assertEquals(c["sous_echantillon"]!!.jsonArray.map { it.jsonPrimitive.content }, Calibration.sousEchantillonCompas(arbres, seuil, rayon), "sous-échantillon : $nom")
        }
    }

    @Test
    fun ordreDeNumerotationNumeriquePuisTexte() {
        assertEquals(listOf("1", "2", "10", "A1", "V1"), listOf("10", "2", "A1", "1", "V1").sortedWith(Calibration.ORDRE_NUMEROS))
    }

    @Test
    fun rapportBiaisEtEcartTypeDesFixtures() {
        for (c in cas("02_rapport_diametres.json")) {
            val arbres = c["arbres"]!!.jsonArray.map { arbre(it.jsonObject) }
            val video = c["detections"]!!.jsonArray.associate { it.jsonObject["uuid"].s()!! to it.jsonObject["dbh_cm"].d() }
            val r = Calibration.rapportDiametres(arbres, video)
            val nom = c["nom"].s()
            assertEquals(c["n"].d()!!.toInt(), r.n, "n : $nom")
            assertEquals(c["sans_video"].d()!!.toInt(), r.sansVideo, "sans vidéo : $nom")
            for ((obtenu, attendu, quoi) in listOf(Triple(r.biaisCm, c["biais_cm"].d(), "biais"), Triple(r.ecartTypeCm, c["ecart_type_cm"].d(), "écart type"))) {
                if (attendu == null) assertNull(obtenu, "$quoi : $nom") else assertEquals(attendu, assertNotNull(obtenu), 1e-6, "$quoi : $nom")
            }
        }
    }

    // ---- closing check ------------------------------------------------------------------------

    private fun placette(vararg v: Pair<String, Any?>) = mapOf<String, Any?>(
        "plot_id" to "P1", "objet" to "calibration_lidar", "rayon_m" to 15.0, "seuil_diam_cm" to 7.5,
        "couvert_strate_1" to 2, "couvert_strate_2" to 4, "couvert_strate_3" to 6, "couvert_strate_4" to 0,
        "h_pot_m" to 28.0, "coupe_recente" to "non",
    ) + v

    private fun arbres(n: Int = 5) = (1..n).map {
        ArbreCalibration("u$it", "$it", 30.0, 30.0, 5.0, dbhMesure = it == 1, origine = "franc_pied")
    }

    private fun controle(p: Map<String, Any?> = placette(), qualite: String? = "fix", mesure: Boolean = true, a: List<ArbreCalibration> = arbres()) =
        Calibration.controler(p, qualite, mesure, a)

    @Test
    fun placetteCompleteSeCloture() {
        val c = controle()
        assertTrue(c.applicable && c.complet, c.manques.toString())
        assertEquals(listOf("u1"), c.sousEchantillon)
    }

    @Test
    fun placetteDInventaireNonConcernee() {
        assertFalse(controle(placette("objet" to "inventaire"), null, false, emptyList()).applicable)
        assertFalse(controle(mapOf("plot_id" to "P1"), null, false, emptyList()).applicable)
    }

    @Test
    fun centrePasAuFixBloque() {
        assertTrue(controle(qualite = null, mesure = false).manques.any { "Centre non mesuré" in it && "RTK" in it })
        for (q in listOf("float", "telephone")) assertTrue(controle(qualite = q).manques.any { "RTK" in it && q in it }, q)
    }

    @Test
    fun origineManquanteBloqueEtCiteLesTiges() {
        val a = arbres().toMutableList()
        a[1] = a[1].copy(origine = null)
        a[2] = a[2].copy(origine = "inconnue")
        val m = controle(a = a).manques.single { it.startsWith("Origine") }
        assertTrue("2 tige(s)" in m && "2" in m && "3" in m, m)
    }

    @Test
    fun fauxPositifNExigePasDOrigine() {
        assertTrue(controle(a = arbres() + ArbreCalibration("uf", "F1", 50.0, origine = null, etatDetection = "faux_positif")).complet)
    }

    @Test
    fun couvertManquantBloqueEtDitLaStrate() {
        for (k in 1..4) assertTrue(controle(placette("couvert_strate_$k" to null)).manques.any { "strate $k" in it && "Couvert" in it }, "strate $k")
    }

    @Test
    fun couvertZeroEstUneValeurDonneeEtOnzeEstRefuse() {
        assertTrue(controle(placette("couvert_strate_4" to 0)).complet)
        assertTrue(controle(placette("couvert_strate_4" to 11)).manques.any { "hors de 0 à 10" in it })
    }

    @Test
    fun sousEchantillonNonMesureBloqueEtListeLesArbres() {
        val a = arbres(7).toMutableList()
        a[0] = a[0].copy(dbhMesure = false)
        val m = controle(a = a).manques.single { "compas" in it }
        assertTrue("2 arbre(s)" in m && "1, 6" in m, m)
    }

    @Test
    fun arbreLimiteNonMesureBloque() {
        val a = arbres().toMutableList()
        a[3] = a[3].copy(dbhCm = 9.0, dbhEstimeCm = 9.0)
        val c = controle(a = a)
        assertTrue("u4" in c.limites && c.manques.any { "compas" in it && "4" in it })
    }

    @Test
    fun perchesReleveesSansRayonNiSeuilBloque() {
        assertEquals(2, controle(placette("perches_relevees" to 1)).manques.count { "Perches" in it })
        assertTrue(controle(placette("perches_relevees" to 1, "rayon_perches_m" to 6.0, "seuil_perches_cm" to 2.5)).complet)
    }

    @Test
    fun avertissementsNeBloquentPas() {
        val c = controle(placette("h_pot_m" to null, "coupe_recente" to "oui"))
        assertTrue(c.complet && c.avertissements.any { "exclue de la calibration" in it } && c.avertissements.any { "Bornes des strates" in it })
        val r = arbres().toMutableList().also { it[0] = it[0].copy(origine = "rejet") }
        assertTrue(controle(a = r).avertissements.any { "cépée" in it })
        r[0] = r[0].copy(cepeeId = "C1")
        assertFalse(controle(a = r).avertissements.any { "cépée" in it })
    }

    @Test
    fun percheExigeUneOrigineMaisPasDeCompas() {
        val c = controle(a = arbres() + ArbreCalibration("up", "p1", 3.0, origine = null, sousPlacette = "perches"))
        assertTrue(c.manques.any { it.startsWith("Origine") })
        assertFalse("up" in c.sousEchantillon)
    }

    // ---- values typed for a plot ------------------------------------------------------------------

    @Test
    fun saisiePlacetteValeursValides() {
        for ((champ, v) in listOf(
            "couvert_strate_1" to "0", "couvert_strate_2" to "10", "couvert_strate_3" to null, "couvert_strate_4" to " ",
            "coupe_recente" to "non", "coupe_recente" to "oui", "coupe_recente" to "inconnu", "coupe_recente" to "",
            "objet" to "calibration_lidar", "objet" to "inventaire", "perches_relevees" to "1", "perches_relevees" to "0",
            "rayon_perches_m" to "6", "rayon_perches_m" to "6,5", "seuil_perches_cm" to "2.5", "strate_bornes_m" to "7;14;21", "strate_bornes_m" to "7,5;15;22.5",
        )) assertNull(SaisiePlacette.controler(champ, v), "$champ=$v")
    }

    @Test
    fun saisiePlacetteValeursRefusees() {
        for ((champ, v) in listOf(
            "couvert_strate_1" to "11", "couvert_strate_1" to "-1", "couvert_strate_1" to "3,5", "couvert_strate_1" to "abc", "couvert_strate_1" to "99999999999",
            "coupe_recente" to "peut-etre", "objet" to "autre", "perches_relevees" to "2", "rayon_perches_m" to "0", "rayon_perches_m" to "51",
            "seuil_perches_cm" to "abc", "strate_bornes_m" to "7;14", "strate_bornes_m" to "21;14;7", "strate_bornes_m" to "a;b;c", "h_pot_m" to "20", "cloturee_le" to "2026-12-01",
        )) assertNotNull(SaisiePlacette.controler(champ, v), "$champ=$v devrait être refusé")
    }

    @Test
    fun saisiePlacetteValeurStockee() {
        assertEquals(7, SaisiePlacette.valeur("couvert_strate_1", "7"))
        assertNull(SaisiePlacette.valeur("couvert_strate_1", ""), "un couvert vide n'est pas 0")
        assertEquals(6.5, SaisiePlacette.valeur("rayon_perches_m", "6,5"))
        assertEquals("7;14.5;21", SaisiePlacette.valeur("strate_bornes_m", "7 ; 14,5 ; 21"))
        assertEquals("inventaire", SaisiePlacette.valeur("objet", ""))
    }

    @Test
    fun saisieArbreOrigineEtCepee() {
        for (v in listOf("franc_pied", "rejet", "inconnue", "", null)) assertNull(SaisieArbre.controler("origine", v), "origine=$v")
        assertNotNull(SaisieArbre.controler("origine", "greffe"))
        assertNotNull(SaisieArbre.controler("origine", "Rejet"))
        assertNull(SaisieArbre.controler("cepee_id", "C12"))
        assertNotNull(SaisieArbre.controler("cepee_id", "x".repeat(41)))
        assertEquals(listOf("essence_arbre", "dbh_cm", "statut", "qualite"), SaisieArbre.CHAMPS, "les quatre champs historiques ne changent pas")
    }

    // ---- bounds of the strata, refusal to send, list of trees to measure ---------------------------

    @Test
    fun bornesDesStratesQuartsDeHPot() {
        val q = assertNotNull(Calibration.intervallesStrates(20.0, null))
        assertEquals(listOf(0.0 to 5.0, 5.0 to 10.0, 10.0 to 15.0, 15.0 to 20.0), q.map { it.basM to it.hautM })
        // h_pot_m wins over typed bounds.
        assertEquals(5.0, Calibration.intervallesStrates(20.0, "1;2;3")!![0].hautM)
    }

    @Test
    fun bornesDesStratesSaisiesQuandHPotEstVide() {
        for (h in listOf(null, 0.0, Double.NaN)) {
            val b = assertNotNull(Calibration.intervallesStrates(h, "7;14;21"), "h_pot_m=$h")
            assertEquals(listOf(0.0 to 7.0, 7.0 to 14.0, 14.0 to 21.0, 21.0 to null), b.map { it.basM to it.hautM })
        }
        assertNull(Calibration.intervallesStrates(null, null))
        assertNull(Calibration.intervallesStrates(null, ""))
        assertNull(Calibration.intervallesStrates(null, "21;14;7"), "bornes non croissantes : inconnues")
    }

    @Test
    fun envoiRefuseSurUneCalibrationNonCloseEtNomme() {
        val m = assertNotNull(Calibration.refusEnvoi("P007", "calibration_lidar", null))
        assertTrue("P007" in m && "non close" in m, m)
        assertNotNull(Calibration.refusEnvoi("P007", "calibration_lidar", "  "))
        assertNull(Calibration.refusEnvoi("P007", "calibration_lidar", "2026-12-02T08:00:00.000Z"))
        assertNull(Calibration.refusEnvoi("P007", "inventaire", null))
        assertNull(Calibration.refusEnvoi("P007", null, null), "un projet d'avant 1.8.0 n'est jamais refusé")
    }

    @Test
    fun listeCompleteDesArbresAuCompasEnNumeros() {
        // 27 trees: ranks 1, 6, 11, 16, 21, 26 -> 6 trees, all of them listed (no cut at 10).
        val arbres = (1..27).map { ArbreCalibration("u$it", "$it", 30.0, 30.0, 5.0) }
        val c = Calibration.controler(mapOf("objet" to "calibration_lidar"), "fix", true, arbres)
        assertEquals(listOf("1", "6", "11", "16", "21", "26"), c.sousEchantillonNumeros)
        // 60 trees with every one borderline: more than MAX_CITES numbers, none dropped.
        val limites = (1..60).map { ArbreCalibration("v$it", "$it", 8.0, 8.0, 5.0) }
        val c2 = Calibration.controler(mapOf("objet" to "calibration_lidar"), "fix", true, limites)
        assertEquals((1..60).map { "$it" }, c2.sousEchantillonNumeros)
        assertEquals(c2.sousEchantillon.size, c2.sousEchantillonNumeros.size)
    }

    @Test
    fun saisieArbreSousPlacette() {
        for (v in listOf("perches", "", null)) assertNull(SaisieArbre.controler("sous_placette", v), "sous_placette=$v")
        assertNotNull(SaisieArbre.controler("sous_placette", "Perches"))
        assertNotNull(SaisieArbre.controler("sous_placette", "gaules"))
        assertTrue("sous_placette" in SaisieArbre.CHAMPS_CALIBRATION)
    }
}
