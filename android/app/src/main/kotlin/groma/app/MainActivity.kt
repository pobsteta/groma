package groma.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import groma.app.carte.configurerOsmdroid
import groma.app.gnss.ServiceGnssRtk
import groma.app.gnss.SourcePosition
import groma.app.ui.EcranCarte
import groma.app.ui.EcranImages
import groma.app.ui.EcranPlacette
import groma.core.CleProjet
import groma.core.ArbrePlacette
import groma.core.EtatCalibration
import groma.core.ChoixPaquet
import groma.core.FilmCapture
import groma.core.CiblePlacee
import groma.core.ParametresPlacette
import groma.core.Position
import groma.app.ui.LocalPleinEcran
import groma.app.ui.EcranParametres
import groma.app.ui.EcranPlacettes
import groma.app.ui.EcranProjets
import groma.app.ui.EcranProjetsServeur
import groma.app.ui.LigneServeur
import groma.app.ui.GromaTheme
import groma.app.ui.LignePlacette
import groma.app.ui.Reglages
import groma.core.MagasinKanban
import groma.core.ReglagesKanban
import groma.core.DonneesCarte
import groma.core.choixThemeDepuis
import groma.core.ProjetsServeur
import groma.core.TriProjets
import java.io.File
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Projects (home) → plots of a project → capture; back goes up one level. */
class MainActivity : AppCompatActivity() {
    private val depot by lazy { DepotProjets(this) }
    private var projets by mutableStateOf<List<EntreeProjet>>(emptyList())
    private var chargement by mutableStateOf(false)
    // Bumped on resume so the lists show the processing state written by a capture.
    private var rafraichir by mutableIntStateOf(0)
    private var projetOuvert by mutableStateOf<Projet?>(null)
    private var plotEnAttente: String? = null
    // Mission 036 (smoke build only): the plot and the film chosen for a replay.
    private var plotRejeu: String? = null
    private var filmRejeu: Uri? = null

