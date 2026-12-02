"""Mission 136: LiDAR calibration plots (schema 1.8.0, brief 2026-11-30, sections 3 to 5).

Written from the brief and the fiche (decision of Pascal, 2026-12-01: borderline trees + one tree
out of five in numbering order); expected values in ``fixtures/calibration`` are written by hand.
"""
from __future__ import annotations

import json
import re
import shutil
import sqlite3
from pathlib import Path

import pytest

from groma import calibration as cal
from groma.gpkg import charger_schema, lire_points
from groma.numerotation import ParametresNumerotation
from groma.rapprochement import ATTRIBUTS_TERRAIN, ParametresRapprochement, rapprocher

RACINE = Path(__file__).resolve().parents[2]
FIX = RACINE / "fixtures" / "calibration"


def _couche(nom):
    return next(c for c in charger_schema()["couches"] if c["nom"] == nom)


def _col(couche, nom):
    return next(c for c in _couche(couche)["colonnes"] if c["nom"] == nom)


# ---- schema 1.8.0 ----------------------------------------------------------------------------


def test_version_1_8_0():
    assert tuple(int(n) for n in charger_schema()["version"].split(".")[:2]) >= (1, 8)


def test_domaines_du_brief():
    d = charger_schema()["domaines"]
    assert d["origine_tige"] == ["franc_pied", "rejet", "inconnue"]
    assert d["objet_placette"] == ["inventaire", "calibration_lidar"]
    assert d["coupe_recente"] == ["non", "oui", "inconnu"]
    assert d["sous_placette"] == ["perches"]


@pytest.mark.parametrize(
    "couche,nom",
    [("arbres", "origine"), ("arbres", "cepee_id"), ("arbres", "sous_placette")]
    + [("placettes", n) for n in ("objet", "h_pot_m", "strate_bornes_m", "perches_relevees", "rayon_perches_m", "seuil_perches_cm", "coupe_recente")]
    + [("placettes", f"couvert_strate_{k}") for k in (1, 2, 3, 4)],
)
def test_champs_du_brief_presents_optionnels_et_nmt(couche, nom):
    c = _col(couche, nom)
    assert not c.get("requis")
    assert re.fullmatch(r"[a-z0-9_]+", nom) and len(nom) <= 30


def test_defauts_du_brief():
    assert _col("arbres", "origine")["defaut"] == "inconnue"
    assert _col("placettes", "objet")["defaut"] == "inventaire"
    assert _col("placettes", "objet")["domaine"] == "objet_placette"
    assert _col("arbres", "origine")["domaine"] == "origine_tige"


def test_couverts_en_dixiemes_entiers():
    for k in (1, 2, 3, 4):
        c = _col("placettes", f"couvert_strate_{k}")
        assert (c["type"], c["min"], c["max"]) == ("INTEGER", 0, 10)


def test_h_pot_en_lecture_seule_origine_typopeuplement():
    c = _col("placettes", "h_pot_m")
    assert c["lecture_seule"] is True and c["origine"] == "typopeuplement"


def test_aucun_nom_de_colonne_au_dela_de_30_caracteres():
    assert max(len(c["nom"]) for l in charger_schema()["couches"] for c in l["colonnes"]) <= 30


# ---- a 1.7.0 GeoPackage stays readable --------------------------------------------------------


@pytest.fixture
def gpkg_17(tmp_path):
    dst = tmp_path / "inventaire_video.gpkg"
    shutil.copy(RACINE / "fixtures" / "schema_1_7_0" / "inventaire_video.gpkg", dst)
    return dst


def test_fixture_17_na_aucun_champ_1_8(gpkg_17):
    cx = sqlite3.connect(gpkg_17)
    assert "objet" not in [r[1] for r in cx.execute("PRAGMA table_info(placettes)")]
    assert "origine" not in [r[1] for r in cx.execute("PRAGMA table_info(arbres)")]


def test_gpkg_17_relu_sans_erreur(gpkg_17):
    assert len(lire_points(gpkg_17, "placettes")) == 2
    assert len(lire_points(gpkg_17, "arbres")) == 18


def test_gpkg_17_controle_non_applicable_et_rapport_calculable(gpkg_17):
    plot = lire_points(gpkg_17, "placettes")[0]["plot_id"]
    controle, rapport = cal.controler_placette_gpkg(gpkg_17, plot)
    assert controle.applicable is False and controle.complet
    assert rapport.n >= 0


