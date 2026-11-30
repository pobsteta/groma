# Brief Groma : placettes de calibration du LiDAR (origine des tiges, couvert des strates, perches)

* **Émetteur** : Pascal, via l'orchestrateur de nemetonplateforme. Copie déposée ici ; la copie de référence est
  `nemetonplateforme/pilotage/briefs/brief-groma-placettes-calibration.md`.
* **Destinataire** : ce dépôt. Sont concernés le schéma `core/src/groma/donnees/inventaire_video.schema.json`, `groma-core`, l'application et le serveur.
* **Type** : `feat:`. Le schéma passe de 1.7.0 à une version mineure, et l'ajout se fait sans rupture.
* **Date** : 2026-11-30.
* **Demande de Pascal** : « fais le brief groma pour l'origine franc-pied/rejet et ce qui manque » (2026-11-30).

## 1. Besoin

typopeuplement (mission 020) doit apprendre la surface terrière par classe de diamètre de 5 cm et par groupe d'essences, plus la part de taillis. Ces grandeurs viennent des métriques LiDAR HD (ADR 0007 de typopeuplement). La calibration n'admet que des placettes de 15 m géolocalisées au mètre près, relevées selon le protocole de l'ADR 0010 de typopeuplement, qui fait foi. Ce protocole demande, en plus de l'essence, du diamètre et de la position de chaque tige :

* l'origine des tiges (franc-pied ou rejet) ;
* l'état des tiges ;
* le rayon mesuré à l'horizontale ;
* les perches, sur une partie des placettes ;
* le couvert de chacune des strates, en dixièmes. Les strates sont les quarts de la hauteur potentielle (GSM, ADR 0008) ;
* la position des arbres, obligatoire pour toute nouvelle placette.

Si Pascal choisit cette voie à la décision de faisabilité de la mission 020, Groma deviendra l'outil de relevé de ces placettes.

## 2. Ce que Groma couvre déjà (schéma 1.7.0)

| Exigence (ADR 0010) | Groma 1.7.0 |
|---|---|
| Rayon de 15 m | `placettes.rayon_m`, 15 par défaut |
| Centre au GNSS de précision | `centres_mesures` : `qualite_gnss`, `precision_h_m`, `hdop`, `nb_positions` |
| Essence et diamètre à 1,30 m par tige | `arbres.essence_arbre`, `dbh_cm`, `dbh_source` (vidéo ou compas) |
| Position des arbres | `arbres.azimut`, `distance_m`, horizontale (`azimut.distance_horizontale`, `numerotation`) |
| État | `arbres.statut` (vivant, mort, chablis, coupe) |
| Seuil de précomptage | `placettes.seuil_diam_cm`, 7,5 par défaut |
| Hauteurs et houppiers, pour le contrôle contre le MNH | `arbres.h_m`, `h_source`, `houppiers` |

## 3. Ce qui manque

1. **Origine de la tige.** Il faut un champ par tige, `arbres.origine`, avec le domaine `franc_pied`, `rejet` et `inconnue` (défaut `inconnue`).
   * Les tiges d'une même cépée doivent pouvoir se rattacher entre elles, par `arbres.cepee_id` (texte, vide pour un franc-pied).
   * La saisie se fait dans Groma, en un geste par arbre, gants aux mains, comme l'essence.
   * La vidéo ne décide pas de l'origine : c'est l'opérateur qui la donne, et rien n'est inventé.
   * Usage : la part de taillis par placette (ADR 0007), et la répartition des rejets par classe de diamètre.
2. **Couvert des strates.** Il faut un champ par placette pour chacune des quatre strates, `placettes.couvert_strate_1` à `couvert_strate_4`, en dixièmes (0 à 10, entiers).
   * Les bornes des strates ne se calculent pas sur le terrain. Ce sont les quarts de la hauteur potentielle, `h_pot`, que typopeuplement fournit au pixel du centre.
   * Le projet préparé par nemeton doit donc porter `h_pot`, et les bornes affichées dans Groma : un champ `placettes.h_pot_m`, en lecture seule, origine `typopeuplement`. Ce champ peut rester vide.
   * Si `h_pot` est vide, les bornes se donnent à la main. Il faut alors les noter dans `placettes.strate_bornes_m` (texte « a;b;c »).
