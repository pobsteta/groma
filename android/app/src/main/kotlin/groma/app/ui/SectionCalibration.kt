package groma.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import groma.app.R
import groma.core.EtatCalibration
import groma.core.IntervalleStrate
import groma.core.SaisiePlacette
import kotlinx.coroutines.launch

private fun un(x: Double?) = x?.let { (Math.round(it * 100) / 100.0).toString().replace('.', ',') } ?: "—"

/** A number of metres or cm typed back in a field: « 6 », « 2,5 ». */
private fun champ(x: Double?) = x?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString().replace('.', ',') }.orEmpty()

private fun metresBorne(x: Double) = champ(Math.round(x * 100) / 100.0)

private fun intervalle(i: IntervalleStrate, ctx: android.content.Context) =
    if (i.hautM != null) ctx.getString(R.string.calib_strate_borne, metresBorne(i.basM), metresBorne(i.hautM!!))
    else ctx.getString(R.string.calib_strate_borne_ouverte, metresBorne(i.basM))

/**
 * LiDAR calibration plot (schema 1.8.0, mission 136): cover of the four strata in tenths (a stepper per
 * stratum, big buttons for gloves, each touch written at once through [onModifier]), recent cut, the
 * closing check that says what is missing, the video/tape report, and « Clore la placette ».
 * The bounds of each stratum are shown (quarters of `h_pot_m`, else the bounds typed here as « a;b;c »), and the poles
 * sub-plot is set here (relevé or not, radius, threshold); the poles themselves are marked on the tree sheet.
 * The whole list of trees to measure with the tape is written out (numbers, in numbering order).
 * Shown only when `etat.applicable` (the plan sets `objet = calibration_lidar`; Groma does not change it).
 * [onModifier] writes a field of [groma.core.SaisiePlacette.CHAMPS]; [onClore] throws IllegalStateException whose
 * message lists what is missing. The caller refreshes [etat] after each call.
 */
