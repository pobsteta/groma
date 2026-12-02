package groma.core

/**
 * Attributes of a plot entered in Groma (schema 1.8.0, mission 136): cover of the four strata in tenths,
 * recent cut, strata bounds, poles sub-plot, object. Same domains as `inventaire_video.schema.json`.
 */
object SaisiePlacette {
    val COUVERTS = (1..4).map { "couvert_strate_$it" }
    val CHAMPS = listOf("objet") + COUVERTS + listOf("strate_bornes_m", "perches_relevees", "rayon_perches_m", "seuil_perches_cm", "coupe_recente")
    val OBJETS = listOf("inventaire", "calibration_lidar")

    private val ENTIER = Regex("^[0-9]+$")

    private fun reel(v: String) = v.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

    /** Bounds typed as « a;b;c » (metres, strictly increasing), null when not three such numbers. */
    fun bornes(v: String): List<Double>? =
        v.split(';').map { reel(it.trim()) ?: return null }.takeIf { it.size == 3 && it[0] > 0 && it[0] < it[1] && it[1] < it[2] }

    /** Null when [valeur] is valid for [champ] (blank = empty = valid), else a French message. */
    fun controler(champ: String, valeur: String?): String? {
        val v = valeur?.trim().orEmpty()
        return when (champ) {
            in COUVERTS -> if (v.isEmpty() || (ENTIER.matches(v) && v.toIntOrNull()?.let { it in 0..10 } == true)) null else "Couvert invalide : « $v » (un entier de 0 à 10, en dixièmes)."
            "coupe_recente" -> if (v.isEmpty() || v in Calibration.COUPES) null else "Coupe récente inconnue : « $v » (${Calibration.COUPES.joinToString(", ")})."
            "objet" -> if (v.isEmpty() || v in OBJETS) null else "Objet inconnu : « $v » (${OBJETS.joinToString(", ")})."
            "perches_relevees" -> if (v.isEmpty() || v == "0" || v == "1") null else "Perches relevées : 0 ou 1."
            "rayon_perches_m" -> if (v.isEmpty() || (reel(v)?.let { it > 0 && it <= 50 } == true)) null else "Rayon des perches invalide : « $v » (un nombre de mètres, de 0 à 50)."
            "seuil_perches_cm" -> if (v.isEmpty() || (reel(v)?.let { it > 0 && it <= 100 } == true)) null else "Seuil des perches invalide : « $v » (un nombre de cm, de 0 à 100)."
            "strate_bornes_m" -> if (v.isEmpty() || bornes(v) != null) null else "Bornes des strates invalides : « $v » (trois mètres croissants, « a;b;c »)."
            else -> "Champ de placette non saisissable dans Groma : « $champ »."
        }
    }

    /** Value to store for a field already checked by [controler]; blank = NULL (an empty cover is not 0). */
    fun valeur(champ: String, brut: String?): Any? {
        val v = brut?.trim().orEmpty()
        if (v.isEmpty()) return if (champ == "objet") "inventaire" else null
        return when (champ) {
            in COUVERTS, "perches_relevees" -> v.toInt()
            "rayon_perches_m", "seuil_perches_cm" -> reel(v)
            "strate_bornes_m" -> bornes(v)!!.joinToString(";") { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
            else -> v
        }
    }
}
