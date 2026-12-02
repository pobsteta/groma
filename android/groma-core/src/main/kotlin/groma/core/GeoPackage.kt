package groma.core

import fr.nemeton.terrain.gpkg.FormatGpkg
import fr.nemeton.terrain.gpkg.Geometrie
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Azimuth unit, magnetic declination and grid convergence of a plot, to place a point from C0. */
data class OrientationPlacette(val unite: String, val declinaisonDeg: Double, val convergenceDeg: Double)

/** A C0 survey written by [GeoPackage.releverC0]: its fid, the targets and the trees added by hand moved to it. */
data class CentreReleve(val fid: Long, val ciblesRecalees: List<String>, val arbresRecales: List<String> = emptyList())

object GeoPackage {
    const val SRS_ID = 2154
    const val GEOMETRIE = "geom"

    val COLONNES_DETECTIONS = listOf(
        "plot_id", "num_provisoire", "azimut", "distance_m", "dbh_cm", "h_m", "h_source",
        "houppier_id", "etat_detection", "methode", "score", "date_detection",
    )

    /** GeoPackage point blob: format layer of terrain-gpkg (byte-identical to the former Groma code). */
    fun encoderPoint(x: Double, y: Double, srsId: Int = SRS_ID): ByteArray = FormatGpkg.encoder(Geometrie.Point(x, y), srsId)

    fun decoderPoint(blob: ByteArray): Pair<Double, Double> {
        val p = FormatGpkg.decoder(blob) as? Geometrie.Point ?: throw IllegalArgumentException("Seuls les points sont pris en charge.")
        return Pair(p.x, p.y)
    }

    /** Exterior ring of a GeoPackage POLYGON / MULTIPOLYGON (first polygon), for the crowns. */
    fun decoderAnneau(blob: ByteArray): List<Pair<Double, Double>> =
        decoderPolygones(blob).first().also { require(it.isNotEmpty()) { "Polygone attendu." } }.first()

    /**
     * Every polygon of a GeoPackage POLYGON / MULTIPOLYGON, each as its rings
     * (exterior first), for the parcels. Z and M values are skipped.
     */
    fun decoderPolygones(blob: ByteArray): List<List<List<Pair<Double, Double>>>> {
        fun polygone(p: Geometrie.Polygone) = p.anneaux.map { r -> r.map { Pair(it.x, it.y) } }
        return when (val g = FormatGpkg.decoder(blob)) {
            is Geometrie.Polygone -> listOf(polygone(g))
            is Geometrie.Collection -> g.parties.map { (it as? Geometrie.Polygone ?: throw IllegalArgumentException("Polygone attendu dans le multipolygone.")).let(::polygone) }
            else -> throw IllegalArgumentException("Polygone attendu.")
        }
    }

    fun maintenant(): String = Instant.now().truncatedTo(ChronoUnit.MILLIS).toString()

    /** Layers the phone writes to: they carry no R*Tree index (mission 028). */
    val TABLES_SANS_INDEX = listOf("centres_mesures", "cibles")

    private fun likeEchappe(s: String) = s.replace("\\", "\\\\").replace("_", "\\_").replace("%", "\\%")

    /**
     * Removes the R*Tree spatial index of [tables] (mission 028), WITHOUT ever loading the `rtree`
     * module, which Android's SQLite lacks ("no such module: rtree"): any statement that touches the
     * virtual table, or a table whose triggers call it, fails there. So no DROP TABLE / DELETE /
     * INSERT on the virtual table: the `rtree_*` triggers are dropped (DROP TRIGGER does not compile
     * the body), the virtual table row is deleted from `sqlite_master` under `writable_schema`
     * (a virtual table owns no page: nothing is orphaned) and `schema_version` incremented, then its
     * ordinary shadow tables `_node/_rowid/_parent` are dropped and the `gpkg_rtree_index` row of
     * `gpkg_extensions` removed. One immediate transaction: rolled back if a row of the table is
     * lost or `integrity_check` is not ok. Idempotent; a pure read when there is nothing to remove.
     * Call it BEFORE any write to these tables, outside a transaction. Returns true if it removed something.
     */
    fun retirerIndexSpatial(db: BaseSqlite, tables: List<String> = TABLES_SANS_INDEX): Boolean {
        class Index(val table: String, val rtree: String)
        val aRetirer = tables.mapNotNull { t ->
            if (db.requete("SELECT 1 AS un FROM sqlite_master WHERE type = 'table' AND name = ?", listOf(t)).isEmpty()) return@mapNotNull null
            val g = db.requete("SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ?", listOf(t))
                .firstOrNull()?.get("column_name")?.toString() ?: GEOMETRIE
            val rtree = "rtree_${t}_$g"
            val present = db.requete(
                "SELECT 1 AS un FROM sqlite_master WHERE name IN (?, ?, ?, ?) " +
                    "OR (type = 'trigger' AND tbl_name = ? AND name LIKE ? ESCAPE '\\')",
                listOf(rtree, rtree + "_node", rtree + "_rowid", rtree + "_parent", t, likeEchappe(rtree) + "\\_%"),
            ).isNotEmpty() ||
                db.requete("SELECT 1 AS un FROM gpkg_extensions WHERE table_name = ? AND extension_name = 'gpkg_rtree_index'", listOf(t)).isNotEmpty()
            if (present) Index(t, rtree) else null
        }
        if (aRetirer.isEmpty()) return false
        db.transactionImmediate {
            for (i in aRetirer) {
                val avant = (db.requete("SELECT COUNT(*) AS n FROM \"${i.table}\"").single()["n"] as Number).toLong()
                val declencheurs = db.requete(
                    "SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = ? AND name LIKE ? ESCAPE '\\'",
                    listOf(i.table, likeEchappe(i.rtree) + "\\_%"),
                )
                for (d in declencheurs) db.executer("DROP TRIGGER \"${d["name"]}\"")
                if (db.requete("SELECT 1 AS un FROM sqlite_master WHERE name = ?", listOf(i.rtree)).isNotEmpty()) {
                    val version = (db.requete("PRAGMA schema_version").single().values.first() as Number).toLong()
                    db.executer("PRAGMA writable_schema = ON")
                    try {
                        db.executer("DELETE FROM sqlite_master WHERE type = 'table' AND name = ?", listOf(i.rtree))
                        db.executer("PRAGMA schema_version = ${version + 1}")
                    } finally {
                        db.executer("PRAGMA writable_schema = OFF")
                    }
                }
                for (suffixe in listOf("_node", "_rowid", "_parent")) db.executer("DROP TABLE IF EXISTS \"${i.rtree}$suffixe\"")
                db.executer("DELETE FROM gpkg_extensions WHERE table_name = ? AND extension_name = 'gpkg_rtree_index'", listOf(i.table))
                check(db.requete("SELECT 1 AS un FROM sqlite_master WHERE name LIKE ? ESCAPE '\\'", listOf(likeEchappe(i.rtree) + "%")).isEmpty()) {
                    "Index spatial de ${i.table} : retrait incomplet."
                }
                val apres = (db.requete("SELECT COUNT(*) AS n FROM \"${i.table}\"").single()["n"] as Number).toLong()
                check(apres == avant) { "Index spatial de ${i.table} : $avant lignes avant, $apres après, retrait annulé." }
            }
            val ok = db.requete("PRAGMA integrity_check").singleOrNull()?.values?.firstOrNull()
            check(ok == "ok") { "Index spatial : base illisible après retrait ($ok), retrait annulé." }
        }
        return true
    }

