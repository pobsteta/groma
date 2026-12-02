"""LiDAR calibration plots (schema 1.8.0, mission 136): borderline trees, tape sub-sample,
closing check and video/tape diameter report.

Pure functions over plain dicts (rows of ``placettes``, ``centres_mesures``, ``arbres``,
``detections``), mirrored line for line by ``groma.core.Calibration`` (Kotlin); the shared cases
are in ``fixtures/calibration``.

Rules
-----
* **Borderline tree** (brief 2026-11-30, § 3.5; ``docs/brief.md``, "Arbres limites"): the video
  diameter lies in ``[seuil, seuil + MARGE_SEUIL_CM]`` or the tree stands at
  ``rayon - MARGE_BORD_M`` or farther from the centre. The brief leaves the exact values to
  Pascal ("seuil + 2 à 3 cm", "moins de 0,5 m du rayon"): the wider ones are taken, so that
  no doubtful tree escapes the tape. **Confirmed by Pascal on 2026-12-02** (current values kept).
* **Tape sub-sample** (decision of Pascal, 2026-12-01): the borderline trees plus one tree out of
  five in numbering order (systematic draw). Numbers sort numerically, numbers before text; the
  draw starts at the first tree and takes ranks 1, 6, 11... (indices 0, 5, 10), hence
  ``ceil(n / 5)`` trees: when ``n`` is not a multiple of five the extra tree is measured, never
  dropped (the more cautious reading: one measures more, never less). A prudent reading of "one tree
  out of five", **not a decision of Pascal**.
* **Closing**: a ``calibration_lidar`` plot closes only if the centre is RTK ``fix``, every stem
  has its origin, the four covers are given and the sub-sample is measured with the tape
  (``dbh_source == 'mesure'``). The messages say what is missing.
"""

from __future__ import annotations

import math
import statistics
from dataclasses import dataclass, field
from typing import Mapping, Sequence

MARGE_SEUIL_CM = 3.0
MARGE_BORD_M = 0.5
PAS_SOUS_ECHANTILLON = 5
STRATES = (1, 2, 3, 4)
ORIGINES_DONNEES = ("franc_pied", "rejet")
MAX_CITES = 10


def numero(arbre: Mapping) -> str | None:
    """Tree number: ``tree_id``, else ``num_provisoire`` (blank counts as absent)."""
    for k in ("tree_id", "num_provisoire"):
        v = arbre.get(k)
        if isinstance(v, str) and v.strip():
            return v
    return None


def cle_numero(n: str) -> tuple:
    """Numbering order: numeric when numeric, numbers before text ("2" before "10")."""
    return (0, int(n), "") if n.isdigit() else (1, 0, n)


def _vide(v) -> bool:
    return v is None or (isinstance(v, str) and not v.strip()) or (isinstance(v, float) and math.isnan(v))


def est_perche(arbre: Mapping) -> bool:
    return arbre.get("sous_placette") == "perches"


def arbres_inventaire(arbres: Sequence[Mapping]) -> list[Mapping]:
    """Trees of the main inventory in numbering order: no false positive, no tree still to be
    verified, no pole, and a number."""
    ok = [
        a
        for a in arbres
        if a.get("etat_detection") not in ("faux_positif", "a_verifier") and not est_perche(a) and numero(a)
    ]
    return sorted(ok, key=lambda a: cle_numero(numero(a)))  # type: ignore[arg-type]


def est_limite(arbre: Mapping, seuil_diam_cm: float, rayon_m: float) -> bool:
    """Borderline tree. The video estimate (``dbh_estime_cm``) is preferred to ``dbh_cm`` so that
    a tape measure does not make the tree leave the group it was drawn in."""
    d = arbre.get("dbh_estime_cm")
    if _vide(d):
        d = arbre.get("dbh_cm")
    if not _vide(d) and seuil_diam_cm <= d <= seuil_diam_cm + MARGE_SEUIL_CM:
        return True
    dist = arbre.get("distance_m")
    return not _vide(dist) and dist >= rayon_m - MARGE_BORD_M


