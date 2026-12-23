package groma.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

/**
 * Minimal TIFF writer for the rasters carried by the package (mission 039): little-endian, one band,
 * strips of about 8 kB, DEFLATE without predictor, north-up, EPSG:2154. No GDAL on the phone.
 */
internal object EcritureTiff {
    private const val OCTETS_PAR_BANDE = 8192

    private class Entree(val tag: Int, val type: Int, val count: Int, val valeur: ByteArray)

    /** [donnees]: the rows of the raster, little-endian, [bits] per sample ([format]: 3 = real, 1 = unsigned). */
    fun ecrire(largeur: Int, hauteur: Int, bits: Int, format: Int, x0: Double, y0: Double, res: Double, nodata: String, donnees: ByteArray): ByteArray {
        val ligne = largeur * bits / 8
        require(donnees.size == ligne * hauteur) { "Taille de raster incohérente." }
        val lignesParBande = (OCTETS_PAR_BANDE / ligne).coerceIn(1, hauteur)
        val sortie = ByteArrayOutputStream()
        sortie.write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0, 0, 0, 0, 0))
        val debuts = ArrayList<Int>(); val comptes = ArrayList<Int>()
        var l = 0
        while (l < hauteur) {
            val n = minOf(lignesParBande, hauteur - l)
            val d = Deflater(6)
            d.setInput(donnees, l * ligne, n * ligne); d.finish()
            val bloc = ByteArrayOutputStream(); val tampon = ByteArray(16384)
            while (!d.finished()) bloc.write(tampon, 0, d.deflate(tampon))
            d.end()
            debuts += sortie.size(); comptes += bloc.size(); bloc.writeTo(sortie)
            l += n
        }
        fun shorts(vararg v: Int) = ByteBuffer.allocate(2 * v.size).order(ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach { b.putShort(it.toShort()) } }.array()
        fun longs(v: List<Int>) = ByteBuffer.allocate(4 * v.size).order(ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach { b.putInt(it) } }.array()
        fun doubles(vararg v: Double) = ByteBuffer.allocate(8 * v.size).order(ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach { b.putDouble(it) } }.array()
        // GeoKeyDirectory: version 1.1.0, 3 keys: model type projected, raster type pixel-is-area, projected CRS 2154.
        val cles = shorts(1, 1, 0, 3, 1024, 0, 1, 1, 1025, 0, 1, 1, 3072, 0, 1, 2154)
        val entrees = listOf(
            Entree(256, 4, 1, longs(listOf(largeur))), Entree(257, 4, 1, longs(listOf(hauteur))),
            Entree(258, 3, 1, shorts(bits)), Entree(259, 3, 1, shorts(8)), Entree(262, 3, 1, shorts(1)),
            Entree(273, 4, debuts.size, longs(debuts)), Entree(277, 3, 1, shorts(1)), Entree(278, 4, 1, longs(listOf(lignesParBande))),
            Entree(279, 4, comptes.size, longs(comptes)), Entree(284, 3, 1, shorts(1)), Entree(339, 3, 1, shorts(format)),
            Entree(33550, 12, 3, doubles(res, res, 0.0)), Entree(33922, 12, 6, doubles(0.0, 0.0, 0.0, x0, y0, 0.0)),
            Entree(34735, 3, cles.size / 2, cles),
            Entree(42113, 2, nodata.length + 1, nodata.toByteArray(Charsets.US_ASCII) + 0),
        )
        // Values larger than 4 bytes go after the strips, word-aligned; then the directory.
        val decalages = HashMap<Int, Int>()
        for (e in entrees) if (e.valeur.size > 4) {
            if (sortie.size() % 2 == 1) sortie.write(0)
            decalages[e.tag] = sortie.size(); sortie.write(e.valeur)
        }
        if (sortie.size() % 2 == 1) sortie.write(0)
        val ifd = sortie.size()
        val dir = ByteBuffer.allocate(2 + 12 * entrees.size + 4).order(ByteOrder.LITTLE_ENDIAN)
        dir.putShort(entrees.size.toShort())
        for (e in entrees) {
            dir.putShort(e.tag.toShort()).putShort(e.type.toShort()).putInt(e.count)
            if (e.valeur.size > 4) dir.putInt(decalages.getValue(e.tag)) else dir.put(e.valeur).put(ByteArray(4 - e.valeur.size))
        }
        dir.putInt(0)
        sortie.write(dir.array())
        val o = sortie.toByteArray()
        ByteBuffer.wrap(o).order(ByteOrder.LITTLE_ENDIAN).putInt(4, ifd)
        return o
    }
}