    /**
     * Appends an RTK centre measured in Groma to `centres_mesures` (brief carte
     * RTK, § 5.4). A centre is never rewritten: a new measurement adds a row,
     * and the latest one counts. The layer has no R*Tree index (mission 028);
     * a project prepared with one loses it first ([retirerIndexSpatial]), as
     * Android's SQLite cannot run its triggers. Returns the new fid.
     */
    fun ajouterCentreMesure(
        db: BaseSqlite, plotId: String, x: Double, y: Double, qualite: String, precisionM: Double,
        ecartPrevuM: Double?, date: String = maintenant(), reception: CentreMesure? = null,
    ): Long {
        retirerIndexSpatial(db)
        return db.transactionImmediate {
            rouvrir(db, plotId)
            insererCentre(db, plotId, x, y, qualite, precisionM, ecartPrevuM, date, reception)
        }
    }

    /**
     * Surveys C0 again (mission 031): appends the centre as [ajouterCentreMesure] and, in the same
     * transaction, moves every target of the plot to the new C0. A target keeps its typed azimuth
     * (`azimut_mesure`, magnetic, plot unit), distance, diameter and source; only its point is
     * recomputed ([PlacementCible.position] with [orientation]). A row without azimuth or distance
     * is left untouched. The trees added by hand (`methode = 'terrain'`, mission 032) follow too, from
     * their stored geographic azimuth and distance; every other attribute and every tree of the video
     * are left untouched. Returns the new fid and the ids of the targets and trees moved.
     */
    fun releverC0(
        db: BaseSqlite, plotId: String, x: Double, y: Double, qualite: String, precisionM: Double,
        ecartPrevuM: Double?, orientation: OrientationPlacette, date: String = maintenant(), reception: CentreMesure? = null,
    ): CentreReleve {
        retirerIndexSpatial(db)
        return db.transactionImmediate {
            rouvrir(db, plotId)
            val fid = insererCentre(db, plotId, x, y, qualite, precisionM, ecartPrevuM, date, reception)
            val recalees = lirePoints(db, "cibles", plotId).mapNotNull { c ->
                val az = (c["azimut_mesure"] as? Number)?.toDouble() ?: return@mapNotNull null
                val d = (c["distance_mesuree_m"] as? Number)?.toDouble() ?: return@mapNotNull null
                val (cx, cy) = PlacementCible.position(Pair(x, y), az, orientation.unite, orientation.declinaisonDeg, orientation.convergenceDeg, d)
                db.executer("UPDATE cibles SET $GEOMETRIE = ? WHERE fid = ?", listOf(encoderPoint(cx, cy), c["fid"]))
                c["id_cible"]?.toString()
            }.sorted()
            // Trees added by hand (mission 032): stored azimuth is geographic, plot unit (see [ajouterArbre]).
            val arbres = db.requete(
                "SELECT fid, tree_id, azimut, distance_m FROM arbres WHERE plot_id = ? AND methode = 'terrain'", listOf(plotId),
            ).mapNotNull { a ->
                val az = (a["azimut"] as? Number)?.toDouble() ?: return@mapNotNull null
                val d = (a["distance_m"] as? Number)?.toDouble() ?: return@mapNotNull null
                val (ax, ay) = PlacementCible.position(Pair(x, y), az, orientation.unite, 0.0, orientation.convergenceDeg, d)
                db.executer("UPDATE arbres SET $GEOMETRIE = ? WHERE fid = ?", listOf(encoderPoint(ax, ay), a["fid"]))
                a["tree_id"]?.toString()
            }.sortedWith(compareBy({ it.length }, { it }))
            CentreReleve(fid, recalees, arbres)
        }
    }

