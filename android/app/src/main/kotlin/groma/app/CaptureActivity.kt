package groma.app

import android.media.Image
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.ar.core.Config
import android.net.Uri
import android.os.StatFs
import com.google.ar.core.Frame
import com.google.ar.core.PlaybackStatus
import com.google.ar.core.RecordingConfig
import com.google.ar.core.RecordingStatus
import com.google.ar.core.Session
import com.google.ar.core.Track
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import groma.core.ImageYuv
import groma.core.CleProjet
import groma.core.ControleQualite
import groma.core.EchantillonPrise
import groma.core.FilmCapture
import groma.core.GeoPackage
import groma.core.Rayon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.objdetect.ArucoDetector
import org.opencv.objdetect.Objdetect
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.hypot

/**
 * Capture of one plot: ARCore tracking + depth, ArUco targets (OpenCV), live
 * quality alerts, key-frame recording, then verdict and provisional computation.
 */
class CaptureActivity : AppCompatActivity(), GLSurfaceView.Renderer {
    private lateinit var session: Session
    /** Set when ARCore could not start: the GL thread then draws nothing (mission 036). */
    @Volatile private var arIndisponible = false
    private lateinit var vue: GLSurfaceView
    private lateinit var etat: TextView
    private lateinit var alerte: TextView
    private val fond = RenduFond()
    private lateinit var cq: ControleQualite
    private val calcul = CalculEmbarque()
    private lateinit var projet: Projet
    private lateinit var plotId: String
    private lateinit var enregistreur: EnregistreurPaquet
    private lateinit var travail: File
    private var dernierCle: FloatArray? = null
    private var tDernierCle = 0.0
    private val ciblesVues = HashMap<String, Int>()

