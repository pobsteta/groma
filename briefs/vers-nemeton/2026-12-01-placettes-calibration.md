# Brief vers nemeton : placettes de calibration du LiDAR (schéma 1.8.0)

* **Émetteur** : dépôt `groma_nemeton` (copie de référence :
  `briefs/vers-nemeton/2026-12-01-placettes-calibration.md`), mission 136, sur la demande de Pascal du
  2026-11-30 (brief `briefs/groma/2026-11-30-placettes-calibration.md`).
* **Destinataire** : `nemeton` (`R/inventaire_video.R` : `creer_projet_inventaire_video()` et
  `importer_inventaire_video()`). Une ligne pour `nemetonshiny` au § 5.
* **Type de changement** : `feat:`. Schéma 1.7.0 vers 1.8.0, **sans rupture** : tous les champs sont
  optionnels, un GeoPackage 1.7.0 reste lisible (testé dans Groma sur une copie figée,
  `fixtures/schema_1_7_0/`).
* **Source du schéma** : `core/src/groma/donnees/inventaire_video.schema.json` (version 1.8.0). En cas
  de doute, le schéma fait foi, pas ce brief.

## 1. Ce que l'import doit lire

### 1.1 Couche `arbres` : trois colonnes

| Colonne | Type | Domaine | Sens |
|---|---|---|---|
| `origine` | TEXT | `franc_pied`, `rejet`, `inconnue` (défaut `inconnue`) | Donnée par l'opérateur, jamais déduite de la vidéo. **Vide (NULL) = `inconnue`** : les déclencheurs de `detections` créent des arbres sans cette colonne. |
| `cepee_id` | TEXT | libre, 40 caractères au plus | Même texte pour les tiges d'une même cépée ; vide pour un franc-pied. |
| `sous_placette` | TEXT | `perches` | Tige de la sous-placette des perches ; vide pour un arbre de l'inventaire. |

Les perches sont des lignes de `arbres` comme les autres (diamètre sous `seuil_diam_cm`, jusqu'à
`seuil_perches_cm`). **Elles ne sont ni numérotées par la numérotation de l'inventaire ni appariées à
la vidéo** : Groma les rend telles quelles au rapprochement. nemeton doit les écarter de tout calcul
d'inventaire qui suppose `dbh_cm >= seuil_diam_cm` (surface terrière, comptages) et les traiter à part.

### 1.2 Couche `placettes` : douze colonnes

| Colonne | Type | Sens |
|---|---|---|
| `objet` | TEXT, `inventaire` (défaut) ou `calibration_lidar` | **Posé par nemeton à la création du plan** : Groma ne le change pas. Une placette `calibration_lidar` ne se clôt que contrôlée. |
| `couvert_strate_1` à `couvert_strate_4` | INTEGER, 0 à 10 | Couvert de la strate en dixièmes, strate 1 la plus basse. **NULL = non donné, jamais 0.** |
| `h_pot_m` | REAL | Hauteur potentielle au pixel du centre (typopeuplement). **Écrit par nemeton à la préparation** quand il la connaît, lecture seule dans Groma. Peut rester vide. |
| `strate_bornes_m` | TEXT « a;b;c » | Bornes des strates en mètres, notées à la main quand `h_pot_m` est vide. |
| `perches_relevees` | INTEGER 0 ou 1 | 1 si la sous-placette des perches a été relevée. |
| `rayon_perches_m`, `seuil_perches_cm` | REAL | Rayon (6 m par exemple) et seuil (2,5 cm) de la sous-placette. |
| `coupe_recente` | TEXT, `non`, `oui`, `inconnu` | Coupe constatée sur le terrain depuis le vol LiDAR. **Vide = `inconnu`.** `oui` : placette à exclure de la calibration (ADR 0010 de typopeuplement). nemeton ou typopeuplement la recoupe avec le MNH. |
| `cloturee_le` | DATETIME (UTC, ISO 8601) | **Ajout de Groma, hors du brief du 2026-11-30**, nécessaire pour qu'une clôture existe. Posée seulement quand le contrôle ne trouve rien à compléter. Vide : placette non close. |

**Règle d'exclusion (décision de Pascal, 2026-12-02) : nemeton exclut de la calibration toute placette
`calibration_lidar` non close, c'est-à-dire dont `cloturee_le` est vide.** La clôture est verrouillée
dans Groma : toute modification d'une placette close, d'un de ses arbres ou de son centre efface
`cloturee_le`, et la placette doit être close de nouveau. Une date présente veut donc dire « rien n'a
bougé depuis le contrôle ». Groma n'envoie d'ailleurs pas le paquet vidéo d'une placette
`calibration_lidar` non close (il part à la clôture) ; le paquet « terrain », lui, part au fil des
saisies : c'est `cloturee_le` qui fait foi à l'import, pas la présence d'un paquet.

## 2. Ce que la préparation (`creer_projet_inventaire_video()`) doit écrire

* `objet = 'calibration_lidar'` sur les placettes d'une campagne de calibration ; `inventaire` (ou
  rien) sinon. Les valeurs sont celles du domaine, pas d'autres.
* `h_pot_m` si typopeuplement le fournit au pixel du centre. **Groma affiche alors lui-même les bornes
  des strates** (un quart de `h_pot_m` chacune) dans l'écran de la placette ; rien à afficher côté
  nemeton. Quand `h_pot_m` reste vide, l'opérateur note les bornes dans Groma (`strate_bornes_m`,
  « a;b;c »).