@Composable
fun SectionCalibration(
    etat: EtatCalibration,
    onModifier: suspend (champ: String, valeur: String) -> Unit,
    onClore: suspend () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val courant = etat // state is hoisted: the plot screen refreshes it after every write, tree sheets included
    var refus by remember { mutableStateOf<String?>(null) }
    var enCours by remember { mutableStateOf(false) }

    fun ecrire(champ: String, valeur: String) {
        enCours = true; refus = null
        scope.launch {
            try { onModifier(champ, valeur) }
            catch (e: Exception) { refus = ctx.getString(R.string.calib_erreur, e.message ?: e.javaClass.simpleName) }
            finally { enCours = false }
        }
    }

    val moins = stringResource(R.string.calib_moins)
    val plus = stringResource(R.string.calib_plus)
    val intervalles = courant.intervallesStrates
    // Text fields start from what is stored and follow it when the plot is read again.
    var bornes by remember(courant.strateBornesM) { mutableStateOf(courant.strateBornesM.orEmpty()) }
    var rayon by remember(courant.rayonPerchesM) { mutableStateOf(champ(courant.rayonPerchesM)) }
    var seuil by remember(courant.seuilPerchesCm) { mutableStateOf(champ(courant.seuilPerchesCm)) }
    val erreurBornes = SaisiePlacette.controler("strate_bornes_m", bornes)
    val erreurRayon = SaisiePlacette.controler("rayon_perches_m", rayon)
    val erreurSeuil = SaisiePlacette.controler("seuil_perches_cm", seuil)

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.calib_titre), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.calib_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        (1..4).forEach { k ->
            val v = courant.couverts[k - 1]
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.widthIn(min = 88.dp)) {
                    Text(stringResource(R.string.calib_strate, k))
                    intervalles?.getOrNull(k - 1)?.let {
                        Text(intervalle(it, ctx), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                OutlinedButton(
                    enabled = !enCours && v != null && v > 0,
                    onClick = { ecrire("couvert_strate_$k", ((v ?: 1) - 1).toString()) },
                    modifier = Modifier.widthIn(min = 64.dp).semantics { contentDescription = moins },
                ) { Text("−", style = MaterialTheme.typography.titleLarge) }
                Text(
                    v?.let { "$it/10" } ?: stringResource(R.string.calib_non_donne),
                    Modifier.widthIn(min = 80.dp),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (v == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                OutlinedButton(
                    enabled = !enCours && (v ?: -1) < 10,
                    onClick = { ecrire("couvert_strate_$k", ((v ?: -1) + 1).toString()) },
                    modifier = Modifier.widthIn(min = 64.dp).semantics { contentDescription = plus },
                ) { Text("+", style = MaterialTheme.typography.titleLarge) }
                if (v != null) TextButton(enabled = !enCours, onClick = { ecrire("couvert_strate_$k", "") }) { Text(stringResource(R.string.calib_effacer)) }
            }
        }

        // Bounds of the strata: the quarters of h_pot_m when the plot has it, else typed by hand.
        if (courant.hPotM == null || courant.hPotM!! <= 0.0) {
            Text(stringResource(R.string.calib_bornes_titre), style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(
                value = bornes,
                onValueChange = { bornes = it },
                label = { Text(stringResource(R.string.calib_bornes)) },
                supportingText = { Text(erreurBornes ?: stringResource(R.string.calib_bornes_aide)) },
                isError = erreurBornes != null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                enabled = !enCours && erreurBornes == null && bornes.trim() != courant.strateBornesM.orEmpty(),
                onClick = { ecrire("strate_bornes_m", bornes.trim()) },
            ) { Text(stringResource(R.string.calib_bornes_enregistrer)) }
        } else {
            Text(stringResource(R.string.calib_bornes_h_pot, metresBorne(courant.hPotM!!)), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Text(stringResource(R.string.calib_perches), style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("1" to R.string.calib_perches_oui, "0" to R.string.calib_perches_non).forEach { (valeur, libelle) ->
                FilterChip(
                    selected = courant.perchesRelevees?.toString() == valeur,
                    enabled = !enCours,
                    onClick = { ecrire("perches_relevees", if (courant.perchesRelevees?.toString() == valeur) "" else valeur) },
                    label = { Text(stringResource(libelle), style = MaterialTheme.typography.titleMedium) },
                )
            }
        }
        if (courant.perchesRelevees == 1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = rayon, onValueChange = { rayon = it },
                    label = { Text(stringResource(R.string.calib_perches_rayon)) },
                    supportingText = { if (erreurRayon != null) Text(erreurRayon) },
                    isError = erreurRayon != null, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = seuil, onValueChange = { seuil = it },
                    label = { Text(stringResource(R.string.calib_perches_seuil)) },
                    supportingText = { if (erreurSeuil != null) Text(erreurSeuil) },
                    isError = erreurSeuil != null, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
            OutlinedButton(
                enabled = !enCours && erreurRayon == null && erreurSeuil == null &&
                    (rayon.trim() != champ(courant.rayonPerchesM) || seuil.trim() != champ(courant.seuilPerchesCm)),
                onClick = {
                    enCours = true; refus = null
                    scope.launch {
                        try {
                            if (rayon.trim() != champ(courant.rayonPerchesM)) onModifier("rayon_perches_m", rayon.trim())
                            if (seuil.trim() != champ(courant.seuilPerchesCm)) onModifier("seuil_perches_cm", seuil.trim())
                        } catch (e: Exception) { refus = ctx.getString(R.string.calib_erreur, e.message ?: e.javaClass.simpleName) }
                        finally { enCours = false }
                    }
                },
            ) { Text(stringResource(R.string.calib_perches_enregistrer)) }
            Text(stringResource(R.string.calib_perches_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Text(stringResource(R.string.calib_coupe), style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("non" to R.string.calib_coupe_non, "oui" to R.string.calib_coupe_oui, "inconnu" to R.string.calib_coupe_inconnu).forEach { (valeur, libelle) ->
                FilterChip(
                    selected = courant.coupeRecente == valeur,
                    enabled = !enCours,
                    onClick = { ecrire("coupe_recente", if (courant.coupeRecente == valeur) "" else valeur) },
                    label = { Text(stringResource(libelle), style = MaterialTheme.typography.titleMedium) },
                )
            }
        }

        val c = courant.controle
        if (c.manques.isNotEmpty()) {
            Text(stringResource(R.string.calib_a_completer), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
            c.manques.forEach { Text("• $it", color = MaterialTheme.colorScheme.error) }
        } else {
            Text(stringResource(R.string.calib_complete), color = MaterialTheme.colorScheme.primary)
        }
        if (c.avertissements.isNotEmpty()) {
            Text(stringResource(R.string.calib_a_noter), style = MaterialTheme.typography.labelLarge)
            c.avertissements.forEach { Text("• $it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        // The whole list, no cut-off: it is what the operator walks with the tape.
        Text(
            if (c.sousEchantillonNumeros.isEmpty()) stringResource(R.string.calib_sous_echantillon_vide)
            else stringResource(R.string.calib_sous_echantillon, c.sousEchantillonNumeros.size, c.sousEchantillonNumeros.joinToString(", ")),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val r = courant.rapport
        Text(
            if (r.n == 0) stringResource(R.string.calib_rapport_vide) else stringResource(R.string.calib_rapport, un(r.biaisCm), un(r.ecartTypeCm), r.n),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        refus?.let { m ->
            Text(stringResource(R.string.calib_refus), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
            Text(m, color = MaterialTheme.colorScheme.error)
        }
        courant.clotureeLe?.let { Text(stringResource(R.string.calib_close_le, it), color = MaterialTheme.colorScheme.primary) }
        Button(
            enabled = !enCours,
            onClick = {
                enCours = true; refus = null
                scope.launch {
                    try { onClore() }
                    catch (e: IllegalStateException) { refus = e.message }
                    catch (e: Exception) { refus = ctx.getString(R.string.calib_erreur, e.message ?: e.javaClass.simpleName) }
                    finally { enCours = false }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.calib_cloturer)) }
    }
}
