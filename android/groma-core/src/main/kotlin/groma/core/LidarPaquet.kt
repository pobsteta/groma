package groma.core

import java.io.File
import java.io.RandomAccessFile
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** What the package carries under `lidar/` ([fichiers]: path in the package -> bytes) and the `lidar` object of the manifest. */
data class ResultatLidar(val fichiers: Map<String, ByteArray>, val manifeste: Map<String, Any?>)

/**
 * Mission 039: the LiDAR the server needs to ground the plot, clipped in a square of 100 m
 * ([DEMI_COTE_M] each side of the surveyed centre) so a plot moved by the survey keeps its DTM and crowns.
 * MNT from the 1 km tiles (`rasters/mnt_KKKK_KKKK.tif`, clipped and assembled, no seam), else the plot raster
 * if it covers the surveyed centre +- radius; CVAT relief clipped from `rasters/cvat.tif`; crowns by their top.
 * Never throws: on failure the files are missing and `remarque` says why.
 */
object LidarPaquet {
    const val DEMI_COTE_M = 50.0
    private const val RES_MNT = 0.5
    private const val NODATA_MNT = -9999f

    fun decouper(dossierProjet: File, db: BaseSqlite, plotId: String, centreX: Double, centreY: Double, rayonM: Double): ResultatLidar {
        val fichiers = LinkedHashMap<String, ByteArray>()
        val manifeste = LinkedHashMap<String, Any?>()
        val remarques = ArrayList<String>()
        var source: String? = null
        try {
            val rasters = File(dossierProjet, "rasters")
            // --- MNT ---
            var mnt = try { mntDesDalles(rasters, centreX, centreY, rayonM, remarques) } catch (e: Exception) {
                remarques += "MNT des dalles illisible : ${e.message ?: e.javaClass.simpleName}"; null
            }
            if (mnt != null) {
                fichiers["lidar/mnt.tif"] = GeoTiff.ecrire(mnt); source = "dalles"
            } else {
                val brut = rasterDePlacette(rasters, "${plotId}_mnt.tif", centreX, centreY, rayonM)
                if (brut != null) { fichiers["lidar/mnt.tif"] = brut; source = "placette" }
                else remarques += "Ni dalle MNT ni raster de placette ne couvrent le centre relevé : sol reconstruit."
            }
            if (fichiers.containsKey("lidar/mnt.tif")) manifeste["mnt"] = "lidar/mnt.tif"
            rasterDePlacette(rasters, "${plotId}_mnh.tif", centreX, centreY, rayonM)?.let {
                fichiers["lidar/mnh.tif"] = it; manifeste["mnh"] = "lidar/mnh.tif"
            }
            // --- CVAT relief ---
            try {
                cvat(File(rasters, "cvat.tif"), centreX, centreY)?.let {
                    fichiers["lidar/cvat.tif"] = GeoTiff.ecrireOctets(it); manifeste["cvat"] = "lidar/cvat.tif"
                }
            } catch (e: Exception) { remarques += "Relief CVAT illisible : ${e.message ?: e.javaClass.simpleName}" }
            // --- crowns ---
            try {
                houppiers(db, plotId, Emprise.autour(Pair(centreX, centreY), DEMI_COTE_M), remarques)?.let {
                    fichiers["lidar/houppiers.geojson"] = it; manifeste["houppiers"] = "lidar/houppiers.geojson"
                }
            } catch (e: Exception) { remarques += "Houppiers illisibles : ${e.message ?: e.javaClass.simpleName}" }
        } catch (e: Exception) {
            fichiers.clear(); manifeste.clear(); source = null
            remarques += "Découpe du LiDAR impossible : ${e.message ?: e.javaClass.simpleName}"
        }
        manifeste["decoupe"] = mapOf("x" to centreX, "y" to centreY, "demi_cote_m" to DEMI_COTE_M, "source_mnt" to source)
        if (remarques.isNotEmpty()) manifeste["remarque"] = remarques.joinToString("; ")
        return ResultatLidar(fichiers, manifeste)
    }

    // ---- MNT -----------------------------------------------------------------------------------