    private val choisirFilm = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val plot = plotRejeu.also { plotRejeu = null }
        if (uri == null || plot == null || !FilmCapture.rejeuAutorise(packageName)) return@registerForActivityResult
        filmRejeu = uri
        demanderPlacette(plot)
    }

    private val choisirRacine = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        depot.choisirRacine(uri)
        actualiser()
    }

    private val importer = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        tache { depot.importer(uri) }
    }

    // ARCore throws if the camera permission is missing: ask before opening a plot.
    private val demanderCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { accorde ->
        val plot = plotEnAttente.also { plotEnAttente = null } ?: return@registerForActivityResult
        if (accorde) ouvrirPlacette(plot)
        else { filmRejeu = null; Toast.makeText(this, R.string.camera_requise, Toast.LENGTH_LONG).show() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        ServeurLocal.demarrerUneFois(File(filesDir, "detections"), File(getExternalFilesDir(null), "projets"))
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        configurerOsmdroid(this, version)
        appliquerPleinEcran(window, Preferences.reglages(this).pleinEcran)
        setContent {
            var reglages by remember { mutableStateOf(Preferences.reglages(this)) }
            val kanban = remember { Preferences.kanban(this) }
            GromaTheme(darkTheme = reglages.theme.estSombre(isSystemInDarkTheme())) {
                CompositionLocalProvider(LocalPleinEcran provides reglages.pleinEcran) {
                    var parametres by rememberSaveable { mutableStateOf(false) }
                    var projetsServeur by rememberSaveable { mutableStateOf(false) }
                    var cle by rememberSaveable { mutableStateOf<String?>(null) }
                    var carte by rememberSaveable { mutableStateOf(false) }
                    var ciblesPlot by rememberSaveable { mutableStateOf<String?>(null) }
                    // Mission 045: images of the plot's package with the trees drawn over them.
                    // The package path is found off the main thread (EtatCibles) and kept with the plot.
                    var imagesPlot by rememberSaveable { mutableStateOf<String?>(null) }
                    var imagesPaquet by rememberSaveable { mutableStateOf<String?>(null) }
                    // Leaving the project releases the RTK receiver (for QField, and the battery).
                    LaunchedEffect(cle) { if (cle == null) ServiceGnssRtk.arreter(this@MainActivity) }
                    val ouvert = remember(cle) { cle?.let(depot::projet) }
                    SideEffect { projetOuvert = ouvert }
                    when {
                        parametres -> {
                            BackHandler { parametres = false }
                            EcranParametres(
                                reglages = reglages,
                                onChange = {
                                    reglages = it
                                    Preferences.memoriserReglages(this, it)
                                    appliquerTheme(it.theme)
                                    appliquerPleinEcran(window, it.pleinEcran)
                                },
                                onRetour = { parametres = false },
                            )
                        }
                        projetsServeur -> {
                            BackHandler { projetsServeur = false }
                            EcranProjetsServeur(
                                serveurConfigure = reglages.serveur.isNotBlank(),
                                racineChoisie = depot.racine != null,
                                charger = { withContext(Dispatchers.IO) { lignesServeur(reglages) } },
                                onTelecharger = { m -> depot.racine?.let { TelechargementProjet.planifier(this, m, it) } },
                                onAnnuler = { m -> TelechargementProjet.annuler(this, m.projetId) },
                                onInstalle = ::actualiser,
                                onParametres = { parametres = true },
                                onChoisirRacine = { choisirRacine.launch(DOSSIER_PAR_DEFAUT) },
                                onRetour = { projetsServeur = false },
                            )
                        }
                        ouvert != null && imagesPlot != null && imagesPaquet != null -> {
                            val plot = imagesPlot!!
                            BackHandler { imagesPlot = null; imagesPaquet = null }
                            EcranImages(plotId = plot, projet = ouvert, paquet = File(imagesPaquet!!), onRetour = { imagesPlot = null; imagesPaquet = null })
                        }
                        ouvert != null && ciblesPlot != null -> {
                            val plot = ciblesPlot!!
                            BackHandler { ciblesPlot = null }
                            // Mission 030: reloaded after « Relever C0 » without leaving the view (a failed reload keeps the previous state).
                            var centreVersion by remember(plot) { mutableIntStateOf(0) }
                            val etat by produceState<EtatCibles?>(null, ouvert, plot, centreVersion) {
                                value = withContext(Dispatchers.IO) {
                                    try {
                                        val p = ouvert.parametres(plot)
                                        val c = ouvert.centrePourCibles(plot)
                                        EtatCibles(p, c.mesure, ouvert.ciblesPlacees(plot, p.uniteAzimut), Pair(c.x, c.y), ouvert.arbres(plot), c.qualite, c.precisionM, c.reception, c.dateMesure, c.ecartM, c.prevu, runCatching { ouvert.etatCalibration(plot) }.getOrNull(), paquetPlacette(ouvert, plot))
                                    } catch (e: Exception) { null }
                                } ?: if (centreVersion > 0) value else null
                            }
                            etat?.let { e ->
                                EcranPlacette(
                                    plotId = plot,
                                    unite = e.parametres.uniteAzimut,
                                    rayonM = e.parametres.rayonM,
                                    declinaisonDeg = e.parametres.declinaisonDeg,
                                    convergenceDeg = e.parametres.convergenceDeg,
                                    centreMesure = e.centreMesure,
                                    centreQualite = e.centreQualite,
                                    centrePrecisionM = e.centrePrecisionM,
                                    centreReception = e.centreReception,
                                    centreDate = e.centreDate,
                                    centreEcartM = e.centreEcartM,
                                    centrePrevu = e.centrePrevu,
                                    onEnregistrerCentre = { plotId, centre ->
                                        withContext(Dispatchers.IO) { ouvert.ajouterCentre(plotId, centre).also { EnvoiTerrainWorker.apresEnregistrement(this@MainActivity, ouvert, plotId) } }
                                            .also { rafraichir++; centreVersion++; ServicePartageQfield.demarrer(this@MainActivity) }
                                    },
                                    initiales = e.cibles,
                                    centre = e.centre,
                                    arbresInitiaux = e.arbres,
                                    onEnregistrerArbre = { uuid, saisie ->
                                        withContext(Dispatchers.IO) { ouvert.modifierArbre(uuid, saisie); EnvoiTerrainWorker.apresEnregistrement(this@MainActivity, ouvert, plot); ouvert.arbres(plot) }
                                            .also { ServicePartageQfield.demarrer(this@MainActivity) }
                                    },
                                    onAjouterArbre = { az, d, saisie ->
                                        withContext(Dispatchers.IO) { ouvert.ajouterArbre(plot, az, d, saisie); EnvoiTerrainWorker.apresEnregistrement(this@MainActivity, ouvert, plot); ouvert.arbres(plot) }
                                            .also { ServicePartageQfield.demarrer(this@MainActivity) }
                                    },
                                    onSupprimerArbre = { uuid ->
                                        withContext(Dispatchers.IO) { ouvert.supprimerArbreAjoute(uuid); EnvoiTerrainWorker.apresEnregistrement(this@MainActivity, ouvert, plot); ouvert.arbres(plot) }
                                            .also { ServicePartageQfield.demarrer(this@MainActivity) }
                                    },
                                    calibrationInitiale = e.calibration,
                                    onEtatCalibration = { withContext(Dispatchers.IO) { ouvert.etatCalibration(plot) } },
                                    onModifierPlacette = { champ, valeur ->
                                        withContext(Dispatchers.IO) { ouvert.modifierPlacette(plot, mapOf(champ to valeur)); EnvoiTerrainWorker.apresEnregistrement(this@MainActivity, ouvert, plot); ouvert.etatCalibration(plot) }
                                            .also { ServicePartageQfield.demarrer(this@MainActivity) }
                                    },
                                    onClorePlacette = {
                                        withContext(Dispatchers.IO) { ouvert.clorePlacette(plot); Preferences.envoiPaquetEnAttente(this@MainActivity, ouvert.projetId, plot); EnvoiTerrainWorker.apresEnregistrement(this@MainActivity, ouvert, plot); ouvert.etatCalibration(plot) }
                                            .also { ServicePartageQfield.demarrer(this@MainActivity) }
                                    },
                                    onPlacer = { id, az, d, dbh, source ->
                                        withContext(Dispatchers.IO) { ouvert.placerCible(plot, id, az, d, dbh, source).also { EnvoiTerrainWorker.apresEnregistrement(this@MainActivity, ouvert, plot) } }
                                            .also { rafraichir++; ServicePartageQfield.demarrer(this@MainActivity) }
                                    },
                                    onFilmer = { demanderPlacette(plot) },
                                    imagesDisponibles = e.paquet != null,
                                    onVoirImages = { e.paquet?.let { imagesPlot = plot; imagesPaquet = it.path } },
                                    onRejouer = if (FilmCapture.rejeuAutorise(packageName)) ({ plotRejeu = plot; choisirFilm.launch(arrayOf("video/mp4", "application/octet-stream")) }) else null,
                                    onRetour = { ciblesPlot = null },
                                    dossierProjet = ouvert.dossier,
                                    onNettoyerPhotos = { chemins -> lifecycleScope.launch(Dispatchers.IO) { runCatching { ouvert.supprimerPhotos(chemins) } } },
                                )
                            }
                        }
                        ouvert != null && carte -> {
                            BackHandler { carte = false }
                            val titre = projets.firstOrNull { it.cle == cle }?.titre ?: ouvert.dossier.name
                            // Reloaded on resume, so a plot filmed from the map changes colour.
                            val donnees by produceState<DonneesCarte?>(null, ouvert, rafraichir) {
                                value = withContext(Dispatchers.IO) {
                                    try { ouvert.donneesCarte() } catch (e: Exception) { null }
                                }
                            }
                            EcranCarte(
                                titre = titre,
                                donnees = donnees,
                                dossierProjet = ouvert.dossier,
                                onRetour = { carte = false },
                                onOuvrirPlacette = ::demanderPlacette,
                                onOuvrirCibles = { ciblesPlot = it },
                                onEnregistrerCentre = { plotId, centre ->
                                    withContext(Dispatchers.IO) { ouvert.ajouterCentre(plotId, centre).also { EnvoiTerrainWorker.apresEnregistrement(this@MainActivity, ouvert, plotId) } }.also { rafraichir++; ServicePartageQfield.demarrer(this@MainActivity) }
                                },
                            )
                        }
                        ouvert != null -> {
                            BackHandler { cle = null }
                            // The list may still be loading (activity recreated after a capture): follow it.
                            val titre = projets.firstOrNull { it.cle == cle }?.titre ?: ouvert.dossier.name
                            val placettes = remember(ouvert, rafraichir) { lignes(ouvert) }
                            // Plots still "to send" (list opened, or server set up since): planned again.
                            LaunchedEffect(ouvert, rafraichir, reglages.serveur) {
                                withContext(Dispatchers.IO) { try { EnvoiTerrainWorker.planifierEnAttente(this@MainActivity, ouvert) } catch (e: Exception) {} }
                            }
                            // Mission 022: the "Terrain envoyé" state is re-read when an upload finishes (unique work "terrain/<cle>", read only).
                            val ids = placettes.map { it.plotId }
                            LaunchedEffect(ouvert, ids) {
                                val wm = androidx.work.WorkManager.getInstance(this@MainActivity)
                                val flux = ids.map { wm.getWorkInfosForUniqueWorkFlow("terrain/" + groma.core.CleProjet.chemin(ouvert.projetId, it)) }
                                if (flux.isNotEmpty()) {
                                    kotlinx.coroutines.flow.combine(flux) { listes -> listes.sumOf { l -> l.count { w -> w.state == androidx.work.WorkInfo.State.SUCCEEDED } } }
                                        .distinctUntilChanged().drop(1).collect { rafraichir++ }
                                }
                            }
                            EcranPlacettes(
                                titre = titre,
                                placettes = placettes,
                                version = version,
                                onRetour = { cle = null },
                                onPlacette = ::demanderPlacette,
                                onCibles = { ciblesPlot = it },
                                onCarte = { carte = true },
                                onParametres = { parametres = true },
                            )
                        }
                        else -> EcranProjets(
                            projets = projets,
                            racineChoisie = depot.racine != null,
                            chargement = chargement,
                            version = version,
                            onOuvrir = { e -> depot.dernierOuvert = e.cle; cle = e.cle; carte = false },
                            onActualiser = ::actualiser,
                            onChoisirRacine = { choisirRacine.launch(DOSSIER_PAR_DEFAUT) },
                            onImporter = { importer.launch(null) },
                            onProjetsServeur = { projetsServeur = true },
                            serveurConfigure = reglages.serveur.isNotBlank(),
                            onMettreAJour = { e -> tache { message(depot.mettreAJour(e), R.string.projet_mis_a_jour) } },
                            onRetirer = { e -> tache { message(depot.retirer(e), null) } },
                            onOuvrirQfield = ::ouvrirQfield,
                            onParametres = { parametres = true },
                            kanban = kanban,
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        rafraichir++
        actualiser()
    }

    /** Copies the new folders and reloads the cards, off the main thread. */
    private fun actualiser() = tache {}

    /** Runs [bloc] off the main thread, then reloads the list; errors are shown, not thrown. */
    private fun tache(bloc: () -> Unit) {
        if (chargement) return
        chargement = true
        lifecycleScope.launch {
            val erreurs = mutableListOf<String>()
            val liste = withContext(Dispatchers.IO) {
                try { bloc() } catch (e: Exception) { erreurs += e.message ?: e.toString() }
                depot.actualiser(erreurs)
            }
            projets = trier(liste)
            chargement = false
            if (erreurs.isNotEmpty()) Toast.makeText(this@MainActivity, erreurs.joinToString("\n"), Toast.LENGTH_LONG).show()
        }
    }

    private fun lignesServeur(r: Reglages): List<LigneServeur> {
        val presents = depot.cles()
        return ProjetsDuServeur.lister(r.serveur, r.jeton.ifBlank { null }).map { m ->
            LigneServeur(m, ProjetsServeur.etat(m, m.projetId in presents, ProjetsDuServeur.versionInstallee(this, m.projetId)))
        }
    }

    /**
     * Hands the QField project to QField as a zip (ACTION_VIEW, then ACTION_SEND):
     * QField imports it into "Imported Projects", plugin included, and opens
     * it. Each import is a new folder there, without what was entered in the
     * previous one: the same version is reopened from QField (resending stays
     * possible if QField's copy was deleted), a new version is sent with a
     * warning. Falls back to the folder to import by hand.
     */
    private fun ouvrirQfield(e: EntreeProjet) {
        lifecycleScope.launch {
            val empreinte = try {
                withContext(Dispatchers.IO) { depot.empreinteQfield(e) }
            } catch (ex: Exception) {
                Toast.makeText(this@MainActivity, ex.message ?: ex.toString(), Toast.LENGTH_LONG).show(); return@launch
            }
            val precedent = depot.envoiQfield(e.cle) ?: return@launch envoyerQfield(e, empreinte)
            val qfield = packageManager.getLaunchIntentForPackage(QFIELD)
            val ouvrir = { startActivity(qfield) }
            val envoyer = { lifecycleScope.launch { envoyerQfield(e, empreinte) } }
            val d = AlertDialog.Builder(this@MainActivity).setNegativeButton(R.string.annuler, null)
            if (precedent == empreinte) {
                d.setTitle(R.string.qfield_deja_titre).setMessage(getString(R.string.qfield_deja_texte, e.cle))
                if (qfield != null) d.setPositiveButton(R.string.qfield_ouvrir_app) { _, _ -> ouvrir() }
                d.setNeutralButton(R.string.qfield_renvoyer) { _, _ -> envoyer() }
            } else {
                d.setTitle(R.string.qfield_nouvelle_version_titre).setMessage(getString(R.string.qfield_nouvelle_version_texte, e.cle))
                d.setPositiveButton(R.string.qfield_envoyer_version) { _, _ -> envoyer() }
                if (qfield != null) d.setNeutralButton(R.string.qfield_ouvrir_app) { _, _ -> ouvrir() }
            }
            d.show()
        }
    }

    private suspend fun envoyerQfield(e: EntreeProjet, empreinte: String) {
        Toast.makeText(this, R.string.qfield_preparation, Toast.LENGTH_SHORT).show()
        val zip = try {
            withContext(Dispatchers.IO) { depot.archiveQfield(e) }
        } catch (ex: Exception) {
            Toast.makeText(this, ex.message ?: ex.toString(), Toast.LENGTH_LONG).show(); return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fichiers", zip)
        val vue = Intent(Intent.ACTION_VIEW).setDataAndType(uri, TYPE_ZIP)
        val envoi = Intent(Intent.ACTION_SEND).setType(TYPE_ZIP).putExtra(Intent.EXTRA_STREAM, uri)
        for (i in listOf(vue, envoi)) {
            i.setPackage(QFIELD).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                startActivity(i)
                depot.memoriserEnvoiQfield(e.cle, empreinte)
                return
            } catch (_: ActivityNotFoundException) {}
        }
        val installe = try { packageManager.getPackageInfo(QFIELD, 0); true } catch (_: PackageManager.NameNotFoundException) { false }
        AlertDialog.Builder(this)
            .setTitle(R.string.qfield_repli_titre)
            .setMessage(getString(R.string.qfield_repli_texte, if (installe) "" else " " + getString(R.string.qfield_absent), e.cle))
            .setPositiveButton(R.string.fermer, null)
            .show()
    }

    private fun message(r: DepotProjets.Resultat, ok: Int?) {
        val texte = when (r) {
            is DepotProjets.Resultat.Refuse -> r.raison
            DepotProjets.Resultat.Fait -> ok?.let(::getString) ?: return
        }
        runOnUiThread { Toast.makeText(this, texte, Toast.LENGTH_LONG).show() }
    }

    /**
     * Last opened project first, then by distance to the phone when a position
     * is known (location allowed on the map), else by name (French collation).
     */
    private fun trier(liste: List<EntreeProjet>): List<EntreeProjet> {
        val collator = Collator.getInstance(Locale.FRENCH)
        val position = SourcePosition.positionApprochee(this)
        return TriProjets.trier(
            liste, depot.dernierOuvert, position, { it.cle }, { it.infos?.emprise },
            Comparator { a, b -> collator.compare(a.titre, b.titre) },
        ).map { it.copy(distanceM = TriProjets.distanceM(position, it.infos?.emprise)) }
    }

    private fun lignes(pr: Projet): List<LignePlacette> = try {
        val projetId = pr.projetId
        pr.placettes().map {
            LignePlacette(
                it["plot_id"] as String,
                it["etat_traitement"] as? String ?: "a_faire",
                (it["rayon_m"] as? Number)?.toDouble(),
                (it["seuil_diam_cm"] as? Number)?.toDouble(),
                EnvoiTerrainWorker.etat(this, projetId, it["plot_id"] as String),
            )
        }
    } catch (e: Exception) {
        Toast.makeText(this, e.message, Toast.LENGTH_LONG).show(); emptyList()
    }

    private fun demanderPlacette(plot: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) ouvrirPlacette(plot)
        else { plotEnAttente = plot; demanderCamera.launch(Manifest.permission.CAMERA) }
    }

    private fun ouvrirPlacette(plot: String) {
        val pr = projetOuvert ?: return
        val film = filmRejeu.also { filmRejeu = null }
        startActivity(Intent(this, CaptureActivity::class.java)
            .putExtra(CaptureActivity.EXTRA_PROJET, pr.dossier.path)
            .putExtra(CaptureActivity.EXTRA_PLOT, plot)
            .apply { if (film != null) { data = film; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) } })
    }

    companion object {
        /** Where the folder picker opens the first time: Téléchargements/groma. */
        private const val QFIELD = "ch.opengis.qfield"
        private const val TYPE_ZIP = "application/zip"

        private val DOSSIER_PAR_DEFAUT: Uri =
            DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/groma")
    }
}

/** Mission 045: the most recent package of the plot, never a replay (null: none on the phone). */
private fun MainActivity.paquetPlacette(projet: Projet, plotId: String): File? {
    val dossier = File(getExternalFilesDir("paquets"), projet.projetId)
    val nom = ChoixPaquet.plusRecent(plotId, dossier.listFiles().orEmpty().filter { it.isFile }.map { it.name to it.lastModified() }) ?: return null
    return File(dossier, nom)
}

/** What the cibles view needs, loaded off the main thread. */
private class EtatCibles(
    val parametres: ParametresPlacette, val centreMesure: Boolean, val cibles: List<CiblePlacee>,
    val centre: Pair<Double, Double>, val arbres: List<ArbrePlacette>,
    val centreQualite: String? = null, val centrePrecisionM: Double? = null,
    val centreReception: String? = null, val centreDate: String? = null,
    val centreEcartM: Double? = null, val centrePrevu: Position? = null,
    /** Schema 1.8.0 (mission 136); null when the project cannot say. */
    val calibration: EtatCalibration? = null,
    /** Mission 045: package of the plot to show on the images screen (null: button greyed). */
    val paquet: File? = null,
)

object Preferences {
    fun kanban(ctx: Context) = ReglagesKanban(object : MagasinKanban {
        private val p = prefs(ctx)
        override fun lireTexte(cle: String) = p.getString(cle, null)
        override fun ecrireTexte(cle: String, valeur: String) = p.edit().putString(cle, valeur).apply()
        override fun lireBooleen(cle: String, parDefaut: Boolean) = p.getBoolean(cle, parDefaut)
        override fun ecrireBooleen(cle: String, valeur: Boolean) = p.edit().putBoolean(cle, valeur).apply()
    })

    fun prefs(ctx: Context) = ctx.getSharedPreferences("groma", Context.MODE_PRIVATE)

    fun reglages(ctx: Context): Reglages = prefs(ctx).let {
        Reglages(it.getString("serveur", "").orEmpty(), it.getString("jeton", "").orEmpty(), it.getBoolean("4g", false),
            choixThemeDepuis(it.getString("theme", null)), it.getBoolean("plein_ecran", false),
            it.getBoolean("film_capture", false))
    }

    fun memoriserReglages(ctx: Context, r: Reglages) =
        prefs(ctx).edit().putString("serveur", r.serveur).putString("jeton", r.jeton).putBoolean("4g", r.envoi4g)
            .putString("theme", r.theme.name).putBoolean("plein_ecran", r.pleinEcran).putBoolean("film_capture", r.enregistrerFilm).apply()

    private fun cleAttente(projetId: String, plotId: String) = "paquet_attente_" + CleProjet.chemin(projetId, plotId)

    /** The package of a calibration plot not yet closed stays on the phone; remembered so that closing the plot sends it. */
    fun attendreCloture(ctx: Context, projetId: String, plotId: String) =
        prefs(ctx).edit().putBoolean(cleAttente(projetId, plotId), true).apply()

    /** Closing a plot sends its package if it was held back ([attendreCloture]); once only. */
    fun envoiPaquetEnAttente(ctx: Context, projetId: String, plotId: String) {
        if (!prefs(ctx).getBoolean(cleAttente(projetId, plotId), false)) return
        val paquet = File(ctx.getExternalFilesDir("paquets"), CleProjet.chemin(projetId, plotId, ".groma.zip"))
        if (!paquet.exists()) return
        planifierEnvoi(ctx, paquet, projetId, plotId)
        prefs(ctx).edit().remove(cleAttente(projetId, plotId)).apply()
    }

    fun planifierEnvoi(ctx: Context, paquet: File, projetId: String, plotId: String) {
        val p = prefs(ctx)
        val serveur = p.getString("serveur", "").orEmpty()
        if (serveur.isBlank()) return // kept on the phone until a server is configured
        EnvoiWorker.planifier(ctx, paquet, projetId, plotId, serveur, p.getString("jeton", null)?.ifBlank { null }, p.getBoolean("4g", false))
    }
}