def test_gpkg_17_ecriture_telephone_toujours_possible(gpkg_17):
    from groma import gpkg

    gpkg.mettre_a_jour_etat(gpkg_17, lire_points(gpkg_17, "placettes")[0]["plot_id"], "provisoire")


def test_gpkg_neuf_porte_les_champs_et_les_defauts(tmp_path):
    gpd = pytest.importorskip("geopandas")
    from shapely.geometry import Point

    from groma.gpkg import creer_gpkg

    p = gpd.GeoDataFrame({"plot_id": ["P1"]}, geometry=[Point(850000, 6690000)], crs=2154)
    chemin = creer_gpkg(tmp_path / "n.gpkg", p)
    ligne = lire_points(chemin, "placettes")[0]
    assert ligne["objet"] == "inventaire"
    assert ligne["couvert_strate_1"] is None and ligne["coupe_recente"] is None
    cols = [r[1] for r in sqlite3.connect(chemin).execute("PRAGMA table_info(arbres)")]
    assert {"origine", "cepee_id", "sous_placette"} <= set(cols)


# ---- borderline trees and tape sub-sample ------------------------------------------------------


def _cas(fichier):
    return json.loads((FIX / fichier).read_text("utf-8"))["cas"]


@pytest.mark.parametrize("cas", _cas("01_sous_echantillon.json"), ids=lambda c: c["nom"])
def test_limites_et_sous_echantillon_des_fixtures(cas):
    assert cal.arbres_limites(cas["arbres"], cas["seuil_diam_cm"], cas["rayon_m"]) == [
        u for u in [a["uuid"] for a in cal.arbres_inventaire(cas["arbres"])] if u in cas["limites"]
    ]
    assert set(cal.arbres_limites(cas["arbres"], cas["seuil_diam_cm"], cas["rayon_m"])) == set(cas["limites"])
    assert cal.sous_echantillon_compas(cas["arbres"], cas["seuil_diam_cm"], cas["rayon_m"]) == cas["sous_echantillon"]


def test_ordre_de_numerotation_numerique_puis_texte():
    ordre = sorted(["10", "2", "A1", "1", "V1"], key=cal.cle_numero)
    assert ordre == ["1", "2", "10", "A1", "V1"]


# ---- closing check -----------------------------------------------------------------------------


def _placette(**kw):
    base = {"plot_id": "P1", "objet": "calibration_lidar", "rayon_m": 15.0, "seuil_diam_cm": 7.5,
            "couvert_strate_1": 2, "couvert_strate_2": 4, "couvert_strate_3": 6, "couvert_strate_4": 0,
            "h_pot_m": 28.0, "coupe_recente": "non"}
    base.update(kw)
    return base


def _arbres(n=5, **kw):
    return [{"uuid": f"u{i}", "tree_id": str(i), "dbh_cm": 30.0, "distance_m": 5.0, "origine": "franc_pied",
             "dbh_source": "mesure" if i == 1 else "estime", **kw} for i in range(1, n + 1)]


FIX_RTK = {"fid": 1, "qualite_gnss": "fix"}


def test_placette_complete_se_cloture():
    c = cal.controler_calibration(_placette(), FIX_RTK, _arbres())
    assert c.applicable and c.complet and c.manques == []
    assert c.sous_echantillon == ["u1"]


def test_placette_d_inventaire_non_concernee():
    c = cal.controler_calibration(_placette(objet="inventaire"), None, [])
    assert c.applicable is False and c.complet
    c = cal.controler_calibration({"plot_id": "P1"}, None, [])  # 1.7.0: no `objet`
    assert c.applicable is False


@pytest.mark.parametrize("centre,mot", [(None, "Centre non mesuré"), ({"fid": 1, "qualite_gnss": "float"}, "float"), ({"fid": 1, "qualite_gnss": "telephone"}, "telephone")])
def test_centre_pas_au_fix_bloque(centre, mot):
    c = cal.controler_calibration(_placette(), centre, _arbres())
    assert not c.complet and any("RTK" in m and mot in m for m in c.manques)


def test_origine_manquante_bloque_et_cite_les_tiges():
    arbres = _arbres()
    arbres[1]["origine"] = None
    arbres[2]["origine"] = "inconnue"
    c = cal.controler_calibration(_placette(), FIX_RTK, arbres)
    msg = [m for m in c.manques if m.startswith("Origine")]
    assert len(msg) == 1 and "2 tige(s)" in msg[0] and "2" in msg[0] and "3" in msg[0]


