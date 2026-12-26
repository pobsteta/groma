package groma.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import groma.app.BoussoleMagnetique
import groma.app.EtalonnageBoussole
import groma.app.LectureBoussoleMagnetique
import groma.app.C0Enregistre
import groma.app.Projet
import groma.app.R
import groma.core.ArbrePlacette
import groma.core.EtatCalibration
import groma.core.CiblePlacee
import groma.core.CentreMesure
import groma.core.EtatCentre
import groma.core.Position
import groma.core.PlacementCible
import java.io.File
import groma.core.SourceAzimut
import groma.core.TypeAlerte
import kotlinx.coroutines.launch
import kotlin.math.max

/** Mission 041b: ribbon state kept for the session (not across launches). */
private var rubanDeplie by mutableStateOf(false)

/**
 * Vue « Placette » (missions 016 and 019). After the centre is measured (C0, on the pole), C1 to
 * C3 are placed on a plan of the plot (north up) from the azimuth (typed from the sighting compass
 * by default, or read live on the phone compass), the horizontal distance and the diameter.
 * [onPlacer] validates and writes the target to the project; it throws on a refused input.
 * The plan also shows the trees of the plot ([arbresInitiaux]); touching one opens its form
 * ([FicheArbre]), whose "Enregistrer" calls [onEnregistrerArbre] (writes through the 018 API and
 * returns the trees read back).
 * Mission 023: "Ajouter un arbre" switches the form to a tree forgotten by the video: same azimuth
 * (sighting compass typed or phone compass) and distance fields, preview of the place on the plan,
 * then the form with the tape diameter required; [onAjouterArbre] writes it and returns the trees
 * read back; [onSupprimerArbre] deletes a tree added by hand (after a confirmation in the form).
 */
