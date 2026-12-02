package groma.core

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mission 136, decision of Pascal (2026-12-02): `cloturee_le` is locked. Any change to a closed calibration plot, to
 * one of its trees or to its centre erases it; the plot must be closed again. Uses only the API of the first
 * version of the mission, so that it fails on the commit before the lock (counter-proof).
 */
class ClotureVerrouilleeTest {
    private fun exemple(bloc: (SqliteJdbc) -> Unit) {
        val tmp = Files.createTempFile("inventaire_video", ".gpkg")
        Files.copy(Fixtures.racine.resolve("fixtures/schema_1_7_0/inventaire_video.gpkg").toPath(), tmp, StandardCopyOption.REPLACE_EXISTING)
        DriverManager.getConnection("jdbc:sqlite:$tmp").use { bloc(SqliteJdbc(it)) }
    }

    private val P = "P001"

    private fun uuidDe(db: SqliteJdbc, numero: String) =
        db.requete("SELECT uuid FROM arbres WHERE plot_id = ? AND tree_id = ?", listOf(P, numero)).single()["uuid"] as String

    private fun cloture(db: SqliteJdbc) = db.requete("SELECT cloturee_le AS c FROM placettes WHERE plot_id = ?", listOf(P)).single()["c"]

    /** A plot that is complete and closed. */
    private fun close(db: SqliteJdbc) {
        GeoPackage.modifierPlacette(db, P, mapOf("objet" to "calibration_lidar", "couvert_strate_1" to "3", "couvert_strate_2" to "5", "couvert_strate_3" to "4", "couvert_strate_4" to "0", "coupe_recente" to "non"))
        for (a in GeoPackage.arbresCalibration(db, P)) GeoPackage.modifierArbre(db, a.uuid, mapOf("origine" to "franc_pied"))
        for (u in GeoPackage.controlerCalibration(db, P).sousEchantillon) GeoPackage.modifierArbre(db, u, mapOf("dbh_cm" to "30"))
        GeoPackage.clorePlacette(db, P, "2026-12-02T08:00:00.000Z")
        assertEquals("2026-12-02T08:00:00.000Z", cloture(db), "point de départ : close")
    }

    @Test
    fun modifierUnArbreRouvre() = exemple { db ->
        close(db)
        GeoPackage.modifierArbre(db, uuidDe(db, "2"), mapOf("essence_arbre" to ""))
        assertNull(cloture(db))
    }

    @Test
    fun changerUneOrigineRouvre() = exemple { db ->
        close(db)
        GeoPackage.modifierArbre(db, uuidDe(db, "2"), mapOf("origine" to "rejet"))
        assertNull(cloture(db))
    }

    @Test
    fun modifierLaPlacetteRouvre() = exemple { db ->
        close(db)
        GeoPackage.modifierPlacette(db, P, mapOf("couvert_strate_1" to "4"))
        assertNull(cloture(db))
    }

    @Test
    fun ajouterUnArbreRouvre() = exemple { db ->
        close(db)
        GeoPackage.ajouterArbre(db, P, 90.0, 5.0, 30.0)
        assertNull(cloture(db))
    }

    @Test
    fun supprimerUnArbreAjouteRouvre() = exemple { db ->
        val u = GeoPackage.ajouterArbre(db, P, 90.0, 5.0, 30.0)
        close(db)
        GeoPackage.supprimerArbreAjoute(db, u)
        assertNull(cloture(db))
    }

    @Test
    fun unNouveauCentreRouvre() = exemple { db ->
        close(db)
        GeoPackage.ajouterCentreMesure(db, P, 925000.0, 6700000.0, "fix", 0.02, 1.0, "2026-12-02T09:00:00.000Z")
        assertNull(cloture(db))
    }

    @Test
    fun releverC0Rouvre() = exemple { db ->
        close(db)
        GeoPackage.releverC0(db, P, 925003.0, 6700004.0, "fix", 0.02, null, OrientationPlacette("deg", 0.0, 0.0))
        assertNull(cloture(db))
    }

    @Test
    fun uneDetectionRecalculeeRouvre() = exemple { db ->
        close(db)
        val d = db.requete("SELECT * FROM detections WHERE plot_id = ? LIMIT 1", listOf(P)).single()
        GeoPackage.ecrireDetections(db, listOf(Detection(
            d["uuid"] as String, P, 925001.0, 6700001.0, d["num_provisoire"] as String, 10.0, 5.0, 31.0, null, "aucune", null, "provisoire", "embarque", null,
        )))
        assertNull(cloture(db))
    }

    @Test
    fun rienNeBougeRienNeRouvre() = exemple { db ->
        close(db)
        GeoPackage.modifierPlacette(db, P, emptyMap())
        GeoPackage.modifierArbre(db, uuidDe(db, "2"), emptyMap())
        GeoPackage.mettreAJourEtat(db, P, "envoye")
        assertNotNull(cloture(db), "aucune modification : la clôture reste")
    }

    @Test
    fun cloreDeNouveauApresReouverture() = exemple { db ->
        close(db)
        GeoPackage.modifierArbre(db, uuidDe(db, "2"), mapOf("origine" to "rejet"))
        assertNull(cloture(db))
        GeoPackage.clorePlacette(db, P, "2026-12-02T10:00:00.000Z")
        assertEquals("2026-12-02T10:00:00.000Z", cloture(db), "clore ne se rouvre pas lui-même")
    }

    @Test
    fun uneModificationRefuseeNeRouvrePas() = exemple { db ->
        close(db)
        assertFailsWith<IllegalArgumentException> { GeoPackage.modifierArbre(db, uuidDe(db, "2"), mapOf("origine" to "cépée")) }
        assertFailsWith<IllegalArgumentException> { GeoPackage.modifierPlacette(db, P, mapOf("couvert_strate_1" to "12")) }
        assertNotNull(cloture(db))
    }

    @Test
    fun unProjet170SansColonneContinueDeS_ecrire() = exemple { db ->
        assertTrue("cloturee_le" !in db.requete("PRAGMA table_info(placettes)").map { it["name"] })
        GeoPackage.modifierArbre(db, uuidDe(db, "2"), mapOf("statut" to "mort"))
        GeoPackage.ajouterArbre(db, P, 90.0, 5.0, 30.0)
        GeoPackage.ajouterCentreMesure(db, P, 925000.0, 6700000.0, "fix", 0.02, 1.0, "2026-12-02T09:00:00.000Z")
        assertTrue("cloturee_le" !in db.requete("PRAGMA table_info(placettes)").map { it["name"] }, "rien n'ajoute la colonne")
    }
}