* Le plan de calibration lui-même (types de peuplement, classes de hauteur) reste **hors de Groma** :
  c'est le brief à `nemetonshiny` du § 5.
* Les formulaires QField, s'il y en a : `origine` (liste de valeurs `franc_pied`, `rejet`, `inconnue`)
  et `cepee_id` sur `arbres` ; `couvert_strate_1` à `4` (entier de 0 à 10), `coupe_recente` sur
  `placettes`. Groma saisit tous les champs de ce brief (hors `objet` et `h_pot_m`, qui viennent de
  nemeton) : origine, cépée, marquage d'une perche (`sous_placette`), couverts, bornes des strates,
  perches relevées avec leur rayon et leur seuil, coupe récente, clôture ; QField est facultatif.

## 3. Ce que Groma garantit (règle 5 : aucun attribut saisi n'est perdu)

* Le rapprochement conserve `origine`, `cepee_id` et `sous_placette` pour chaque arbre apparié, non
  retrouvé (`a_verifier`, attributs gardés) ou sorti de l'inventaire. Test dédié :
  `core/tests/test_calibration.py`.
* Les déclencheurs de `detections` n'écrivent ni ne ramènent jamais `origine`, `cepee_id` ni
  `sous_placette`.
* Groma ajoute les colonnes à un projet préparé en 1.7.0 par `ALTER TABLE ... ADD COLUMN` à la première
  saisie ; les lignes existantes prennent `origine = 'inconnue'` et `objet = 'inventaire'`.
* Le paquet « terrain » (`<plot_id>.terrain.zip`) porte les nouvelles colonnes (copie `SELECT *`).
* **Plugin QField** (`inventaire_video.qml`) : il recopie aujourd'hui `essence_arbre`, `qualite`,
  `statut`, `dbh_cm` et `dbh_source` de Groma vers QField. Groma sert maintenant aussi `origine` et
  `cepee_id` dans la clé `arbres` de sa réponse locale ; le plugin ne les recopie pas encore. À
  traiter côté plugin si QField doit voir ces champs.

## 4. Règles de contrôle à connaître (pas à recoder)

Une placette `calibration_lidar` se clôt si, et seulement si :

1. le dernier centre mesuré est au `fix` RTK ;
2. chaque tige (hors faux positifs, perches comprises) a `origine` = `franc_pied` ou `rejet` ;
3. les quatre couverts sont donnés (0 compte comme donné) ;
4. si `perches_relevees = 1`, `rayon_perches_m` et `seuil_perches_cm` sont donnés ;
5. les arbres du **sous-échantillon au compas** ont `dbh_source = 'mesure'` (les arbres `a_verifier` et
   les perches n'en font pas partie). Sous-échantillon, par
   décision de Pascal du 2026-12-01 : les **arbres limites** plus **un arbre sur cinq** dans l'ordre de
   numérotation (rangs 1, 6, 11, ...). Un arbre est limite si son diamètre estimé par la vidéo est dans
   `[seuil ; seuil + 3 cm]` ou s'il est à `rayon - 0,5 m` ou plus du centre.

Les valeurs de « limite » (3 cm, 0,5 m) sont **confirmées par Pascal (2026-12-02)**. Le départ du tirage
au rang 1 et l'arrondi vers le haut (on mesure plus, jamais moins) sont une **lecture prudente** de
« un arbre sur cinq », pas une décision de Pascal. Le rapport de qualité (biais et écart type, vidéo moins compas, sur les arbres mesurés
au compas que la vidéo avait vus) se calcule avec `groma.calibration.rapport_diametres` (Python) ou
`GeoPackage.rapportDiametres` (Kotlin) : nemeton peut le recalculer à l'import avec
`detections.dbh_cm` (vidéo) et `arbres.dbh_cm` où `dbh_source = 'mesure'` (compas).

## 5. Pour `nemetonshiny`

Le sous-onglet « Inventaire vidéo » devra pouvoir marquer une campagne `calibration_lidar` et générer
le plan de calibration (couverture des types de peuplement et des classes de hauteur de la carte de
typopeuplement). Hors périmètre de Groma ; un brief à `nemetonshiny` suivra si Pascal retient cette voie.

## 6. Critères d'acceptation côté nemeton

* **Recopier le schéma 1.8.0** (`core/src/groma/donnees/inventaire_video.schema.json`) dans
  `inst/inventaire_video/`, comme pour les briefs 1.4.0, 1.6.0 et 1.7.0. L'exemple de référence
  `exemples/inventaire_video/` de Groma reste en 1.7.0 : il n'est pas régénéré par cette mission.
* `importer_inventaire_video()` lit les trois colonnes de `arbres` et les douze de `placettes`, et lit
  sans erreur un GeoPackage 1.7.0 (colonnes absentes : `origine` inconnue, `objet` inventaire).
* Une tige à `origine` vide est comptée `inconnue`, pas rejetée.
* Les perches sont séparées des arbres d'inventaire.
* Une placette `calibration_lidar` sans `cloturee_le` (non close) est **exclue** de la calibration et
  signalée ; il en va de même, signalée de même, avec `coupe_recente = 'oui'`.
