package groma.core

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mission 136: schema 1.8.0 written and read on a GeoPackage prepared with 1.7.0 (the committed example:
 * plot P001, 18 trees numbered 1 to 18, radius 20 m, threshold 7.5 cm, centre at RTK fix, tree 18 at 19.999 m).
 */
class CalibrationGeoPackageTest {
    private fun exemple(bloc: (SqliteJdbc) -> Unit) {
        val tmp = Files.createTempFile("inventaire_video", ".gpkg")
        Files.copy(Fixtures.racine.resolve("fixtures/schema_1_7_0/inventaire_video.gpkg").toPath(), tmp, StandardCopyOption.REPLACE_EXISTING)
        DriverManager.getConnection("jdbc:sqlite:$tmp").use { bloc(SqliteJdbc(it)) }
    }

    private val P = "P001"

    private fun uuidDe(db: SqliteJdbc, numero: String) =
        db.requete("SELECT uuid FROM arbres WHERE plot_id = ? AND tree_id = ?", listOf(P, numero)).single()["uuid"] as String

    private fun colonnes(db: SqliteJdbc, table: String) = db.requete("PRAGMA table_info($table)").map { it["name"] }

    private fun completer(db: SqliteJdbc) {
        GeoPackage.modifierPlacette(db, P, mapOf("objet" to "calibration_lidar", "couvert_strate_1" to "3", "couvert_strate_2" to "5", "couvert_strate_3" to "4", "couvert_strate_4" to "0", "coupe_recente" to "non"))
        for (a in GeoPackage.arbresCalibration(db, P)) GeoPackage.modifierArbre(db, a.uuid, mapOf("origine" to "franc_pied"))
    }

    @Test
    fun lePointDeDepartEstBienUn170() = exemple { db ->
        assertFalse("objet" in colonnes(db, "placettes"))
        assertFalse("origine" in colonnes(db, "arbres"))
        assertEquals(18, GeoPackage.arbresCalibration(db, P).size)
        assertFalse(GeoPackage.controlerCalibration(db, P).applicable, "un projet 1.7.0 n'est pas une calibration")
        assertEquals(0, GeoPackage.rapportDiametres(db, P).n)
        assertTrue(GeoPackage.arbresSaisis(db).isEmpty() || GeoPackage.arbresSaisis(db).all { "origine" !in it })
    }

    @Test
    fun origineEtCepeeEcritesSurUnProjet170() = exemple { db ->
        val u = uuidDe(db, "3")
        val autre = uuidDe(db, "4")
        val avant = db.requete("SELECT * FROM arbres WHERE uuid = ?", listOf(autre)).single()
        GeoPackage.modifierArbre(db, u, mapOf("origine" to "rejet", "cepee_id" to "C1"))
        val a = db.requete("SELECT * FROM arbres WHERE uuid = ?", listOf(u)).single()
        assertEquals("rejet", a["origine"]); assertEquals("C1", a["cepee_id"])
        assertEquals("inconnue", db.requete("SELECT origine FROM arbres WHERE uuid = ?", listOf(autre)).single()["origine"], "défaut des lignes existantes")
        val apres = db.requete("SELECT * FROM arbres WHERE uuid = ?", listOf(autre)).single()
        for (k in avant.keys) if (avant[k] !is ByteArray) assertEquals(avant[k], apres[k], k)
        assertEquals("rejet", GeoPackage.arbresCalibration(db, P).single { it.uuid == u }.origine)
        // The entry travels to QField with the others.
        val saisi = GeoPackage.arbresSaisis(db).single { it["uuid"] == u }
        assertEquals("rejet", saisi["origine"]); assertEquals("C1", saisi["cepee_id"])
    }

    @Test
    fun origineVideEffaceVersInconnueEtCepeeVersNull() = exemple { db ->
        val u = uuidDe(db, "3")
        GeoPackage.modifierArbre(db, u, mapOf("origine" to "rejet", "cepee_id" to "C1"))
        GeoPackage.modifierArbre(db, u, mapOf("origine" to "", "cepee_id" to " "))
        val a = db.requete("SELECT origine, cepee_id FROM arbres WHERE uuid = ?", listOf(u)).single()
        assertEquals("inconnue", a["origine"]); assertNull(a["cepee_id"])
    }

    @Test
    fun origineInvalideRefuseeRienEcrit() = exemple { db ->
        val u = uuidDe(db, "3")
        assertFailsWith<IllegalArgumentException> { GeoPackage.modifierArbre(db, u, mapOf("origine" to "greffe", "statut" to "mort")) }
        assertFalse("origine" in colonnes(db, "arbres"), "refus avant toute migration")
        assertEquals("vivant", db.requete("SELECT statut FROM arbres WHERE uuid = ?", listOf(u)).single()["statut"])
    }