def test_faux_positif_n_exige_pas_d_origine():
    arbres = _arbres() + [{"uuid": "uf", "tree_id": "F1", "etat_detection": "faux_positif", "origine": None}]
    assert cal.controler_calibration(_placette(), FIX_RTK, arbres).complet


@pytest.mark.parametrize("k", [1, 2, 3, 4])
def test_couvert_manquant_bloque_et_dit_la_strate(k):
    c = cal.controler_calibration(_placette(**{f"couvert_strate_{k}": None}), FIX_RTK, _arbres())
    assert any(f"strate {k}" in m and "Couvert" in m for m in c.manques)


def test_couvert_zero_est_une_valeur_donnee_et_onze_est_refuse():
    assert cal.controler_calibration(_placette(couvert_strate_4=0), FIX_RTK, _arbres()).complet
    c = cal.controler_calibration(_placette(couvert_strate_4=11), FIX_RTK, _arbres())
    assert any("hors de 0 à 10" in m for m in c.manques)


def test_sous_echantillon_non_mesure_bloque_et_liste_les_arbres():
    arbres = _arbres(7)
    arbres[0]["dbh_source"] = "estime"
    arbres[5]["dbh_source"] = "estime"  # tree 6, systematic rank 6
    c = cal.controler_calibration(_placette(), FIX_RTK, arbres)
    msg = [m for m in c.manques if "compas" in m]
    assert len(msg) == 1 and "2 arbre(s)" in msg[0] and "1, 6" in msg[0]


def test_arbre_limite_non_mesure_bloque():
    arbres = _arbres()
    arbres[3]["dbh_cm"] = 9.0  # tree 4: borderline, video diameter
    c = cal.controler_calibration(_placette(), FIX_RTK, arbres)
    assert "u4" in c.limites and any("compas" in m and "4" in m for m in c.manques)


def test_perches_relevees_sans_rayon_ni_seuil_bloque():
    c = cal.controler_calibration(_placette(perches_relevees=1), FIX_RTK, _arbres())
    assert sum("Perches" in m for m in c.manques) == 2
    ok = cal.controler_calibration(_placette(perches_relevees=1, rayon_perches_m=6, seuil_perches_cm=2.5), FIX_RTK, _arbres())
    assert ok.complet


def test_avertissements_ne_bloquent_pas():
    c = cal.controler_calibration(_placette(h_pot_m=None, coupe_recente="oui"), FIX_RTK, _arbres())
    assert c.complet and any("exclue de la calibration" in a for a in c.avertissements)
    assert any("Bornes des strates" in a for a in c.avertissements)
    r = _arbres()
    r[0]["origine"] = "rejet"
    c = cal.controler_calibration(_placette(), FIX_RTK, r)
    assert c.complet and any("cépée" in a for a in c.avertissements)
    r[0]["cepee_id"] = "C1"
    assert not any("cépée" in a for a in cal.controler_calibration(_placette(), FIX_RTK, r).avertissements)


def test_perche_exige_une_origine_mais_pas_de_compas():
    arbres = _arbres() + [{"uuid": "up", "tree_id": "p1", "dbh_cm": 3.0, "sous_placette": "perches", "origine": None}]
    c = cal.controler_calibration(_placette(), FIX_RTK, arbres)
    assert any(m.startswith("Origine") for m in c.manques)
    assert "up" not in c.sous_echantillon


# ---- video / tape report -----------------------------------------------------------------------


@pytest.mark.parametrize("cas", _cas("02_rapport_diametres.json"), ids=lambda c: c["nom"])
def test_rapport_biais_et_ecart_type(cas):
    r = cal.rapport_diametres(cas["arbres"], cas["detections"])
    assert r.n == cas["n"] and r.sans_video == cas["sans_video"]
    for obtenu, attendu in ((r.biais_cm, cas["biais_cm"]), (r.ecart_type_cm, cas["ecart_type_cm"])):
        assert (obtenu is None) if attendu is None else obtenu == pytest.approx(attendu, abs=1e-6)


# ---- rapprochement keeps the new attributes (rule 5) --------------------------------------------

P1 = (1004.242641, 2004.242641)  # azimuth 45 deg, 6 m from (1000, 2000)
P2 = (992.0, 2000.0)


