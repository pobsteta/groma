# Groma

[![ci](https://github.com/pobsteta/groma/actions/workflows/ci.yml/badge.svg)](https://github.com/pobsteta/groma/actions/workflows/ci.yml)
[![licence](https://img.shields.io/badge/licence-GPL--3.0--or--later-blue)](LICENSE)
[![release](https://img.shields.io/github/v/release/pobsteta/groma?include_prereleases&sort=semver)](https://github.com/pobsteta/groma/releases) [![Méthode](https://img.shields.io/badge/m%C3%A9thode-Imp%C3%A9ratrice-8d6e63)](https://pobsteta.github.io/methode-imperatrice/)

Inventaire forestier sur placette circulaire **par vidéo au smartphone**.
Groma retrouve chaque arbre de la placette, estime son diamètre à 1,30 m,
calcule sa position, le numérote selon une règle fixe, propose le groupe
d'essence (à confirmer par l'opérateur) et renvoie le résultat à nemeton.
Voir [`docs/brief.md`](docs/brief.md).

Le nom vient de la *groma* des arpenteurs romains, plantée en un point
central pour viser les directions autour, comme le récepteur RTK au centre
de la placette. Groma fait partie de la plateforme **Néméton** : le
GeoPackage de terrain est préparé et relu par
[`nemeton`](https://github.com/pobsteta/nemeton) et `nemetonshiny`, les
évolutions demandées à ces paquets sont livrées en briefs (`briefs/`).

> **État : prototype (0.x).** La chaîne est validée sur données
> synthétiques ; l'application Android compile mais n'a pas encore été
> testée sur appareil, et aucune placette réelle n'a été mesurée. Voir
> [`PLAN.md`](PLAN.md).

## Principe

```
nemetonshiny ── prépare le projet QField (inventaire_video.gpkg + rasters)
      │
Téléphone ── QField : centre RTK, cibles, essences
      └─ Groma : vidéo ARCore + profondeur + ArUco
            ├─ contrôle qualité en direct
            ├─ A. calcul embarqué ──► arbres provisoires (saisie des essences)
            └─ paquet <plot>.groma.zip ──► envoi reprenable
                                                │
Serveur Groma (API + worker GPU) ◄──────────────┘
      reconstruction 3D → tranche 1,30 m → cercles → géoréférencement
      → numérotation → hauteurs par houppiers
      └─ B. arbres définitifs + rapport de qualité ──► nemetonshiny
```

| | Où | Quand | Résultat |
|---|---|---|---|
| **A. Embarqué** | téléphone, hors ligne | fin de prise de vue (< 2 min) | contrôle de la prise de vue, arbres **provisoires** |
| **B. Serveur** | PC avec GPU ou machine louée | dès qu'un réseau permet l'envoi | arbres **définitifs** + rapport de qualité |

Le rapprochement provisoire → définitif est fait par nemeton
(`rapprocher_arbres()`), sans perte d'attribut saisi sur le terrain.
Détails : [`docs/architecture.md`](docs/architecture.md).

## Contenu du dépôt

| Dossier | Contenu | Langage | État |
|---|---|---|---|
| [`core/`](core/) | paquet `groma` : numérotation, azimuts, cercles, troncs, géoréférencement, houppiers, MNT, rapprochement, schéma et écriture du GeoPackage | Python | testé |
| [`server/`](server/) | `groma-server` : API FastAPI (envoi reprenable), file de tâches SQLite, pipeline 3D, rapport, image Docker | Python | testé sur données synthétiques |
| [`android/groma-core`](android/groma-core/) | portage de la logique commune (numérotation, cercles, appariement, GeoPackage, contrôle qualité…) | Kotlin/JVM | testé |
| [`android/app`](android/app/) | application Groma : capture ARCore, ArUco, calcul embarqué, envoi | Kotlin/Android | compile (CI), **non testée sur appareil** |
| [`fixtures/`](fixtures/) | cas de test communs aux trois langages (numérotation, rapprochement) | JSON | |
| [`briefs/`](briefs/) | briefs pour `nemeton` et `nemetonshiny`, code R de référence et tests | R, Markdown | |
| [`exemples/`](exemples/) | GeoPackage d'exemple (2 placettes, rasters) et résultat serveur | | passe la chaîne nemeton |
| [`benchmark/`](benchmark/) | comparaison des méthodes aux mesures manuelles | Python | en attente d'une placette réelle |
| [`docs/`](docs/) | [architecture](docs/architecture.md), [terrain](docs/terrain.md) (QField, NTRIP), [serveur](docs/serveur.md), [dépendances et licences](docs/dependances.md) | | |

## Installation et tests

Prérequis : Python ≥ 3.11, JDK ≥ 17 et Gradle 9.8 pour le Kotlin, R avec
`sf` et `testthat` pour les tests R, SDK Android pour l'application.

```bash
# Python
python -m venv .venv && . .venv/bin/activate
pip install -e "core[dev]" -e "server[dev]"
pytest core server benchmark

# Kotlin (logique commune, sans SDK Android)
cd android && gradle :groma-core:test

# Application Android (SDK Android requis : ANDROID_HOME ou local.properties)
cd android && gradle :app:assembleDebug

# R : numérotation sur les cas communs
GROMA_FIXTURES=$PWD/fixtures/numerotation Rscript -e 'source("briefs/vers-nemeton/R/numerotation.R"); testthat::test_file("briefs/vers-nemeton/tests/test-numerotation.R")'

# R : intégration avec nemeton sur le GeoPackage d'exemple
NEMETON_SRC=/chemin/vers/nemeton GROMA_RACINE=$PWD Rscript -e 'testthat::test_file("briefs/vers-nemeton/tests/test-integration-gpkg.R")'

# Regénérer l'exemple et les cas communs
python exemples/creer_exemple.py
python fixtures/numerotation/generer.py && python fixtures/rapprochement/generer.py
```

## Serveur

```bash
# Image publiée à chaque version
docker pull ghcr.io/pobsteta/groma-server:latest

# Ou construite localement, API + worker
GROMA_JETON=secret docker compose -f server/docker-compose.yml up -d
```

Configuration, GPU (COLMAP CUDA, VGGT, SAM 2) et stockage S3 :
[`docs/serveur.md`](docs/serveur.md).

## Intégration continue et versions

**Tests** (`.github/workflows/ci.yml`), à chaque PR et à chaque push sur
`main` :

| Job | Vérifie |
|---|---|
| `version` | toutes les parties portent `VERSION`, journal à jour |
| `python` | `pytest core server benchmark` sous Python 3.11 et 3.12 |
| `kotlin` | `gradle :groma-core:test` |
| `android-app` | `gradle :app:assembleDebug`, APK de debug en artefact |
| `r` | numérotation R sur les cas communs et intégration avec `nemeton` |
| `docker` | construction de l'image serveur |

**Versions**, comme nemeton : une seule pour tout le dépôt, `AAAA.M.N` (tags
`vAAAA.M.N`), mois sans zéro, `N` repart à 1 chaque mois. La source unique est
le fichier `VERSION`, recopié dans les deux `pyproject.toml`, les deux
`__init__.py` et `android/app/build.gradle.kts` (la CI vérifie l'accord).
Entre deux versions, il porte `AAAA.M.N.9000` (`N` = dernière publiée) et
**une fusion ne publie rien**.

**Publication**, quand on la décide :

1. PR : `python3 .github/scripts/version.py set AAAA.M.N`, plus l'entrée
   `## AAAA.M.N` en tête de `CHANGELOG.md` (elle devient le texte de la release).
2. La fusionner : après la CI verte, `.github/workflows/release.yml` pose le
   tag, crée la release (wheels, sdist, APK signée) puis publie les
   images `ghcr.io/pobsteta/groma-server:AAAA.M.N` (et `AAAA.M`, `latest`) et
   `groma-worker-gpu`. En cas d'échec : « Re-run failed jobs » (ou relancer
   le job en échec) ; les fichiers manquants rejoignent la release.
3. PR de retour : `version.py set AAAA.M.N.9000`.

Les PR sont fusionnées en *squash* : le titre de la PR devient le commit et
suit [Conventional Commits](https://www.conventionalcommits.org/fr/)
(vérifié par `pr-title.yml`).

Secrets facultatifs du dépôt :

| Secret | Usage |
|---|---|
| `GROMA_KEYSTORE_BASE64`, `GROMA_KEYSTORE_PASSWORD`, `GROMA_KEY_ALIAS`, `GROMA_KEY_PASSWORD` | signature de l'APK de release |

**Signature de l'APK.** Les quatre secrets `GROMA_KEY*` sont configurés
depuis le 13/10/2026 (clé RSA 4096, alias `groma`, empreinte SHA-256
`C9:DE:5B:DF:…:EC:C4:50:12`). La clé et ses mots de passe sont chez le
mainteneur, hors du dépôt : `~/.config/groma/groma-release.jks` et
`~/.config/groma/signature.env`. **Il faut en garder une copie de
sauvegarde** : sans cette clé, plus aucune mise à jour de l'application ne
s'installe par-dessus la précédente. APK signée en local :

```bash
set -a; . ~/.config/groma/signature.env; set +a
cd android && gradle :app:assembleRelease
```

Sans la clé, la release ne reçoit aucune APK (le job `android` échoue). Une
APK de debug (build local) n'est pas signée avec la même clé : Android refuse
de la mettre à jour avec une APK de release. Dans ce cas, **rendre d'abord les
données** de terrain : elles sont sur le téléphone.

Dependabot propose chaque mois les mises à jour des actions, des
dépendances Python et Gradle et de l'image de base Docker.

## Contribuer

Règles du projet (une seule source pour le schéma, numérotation identique
en Python, Kotlin et R, aucune modification directe de nemeton…) :
[`CLAUDE.md`](CLAUDE.md). Code et commentaires en anglais, documentation et
noms de champs en français.

## Licence

[GPL-3.0-or-later](LICENSE), comme nemeton.
Les licences des dépendances sont recensées dans
[`docs/dependances.md`](docs/dependances.md).