3. **Perches.** Il faut une sous-placette optionnelle pour les tiges sous le seuil de précomptage :
   * `placettes.perches_relevees` (booléen) ;
   * `rayon_perches_m` (par exemple 6) ;
   * `seuil_perches_cm` (par exemple 2,5).

   Les perches sont des arbres de `arbres`, marqués par `arbres.sous_placette = 'perches'`. Le brief actuel exclut les arbres sous le seuil (« Pas d'arbres sous le seuil de diamètre ») : cette exclusion se lève pour la sous-placette seulement, quand elle est relevée.
4. **Objet de la placette.** Il faut un champ `placettes.objet`, avec le domaine `inventaire` (défaut) ou `calibration_lidar`.
   * Une placette de calibration impose : le centre au fix RTK (`qualite_gnss = fix`), l'origine renseignée pour chaque tige, le couvert des strates, et le diamètre au compas sur un sous-échantillon (voir 5).
   * Le contrôle qualité de Groma signale ce qui manque avant la fin de la placette.
5. **Diamètres de référence.** Sur les placettes de calibration, il faut mesurer au compas (`dbh_source = mesure`) au moins les arbres limites, que Groma signale déjà. Un sous-échantillon fixe est à décider par Pascal.
   * Le rapport de qualité donne, pour la placette, le biais et l'écart type entre la vidéo et le compas.
   * **Préalable** : le banc d'essai (`benchmark/`) doit avoir tourné sur une placette réelle avant toute calibration. Aujourd'hui, aucune placette réelle n'a été mesurée.
6. **Contrôle des coupes.** Il faut un champ `placettes.coupe_recente`, avec le domaine `non`, `oui` et `inconnu` : une coupe constatée sur le terrain depuis le vol LiDAR HD.
   * L'opérateur le saisit, et nemeton ou typopeuplement le recoupe avec le MNH.
   * Une placette coupée depuis le vol est exclue de la calibration (ADR 0010, « sans coupe détectée entre relevé et vol »).
7. **Placement des placettes.** Pour une campagne de calibration, nemeton génère le plan. Il doit couvrir les types de peuplement et les classes de hauteur de la carte de typopeuplement, et pas seulement le plan GRTS d'inventaire. Ce point est hors de Groma : un brief à nemetonshiny suivra si Pascal retient cette voie. Groma n'a qu'à lire le plan.

## 4. Contraintes

* **Le schéma n'a qu'une source**, `inventaire_video.schema.json` (règle 3 du CLAUDE.md de Groma). Python, Kotlin et le brief nemeton suivent. Tout ajout est optionnel : un GeoPackage 1.7.0 reste lisible.
* La numérotation ne change pas.
* Le rapprochement entre l'état provisoire et l'état définitif ne perd jamais un attribut saisi (règle 5) : `origine`, `cepee_id`, les couverts et `coupe_recente` passent dans le test dédié.
* Les noms de champs suivent la convention NMT : snake_case sans accent, 30 caractères au plus.
* nemeton lit ces champs dans `importer_inventaire_video()`. Un brief vers nemeton est à écrire par Groma, comme d'habitude, dans `briefs/vers-nemeton/`.

## 5. Critères d'acceptation

* Le schéma porte les champs du § 3, avec leurs domaines. Les tests Python et Kotlin sont verts. Un GeoPackage 1.7.0 s'ouvre sans erreur.
* Dans l'application, l'origine se saisit en un geste par arbre, et les couverts en dixièmes par placette.
* Le contrôle qualité bloque la clôture d'une placette `calibration_lidar` incomplète, en disant ce qui manque.
* Le rapport de qualité donne le biais et l'écart type entre la vidéo et le compas sur les arbres mesurés au compas.
* Un cas de test de rapprochement conserve `origine` et `cepee_id`.

## 6. Hors périmètre

* La génération du plan de calibration (nemeton et nemetonshiny).
* L'appariement des arbres au MNH (lidaRtRee, côté typopeuplement).
* Le modèle de surface terrière (typopeuplement, mission 020).