    private fun insererCentre(
        db: BaseSqlite, plotId: String, x: Double, y: Double, qualite: String, precisionM: Double,
        ecartPrevuM: Double?, date: String, reception: CentreMesure?,
    ): Long {
        assurerQualiteReception(db)
        db.executer(
            "INSERT INTO centres_mesures ($GEOMETRIE, plot_id, qualite_gnss, precision_h_m, ecart_prevu_m, date_mesure, " +
                "nb_positions, nb_satellites, hdop, age_corrections_s, duree_mesure_s) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            listOf(
                encoderPoint(x, y), plotId, qualite, precisionM, ecartPrevuM, date,
                reception?.nbFixes, reception?.nbSatellites, reception?.hdop?.let { Math.round(it * 100) / 100.0 },
                reception?.ageCorrectionsS?.let { Math.round(it * 10) / 10.0 }, reception?.dureeS?.let { Math.round(it * 10) / 10.0 },
            ),
        )
        return (db.requete("SELECT last_insert_rowid() AS fid").single()["fid"] as Number).toLong()
    }

    /**
     * Writes a target placed in Groma (vue Cibles, schema 1.3.0) to `cibles`: one row per
     * (plot_id, id_cible), replaced if the target is placed again (the old measure is not
     * kept). No R*Tree index (mission 028): a project prepared with one loses it first
     * ([retirerIndexSpatial]). A project prepared before 1.3.0 gets the `source_azimut`
     * column added. Returns the new fid.
     */
    fun ecrireCible(
        db: BaseSqlite, plotId: String, c: CiblePlacee, x: Double, y: Double, azimutUnite: Double,
    ): Long {
        retirerIndexSpatial(db)
        return db.transactionImmediate {
            val colonnes = db.requete("PRAGMA table_info(cibles)").map { it["name"] }
            if ("source_azimut" !in colonnes) db.executer("ALTER TABLE cibles ADD COLUMN source_azimut TEXT")
            val anciennes = db.requete("SELECT fid FROM cibles WHERE plot_id = ? AND id_cible = ?", listOf(plotId, c.id))
            for (a in anciennes) db.executer("DELETE FROM cibles WHERE fid = ?", listOf(a["fid"]))
            db.executer(
                "INSERT INTO cibles ($GEOMETRIE, plot_id, id_cible, azimut_mesure, distance_mesuree_m, dbh_mesure_cm, source_azimut) VALUES (?, ?, ?, ?, ?, ?, ?)",
                listOf(encoderPoint(x, y), plotId, c.id, azimutUnite, c.distanceM, c.dbhCm, c.source.code),
            )
            (db.requete("SELECT last_insert_rowid() AS fid").single()["fid"] as Number).toLong()
        }
    }

    /**
     * Writes the values entered in Groma for ONE tree (by uuid) into Groma's own copy of `arbres`
     * (mission 018), in one immediate transaction; [saisie] maps a field of [SaisieArbre.CHAMPS] to
     * the raw text typed, an absent key leaves the column untouched. An empty value erases that
     * attribute only (essence, qualite: NULL; statut: 'vivant'; dbh_cm: the estimate of the
     * `detections` row, dbh_source = 'estime'); a non-empty dbh_cm sets dbh_source = 'mesure'.
     * Throws IllegalArgumentException, nothing written, on an invalid value or an unknown uuid.
     * A project prepared before 1.4.0 gets the `dbh_source` column and the two `detections`
     * triggers recreated as in `declencheurs.sql` (resource), like `source_azimut` in [ecrireCible].
     */
    fun modifierArbre(db: BaseSqlite, uuid: String, saisie: Map<String, String?>) {
        for ((champ, valeur) in saisie) SaisieArbre.controler(champ, valeur)?.let { throw IllegalArgumentException(it) }
        db.transactionImmediate {
            require(db.requete("SELECT 1 AS un FROM arbres WHERE uuid = ?", listOf(uuid)).isNotEmpty()) { "Arbre inconnu : $uuid." }
            assurerDbhSource(db)
            if (saisie.keys.any { it in SaisieArbre.CHAMPS_CALIBRATION }) assurerColonnes(db, "arbres", COLONNES_ARBRES_1_8)
            // A closed calibration plot stays closed only as long as nothing in it moves (decision of Pascal, 2026-12-02).
            if (saisie.isNotEmpty()) rouvrir(db, db.requete("SELECT plot_id FROM arbres WHERE uuid = ?", listOf(uuid)).single()["plot_id"] as? String)
            val terrain = db.requete("SELECT methode FROM arbres WHERE uuid = ?", listOf(uuid)).single()["methode"] == "terrain"
            if (terrain && saisie.containsKey("dbh_cm") && saisie["dbh_cm"]?.trim().isNullOrEmpty()) {
                throw IllegalArgumentException("Le diamètre au compas d'un arbre ajouté à la main est obligatoire : il ne peut pas être vidé.")
            }
            val maj = LinkedHashMap<String, Any?>()
            for ((champ, brut) in saisie) {
                val v = brut?.trim().orEmpty()
                when (champ) {
                    "essence_arbre", "qualite" -> maj[champ] = v.ifEmpty { null }
                    // Schema 1.8.0 (mission 136): empty origin = not given ("inconnue"), never invented.
                    "origine" -> maj[champ] = v.ifEmpty { "inconnue" }
                    "cepee_id", "sous_placette" -> maj[champ] = v.ifEmpty { null }
                    "statut" -> maj[champ] = v.ifEmpty { "vivant" }
                    // Mission 022: the value replaces the column (the form starts from the stored one; empty = explicit erase).
                    "notes" -> maj[champ] = brut?.trim()?.takeIf { it.isNotEmpty() }
                    "photos" -> maj[champ] = PhotosArbre.joindre(PhotosArbre.lister(brut))
                    "dbh_cm" -> if (v.isNotEmpty()) {
                        maj["dbh_cm"] = SaisieArbre.diametre(v)
                        maj["dbh_source"] = "mesure"
                    } else {
                        db.requete("SELECT dbh_cm FROM detections WHERE uuid = ?", listOf(uuid)).firstOrNull()?.get("dbh_cm")?.let { maj["dbh_cm"] = it }
                        maj["dbh_source"] = "estime"
                    }
                }
            }
            if (maj.isNotEmpty()) {
                db.executer("UPDATE arbres SET ${maj.keys.joinToString(", ") { "$it = ?" }} WHERE uuid = ?", maj.values.toList() + uuid)
            }
        }
    }

    /** Adds the five reception-quality columns (schema 1.6.0) to `centres_mesures` of a project prepared before; rows kept. */
    private fun assurerQualiteReception(db: BaseSqlite) {
        val colonnes = db.requete("PRAGMA table_info(centres_mesures)").map { it["name"] }
        for ((nom, type) in listOf(
            "nb_positions" to "INTEGER", "nb_satellites" to "INTEGER", "hdop" to "REAL",
            "age_corrections_s" to "REAL", "duree_mesure_s" to "REAL",
        )) if (nom !in colonnes) db.executer("ALTER TABLE centres_mesures ADD COLUMN $nom $type")
    }

    /** Adds the `dbh_source` column and recreates the two `detections` triggers in a project prepared before 1.4.0. */
    private fun assurerDbhSource(db: BaseSqlite) {
        val colonnes = db.requete("PRAGMA table_info(arbres)").map { it["name"] }
        if ("dbh_source" !in colonnes) {
            db.executer("ALTER TABLE arbres ADD COLUMN dbh_source TEXT DEFAULT 'estime'")
            recreerDeclencheursDetections(db)
        }
    }

    private val NUMERO_AJOUTE = Regex("^A([0-9]+)$")

    /**
     * Adds ONE tree forgotten by the video to `arbres` of Groma's own copy (mission 023, schema 1.5.0):
     * direct INSERT in one immediate transaction, nothing in `detections`; returns its new uuid.
     * Position from the latest measured centre as [PlacementCible.position]; [azimut] is magnetic, in
     * the plot unit; the stored azimuth is geographic, in the plot unit. Tape diameter [dbhCm] required.
     * Throws IllegalArgumentException, nothing written, on any refused input (see AjouterArbreTest).
     */
    fun ajouterArbre(
        db: BaseSqlite, plotId: String, azimut: Double, distanceM: Double, dbhCm: Double,
        essence: String? = null, statut: String? = null, qualite: String? = null,
        origine: String? = null, cepeeId: String? = null, sousPlacette: String? = null,
    ): String {
        require(dbhCm.isFinite() && dbhCm >= 0.0 && dbhCm <= SaisieArbre.DBH_MAX_CM) {
            "Le diamètre au compas est obligatoire, entre 0 et ${SaisieArbre.DBH_MAX_CM.toInt()} cm."
        }
        for ((champ, v) in listOf(
            "essence_arbre" to essence, "statut" to statut, "qualite" to qualite,
            "origine" to origine, "cepee_id" to cepeeId, "sous_placette" to sousPlacette,
        )) {
            SaisieArbre.controler(champ, v)?.let { throw IllegalArgumentException(it) }
        }
        return db.transactionImmediate {
            val placette = db.requete(
                "SELECT unite_azimut, declinaison_deg, convergence_deg FROM placettes WHERE plot_id = ?", listOf(plotId),
            ).firstOrNull() ?: throw IllegalArgumentException("Placette inconnue : $plotId.")
            val centre = dernierCentreParPlacette(db, plotId).firstOrNull()
                ?: throw IllegalArgumentException("La placette $plotId n'a pas de centre mesuré : mesurez le centre avant d'ajouter un arbre.")
            val unite = placette["unite_azimut"]?.toString() ?: "deg"
            val declinaison = (placette["declinaison_deg"] as? Number)?.toDouble() ?: 0.0
            val convergence = (placette["convergence_deg"] as? Number)?.toDouble() ?: 0.0
            val (x, y) = PlacementCible.position(
                Pair(centre["x"] as Double, centre["y"] as Double), azimut, unite, declinaison, convergence, distanceM,
            )
            val geographique = Azimut.magnetiqueVersGeographique(Azimut.depuisUnite(azimut, unite), declinaison)
            assurerDbhSource(db)
            val calibration = !origine?.trim().isNullOrEmpty() || !cepeeId?.trim().isNullOrEmpty() || !sousPlacette?.trim().isNullOrEmpty()
            if (calibration) assurerColonnes(db, "arbres", COLONNES_ARBRES_1_8)
            rouvrir(db, plotId)
            val numeros = db.requete("SELECT tree_id, num_provisoire FROM arbres WHERE plot_id = ?", listOf(plotId))
                .flatMap { listOf(it["tree_id"], it["num_provisoire"]) }
                .mapNotNull { (it as? String)?.let(NUMERO_AJOUTE::matchEntire)?.groupValues?.get(1)?.toLongOrNull() }
            val numero = "A${(numeros.maxOrNull() ?: 0L) + 1}"
            val uuid = java.util.UUID.randomUUID().toString()
            db.executer(
                "INSERT INTO arbres ($GEOMETRIE, plot_id, tree_id, num_provisoire, dbh_cm, dbh_source, statut, qualite, essence_arbre, " +
                    "uuid, azimut, distance_m, h_source, etat_detection, methode) " +
                    "VALUES (?, ?, ?, ?, ?, 'mesure', ?, ?, ?, ?, ?, ?, 'aucune', 'provisoire', 'terrain')",
                listOf(
                    encoderPoint(x, y), plotId, numero, numero, dbhCm,
                    statut?.trim().orEmpty().ifEmpty { "vivant" }, qualite?.trim()?.ifEmpty { null }, essence?.trim()?.ifEmpty { null },
                    uuid, Azimut.versUnite(geographique, unite), distanceM,
                ),
            )
            if (calibration) {
                // Schema 1.8.0 (mission 136): origin, coppice and sub-plot given at the creation (empty origin = "inconnue").
                db.executer(
                    "UPDATE arbres SET origine = ?, cepee_id = ?, sous_placette = ? WHERE uuid = ?",
                    listOf(origine?.trim().orEmpty().ifEmpty { "inconnue" }, cepeeId?.trim()?.ifEmpty { null }, sousPlacette?.trim()?.ifEmpty { null }, uuid),
                )
            }
            uuid
        }
    }

    /**
     * Deletes a tree added by mistake: only a row with methode = 'terrain'; IllegalArgumentException otherwise.
     * With [dossierProjet] (mission 022), the photos Groma took for that tree and no other row cites are deleted
     * too ([PhotosArbre.supprimerFichier]); a photo of QField stays in the project.
     */
    fun supprimerArbreAjoute(db: BaseSqlite, uuid: String, dossierProjet: java.io.File? = null) {
        val photos = db.transactionImmediate {
            val ligne = db.requete("SELECT methode, photos, plot_id FROM arbres WHERE uuid = ?", listOf(uuid)).firstOrNull()
                ?: throw IllegalArgumentException("Arbre inconnu : $uuid.")
            require(ligne["methode"] == "terrain") { "Seul un arbre ajouté à la main peut être supprimé (jamais un arbre de la vidéo)." }
            rouvrir(db, ligne["plot_id"] as? String)
            db.executer("DELETE FROM arbres WHERE uuid = ? AND methode = 'terrain'", listOf(uuid))
            PhotosArbre.lister(ligne["photos"] as? String)
        }
        if (dossierProjet != null) for (c in photos) PhotosArbre.supprimerFichier(db, dossierProjet, c)
    }

    /** Drops and recreates `trg_detections_insert` and `trg_detections_update` from the resource `declencheurs.sql`. */
    private fun recreerDeclencheursDetections(db: BaseSqlite) {
        val sql = GeoPackage::class.java.getResourceAsStream("/groma/declencheurs.sql")?.bufferedReader()?.readText()
            ?: error("Ressource declencheurs.sql absente.")
        val creations = Regex("CREATE TRIGGER IF NOT EXISTS (\\w+)\\n.*?\\nEND;", RegexOption.DOT_MATCHES_ALL).findAll(sql).toList()
        check(creations.size == 2) { "declencheurs.sql : deux déclencheurs attendus." }
        for (c in creations) {
            db.executer("DROP TRIGGER IF EXISTS ${c.groupValues[1]}")
            db.executer(c.value)
        }
    }

    /**
     * Trees of `arbres` carrying an entry made in Groma (essence or quality filled, status other
     * than 'vivant', or tape diameter), keyed by `uuid`, for the local server (mission 018).
     */
    fun arbresSaisis(db: BaseSqlite): List<Map<String, Any?>> {
        val colonnes = db.requete("PRAGMA table_info(arbres)").map { it["name"] }
        val source = if ("dbh_source" in colonnes) "dbh_source" else "'estime' AS dbh_source"
        // Schema 1.8.0 (mission 136): origin and coppice travel with the other entries when the project has them.
        val calibration = SaisieArbre.CHAMPS_CALIBRATION.filter { it in colonnes }
        val supplement = calibration.joinToString("") { ", $it" }
        return db.requete("SELECT uuid, essence_arbre, dbh_cm, $source, statut, qualite$supplement FROM arbres WHERE uuid IS NOT NULL ORDER BY uuid")
            .filter { a ->
                a["essence_arbre"]?.toString()?.isNotBlank() == true || a["qualite"]?.toString()?.isNotBlank() == true ||
                    (a["statut"] != null && a["statut"] != "vivant") || a["dbh_source"] == "mesure" ||
                    (a["origine"] != null && a["origine"] != "inconnue") || a["cepee_id"]?.toString()?.isNotBlank() == true ||
                    a["sous_placette"]?.toString()?.isNotBlank() == true
            }
    }

    // ---- Schema 1.8.0: LiDAR calibration plots (mission 136) ---------------------------------------

    private val COLONNES_ARBRES_1_8 = listOf("origine" to "TEXT DEFAULT 'inconnue'", "cepee_id" to "TEXT", "sous_placette" to "TEXT")
    private val COLONNES_PLACETTES_1_8 = listOf(
        "objet" to "TEXT DEFAULT 'inventaire'",
        "couvert_strate_1" to "INTEGER", "couvert_strate_2" to "INTEGER", "couvert_strate_3" to "INTEGER", "couvert_strate_4" to "INTEGER",
        "h_pot_m" to "REAL", "strate_bornes_m" to "TEXT", "perches_relevees" to "INTEGER", "rayon_perches_m" to "REAL",
        "seuil_perches_cm" to "REAL", "coupe_recente" to "TEXT", "cloturee_le" to "DATETIME",
    )

    /** Adds the columns of [colonnes] missing from [table] (a project prepared before 1.8.0); rows kept. */
    private fun assurerColonnes(db: BaseSqlite, table: String, colonnes: List<Pair<String, String>>) {
        val presentes = db.requete("PRAGMA table_info($table)").map { it["name"] }
        for ((nom, type) in colonnes) if (nom !in presentes) db.executer("ALTER TABLE $table ADD COLUMN $nom $type")
    }

    /**
     * Locks the closing (decision of Pascal, 2026-12-02): any change to a closed plot, or to one of its trees or its
     * centre, erases `cloturee_le`; the plot must be closed again. Inside the caller's transaction; does nothing for a
     * project prepared before 1.8.0 (no column) or an open plot. Only [clorePlacette] writes `cloturee_le`.
     */
    private fun rouvrir(db: BaseSqlite, plotId: String?) {
        if (plotId == null || "cloturee_le" !in db.requete("PRAGMA table_info(placettes)").map { it["name"] }) return
        db.executer("UPDATE placettes SET cloturee_le = NULL WHERE plot_id = ? AND cloturee_le IS NOT NULL", listOf(plotId))
    }

    /**
     * Writes values entered for ONE plot (schema 1.8.0): [saisie] maps a field of [SaisiePlacette.CHAMPS] to the raw
     * text typed; an absent key leaves the column untouched, an empty value erases it (NULL, never a default: a
     * cover left blank is "not given", not 0). One immediate transaction; IllegalArgumentException, nothing
     * written, on an invalid value or an unknown plot. A project prepared before 1.8.0 gets the columns added.
     */
    fun modifierPlacette(db: BaseSqlite, plotId: String, saisie: Map<String, String?>) {
        for ((champ, valeur) in saisie) SaisiePlacette.controler(champ, valeur)?.let { throw IllegalArgumentException(it) }
        db.transactionImmediate {
            require(db.requete("SELECT 1 AS un FROM placettes WHERE plot_id = ?", listOf(plotId)).isNotEmpty()) { "Placette inconnue : $plotId." }
            assurerColonnes(db, "placettes", COLONNES_PLACETTES_1_8)
            if (saisie.isNotEmpty()) rouvrir(db, plotId)
            val maj = LinkedHashMap<String, Any?>()
            for ((champ, brut) in saisie) maj[champ] = SaisiePlacette.valeur(champ, brut)
            if (maj.isNotEmpty()) {
                db.executer("UPDATE placettes SET ${maj.keys.joinToString(", ") { "$it = ?" }} WHERE plot_id = ?", maj.values.toList() + plotId)
            }
        }
    }

    /** Trees of [plotId] as the calibration check sees them (tolerates a project prepared before 1.8.0). */
    fun arbresCalibration(db: BaseSqlite, plotId: String): List<ArbreCalibration> {
        val video = db.requete("SELECT uuid, dbh_cm FROM detections WHERE plot_id = ?", listOf(plotId))
            .associate { it["uuid"] as? String to (it["dbh_cm"] as? Number)?.toDouble() }
        return lirePoints(db, "arbres", plotId).mapNotNull { r ->
            val uuid = r["uuid"] as? String ?: return@mapNotNull null
            val dbh = (r["dbh_cm"] as? Number)?.toDouble()
            val mesure = r["dbh_source"] == "mesure"
            ArbreCalibration(
                uuid = uuid,
                numero = (r["tree_id"] as? String)?.takeIf { it.isNotBlank() } ?: (r["num_provisoire"] as? String)?.takeIf { it.isNotBlank() },
                dbhCm = dbh,
                dbhEstimeCm = video[uuid] ?: dbh.takeIf { !mesure },
                distanceM = (r["distance_m"] as? Number)?.toDouble(),
                dbhMesure = mesure,
                origine = r["origine"] as? String,
                cepeeId = r["cepee_id"] as? String,
                sousPlacette = r["sous_placette"] as? String,
                etatDetection = r["etat_detection"] as? String,
            )
        }
    }

    /**
     * Closing check of [plotId]: not applicable unless `objet = 'calibration_lidar'`. The centre counts as
     * measured at RTK fix only if the LATEST `centres_mesures` row (highest fid) says `fix`.
     */
    fun controlerCalibration(db: BaseSqlite, plotId: String): ControleCalibration {
        val placette = db.requete("SELECT * FROM placettes WHERE plot_id = ?", listOf(plotId)).firstOrNull()
            ?: throw IllegalArgumentException("Placette inconnue : $plotId.")
        val centre = dernierCentreParPlacette(db, plotId).firstOrNull()
        return Calibration.controler(placette, centre?.get("qualite_gnss") as? String, centre != null, arbresCalibration(db, plotId))
    }

    /** Everything the plot screen shows for [plotId], read in one go (tolerates a project prepared before 1.8.0). */
    fun etatCalibration(db: BaseSqlite, plotId: String): EtatCalibration {
        val p = db.requete("SELECT * FROM placettes WHERE plot_id = ?", listOf(plotId)).firstOrNull()
            ?: throw IllegalArgumentException("Placette inconnue : $plotId.")
        val controle = controlerCalibration(db, plotId)
        return EtatCalibration(
            applicable = controle.applicable,
            couverts = (1..4).map { (p["couvert_strate_$it"] as? Number)?.toInt() },
            coupeRecente = (p["coupe_recente"] as? String)?.takeIf { it.isNotBlank() },
            clotureeLe = (p["cloturee_le"] as? String)?.takeIf { it.isNotBlank() },
            controle = controle,
            rapport = rapportDiametres(db, plotId),
            hPotM = (p["h_pot_m"] as? Number)?.toDouble(),
            strateBornesM = (p["strate_bornes_m"] as? String)?.takeIf { it.isNotBlank() },
            perchesRelevees = (p["perches_relevees"] as? Number)?.toInt(),
            rayonPerchesM = (p["rayon_perches_m"] as? Number)?.toDouble(),
            seuilPerchesCm = (p["seuil_perches_cm"] as? Number)?.toDouble(),
        )
    }

    /** Video minus tape diameters of [plotId] (the report asked by the brief, section 3.5). */
    fun rapportDiametres(db: BaseSqlite, plotId: String): RapportDiametres {
        val video = db.requete("SELECT uuid, dbh_cm FROM detections WHERE plot_id = ?", listOf(plotId))
            .mapNotNull { r -> (r["uuid"] as? String)?.let { it to (r["dbh_cm"] as? Number)?.toDouble() } }.toMap()
        return Calibration.rapportDiametres(arbresCalibration(db, plotId), video)
    }

    /**
     * Why the package of [plotId] must not be sent, null when it may ([Calibration.refusEnvoi]): a `calibration_lidar`
     * plot not closed. Tolerates a project prepared before 1.8.0 (never refused). Unknown plot: null (nothing to say).
     */
    fun refusEnvoi(db: BaseSqlite, plotId: String): String? {
        val colonnes = db.requete("PRAGMA table_info(placettes)").map { it["name"] }
        if ("objet" !in colonnes) return null
        val p = db.requete("SELECT * FROM placettes WHERE plot_id = ?", listOf(plotId)).firstOrNull() ?: return null
        return Calibration.refusEnvoi(plotId, p["objet"] as? String, p["cloturee_le"] as? String)
    }

    /**
     * Closes a `calibration_lidar` plot: [controlerCalibration] must find nothing missing, then `cloturee_le`
     * is stamped. Otherwise IllegalStateException whose message lists what is missing (one line each) and
     * nothing is written. IllegalArgumentException for a plot that is not a calibration plot.
     */
    fun clorePlacette(db: BaseSqlite, plotId: String, date: String = maintenant()): ControleCalibration {
        val controle = controlerCalibration(db, plotId)
        require(controle.applicable) { "La placette $plotId n'est pas une placette de calibration du LiDAR." }
        check(controle.complet) { controle.manques.joinToString("\n") }
        db.transactionImmediate {
            assurerColonnes(db, "placettes", COLONNES_PLACETTES_1_8)
            db.executer("UPDATE placettes SET cloturee_le = ? WHERE plot_id = ?", listOf(date, plotId))
        }
        return controle
    }

    /** Latest row of `centres_mesures` for each plot (or for [plotId] only): highest fid. */
    fun dernierCentreParPlacette(db: BaseSqlite, plotId: String? = null): List<Map<String, Any?>> =
        lirePoints(db, "centres_mesures", plotId)
            .groupBy { it["plot_id"]?.toString() }
            .mapNotNull { (_, lignes) -> lignes.maxByOrNull { (it["fid"] as Number).toLong() } }

    /** Insert or update detections keyed by uuid. Returns (inserted, updated). */
    fun ecrireDetections(db: BaseSqlite, detections: List<Detection>): Pair<Int, Int> = db.transactionImmediate {
        var inseres = 0
        var maj = 0
        for (d in detections) {
            val valeurs = d.valeurs().toMutableMap()
            valeurs.putIfAbsent("date_detection", maintenant())
            valeurs[GEOMETRIE] = encoderPoint(d.x, d.y)
            val existe = db.requete("SELECT 1 AS un FROM detections WHERE uuid = ?", listOf(d.uuid)).isNotEmpty()
            if (existe) {
                db.executer("UPDATE detections SET ${valeurs.keys.joinToString(", ") { "$it = ?" }} WHERE uuid = ?", valeurs.values.toList() + d.uuid)
                maj++
            } else {
                val cols = listOf("uuid") + valeurs.keys
                db.executer("INSERT INTO detections (${cols.joinToString(", ")}) VALUES (${cols.joinToString(", ") { "?" }})", listOf(d.uuid) + valeurs.values)
                inseres++
            }
        }
        // Trees move through the detection triggers: a closed calibration plot must be closed again.
        for (plot in detections.map { it.plotId }.distinct()) rouvrir(db, plot)
        Pair(inseres, maj)
    }

    fun lirePoints(db: BaseSqlite, couche: String, plotId: String? = null): List<Map<String, Any?>> {
        require(couche.matches(Regex("[a-z_]+"))) { "Nom de couche invalide." }
        val lignes = if (plotId == null) db.requete("SELECT * FROM $couche") else db.requete("SELECT * FROM $couche WHERE plot_id = ?", listOf(plotId))
        return lignes.map { l ->
            val m = l.toMutableMap()
            (m.remove(GEOMETRIE) as? ByteArray)?.let { val (x, y) = decoderPoint(it); m["x"] = x; m["y"] = y }
            m
        }
    }

    /**
     * The one-row `projet` table (schema 1.1.0), or null when the GeoPackage
     * was prepared before it existed or the table is empty: the project list
     * then falls back on the folder name.
     */
    fun lireProjet(db: BaseSqlite): InfosProjet? {
        if (db.requete("SELECT 1 AS un FROM sqlite_master WHERE type = 'table' AND name = 'projet'").isEmpty()) return null
        val l = db.requete("SELECT * FROM projet ORDER BY fid LIMIT 1").firstOrNull() ?: return null
        fun texte(c: String) = (l[c] as? String)?.takeIf { it.isNotBlank() }
        fun reel(c: String) = (l[c] as? Number)?.toDouble()
        fun entier(c: String) = (l[c] as? Number)?.toInt()
        return InfosProjet(
            projetId = texte("projet_id") ?: return null,
            projetNom = texte("projet_nom") ?: return null,
            description = texte("description"),
            proprietaire = texte("proprietaire"),
            communes = texte("communes"),
            surfaceZoneHa = reel("surface_zone_ha"),
            surfaceCadastreHa = reel("surface_cadastre_ha"),
            nbParcelles = entier("nb_parcelles"),
            nbUg = entier("nb_ug"),
            nbPlacettesBase = entier("nb_placettes_base"),
            nbPlacettesRempl = entier("nb_placettes_rempl"),
            planGenereLe = texte("plan_genere_le"),
            prepareLe = texte("prepare_le"),
            preparePar = texte("prepare_par"),
            emprise = texte("emprise"),
        )
    }

    /**
     * The `parcelles` layer (schema 1.2.0), Lambert-93: empty when the
     * GeoPackage was prepared before it existed or holds no parcel.
     */
    fun lireParcelles(db: BaseSqlite): List<Parcelle> {
        if (db.requete("SELECT 1 AS un FROM sqlite_master WHERE type = 'table' AND name = 'parcelles'").isEmpty()) return emptyList()
        return db.requete("SELECT * FROM parcelles ORDER BY fid").mapNotNull { l ->
            val g = l[GEOMETRIE] as? ByteArray ?: return@mapNotNull null
            Parcelle(
                idu = l["idu"]?.toString() ?: return@mapNotNull null,
                commune = l["commune"] as? String,
                section = l["section"] as? String,
                numero = l["numero"] as? String,
                contenanceM2 = (l["contenance_m2"] as? Number)?.toDouble(),
                polygones = decoderPolygones(g),
            )
        }
    }

    /**
     * The `ugf` layer (forest management units), Lambert-93: empty when the
     * GeoPackage was prepared before it existed or holds no unit.
     */
    fun lireUgf(db: BaseSqlite): List<Ugf> {
        if (db.requete("SELECT 1 AS un FROM sqlite_master WHERE type = 'table' AND name = 'ugf'").isEmpty()) return emptyList()
        return db.requete("SELECT * FROM ugf ORDER BY fid").mapNotNull { l ->
            val g = l[GEOMETRIE] as? ByteArray ?: return@mapNotNull null
            Ugf(
                ugId = l["ug_id"]?.toString() ?: return@mapNotNull null,
                libelle = l["libelle"] as? String,
                foret = l["foret"] as? String,
                parcelleOnf = l["parcelle_onf"] as? String,
                surfaceM2 = (l["surface_m2"] as? Number)?.toDouble(),
                polygones = decoderPolygones(g),
            )
        }
    }

    fun mettreAJourEtat(db: BaseSqlite, plotId: String, etat: String) {
        require(etat in setOf("a_faire", "provisoire", "envoye", "definitif"))
        db.transactionImmediate { db.executer("UPDATE placettes SET etat_traitement = ? WHERE plot_id = ?", listOf(etat, plotId)) }
    }
}