    // Mission 036. Replay: only in the smoke build, from the film given as the intent data.
    private var filmRejeu: Uri? = null
    private val rejeu get() = filmRejeu != null
    private var rejeuEngage = false
    private var rejeuTermine = false
    // Recording: one attempt per capture; the file is never part of the package.
    private var filmTente = false
    private var filmEnCours: File? = null
    private var identiteAEcrire = false
    private var messageFilm: String? = null
    private val aruco by lazy { ArucoDetector(Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activite_capture)
        appliquerPleinEcran(window, Preferences.reglages(this).pleinEcran)
        OpenCVLoader.initLocal()
        projet = Projet(File(intent.getStringExtra(EXTRA_PROJET)!!))
        filmRejeu = intent.data?.takeIf { FilmCapture.rejeuAutorise(packageName) }
        plotId = intent.getStringExtra(EXTRA_PLOT)!!
        // Mission 035: coverage checked over the plot's radius, not a fixed 20 m.
        cq = ControleQualite.pourRayon(runCatching { projet.parametres(plotId).rayonM }.getOrDefault(15.0))
        travail = File(cacheDir, "capture/" + CleProjet.chemin(projet.projetId, plotId)).apply { deleteRecursively(); mkdirs() }
        enregistreur = EnregistreurPaquet(travail, projet.projetId, plotId)
        vue = findViewById(R.id.vue); etat = findViewById(R.id.etat); alerte = findViewById(R.id.alerte)
        // The camera fills the screen; the overlays stay clear of the system bars.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.surcouche)) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        vue.preserveEGLContextOnPause = true
        vue.setEGLContextClientVersion(2)
        vue.setRenderer(this)
        vue.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        // ARCore may refuse to open (e.g. emulator without camera 0, FatalException): say so and go back to the plot,
        // never crash (mission 036, replay attempt on the API 36.1 emulator).
        session = try {
            Session(this).also {
                it.configure(Config(it).apply {
                    depthMode = if (it.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED
                    focusMode = Config.FocusMode.AUTO
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                })
            }
        } catch (e: Exception) {
            abandonnerAr(e); return
        }
        findViewById<Button>(R.id.terminer).setOnClickListener { terminer() }
    }

    /** ARCore unavailable: message, then back to the plot. Nothing is written, no package and no film. */
    private fun abandonnerAr(e: Exception) {
        arIndisponible = true
        android.util.Log.e("groma", "ARCore session unavailable", e)
        Toast.makeText(this, getString(R.string.ar_indisponible, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onResume() {
        super.onResume()
        // The dataset must be set while the session is paused, before resume(); once per capture.
        filmRejeu?.let { uri ->
            if (!rejeuEngage) {
                try { session.setPlaybackDatasetUri(uri); rejeuEngage = true } catch (e: Exception) {
                    Toast.makeText(this, getString(R.string.rejeu_erreur, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                    finish(); return
                }
            }
        }
        try { session.resume() } catch (e: Exception) { abandonnerAr(e); return }
        // Started before the GL thread resumes, so session.update() never runs concurrently with startRecording().
        demarrerFilm()
        vue.onResume()
    }
    override fun onPause() {
        super.onPause()
        if (!::session.isInitialized) return
        vue.onPause(); session.pause()
    }
    override fun onDestroy() {
        super.onDestroy()
        if (!::session.isInitialized) return
        arreterFilm()
        session.close()
    }

    /**
     * Mission 036: starts the ARCore recording when the setting is on. Never blocks the capture: any failure
     * (space, ARCore) becomes a message and the package is written as usual.
     */
    private fun demarrerFilm() {
        if (filmTente) return
        filmTente = true
        try {
            val dossier = File(getExternalFilesDir("paquets"), projet.projetId).apply { mkdirs() }
            val libre = StatFs(dossier.path).availableBytes
            when (val d = FilmCapture.decision(Preferences.reglages(this).enregistrerFilm, rejeu, libre)) {
                FilmCapture.Decision.Aucun -> return
                is FilmCapture.Decision.PlaceInsuffisante -> {
                    messageFilm = getString(R.string.film_place_insuffisante, d.libreOctets shr 20, d.requisOctets shr 20)
                    Toast.makeText(this, messageFilm, Toast.LENGTH_LONG).show()
                    return
                }
                FilmCapture.Decision.Enregistrer -> Unit
            }
            val horodatage = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
            val fichier = File(dossier, FilmCapture.nomFilm(plotId, dossier.list().orEmpty().toSet(), horodatage))
            val piste = Track(session).setId(FilmCapture.PISTE_IDENTITE).setMimeType(FilmCapture.TYPE_MIME_IDENTITE)
            session.startRecording(RecordingConfig(session).setMp4DatasetFilePath(fichier.path).addTrack(piste))
            filmEnCours = fichier
            identiteAEcrire = true
        } catch (e: Exception) {
            filmEnCours = null
            messageFilm = getString(R.string.film_erreur, e.message ?: e.javaClass.simpleName)
            Toast.makeText(this, messageFilm, Toast.LENGTH_LONG).show()
        }
    }

    /** Identity of the film, written once as the first sample of the custom track (Frame.recordTrackData, so after update()). */
    private fun ecrireIdentite(frame: Frame) {
        identiteAEcrire = false
        try {
            val p = projet.parametres(plotId)
            val json = FilmCapture.Identite(projet.projetId, plotId, packageManager.getPackageInfo(packageName, 0).versionName.orEmpty(),
                java.time.Instant.now().toString(), p.rayonM, p.seuilDiamCm).json().toByteArray(Charsets.UTF_8)
            frame.recordTrackData(FilmCapture.PISTE_IDENTITE, ByteBuffer.allocateDirect(json.size).put(json).apply { flip() })
        } catch (e: Exception) {
            android.util.Log.w("groma", "film identity not recorded", e)
        }
    }

    /** Stops the recording (if any) and returns the message about the film for the end-of-capture dialog. */
    private fun arreterFilm(): String? {
        val f = filmEnCours ?: return messageFilm
        filmEnCours = null
        return try {
            val coupe = session.recordingStatus != RecordingStatus.OK
            session.stopRecording()
            if (coupe) getString(R.string.film_interrompu) else getString(R.string.film_enregistre, f.name)
        } catch (e: Exception) {
            getString(R.string.film_erreur, e.message ?: e.javaClass.simpleName)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        if (arIndisponible || !::session.isInitialized) return
        fond.creer()
        session.setCameraTextureName(fond.texture)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        GLES20.glViewport(0, 0, w, h)
        if (arIndisponible || !::session.isInitialized) return
        session.setDisplayGeometry(windowManager.defaultDisplay.rotation, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (arIndisponible || !::session.isInitialized) return
        val frame = session.update()
        fond.dessiner(frame)
        traiter(frame)
        if (identiteAEcrire) ecrireIdentite(frame)
        // End of a replayed film: same as pressing "Terminer".
        if (rejeu && !rejeuTermine && session.playbackStatus == PlaybackStatus.FINISHED) {
            rejeuTermine = true
            runOnUiThread { terminer() }
        }
    }

    private fun traiter(frame: Frame) {
        val cam = frame.camera
        val t = frame.timestamp / 1e9
        val suivi = cam.trackingState == TrackingState.TRACKING
        val pose = FloatArray(16).also { cam.pose.toMatrix(it, 0) } // world_from_camera, column-major
        // Local frame: x = X, y = -Z, z = Y (ARCore world is Y up).
        val px = pose[12].toDouble(); val py = -pose[14].toDouble(); val pz = pose[13].toDouble()
        val vx = -pose[8].toDouble(); val vy = pose[10].toDouble() // camera looks along -Z
        val nv = hypot(vx, vy).coerceAtLeast(1e-9)

        var gris: ByteArray? = null; var nv21: ByteArray? = null; var lI = 0; var hI = 0
        try {
            frame.acquireCameraImage().use { img -> lI = img.width; hI = img.height; val y = luminance(img); gris = y; nv21 = versNv21(img, y) }
        } catch (e: NotYetAvailableException) { }

        val vues = HashSet<String>()
        val kImg = cam.imageIntrinsics
        val dets = if (gris != null && suivi) detecterCibles(gris!!, lI, hI) else emptyList()
        for ((id, u, v) in dets) {
            vues += id
            ciblesVues[id] = (ciblesVues[id] ?: 0) + 1
            val f = kImg.focalLength; val c = kImg.principalPoint
            // Ray in camera (OpenGL) then local frame.
            val dc = doubleArrayOf((u - c[0]) / f[0], -(v - c[1]) / f[1], -1.0)
            val dw = DoubleArray(3) { r -> (0..2).sumOf { k -> pose[k * 4 + r] * dc[k] } }
            val dl = doubleArrayOf(dw[0], -dw[2], dw[1]).let { d -> val n = Math.sqrt(d.sumOf { it * it }); DoubleArray(3) { d[it] / n } }
            calcul.ajouterRayonCible(id, Rayon(doubleArrayOf(px, py, pz), dl))
            if (id == "C0" && (ciblesVues[id] ?: 0) == 1) cq.fixerCentre(px, py)
        }
        val nettete = gris?.let { ControleQualite.nettete(it, lI, hI, pas = 4) } ?: 0.0
        val alertes = cq.ajouter(EchantillonPrise(t, px, py, pz, Pair(vx / nv, vy / nv), suivi, nettete, vues))

        // Key frame: every 0.25 s and after 10 cm or 10° of motion.
        if (suivi && t - tDernierCle >= 0.25 && aBouge(pose)) {
            tDernierCle = t; dernierCle = pose
            enregistrerCle(frame, t, pose, nv21, lI, hI, dets)
        }
        runOnUiThread {
            etat.text = getString(if (suivi) R.string.suivi_ok else R.string.suivi_perdu) + "\n" +
                getString(R.string.couverture, cq.couverturePct().toInt()) + "\n" +
                getString(R.string.cibles_vues, listOf("C0", "C1", "C2", "C3").joinToString(" ") { "$it:${ciblesVues[it] ?: 0}" })
            alerte.visibility = if (alertes.isEmpty()) View.GONE else View.VISIBLE
            alerte.text = alertes.joinToString("\n")
        }
    }

    private fun aBouge(p: FloatArray): Boolean {
        val q = dernierCle ?: return true
        val d = hypot(hypot((p[12] - q[12]).toDouble(), (p[13] - q[13]).toDouble()), (p[14] - q[14]).toDouble())
        val cosA = (p[8] * q[8] + p[9] * q[9] + p[10] * q[10]).toDouble()
        return d > 0.10 || cosA < Math.cos(Math.toRadians(10.0))
    }

    private fun enregistrerCle(frame: Frame, t: Double, pose: FloatArray, nv21: ByteArray?, lI: Int, hI: Int, dets: List<Triple<String, Double, Double>>) {
        var prof: ByteBuffer? = null; var conf: ByteBuffer? = null; var kP: EnregistreurPaquet.Intrinseques? = null
        try {
            frame.acquireDepthImage16Bits().use { d ->
                frame.acquireRawDepthConfidenceImage().use { c ->
                    prof = compacter(d, 2); conf = compacter(c, 1)
                    val k = frame.camera.textureIntrinsics
                    // Depth intrinsics: texture intrinsics rescaled to the depth resolution.
                    val sx = d.width.toFloat() / k.imageDimensions[0]; val sy = d.height.toFloat() / k.imageDimensions[1]
                    kP = EnregistreurPaquet.Intrinseques(k.focalLength[0] * sx, k.focalLength[1] * sy, k.principalPoint[0] * sx, k.principalPoint[1] * sy, d.width, d.height)
                    accumulerNuage(prof!!.duplicate(), conf!!.duplicate(), kP!!, pose)
                }
            }
        } catch (e: NotYetAvailableException) { }
        val ki = frame.camera.imageIntrinsics
        val kImg = EnregistreurPaquet.Intrinseques(ki.focalLength[0], ki.focalLength[1], ki.principalPoint[0], ki.principalPoint[1], lI, hI)
        val id = enregistreur.ajouterImage(t, pose, true, nv21, lI, hI, kImg, prof, conf, kP)
        // Target detections of this frame go into the package for the server.
        for ((c, u, v) in dets) enregistreur.ajouterCible(id, c, u, v)
    }

    private fun accumulerNuage(prof: ByteBuffer, conf: ByteBuffer, k: EnregistreurPaquet.Intrinseques, pose: FloatArray) {
        prof.order(ByteOrder.LITTLE_ENDIAN)
        for (v in 0 until k.hauteur step 2) for (u in 0 until k.largeur step 2) {
            val i = v * k.largeur + u
            if ((conf.get(i).toInt() and 0xFF) < 128) continue
            val z = (prof.getShort(i * 2).toInt() and 0xFFFF) / 1000.0
            if (z < 0.3 || z > 6.0) continue
            val xc = (u + 0.5 - k.cx) / k.fx * z; val yc = -(v + 0.5 - k.cy) / k.fy * z; val zc = -z
            val wx = pose[0] * xc + pose[4] * yc + pose[8] * zc + pose[12]
            val wy = pose[1] * xc + pose[5] * yc + pose[9] * zc + pose[13]
            val wz = pose[2] * xc + pose[6] * yc + pose[10] * zc + pose[14]
            calcul.ajouterPoint(wx, -wz, wy)
        }
    }

    private fun detecterCibles(gris: ByteArray, l: Int, h: Int): List<Triple<String, Double, Double>> {
        val m = Mat(h, l, CvType.CV_8UC1).apply { put(0, 0, gris) }
        val coins = ArrayList<Mat>(); val ids = Mat()
        aruco.detectMarkers(m, coins, ids)
        // OpenCV 5 may return the ids as a row or a column, and the corners as 1x4 or 4x1:
        // read both as flat arrays, whatever their shape.
        val n = ids.total().toInt()
        if (n == 0 || coins.size != n) return emptyList()
        val tab = IntArray(n).also { Mat().apply { ids.convertTo(this, CvType.CV_32S) }.get(0, 0, it) }
        val out = ArrayList<Triple<String, Double, Double>>()
        for (i in 0 until n) {
            val id = tab[i]
            if (id !in 0..3) continue // identity always from the ArUco decoding
            val xy = FloatArray(8).also { coins[i].get(0, 0, it) }
            val u = (0 until 4).sumOf { xy[2 * it].toDouble() } / 4; val v = (0 until 4).sumOf { xy[2 * it + 1].toDouble() } / 4
            out += Triple("C$id", u, v)
        }
        return out
    }

    private fun terminer() {
        val verdict = cq.verdict()
        // Mission 036: the film is closed first; whatever happens to it, the package below is written.
        val messageDuFilm = arreterFilm()
        lifecycleScope.launch {
            val p = withContext(Dispatchers.IO) { projet.parametres(plotId) }
            val message = withContext(Dispatchers.Default) {
                // Mission 033: the package is written FIRST, so a failed on-phone computation never loses a capture.
                val ecrit = try {
                    val sortie = if (rejeu) {
                        // Replay: a distinct name, an existing package is never overwritten; not uploaded.
                        val dossier = File(getExternalFilesDir("paquets"), projet.projetId).apply { mkdirs() }
                        val horodatage = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
                        File(dossier, FilmCapture.nomPaquetRejeu(plotId, dossier.list().orEmpty().toSet(), horodatage))
                    } else File(getExternalFilesDir("paquets"), CleProjet.chemin(projet.projetId, plotId, ".groma.zip"))
                    sortie.parentFile!!.mkdirs()
                    // Mission 039: LiDAR clipped around the surveyed centre; a failure only costs the `lidar/` folder.
                    val lidar = runCatching { projet.lidar(plotId, p) }.getOrNull()
                    val paquet = enregistreur.terminer(manifeste(p), sortie, lidar)
                    if (rejeu) getString(R.string.rejeu_paquet, paquet.name)
                    else {
                        // Decision of Pascal, 2026-12-02: a calibration plot not closed does not leave the phone. The package
                        // is kept; it goes when the plot is closed (see [Preferences.envoiPaquetEnAttente]).
                        val refus = try { projet.refusEnvoi(plotId) } catch (e: Exception) { null }
                        if (refus == null) { Preferences.planifierEnvoi(this@CaptureActivity, paquet, projet.projetId, plotId); null }
                        else { Preferences.attendreCloture(this@CaptureActivity, projet.projetId, plotId); refus }
                    }
                } catch (e: Exception) {
                    getString(R.string.paquet_erreur, e.message ?: e.javaClass.simpleName)
                }
                // A replay leaves the project (detections, QField endpoint) untouched: only the package is produced.
                val calcule = if (rejeu) null else try {
                    val prec = projet.ouvrir().use { db -> GeoPackage.lirePoints(SqliteAndroid(db), "detections", plotId) }.map { l ->
                        groma.core.Detection(l["uuid"] as String, plotId, l["x"] as Double, l["y"] as Double, l["num_provisoire"] as String,
                            0.0, 0.0, (l["dbh_cm"] as Number).toDouble(), null, "aucune", null, "provisoire", "embarque", null)
                    }
                    val r = calcul.calculer(p, projet.cibles(plotId), projet.houppiers(plotId), projet.mnt(plotId), prec)
                    if (r.detections.isNotEmpty()) {
                        CalculEmbarque.ecrire(projet, plotId, r.detections)
                        exporterJson(r.detections)
                        ServicePartageQfield.demarrer(this@CaptureActivity)
                    }
                    listOfNotNull("${r.detections.size} arbres provisoires.", r.message).joinToString("\n")
                } catch (e: Exception) {
                    getString(R.string.calcul_erreur, e.message ?: e.javaClass.simpleName)
                }
                listOfNotNull(ecrit, calcule, messageDuFilm).joinToString("\n")
            }
            AlertDialog.Builder(this@CaptureActivity)
                .setTitle(if (verdict.suffisante) R.string.verdict_ok else R.string.verdict_refaire)
                .setMessage((verdict.raisons + message).joinToString("\n"))
                .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
                .show()
        }
    }

    private fun manifeste(p: groma.core.ParametresPlacette): JSONObject {
        val cibles = JSONArray(projet.cibles(plotId).map {
            JSONObject().put("id_cible", it.idCible).put("azimut_mesure", it.azimutMesure).put("distance_mesuree_m", it.distanceMesureeM).put("dbh_mesure_cm", it.dbhMesureCm)
                .put("source_azimut", it.sourceAzimut)
        })
        return JSONObject()
            .put("date", java.time.Instant.now().toString())
            .put("source", FilmCapture.source(rejeu))
            .put("appareil", JSONObject().put("modele", android.os.Build.MODEL))
            .put("placette", JSONObject().put("rayon_m", p.rayonM).put("seuil_diam_cm", p.seuilDiamCm).put("unite_azimut", p.uniteAzimut)
                .put("declinaison_deg", p.declinaisonDeg).put("convergence_deg", p.convergenceDeg))
            .put("centre", JSONObject().put("x", p.centreX).put("y", p.centreY))
            .put("cibles_mesurees", cibles)
            .put("suivi", JSONObject().put("boucle_fermee", true))
    }

    /** Provisional detections as JSON for the local endpoint read by the QField plugin. */
    private fun exporterJson(det: List<groma.core.Detection>) {
        val f = File(File(filesDir, "detections"), CleProjet.chemin(projet.projetId, plotId, ".json"))
        f.parentFile!!.mkdirs()
        f.writeText(JSONArray(det.map { d ->
            JSONObject(d.valeurs()).put("uuid", d.uuid).put("x", d.x).put("y", d.y)
        }).toString())
    }

    private fun compacter(img: Image, octets: Int): ByteBuffer {
        val plan = img.planes[0]
        val out = ByteBuffer.allocateDirect(img.width * img.height * octets)
        val src = plan.buffer
        for (r in 0 until img.height) {
            src.position(r * plan.rowStride)
            val ligne = ByteArray(img.width * octets)
            src.get(ligne, 0, minOf(ligne.size, src.remaining()))
            out.put(ligne)
        }
        out.flip()
        return out
    }

    // Mission 033: each plane buffer fetched once (ARCore returns a new buffer on every getBuffer()).
    private fun luminance(img: Image): ByteArray {
        val p = img.planes[0]
        return ImageYuv.luminance(p.buffer, img.width, img.height, p.rowStride, p.pixelStride)
    }

    private fun versNv21(img: Image, lum: ByteArray): ByteArray {
        val u = img.planes[1]; val v = img.planes[2]
        return ImageYuv.nv21(lum, img.width, img.height, u.buffer, u.rowStride, u.pixelStride, v.buffer, v.rowStride, v.pixelStride)
    }

    companion object {
        const val EXTRA_PROJET = "projet"
        const val EXTRA_PLOT = "plot_id"
    }
}