@Composable
fun EcranPlacette(
    plotId: String,
    unite: String,
    rayonM: Double,
    declinaisonDeg: Double,
    convergenceDeg: Double,
    centreMesure: Boolean,
    centreQualite: String? = null,
    centrePrecisionM: Double? = null,
    centreReception: String? = null,
    centreDate: String? = null,
    centreEcartM: Double? = null,
    /** Planned point of the plot (WGS 84), for the 30 m warning of « Relever C0 ». */
    centrePrevu: Position? = null,
    /** Writes a centre surveyed here (mission 030) and returns its distance to the planned point; the view is then reloaded. */
    onEnregistrerCentre: suspend (plotId: String, centre: CentreMesure) -> C0Enregistre = { _, _ -> C0Enregistre(null, emptyList()) },
    initiales: List<CiblePlacee>,
    centre: Pair<Double, Double>,
    arbresInitiaux: List<ArbrePlacette>,
    onEnregistrerArbre: suspend (uuid: String, saisie: Map<String, String?>) -> List<ArbrePlacette>,
    onAjouterArbre: suspend (azimut: Double, distanceM: Double, saisie: Map<String, String?>) -> List<ArbrePlacette>,
    onSupprimerArbre: suspend (uuid: String) -> List<ArbrePlacette>,
    /** Schema 1.8.0 (mission 136): state of a LiDAR calibration plot, null for a project without the columns. */
    calibrationInitiale: EtatCalibration? = null,
    onEtatCalibration: suspend () -> EtatCalibration? = { null },
    onModifierPlacette: suspend (champ: String, valeur: String) -> EtatCalibration? = { _, _ -> null },
    onClorePlacette: suspend () -> EtatCalibration? = { null },
    onPlacer: suspend (id: String, azimut: Double, distanceM: Double, dbhCm: Double, source: SourceAzimut) -> CiblePlacee,
    onFilmer: () -> Unit,
    /** Mission 045: images of the plot's package with the trees over them; greyed without package. */
    imagesDisponibles: Boolean = false,
    onVoirImages: () -> Unit = {},
    /** Mission 036: replay of a recorded film, given only by the smoke build (null: no button). */
    onRejouer: (() -> Unit)? = null,
    onRetour: () -> Unit,
    dossierProjet: File? = null,
    onNettoyerPhotos: (List<String>) -> Unit = {},
) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val clavier = LocalSoftwareKeyboardController.current
    // Mission 025: the numeric keyboard of the azimuth/distance fields must not stay over the sheets.
    fun fermerClavier() { focus.clearFocus(); clavier?.hide() }
    val scope = rememberCoroutineScope()
    var cibles by remember { mutableStateOf(initiales) }
    var arbres by remember { mutableStateOf(arbresInitiaux) }
    var calibration by remember { mutableStateOf(calibrationInitiale) }
    // The check counts every tree (origin, tape diameter): re-read it after each tree is written.
    suspend fun rafraichirCalibration() { if (calibration?.applicable == true) calibration = onEtatCalibration() ?: calibration }
    var fiche by rememberSaveable { mutableStateOf<String?>(null) }
    var ajout by remember { mutableStateOf(false) }
    var creation by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var choisie by remember { mutableStateOf("C1") }
    var azimutTexte by remember { mutableStateOf("") }
    var distanceTexte by remember { mutableStateOf("") }
    var dbhTexte by remember { mutableStateOf("") }
    var source by remember { mutableStateOf(SourceAzimut.BOUSSOLE_VISEE) }
    var erreur by remember { mutableStateOf<String?>(null) }
    var telephone by remember { mutableStateOf(false) }
    var lecture by remember { mutableStateOf(LectureBoussoleMagnetique(null, EtalonnageBoussole.A_ETALONNER)) }
    var sansCapteur by remember { mutableStateOf(false) }

    // Mission 030: same « Relever C0 » flow as the map; the position is listened to while this view is shown.
    EcouteGnss()
    val releve = rememberReleveC0(
        ancien = { if (centreMesure) AncienC0(centreQualite, centreEcartM) else null },
        // A new C0 can change the check (centre at RTK fix): read the state again.
        enregistrer = { pid, c -> onEnregistrerCentre(pid, c).also { rafraichirCalibration() } },
    )
    DialoguesReleveC0(releve)

    DisposableEffect(telephone) {
        val b = if (telephone) BoussoleMagnetique(ctx) { lecture = it } else null
        sansCapteur = telephone && b?.disponible != true
        onDispose { b?.close() }
    }

    fun nombre(t: String) = t.trim().replace(',', '.').toDoubleOrNull()
    fun formater(x: Double) = (Math.round(x * 10) / 10.0).toString().replace('.', ',')
    val uniteTexte = if (unite == "gr") "gr" else "°"

    // Pre-fill the fields with the target already placed under the chosen name.
    fun remplir(id: String) {
        choisie = id; erreur = null
        val c = cibles.firstOrNull { it.id == id }
        azimutTexte = c?.let { formater(PlacementCible.azimutAffiche(it.azimutDeg, unite)) } ?: ""
        distanceTexte = c?.let { formater(it.distanceM) } ?: ""
        dbhTexte = c?.let { formater(it.dbhCm) } ?: ""
        source = c?.source ?: SourceAzimut.BOUSSOLE_VISEE
    }

    LaunchedEffect(Unit) { remplir("C1") }

    Scaffold(
        contentWindowInsets = margesContenu(),
        topBar = {
            BandeauCompact(
                titre = stringResource(R.string.placette_titre, plotId),
                navigationIcon = {
                    IconButton(onClick = onRetour) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.retour))
                    }
                },
                actions = {},
            )
        },
    ) { padding ->
        fiche?.let { uuid ->
            arbres.firstOrNull { it.uuid == uuid }?.let { a ->
                FicheArbre(
                    arbre = a,
                    suivant = ArbrePlacette.suivant(arbres, uuid),
                    onEnregistrer = { saisie -> if (saisie.isNotEmpty()) { arbres = onEnregistrerArbre(uuid, saisie); rafraichirCalibration() } },
                    onOuvrir = { fiche = it.uuid },
                    onFermer = { fiche = null },
                    onSupprimer = if (a.ajoute) ({ arbres = onSupprimerArbre(uuid); fiche = null; rafraichirCalibration() }) else null,
                    dossierProjet = dossierProjet,
                    plotId = plotId,
                    onNettoyerPhotos = onNettoyerPhotos,
                    aMesurerAuCompas = calibration?.takeIf { it.applicable }?.controle?.sousEchantillon?.contains(uuid) == true,
                )
            }
        }
        creation?.let { (az, d) ->
            FicheArbre(
                arbre = ArbrePlacette("", "A?", 0.0, 0.0, null, false, null, "vivant", null),
                suivant = null,
                onEnregistrer = { saisie ->
                    val avant = arbres.map { it.uuid }.toSet()
                    arbres = onAjouterArbre(az, d, saisie)
                    rafraichirCalibration() // the new tree counts in the check at once
                    ajout = false; azimutTexte = ""; distanceTexte = ""
                    // Mission 025: the tree now exists (A<n>): its full form (note, photos) opens at once,
                    // so no photo is ever named before the number is known.
                    fermerClavier()
                    fiche = arbres.firstOrNull { it.uuid !in avant }?.uuid
                },
                onOuvrir = {},
                onFermer = { creation = null },
                creation = true,
            )
        }

        // Preview of the tree being added: offset (east, north) from the centre, null while the input is not valid.
        val apercu = if (ajout) {
            val az = nombre(azimutTexte); val d = nombre(distanceTexte)
            if (az == null || d == null) null
            else runCatching { PlacementCible.position(Pair(0.0, 0.0), az, unite, declinaisonDeg, convergenceDeg, d) }.getOrNull()
        } else null
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Missions 029 and 041b: the state of C0 stays on one line (red if not measured / phone GNSS);
            // the notices fold under it, folded by default, so the plan shows at once.
            RubanReplie(
                resume = EtatCentre.ligne(centreMesure, centreQualite, centrePrecisionM, centreDate),
                alerte = RubanCentre.alerte(centreMesure, centreQualite),
                deplie = rubanDeplie,
                onBasculer = { rubanDeplie = !rubanDeplie },
            ) {
                if (!centreMesure) {
                    Text(stringResource(R.string.cibles_centre_prevu), color = MaterialTheme.colorScheme.error)
                } else if (centreQualite == "telephone") {
                    // Mission 025: a centre taken with the phone's GNSS is flagged, like the planned-centre notice.
                    Text(
                        stringResource(R.string.cibles_centre_telephone, centrePrecisionM?.let(::metres) ?: "?"),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (centreMesure && centreReception != null) {
                    Text(stringResource(R.string.cibles_centre_reception, centreReception), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // Mission 042: CVAT relief and crowns of the project, read from the folder (null without it: no layer).
            val chargerCouches = remember(dossierProjet, centre) { dossierProjet?.let { d -> { demiM: Double -> Projet(d).couchesPlan(centre, demiM) } } }
            Plan(rayonM, unite, declinaisonDeg, convergenceDeg, cibles, choisie, arbres, centre, fiche, apercu, chargerCouches) { fiche = it.uuid }

            // Mission 136: covers, recent cut, closing check and report of a LiDAR calibration plot.
            calibration?.takeIf { it.applicable && !ajout }?.let { e ->
                SectionCalibration(
                    etat = e,
                    onModifier = { champ, valeur -> calibration = onModifierPlacette(champ, valeur) ?: calibration },
                    onClore = { calibration = onClorePlacette() ?: calibration },
                )
            }

            // Missions 041 and 041b: « Relever C0 » sits left of C1 (same flow as mission 030); in tree-add mode
            // only trees are surveyed, so neither C0 nor the targets are offered.
            if (ajout) {
                Text(stringResource(R.string.arbre_ajout_aide), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { fermerClavier(); releve.demanderDepuisFiche(plotId, centrePrevu) },
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) { Text(stringResource(R.string.relever_c0), maxLines = 1) }
                    PlacementCible.IDENTIFIANTS.forEach { id ->
                        FilterChip(
                            selected = choisie == id,
                            onClick = { remplir(id) },
                            label = { Text(if (cibles.any { it.id == id }) "$id ✓" else id) },
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !telephone, onClick = { telephone = false },
                    label = { Text(stringResource(R.string.cibles_boussole_visee)) })
                FilterChip(selected = telephone, onClick = { telephone = true },
                    label = { Text(stringResource(R.string.cibles_boussole_telephone)) })
            }
            if (telephone) {
                if (sansCapteur) {
                    Text(stringResource(R.string.cibles_sans_capteur), color = MaterialTheme.colorScheme.error)
                } else {
                    val cap = lecture.capDeg
                    Text(
                        stringResource(R.string.cibles_lecture, cap?.let { formater(PlacementCible.azimutAffiche(it, unite)) } ?: "…", uniteTexte),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        stringResource(
                            when (lecture.etalonnage) {
                                EtalonnageBoussole.BON -> R.string.cibles_etalonnage_bon
                                EtalonnageBoussole.MOYEN -> R.string.cibles_etalonnage_moyen
                                EtalonnageBoussole.FAIBLE -> R.string.cibles_etalonnage_faible
                                EtalonnageBoussole.A_ETALONNER -> R.string.cibles_etalonnage_a_faire
                            },
                        ),
                        color = if (lecture.etalonnage == EtalonnageBoussole.BON) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(
                        enabled = cap != null,
                        onClick = {
                            cap?.let {
                                azimutTexte = formater(PlacementCible.azimutAffiche(it, unite))
                                source = SourceAzimut.BOUSSOLE_TELEPHONE
                            }
                        },
                    ) { Text(stringResource(R.string.cibles_prendre_cap)) }
                }
            }

            OutlinedTextField(
                value = azimutTexte,
                onValueChange = { azimutTexte = it; source = SourceAzimut.BOUSSOLE_VISEE },
                label = { Text(stringResource(R.string.cibles_azimut, if (unite == "gr") "gr" else "°")) },
                supportingText = { Text(stringResource(if (source == SourceAzimut.BOUSSOLE_TELEPHONE) R.string.cibles_source_telephone else R.string.cibles_source_visee)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = distanceTexte, onValueChange = { distanceTexte = it },
                    label = { Text(stringResource(R.string.cibles_distance)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true, modifier = Modifier.weight(1f),
                )
                if (!ajout) OutlinedTextField(
                    value = dbhTexte, onValueChange = { dbhTexte = it },
                    label = { Text(stringResource(R.string.cibles_diametre)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true, modifier = Modifier.weight(1f),
                )
            }
            erreur?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (ajout) {
                if (!centreMesure) Text(stringResource(R.string.arbre_ajout_sans_centre), color = MaterialTheme.colorScheme.error)
                Button(
                    enabled = centreMesure,
                    onClick = {
                        val az = nombre(azimutTexte); val d = nombre(distanceTexte)
                        if (az == null || d == null) { erreur = ctx.getString(R.string.arbre_ajout_saisie_incomplete); return@Button }
                        try {
                            PlacementCible.position(Pair(0.0, 0.0), az, unite, declinaisonDeg, convergenceDeg, d)
                            erreur = null
                            fermerClavier()
                            creation = Pair(az, d)
                        } catch (e: IllegalArgumentException) {
                            erreur = e.message
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.arbre_ajout_continuer)) }
                OutlinedButton(
                    onClick = { ajout = false; remplir(choisie) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.arbre_ajout_annuler)) }
            } else Button(
                onClick = {
                    val az = nombre(azimutTexte); val d = nombre(distanceTexte); val dbh = nombre(dbhTexte)
                    if (az == null || d == null || dbh == null) { erreur = ctx.getString(R.string.cibles_saisie_incomplete); return@Button }
                    scope.launch {
                        try {
                            val c = onPlacer(choisie, az, d, dbh, source)
                            cibles = PlacementCible.placer(cibles, c)
                            erreur = null
                        } catch (e: IllegalArgumentException) {
                            erreur = e.message
                        } catch (e: Exception) {
                            erreur = ctx.getString(R.string.cibles_erreur, e.message ?: e.javaClass.simpleName)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.cibles_placer, choisie)) }

            PlacementCible.alertes(cibles).forEach { a ->
                val noms = a.cibles.joinToString(" et ")
                Text(
                    when (a.type) {
                        TypeAlerte.ECART_ANGULAIRE -> stringResource(R.string.cibles_alerte_ecart, noms, PlacementCible.ECART_ANGULAIRE_MIN_DEG.toInt())
                        TypeAlerte.TROP_PROCHE_DU_CENTRE -> stringResource(R.string.cibles_alerte_proche, noms, PlacementCible.DISTANCE_MIN_CENTRE_M.toInt())
                        TypeAlerte.MOINS_DE_TROIS_CIBLES -> stringResource(R.string.cibles_alerte_moins_de_trois)
                    },
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            if (!ajout) {
                OutlinedButton(
                    onClick = { ajout = true; erreur = null; azimutTexte = ""; distanceTexte = ""; source = SourceAzimut.BOUSSOLE_VISEE },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.arbre_ajouter)) }
            }
            Button(onClick = onFilmer, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) { Text(stringResource(R.string.filmer)) }
            OutlinedButton(
                onClick = onVoirImages, enabled = imagesDisponibles,
                modifier = Modifier.fillMaxWidth().padding(bottom = if (onRejouer == null) 24.dp else 8.dp),
            ) { Text(stringResource(R.string.voir_images)) }
            if (onRejouer != null) {
                OutlinedButton(onClick = onRejouer, modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) { Text(stringResource(R.string.rejouer_film)) }
            }
        }
    }
}