/** Cadastral parcel of the `parcelles` layer: polygons → rings → points, Lambert-93. */
data class Parcelle(
    val idu: String, val commune: String?, val section: String?, val numero: String?, val contenanceM2: Double?,
    val polygones: List<List<List<Pair<Double, Double>>>>,
)

/** Forest management unit of the `ugf` layer: ONF parcel number, polygons in Lambert-93. */
data class Ugf(
    val ugId: String, val libelle: String?, val foret: String?, val parcelleOnf: String?, val surfaceM2: Double?,
    val polygones: List<List<List<Pair<Double, Double>>>>,
)

/** Row of the `projet` table: the nemetonshiny project the plan comes from. */
data class InfosProjet(
    val projetId: String, val projetNom: String, val description: String?, val proprietaire: String?,
    val communes: String?, val surfaceZoneHa: Double?, val surfaceCadastreHa: Double?, val nbParcelles: Int?,
    val nbUg: Int?, val nbPlacettesBase: Int?, val nbPlacettesRempl: Int?, val planGenereLe: String?,
    val prepareLe: String?, val preparePar: String?, val emprise: String?,
)

data class Detection(
    val uuid: String, val plotId: String, val x: Double, val y: Double, val numProvisoire: String,
    val azimut: Double, val distanceM: Double, val dbhCm: Double, val hM: Double?, val hSource: String,
    val houppierId: Int?, val etatDetection: String, val methode: String, val score: Double?,
) {
    fun valeurs(): Map<String, Any?> = linkedMapOf(
        "plot_id" to plotId, "num_provisoire" to numProvisoire, "azimut" to azimut, "distance_m" to distanceM,
        "dbh_cm" to dbhCm, "h_m" to hM, "h_source" to hSource, "houppier_id" to houppierId,
        "etat_detection" to etatDetection, "methode" to methode, "score" to score,
    )
}