    /** Square of [DEMI_COTE_M] around the centre on the 0.5 m grid of the tiles, assembled; null without any valid pixel in the plot. */
    private fun mntDesDalles(rasters: File, cx: Double, cy: Double, rayon: Double, remarques: MutableList<String>): Grille? {
        val n = (2 * DEMI_COTE_M / RES_MNT).roundToInt()
        val x0 = Math.rint(cx / RES_MNT) * RES_MNT - DEMI_COTE_M
        val y0 = Math.rint(cy / RES_MNT) * RES_MNT + DEMI_COTE_M
        val carre = Emprise(x0, y0 - 2 * DEMI_COTE_M, x0 + 2 * DEMI_COTE_M, y0)
        val valeurs = FloatArray(n * n) { Float.NaN }
        for (kx in floor(carre.xmin / 1000.0).toInt()..floor((carre.xmax - 1e-6) / 1000.0).toInt())
            for (ky in floor(carre.ymin / 1000.0).toInt()..floor((carre.ymax - 1e-6) / 1000.0).toInt()) {
                val f = File(rasters, "mnt_%04d_%04d.tif".format(kx, ky))
                if (!f.isFile) continue
                val g = try { GeoTiffReel.fenetre(f, carre) } catch (e: Exception) {
                    remarques += "Dalle ${f.name} illisible : ${e.message ?: e.javaClass.simpleName}"; null
                } ?: continue
                if (abs(g.res - RES_MNT) > 1e-9) { remarques += "Dalle ${f.name} : résolution ${g.res} m au lieu de 0,5 m."; continue }
                val c0 = ((g.x0 - x0) / RES_MNT).roundToInt(); val l0 = ((y0 - g.y0) / RES_MNT).roundToInt()
                for (l in 0 until g.hauteur) for (c in 0 until g.largeur) {
                    val lo = l0 + l; val co = c0 + c
                    if (lo in 0 until n && co in 0 until n) { val v = g.valeurs[l * g.largeur + c]; if (!v.isNaN()) valeurs[lo * n + co] = v }
                }
            }
        val grille = Grille(n, n, x0, y0, RES_MNT, valeurs)
        var total = 0; var valides = 0
        for (l in 0 until n) for (c in 0 until n) {
            val dx = x0 + (c + 0.5) * RES_MNT - cx; val dy = y0 - (l + 0.5) * RES_MNT - cy
            if (dx * dx + dy * dy <= rayon * rayon) { total++; if (!valeurs[l * n + c].isNaN()) valides++ }
        }
        if (valides == 0) return null
        if (valides < total) remarques += "MNT partiel : %.0f %% de la placette".format(java.util.Locale.ROOT, 100.0 * valides / total)
        return grille
    }

    /** Bytes of `rasters/[nom]` when it covers the centre +- [rayon], as they are; null otherwise (or unreadable). */
    private fun rasterDePlacette(rasters: File, nom: String, cx: Double, cy: Double, rayon: Double): ByteArray? {
        val f = File(rasters, nom)
        if (!f.isFile) return null
        return try {
            val octets = f.readBytes()
            val g = GeoTiff.lire(octets)
            val couvre = g.x0 <= cx - rayon && g.x0 + g.largeur * g.res >= cx + rayon &&
                g.y0 >= cy + rayon && g.y0 - g.hauteur * g.res <= cy - rayon
            octets.takeIf { couvre }
        } catch (e: Exception) { null }
    }

    // ---- CVAT ----------------------------------------------------------------------------------

    /** 100 m square around the centre on the pixel grid of `cvat.tif`; null without the raster or outside it. */
    private fun cvat(f: File, cx: Double, cy: Double): GrilleOctets? {
        if (!f.isFile) return null
        // The grid origin is not known before reading: a first tiny window gives it.
        val sonde = GeoTiffOctets.fenetre(f, Emprise(cx - 1.0, cy - 1.0, cx + 1.0, cy + 1.0)) ?: return null
        val res = sonde.res
        val xmin = sonde.x0 + Math.rint((cx - DEMI_COTE_M - sonde.x0) / res) * res
        val ymax = sonde.y0 - Math.rint((sonde.y0 - (cy + DEMI_COTE_M)) / res) * res
        val cote = 2 * DEMI_COTE_M
        val e = 1e-6
        return GeoTiffOctets.fenetre(f, Emprise(xmin + e, ymax - cote + e, xmin + cote - e, ymax - e))
    }

    // ---- crowns --------------------------------------------------------------------------------