    @Test
    fun couvertsEnDixiemesParPlacette() = exemple { db ->
        GeoPackage.modifierPlacette(db, P, mapOf("couvert_strate_1" to "3", "couvert_strate_2" to "10", "couvert_strate_3" to "0", "coupe_recente" to "oui", "strate_bornes_m" to "7;14;21"))
        val p = db.requete("SELECT * FROM placettes WHERE plot_id = ?", listOf(P)).single()
        assertEquals(3, (p["couvert_strate_1"] as Number).toInt()); assertEquals(10, (p["couvert_strate_2"] as Number).toInt())
        assertEquals(0, (p["couvert_strate_3"] as Number).toInt()); assertNull(p["couvert_strate_4"], "non donné, pas 0")
        assertEquals("oui", p["coupe_recente"]); assertEquals("7;14;21", p["strate_bornes_m"]); assertEquals("inventaire", p["objet"])
        // The other plot, and the plan columns, are untouched.
        assertNull(db.requete("SELECT couvert_strate_1 AS c FROM placettes WHERE plot_id = 'P002'").single()["c"])
        assertEquals(20.0, (p["rayon_m"] as Number).toDouble())
        GeoPackage.modifierPlacette(db, P, mapOf("couvert_strate_1" to ""))
        assertNull(db.requete("SELECT couvert_strate_1 AS c FROM placettes WHERE plot_id = ?", listOf(P)).single()["c"])
    }

    @Test
    fun placetteInconnueOuValeurInvalideRefusees() = exemple { db ->
        assertFailsWith<IllegalArgumentException> { GeoPackage.modifierPlacette(db, "P999", mapOf("couvert_strate_1" to "3")) }
        assertFailsWith<IllegalArgumentException> { GeoPackage.modifierPlacette(db, P, mapOf("couvert_strate_1" to "12")) }
        assertFailsWith<IllegalArgumentException> { GeoPackage.modifierPlacette(db, P, mapOf("cloturee_le" to "2026-12-01")) }
    }

    @Test
    fun clotureBloqueeDitCeQuiManqueEtNEcritRien() = exemple { db ->
        GeoPackage.modifierPlacette(db, P, mapOf("objet" to "calibration_lidar"))
        val e = assertFailsWith<IllegalStateException> { GeoPackage.clorePlacette(db, P) }
        val m = e.message!!
        for (mot in listOf("Origine non donnée pour 18 tige(s)", "Couvert non donné : strate 1, strate 2, strate 3, strate 4", "Diamètre au compas manquant pour 5 arbre(s)")) assertTrue(mot in m, "« $mot » absent de : $m")
        assertFalse("RTK" in m, "le centre est au fix : pas de message")
        assertNull(db.requete("SELECT cloturee_le AS c FROM placettes WHERE plot_id = ?", listOf(P)).single()["c"])
    }

    @Test
    fun sousEchantillonDeLExemple() = exemple { db ->
        GeoPackage.modifierPlacette(db, P, mapOf("objet" to "calibration_lidar"))
        val c = GeoPackage.controlerCalibration(db, P)
        // Indices 0, 5, 10, 15 of the numbering order (trees 1, 6, 11, 16) plus tree 18 (19.999 m of the 20 m radius).
        assertEquals(listOf("1", "6", "11", "16", "18").map { uuidDe(db, it) }, c.sousEchantillon)
        assertEquals(listOf(uuidDe(db, "18")), c.limites)
    }

    @Test
    fun centreLatestPasAuFixBloque() = exemple { db ->
        completer(db)
        for (u in GeoPackage.controlerCalibration(db, P).sousEchantillon) GeoPackage.modifierArbre(db, u, mapOf("dbh_cm" to "30"))
        assertTrue(GeoPackage.controlerCalibration(db, P).complet)
        GeoPackage.ajouterCentreMesure(db, P, 925000.0, 6700000.0, "float", 0.4, 1.0, "2026-12-01T10:00:00.000Z")
        assertTrue(GeoPackage.controlerCalibration(db, P).manques.any { "RTK" in it && "float" in it })
        GeoPackage.ajouterCentreMesure(db, P, 925000.0, 6700000.0, "fix", 0.02, 1.0, "2026-12-01T10:05:00.000Z")
        assertTrue(GeoPackage.controlerCalibration(db, P).complet, "le dernier centre compte")
    }