def arbres_limites(arbres: Sequence[Mapping], seuil_diam_cm: float = 7.5, rayon_m: float = 15.0) -> list[str]:
    return [a["uuid"] for a in arbres_inventaire(arbres) if est_limite(a, seuil_diam_cm, rayon_m)]


def sous_echantillon_compas(arbres: Sequence[Mapping], seuil_diam_cm: float = 7.5, rayon_m: float = 15.0) -> list[str]:
    """Uuids to measure with the tape, in numbering order: borderline trees + one in five."""
    inv = arbres_inventaire(arbres)
    choisis = {a["uuid"] for i, a in enumerate(inv) if i % PAS_SOUS_ECHANTILLON == 0}
    choisis |= {a["uuid"] for a in inv if est_limite(a, seuil_diam_cm, rayon_m)}
    return [a["uuid"] for a in inv if a["uuid"] in choisis]


@dataclass
class ControleCalibration:
    """``manques`` block the closing; ``avertissements`` do not."""

    applicable: bool = True
    manques: list[str] = field(default_factory=list)
    avertissements: list[str] = field(default_factory=list)
    limites: list[str] = field(default_factory=list)
    sous_echantillon: list[str] = field(default_factory=list)

    @property
    def complet(self) -> bool:
        return not self.manques


def _liste(noms: Sequence[str]) -> str:
    noms = list(noms)
    court = ", ".join(noms[:MAX_CITES])
    return court + (f" (+ {len(noms) - MAX_CITES})" if len(noms) > MAX_CITES else "")


def _entier(v) -> int | None:
    if _vide(v):
        return None
    try:
        return int(v)
    except (TypeError, ValueError):
        return None


def controler_calibration(
    placette: Mapping, centre: Mapping | None, arbres: Sequence[Mapping]
) -> ControleCalibration:
    """Closing check of one plot. ``centre``: the latest row of ``centres_mesures`` (highest fid),
    ``arbres``: rows of ``arbres`` of the plot, each optionally with ``dbh_estime_cm``."""
    if placette.get("objet") != "calibration_lidar":
        return ControleCalibration(applicable=False)
    c = ControleCalibration()
    seuil = placette.get("seuil_diam_cm")
    rayon = placette.get("rayon_m")
    seuil = 7.5 if _vide(seuil) else float(seuil)
    rayon = 15.0 if _vide(rayon) else float(rayon)

    qualite = None if centre is None else centre.get("qualite_gnss")
    if centre is None:
        c.manques.append("Centre non mesuré : le centre doit être mesuré au RTK (fix).")
    elif qualite != "fix":
        c.manques.append(f"Centre non mesuré au RTK fixe (qualité : {qualite or 'inconnue'}) : refaire la mesure en fix.")

    stems = [a for a in arbres if a.get("etat_detection") != "faux_positif"]
    sans_origine = [numero(a) or str(a.get("uuid")) for a in stems if a.get("origine") not in ORIGINES_DONNEES]
    if sans_origine:
        c.manques.append(f"Origine non donnée pour {len(sans_origine)} tige(s) : {_liste(sans_origine)}.")
    rejets_sans_cepee = [numero(a) or str(a.get("uuid")) for a in stems if a.get("origine") == "rejet" and _vide(a.get("cepee_id"))]
    if rejets_sans_cepee:
        c.avertissements.append(f"Rejet sans cépée renseignée : {_liste(rejets_sans_cepee)}.")

    absents, hors = [], []
    for k in STRATES:
        v = placette.get(f"couvert_strate_{k}")
        if _entier(v) is None:
            absents.append(f"strate {k}")
        elif not 0 <= _entier(v) <= 10:  # type: ignore[operator]
            hors.append(f"strate {k}")
    if absents:
        c.manques.append(f"Couvert non donné : {', '.join(absents)} (dixièmes, de 0 à 10).")
    if hors:
        c.manques.append(f"Couvert hors de 0 à 10 : {', '.join(hors)}.")
    if _vide(placette.get("h_pot_m")) and _vide(placette.get("strate_bornes_m")):
        c.avertissements.append("Bornes des strates inconnues : h_pot_m vide, strate_bornes_m non notées.")

    if _entier(placette.get("perches_relevees")) == 1:
        for col, nom in (("rayon_perches_m", "rayon des perches"), ("seuil_perches_cm", "seuil des perches")):
            if _vide(placette.get(col)):
                c.manques.append(f"Perches relevées mais {nom} non donné ({col}).")

    c.limites = arbres_limites(arbres, seuil, rayon)
    c.sous_echantillon = sous_echantillon_compas(arbres, seuil, rayon)
    par_uuid = {a["uuid"]: a for a in arbres}
    non_mesures = [numero(par_uuid[u]) or u for u in c.sous_echantillon if par_uuid[u].get("dbh_source") != "mesure"]
    if non_mesures:
        c.manques.append(
            f"Diamètre au compas manquant pour {len(non_mesures)} arbre(s) du sous-échantillon "
            f"(arbres limites + un sur cinq) : {_liste(non_mesures)}."
        )

    coupe = placette.get("coupe_recente")
    if coupe == "oui":
        c.avertissements.append("Coupe constatée depuis le vol LiDAR : placette exclue de la calibration.")
    elif _vide(coupe) or coupe == "inconnu":
        c.avertissements.append("Coupe récente non renseignée (coupe_recente).")
    return c