def _prov(uuid, tree_id, pos, dbh, **kw):
    base = {"uuid": uuid, "plot_id": "P01", "tree_id": tree_id, "dbh_cm": dbh, "dbh_source": "estime", "statut": "vivant",
            "etat_detection": "provisoire", "methode": "embarque", "h_m": None, "h_source": "aucune", "essence_arbre": None,
            "qualite": None, "notes": None, "photos": None, "x": pos[0], "y": pos[1]}
    base.update(kw)
    return base


def _run(prov, defs):
    n = iter(range(100))
    return rapprocher(prov, defs, (1000.0, 2000.0), 0.0, ParametresNumerotation(20.0, 7.5, "deg", 1.0),
                      ParametresRapprochement(tolerance_m=0.5), generer_uuid=lambda: f"n{next(n)}")


def _def(pos, dbh):
    return {"plot_id": "P01", "dbh_cm": dbh, "methode": "classique", "x": pos[0], "y": pos[1]}


def test_nouveaux_attributs_dans_attributs_terrain():
    assert {"origine", "cepee_id", "sous_placette"} <= set(ATTRIBUTS_TERRAIN)


def test_rapprochement_conserve_origine_et_cepee_id():
    prov = [_prov("u1", "1", P1, 30.0, origine="rejet", cepee_id="C7"), _prov("u2", "2", P2, 20.0, origine="franc_pied")]
    res = _run(prov, [_def(P1, 31.0), _def(P2, 21.0)])
    a = {x["uuid"]: x for x in res.arbres}
    assert (a["u1"]["origine"], a["u1"]["cepee_id"]) == ("rejet", "C7")
    assert a["u2"]["origine"] == "franc_pied" and a["u2"].get("cepee_id") in (None, "")


def test_rapprochement_arbre_non_retrouve_garde_origine_et_cepee_id():
    prov = [_prov("u1", "1", P1, 30.0, origine="rejet", cepee_id="C7")]
    res = _run(prov, [])
    (a,) = res.arbres
    assert a["etat_detection"] == "a_verifier" and (a["origine"], a["cepee_id"]) == ("rejet", "C7")


def test_origine_seule_empeche_de_perdre_un_arbre_sorti_de_l_inventaire():
    # Matched with a detection outside the radius, no number, no attribute but its origin: it is the only
    # reason to keep it (without ``origine`` in ``_a_attributs_terrain`` the tree is dropped).
    loin = (1030.0, 2000.0)
    prov = [_prov("u1", None, loin, 30.0, origine="franc_pied")]
    res = _run(prov, [_def(loin, 30.0)])
    assert [a["uuid"] for a in res.arbres] == ["u1"]
    assert res.arbres[0]["etat_detection"] == "a_verifier" and res.arbres[0]["origine"] == "franc_pied"


def test_origine_inconnue_ne_retient_pas_un_arbre_sorti_de_l_inventaire():
    # Counter-proof: with no origin given (or "inconnue") the same tree leaves, as before 1.8.0.
    loin = (1030.0, 2000.0)
    for origine in (None, "inconnue"):
        res = _run([_prov("u1", None, loin, 30.0, origine=origine)], [_def(loin, 30.0)])
        assert res.arbres == []


def test_cepee_seule_retient_un_arbre_sorti_de_l_inventaire():
    loin = (1030.0, 2000.0)
    res = _run([_prov("u1", None, loin, 30.0, cepee_id="C7")], [_def(loin, 30.0)])
    assert [a["uuid"] for a in res.arbres] == ["u1"]


def test_perche_traversee_sans_numerotation_ni_alerte():
    perche = _prov("up", "p1", (1001.0, 2001.0), 3.0, sous_placette="perches", origine="franc_pied", etat_detection="provisoire")
    res = _run([_prov("u1", "1", P1, 30.0), perche], [_def(P1, 31.0)])
    a = {x["uuid"]: x for x in res.arbres}
    assert a["up"]["tree_id"] == "p1" and a["up"]["sous_placette"] == "perches" and a["up"]["etat_detection"] == "provisoire"
    assert a["u1"]["tree_id"] == "1"  # the numbering of the inventory ignores poles
    assert "up" not in res.non_retrouves and "up" not in [t[0] for t in res.numeros_modifies]