    @Test
    fun placeteCompleteSeClotureEtLaDateEstPosee() = exemple { db ->
        completer(db)
        for (u in GeoPackage.controlerCalibration(db, P).sousEchantillon) GeoPackage.modifierArbre(db, u, mapOf("dbh_cm" to "30"))
        val c = GeoPackage.clorePlacette(db, P, "2026-12-01T12:00:00.000Z")
        assertTrue(c.complet)
        assertEquals("2026-12-01T12:00:00.000Z", db.requete("SELECT cloturee_le AS c FROM placettes WHERE plot_id = ?", listOf(P)).single()["c"])
    }

    @Test
    fun cloturerUneInventaireEstRefuse() = exemple { db ->
        assertFailsWith<IllegalArgumentException> { GeoPackage.clorePlacette(db, P) }
    }

    @Test
    fun rapportVideoCompasSurLExemple() = exemple { db ->
        // Tree 1: video 39.5 -> tape 38 ; tree 6: video 36.9 -> tape 38.9 ; tree 11: video 18.9 -> tape 18.9.
        GeoPackage.modifierArbre(db, uuidDe(db, "1"), mapOf("dbh_cm" to "38"))
        GeoPackage.modifierArbre(db, uuidDe(db, "6"), mapOf("dbh_cm" to "38.9"))
        GeoPackage.modifierArbre(db, uuidDe(db, "11"), mapOf("dbh_cm" to "18.9"))
        val r = GeoPackage.rapportDiametres(db, P)
        assertEquals(3, r.n)
        assertEquals((1.5 - 2.0 + 0.0) / 3, assertNotNull(r.biaisCm), 1e-9)
        val m = r.ecartsCm.average()
        assertEquals(kotlin.math.sqrt(r.ecartsCm.sumOf { (it - m) * (it - m) } / 2), assertNotNull(r.ecartTypeCm), 1e-9)
    }

    @Test
    fun uneArbreAjouteALaMainNEstPasCompareALaVideo() = exemple { db ->
        val u = GeoPackage.ajouterArbre(db, P, 90.0, 5.0, 30.0)
        val r = GeoPackage.rapportDiametres(db, P)
        assertEquals(0, r.n); assertEquals(1, r.sansVideo)
        assertTrue(GeoPackage.arbresCalibration(db, P).any { it.uuid == u })
    }

    @Test
    fun etatCalibrationLuEnUnCoup() = exemple { db ->
        assertFalse(GeoPackage.etatCalibration(db, P).applicable)
        GeoPackage.modifierPlacette(db, P, mapOf("objet" to "calibration_lidar", "couvert_strate_2" to "7", "coupe_recente" to "non"))
        val e = GeoPackage.etatCalibration(db, P)
        assertTrue(e.applicable)
        assertEquals(listOf(null, 7, null, null), e.couverts)
        assertEquals("non", e.coupeRecente); assertNull(e.clotureeLe)
        assertFalse(e.controle.complet)
        assertEquals(0, e.rapport.n)
        assertFailsWith<IllegalArgumentException> { GeoPackage.etatCalibration(db, "P999") }
    }

    // ---- decisions of Pascal, 2026-12-02 ---------------------------------------------------------------

    @Test
    fun envoiDuPaquetRefuseTantQueLaPlacetteNEstPasCloseEtDitLaquelle() = exemple { db ->
        assertNull(GeoPackage.refusEnvoi(db, P), "un projet 1.7.0 (inventaire) part")
        assertNull(GeoPackage.refusEnvoi(db, "P999"), "placette inconnue : rien à dire")
        GeoPackage.modifierPlacette(db, P, mapOf("objet" to "inventaire"))
        assertNull(GeoPackage.refusEnvoi(db, P), "une placette d'inventaire part")
        completer(db)
        for (u in GeoPackage.controlerCalibration(db, P).sousEchantillon) GeoPackage.modifierArbre(db, u, mapOf("dbh_cm" to "30"))
        val m = assertNotNull(GeoPackage.refusEnvoi(db, P), "complète mais pas close : refusée")
        assertTrue(P in m, m)
        GeoPackage.clorePlacette(db, P, "2026-12-02T08:00:00.000Z")
        assertNull(GeoPackage.refusEnvoi(db, P))
        GeoPackage.modifierArbre(db, uuidDe(db, "2"), mapOf("origine" to "rejet"))
        assertNotNull(GeoPackage.refusEnvoi(db, P), "rouverte : refusée de nouveau")
    }