@dataclass
class RapportDiametres:
    """Video minus tape, in cm, on the trees measured with the tape that the video also saw."""

    n: int
    biais_cm: float | None
    ecart_type_cm: float | None
    ecarts_cm: list[float] = field(default_factory=list)
    sans_video: int = 0


def rapport_diametres(arbres: Sequence[Mapping], detections: Sequence[Mapping]) -> RapportDiametres:
    """Bias (mean of video - tape) and standard deviation (n - 1) of the diameters.

    Tape = ``arbres.dbh_cm`` where ``dbh_source == 'mesure'``; video = ``detections.dbh_cm`` with
    the same ``uuid`` (a tree added by hand has none: counted in ``sans_video``, not compared).
    The standard deviation needs two trees (None otherwise); the bias one.
    """
    video = {d["uuid"]: d.get("dbh_cm") for d in detections if not _vide(d.get("dbh_cm"))}
    ecarts, sans = [], 0
    for a in arbres:
        if a.get("dbh_source") != "mesure" or _vide(a.get("dbh_cm")) or a.get("etat_detection") == "faux_positif":
            continue
        if a["uuid"] in video:
            ecarts.append(float(video[a["uuid"]]) - float(a["dbh_cm"]))
        else:
            sans += 1
    n = len(ecarts)
    return RapportDiametres(
        n=n,
        biais_cm=statistics.fmean(ecarts) if n else None,
        ecart_type_cm=statistics.stdev(ecarts) if n >= 2 else None,
        ecarts_cm=ecarts,
        sans_video=sans,
    )


def controler_placette_gpkg(chemin, plot_id: str) -> tuple[ControleCalibration, RapportDiametres]:
    """Check and report read from an ``inventaire_video.gpkg`` (plain SQLite)."""
    from .gpkg import lire_points

    pl = next((p for p in lire_points(chemin, "placettes", plot_id)), None)
    if pl is None:
        raise KeyError(plot_id)
    centres = lire_points(chemin, "centres_mesures", plot_id)
    centre = max(centres, key=lambda r: r["fid"]) if centres else None
    arbres = lire_points(chemin, "arbres", plot_id)
    detections = lire_points(chemin, "detections", plot_id)
    estimes = {d["uuid"]: d.get("dbh_cm") for d in detections}
    arbres = [{**a, "dbh_estime_cm": estimes.get(a["uuid"])} for a in arbres]
    return controler_calibration(pl, centre, arbres), rapport_diametres(arbres, detections)