def test_aller_retour_gpkg_origine_cepee_couverts(tmp_path):
    """The new columns written in a GeoPackage come back unchanged through the plain-SQLite reader."""
    gpd = pytest.importorskip("geopandas")
    from shapely.geometry import Point

    from groma.gpkg import creer_gpkg, encoder_point

    p = gpd.GeoDataFrame({"plot_id": ["P1"], "objet": ["calibration_lidar"], "couvert_strate_1": [3], "couvert_strate_2": [10],
                          "couvert_strate_3": [0], "couvert_strate_4": [5], "coupe_recente": ["non"]},
                         geometry=[Point(850000, 6690000)], crs=2154)
    chemin = creer_gpkg(tmp_path / "n.gpkg", p)
    with sqlite3.connect(chemin) as cx:
        cx.execute("INSERT INTO arbres (geom, plot_id, tree_id, uuid, origine, cepee_id, sous_placette) VALUES (?, 'P1', '1', 'u1', 'rejet', 'C1', 'perches')",
                   (encoder_point(850001, 6690001),))
    pl = lire_points(chemin, "placettes")[0]
    assert (pl["objet"], pl["couvert_strate_1"], pl["couvert_strate_2"], pl["couvert_strate_3"], pl["couvert_strate_4"], pl["coupe_recente"]) == ("calibration_lidar", 3, 10, 0, 5, "non")
    (a,) = lire_points(chemin, "arbres")
    assert (a["origine"], a["cepee_id"], a["sous_placette"]) == ("rejet", "C1", "perches")


def test_declencheur_de_mise_a_jour_ne_touche_pas_origine(tmp_path):
    """A re-run of the video (detections update) never erases what the operator gave."""
    gpd = pytest.importorskip("geopandas")
    from shapely.geometry import Point

    from groma.gpkg import creer_gpkg, ecrire_detections

    p = gpd.GeoDataFrame({"plot_id": ["P1"]}, geometry=[Point(850000, 6690000)], crs=2154)
    chemin = creer_gpkg(tmp_path / "n.gpkg", p)
    d = {"uuid": "u1", "plot_id": "P1", "x": 850003.0, "y": 6690004.0, "num_provisoire": "1", "azimut": 37.0, "distance_m": 5.0,
         "dbh_cm": 30.0, "etat_detection": "provisoire", "methode": "embarque"}
    ecrire_detections(chemin, [d])
    with sqlite3.connect(chemin) as cx:
        cx.execute("UPDATE arbres SET origine = 'rejet', cepee_id = 'C1' WHERE uuid = 'u1'")
    ecrire_detections(chemin, [{**d, "dbh_cm": 31.0}])
    (a,) = lire_points(chemin, "arbres")
    assert (a["origine"], a["cepee_id"], a["dbh_cm"]) == ("rejet", "C1", 31.0)


def test_perche_sans_numero_n_entre_pas_en_collision_avec_une_perche_deja_numerotee():
    p1 = _prov("up1", "P1", (1001.0, 2001.0), 3.0, sous_placette="perches")
    sans = _prov("up2", None, (1002.0, 2001.0), 3.0, sous_placette="perches")
    sans["num_provisoire"] = None
    res = _run([_prov("u1", "1", P1, 30.0), p1, sans], [_def(P1, 31.0)])
    a = {x["uuid"]: x for x in res.arbres}
    assert a["up1"]["tree_id"] == "P1"
    assert a["up2"]["tree_id"] == "P2"
    ids = [x["tree_id"] for x in res.arbres]
    assert len(ids) == len(set(ids))


def test_sous_echantillon_exclut_les_arbres_a_verifier():
    arbres = [
        {"uuid": f"u{i}", "tree_id": str(i), "dbh_cm": 30.0, "dbh_estime_cm": 30.0, "distance_m": 5.0, "etat_detection": "definitif"}
        for i in range(1, 8)
    ]
    # u1 and u6 are the one-in-five draw (ranks 1 and 6). Marking u1 "a_verifier" removes it from the
    # inventory: the draw restarts on the remaining trees, and u1 is never asked for the tape.
    arbres[0]["etat_detection"] = "a_verifier"
    inv = [a["uuid"] for a in cal.arbres_inventaire(arbres)]
    assert "u1" not in inv
    echantillon = cal.sous_echantillon_compas(arbres)
    assert "u1" not in echantillon
    assert echantillon == ["u2", "u7"]
    # a borderline tree still to be verified is not asked either
    arbres[2]["etat_detection"] = "a_verifier"
    arbres[2]["distance_m"] = 14.9
    assert "u3" not in cal.sous_echantillon_compas(arbres) and "u3" not in cal.arbres_limites(arbres)