    @Test
    fun etatCalibrationDitLesBornesLesPerchesEtLaListeDesArbresAuCompas() = exemple { db ->
        GeoPackage.modifierPlacette(db, P, mapOf("objet" to "calibration_lidar", "strate_bornes_m" to "5;10;15", "perches_relevees" to "1", "rayon_perches_m" to "6", "seuil_perches_cm" to "2,5"))
        var e = GeoPackage.etatCalibration(db, P)
        assertNull(e.hPotM)
        assertEquals("5;10;15", e.strateBornesM)
        assertEquals(listOf(0.0 to 5.0, 5.0 to 10.0, 10.0 to 15.0, 15.0 to null), e.intervallesStrates!!.map { it.basM to it.hautM })
        assertEquals(1, e.perchesRelevees); assertEquals(6.0, e.rayonPerchesM); assertEquals(2.5, e.seuilPerchesCm)
        assertEquals(listOf("1", "6", "11", "16", "18"), e.controle.sousEchantillonNumeros)
        // h_pot_m (read-only in Groma, given by typopeuplement) wins.
        db.executer("UPDATE placettes SET h_pot_m = 24 WHERE plot_id = ?", listOf(P))
        e = GeoPackage.etatCalibration(db, P)
        assertEquals(24.0, e.hPotM)
        assertEquals(6.0, e.intervallesStrates!![0].hautM)
    }

    @Test
    fun uneChevilleDePerchesSortDuSousEchantillonEtVoyageAvecLesSaisies() = exemple { db ->
        GeoPackage.modifierPlacette(db, P, mapOf("objet" to "calibration_lidar"))
        val u6 = uuidDe(db, "6")
        GeoPackage.modifierArbre(db, u6, mapOf("sous_placette" to "perches"))
        assertEquals("perches", db.requete("SELECT sous_placette FROM arbres WHERE uuid = ?", listOf(u6)).single()["sous_placette"])
        assertEquals("perches", ArbrePlacette.lire(db, P).single { it.uuid == u6 }.sousPlacette)
        assertNull(ArbrePlacette.lire(db, P).single { it.uuid == uuidDe(db, "5") }.sousPlacette)
        assertEquals("perches", GeoPackage.arbresSaisis(db).single { it["uuid"] == u6 }["sous_placette"])
        // The pole leaves the main inventory: 17 trees remain, the draw restarts on 1-5, 7-18: ranks 1, 6, 11, 16 are trees 1, 7, 12, 17.
        val c = GeoPackage.controlerCalibration(db, P)
        assertTrue(u6 !in c.sousEchantillon)
        assertEquals(listOf("1", "7", "12", "17", "18"), c.sousEchantillonNumeros)
        GeoPackage.modifierArbre(db, u6, mapOf("sous_placette" to ""))
        assertNull(db.requete("SELECT sous_placette FROM arbres WHERE uuid = ?", listOf(u6)).single()["sous_placette"])
        assertTrue(u6 in GeoPackage.controlerCalibration(db, P).sousEchantillon)
    }

    @Test
    fun ajouterArbreAvecOrigineCepeeEtPerche() = exemple { db ->
        val u = GeoPackage.ajouterArbre(db, P, 90.0, 5.0, 30.0, origine = "rejet", cepeeId = " C9 ", sousPlacette = "perches")
        val a = db.requete("SELECT origine, cepee_id, sous_placette, methode FROM arbres WHERE uuid = ?", listOf(u)).single()
        assertEquals("rejet", a["origine"]); assertEquals("C9", a["cepee_id"]); assertEquals("perches", a["sous_placette"]); assertEquals("terrain", a["methode"])
        val sans = GeoPackage.ajouterArbre(db, P, 100.0, 6.0, 25.0)
        assertEquals("inconnue", db.requete("SELECT origine FROM arbres WHERE uuid = ?", listOf(sans)).single()["origine"], "origine non donnée : inconnue, jamais inventée")
        assertFailsWith<IllegalArgumentException> { GeoPackage.ajouterArbre(db, P, 90.0, 5.0, 30.0, origine = "greffe") }
        assertFailsWith<IllegalArgumentException> { GeoPackage.ajouterArbre(db, P, 90.0, 5.0, 30.0, sousPlacette = "gaules") }
    }

    @Test
    fun ajouterArbreSansCalibrationNAjouteAucuneColonneSurUn170() = exemple { db ->
        GeoPackage.ajouterArbre(db, P, 90.0, 5.0, 30.0)
        assertFalse("origine" in colonnes(db, "arbres"))
    }
}