    /** GeoJSON of the crowns whose top (1.7.0) or ring (1.6.0, this plot only) falls in [carre]; null when none. */
    private fun houppiers(db: BaseSqlite, plotId: String, carre: Emprise, remarques: MutableList<String>): ByteArray? {
        val colonnes = db.requete("PRAGMA table_info(houppiers)").mapNotNull { it["name"] as? String }.toSet()
        val avecSommet = "x_sommet" in colonnes && "y_sommet" in colonnes
        val lignes = if (avecSommet) db.requete(
            "SELECT houppier_id, h_max, surface_m2, x_sommet, y_sommet, geom FROM houppiers WHERE x_sommet BETWEEN ? AND ? AND y_sommet BETWEEN ? AND ?",
            listOf(carre.xmin, carre.xmax, carre.ymin, carre.ymax),
        ) else db.requete("SELECT houppier_id, h_max, surface_m2, geom FROM houppiers WHERE plot_id = ?", listOf(plotId))
        class Retenu(val id: Int, val h: Double?, val surface: Double?, val sommet: Pair<Double, Double>?, val anneau: List<Pair<Double, Double>>)
        val retenus = lignes.mapNotNull { l ->
            // A malformed ring drops that crown only, never the whole layer.
            runCatching {
                val xs = (l["x_sommet"] as? Number)?.toDouble(); val ys = (l["y_sommet"] as? Number)?.toDouble()
                val anneau = GeoPackage.decoderAnneau(l["geom"] as ByteArray)
                Retenu((l["houppier_id"] as Number).toInt(), (l["h_max"] as? Number)?.toDouble(), (l["surface_m2"] as? Number)?.toDouble(),
                    if (xs != null && ys != null) Pair(xs, ys) else null, anneau)
            }.getOrNull()?.takeIf { avecSommet || Houppier(it.id, it.anneau, it.h).touche(carre) }
        }
        if (retenus.isEmpty()) {
            if (!avecSommet) remarques += "Aucun houppier de la placette dans le carré de 100 m autour du centre relevé."
            return null
        }
        if (retenus.map { it.id }.toSet().size != retenus.size) remarques += "Identifiants de houppiers en double dans la sélection."
        fun nb(v: Double?) = if (v == null || v.isNaN() || v.isInfinite()) "null" else BigDecimal(v.toString()).toPlainString()
        val sb = StringBuilder("""{"type":"FeatureCollection","crs":{"type":"name","properties":{"name":"urn:ogc:def:crs:EPSG::2154"}},"features":[""")
        retenus.forEachIndexed { i, h ->
            if (i > 0) sb.append(',')
            sb.append("""{"type":"Feature","properties":{"houppier_id":${h.id},"h_max":${nb(h.h)},"surface_m2":${nb(h.surface)}""")
            h.sommet?.let { sb.append(""","x_sommet":${nb(it.first)},"y_sommet":${nb(it.second)}""") }
            sb.append("""},"geometry":{"type":"Polygon","coordinates":[[""")
            sb.append(h.anneau.joinToString(",") { "[${nb(it.first)},${nb(it.second)}]" })
            sb.append("]]}}")
        }
        sb.append("]}")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}

/**
 * Window of a one-band Float32 GeoTIFF (a 1 km DTM tile): only the strips that meet the window are read and
 * inflated. Strips, none or DEFLATE compression without predictor, north-up, nodata read as NaN.
 */
internal object GeoTiffReel {
    /** Part of the raster inside [e] (clipped to the raster), or null when they do not meet. */
    fun fenetre(fichier: File, e: Emprise): Grille? = RandomAccessFile(fichier, "r").use { f ->
        val entete = ByteArray(8).also { f.seek(0); f.readFully(it) }
        val ordre = when (String(entete, 0, 2, Charsets.US_ASCII)) {
            "II" -> ByteOrder.LITTLE_ENDIAN
            "MM" -> ByteOrder.BIG_ENDIAN
            else -> throw IllegalArgumentException("Pas un fichier TIFF.")
        }
        val eb = ByteBuffer.wrap(entete).order(ordre)
        require(eb.getShort(2).toInt() == 42) { "BigTIFF non pris en charge." }
        fun lire(pos: Long, n: Int): ByteBuffer = ByteBuffer.wrap(ByteArray(n).also { f.seek(pos); f.readFully(it) }).order(ordre)
        val ifd = eb.getInt(4).toLong() and 0xFFFFFFFFL
        val n = lire(ifd, 2).getShort(0).toInt() and 0xFFFF
        val entrees = lire(ifd + 2, 12 * n)
        val entiers = HashMap<Int, LongArray>(); val reels = HashMap<Int, DoubleArray>()
        var nodata: Double? = null
        for (k in 0 until n) {
            val e0 = 12 * k
            val tag = entrees.getShort(e0).toInt() and 0xFFFF
            val type = entrees.getShort(e0 + 2).toInt()
            val count = entrees.getInt(e0 + 4)
            val taille = mapOf(1 to 1, 2 to 1, 3 to 2, 4 to 4, 12 to 8)[type] ?: continue
            val valeurs = if (taille * count <= 4) ByteBuffer.wrap(ByteArray(4).also { entrees.get(e0 + 8, it) }).order(ordre)
            else lire(entrees.getInt(e0 + 8).toLong() and 0xFFFFFFFFL, taille * count)
            when (type) {
                3 -> entiers[tag] = LongArray(count) { (valeurs.getShort(2 * it).toInt() and 0xFFFF).toLong() }
                4 -> entiers[tag] = LongArray(count) { valeurs.getInt(4 * it).toLong() and 0xFFFFFFFFL }
                12 -> reels[tag] = DoubleArray(count) { valeurs.getDouble(8 * it) }
                2 -> if (tag == 42113) nodata = String(ByteArray(count) { valeurs.get(it) }, Charsets.US_ASCII).trim('\u0000', ' ').toDoubleOrNull()
            }
        }
        val largeur = entiers.getValue(256)[0].toInt()
        val hauteur = entiers.getValue(257)[0].toInt()
        require(entiers[322] == null) { "Raster tuilé non pris en charge (écrire en bandes)." }
        require(entiers[258]?.get(0) == 32L && entiers[339]?.get(0) == 3L) { "Seul le Float32 est pris en charge." }
        require((entiers[277]?.get(0) ?: 1L) == 1L) { "Une seule bande attendue." }
        require((entiers[317]?.get(0) ?: 1L) == 1L) { "Prédicteur non pris en charge." }
        val compression = entiers[259]?.get(0) ?: 1L
        val debuts = entiers.getValue(273); val comptes = entiers.getValue(279)
        val lignesParBande = minOf(entiers[278]?.get(0) ?: hauteur.toLong(), hauteur.toLong()).toInt().coerceAtLeast(1)
        val echelle = reels.getValue(33550); val point = reels.getValue(33922)
        require(abs(echelle[0] - echelle[1]) < 1e-9) { "Pixels carrés attendus." }
        val res = echelle[0]
        val xr = point[3] - point[0] * res; val yr = point[4] + point[1] * res
        val c0 = floor((e.xmin - xr) / res).toInt().coerceAtLeast(0)
        val c1 = ceil((e.xmax - xr) / res).toInt().coerceAtMost(largeur)
        val l0 = floor((yr - e.ymax) / res).toInt().coerceAtLeast(0)
        val l1 = ceil((yr - e.ymin) / res).toInt().coerceAtMost(hauteur)
        if (c1 <= c0 || l1 <= l0) return@use null
        val lw = c1 - c0
        val sortie = FloatArray(lw * (l1 - l0))
        for (b in (l0 / lignesParBande)..((l1 - 1) / lignesParBande)) {
            val premiere = b * lignesParBande
            val nb = minOf(lignesParBande, hauteur - premiere)
            val bloc = ByteArray(comptes[b].toInt()).also { f.seek(debuts[b]); f.readFully(it) }
            val brut = when (compression) {
                1L -> bloc
                8L, 32946L -> GeoTiff.inflate(bloc)
                else -> throw IllegalArgumentException("Compression $compression non prise en charge.")
            }
            require(brut.size >= nb * largeur * 4) { "Bande de raster tronquée." }
            val bb = ByteBuffer.wrap(brut).order(ordre)
            for (l in maxOf(l0, premiere) until minOf(l1, premiere + nb)) {
                val d = ((l - premiere) * largeur + c0) * 4
                for (c in 0 until lw) {
                    val v = bb.getFloat(d + 4 * c)
                    sortie[(l - l0) * lw + c] = if (nodata != null && v.toDouble() == nodata) Float.NaN else v
                }
            }
        }
        Grille(lw, l1 - l0, xr + c0 * res, yr - l0 * res, res, sortie)
    }
}
