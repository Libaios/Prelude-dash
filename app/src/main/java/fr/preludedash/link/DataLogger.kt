package fr.preludedash.link

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import fr.preludedash.data.EngineData
import fr.preludedash.data.LogFormat
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Enregistrement du datalog en CSV, dans Téléchargements/PreludeDash.
 * Pendant l'enregistrement, [LinkManager] interroge l'ECU aussi vite que la liaison le permet,
 * puis revient au rythme normal à l'arrêt (moins de batterie, moins de lag).
 * Les lignes partent dans une file et sont écrites par un fil à part : l'écriture
 * ne ralentit jamais la liaison.
 */
object DataLogger {
    private const val CLIENT = "rec"

    /** Plus aucune trame depuis 1 min (contact coupé) : on ferme le fichier tout seul. */
    private const val NO_DATA_STOP_MS = 60_000L

    /** Avant la première trame, on attend plus longtemps (Rec lancé avant de monter dans la voiture). */
    private const val NO_FIRST_FRAME_STOP_MS = 10 * 60_000L
    private const val FLUSH_MS = 1000L
    private const val STOP = "\u0000stop"

    @Volatile
    var recording = false
        private set

    @Volatile
    var rows = 0L
        private set

    /** Emplacement lisible du fichier en cours, ou du dernier fichier fermé. */
    @Volatile
    var fileLabel: String? = null
        private set

    /** Dernier fichier, pour le partager (null avant Android 10). */
    @Volatile
    var fileUri: Uri? = null
        private set

    @Volatile
    var error: String? = null
        private set

    /** Pourquoi le dernier enregistrement s'est arrêté tout seul (null = arrêté à la main). */
    @Volatile
    var stopReason: String? = null
        private set

    @Volatile
    private var gotFrame = false

    @Volatile
    private var startMs = 0L

    @Volatile
    private var lastFrameMs = 0L

    @Volatile
    private var queue: LinkedBlockingQueue<String>? = null

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Runnable>()

    /** Prévenu (sur le fil principal) au début et à la fin d'un enregistrement. */
    fun addListener(l: Runnable) {
        listeners.add(l)
    }

    fun removeListener(l: Runnable) {
        listeners.remove(l)
    }

    /** Durée de l'enregistrement en cours, en ms. */
    fun elapsedMs(): Long = if (recording) SystemClock.elapsedRealtime() - startMs else 0L

    /** "12:34" */
    fun elapsedText(): String {
        val s = elapsedMs() / 1000
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    fun toggle(ctx: Context) {
        if (recording) stop() else start(ctx)
    }

    @Synchronized
    fun start(ctx: Context): Boolean {
        if (recording) return true
        val app = ctx.applicationContext
        val name = "PreludeDash_" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date()) + ".csv"
        val target = try {
            open(app, name)
        } catch (e: Exception) {
            error = "Fichier impossible à créer : ${e.message ?: "erreur"}"
            fire()
            return false
        }
        val q = LinkedBlockingQueue<String>(20_000)
        q.offer(LogFormat.HEADER)
        error = null
        stopReason = null
        gotFrame = false
        rows = 0
        fileLabel = target.label
        fileUri = target.uri
        startMs = SystemClock.elapsedRealtime()
        lastFrameMs = startMs
        queue = q
        recording = true
        Writer(target.out, q).start()
        // La liaison reste ouverte tant qu'on enregistre, même si l'appli passe en arrière-plan
        LinkManager.acquire(app, CLIENT)
        fire()
        return true
    }

    @Synchronized
    fun stop() {
        if (!recording) return
        recording = false
        queue?.offer(STOP)
        queue = null
        LinkManager.release(CLIENT)
        fire()
    }

    /** Appelé à chaque trame décodée, depuis le fil de la liaison. */
    fun onFrame(d: EngineData) {
        if (!recording) return
        val q = queue ?: return
        val now = SystemClock.elapsedRealtime()
        lastFrameMs = now
        gotFrame = true
        if (q.offer(LogFormat.line((now - startMs) / 1000.0, d))) rows++
    }

    private fun fire() {
        main.post {
            for (l in listeners) {
                try {
                    l.run()
                } catch (_: Exception) {
                }
            }
        }
    }

    private class Target(val out: OutputStream, val uri: Uri?, val label: String)

    private fun open(ctx: Context, name: String): Target {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PreludeDash")
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Android a refusé de créer le fichier")
            val out = resolver.openOutputStream(uri) ?: throw IOException("fichier inaccessible")
            return Target(out, uri, "Téléchargements/PreludeDash/$name")
        }
        // Android 8 et 9 : dossier de l'appli, sans permission de stockage
        val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "datalogs")
        dir.mkdirs()
        val file = File(dir, name)
        return Target(FileOutputStream(file), null, file.absolutePath)
    }

    /**
     * Écrit les lignes de la file dans le fichier, vide le tampon chaque seconde.
     * Tout est préfixé par DataLogger : Thread a ses propres stop() et autres membres.
     */
    private class Writer(
        private val out: OutputStream,
        private val q: LinkedBlockingQueue<String>,
    ) : Thread("datalog-writer") {
        override fun run() {
            try {
                BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8), 32 * 1024).use { w ->
                    var lastFlush = SystemClock.elapsedRealtime()
                    while (true) {
                        val line = q.poll(500, TimeUnit.MILLISECONDS)
                        if (line == STOP) break
                        if (line != null) {
                            w.write(line)
                            w.write("\n")
                        } else if (DataLogger.queue !== q) {
                            break // arrêté et tout est écrit
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastFlush >= FLUSH_MS) {
                            w.flush()
                            lastFlush = now
                        }
                        val limit = if (DataLogger.gotFrame) NO_DATA_STOP_MS else NO_FIRST_FRAME_STOP_MS
                        if (DataLogger.recording && DataLogger.queue === q && now - DataLogger.lastFrameMs > limit) {
                            DataLogger.stopReason = if (DataLogger.gotFrame) {
                                "plus de données de l'ECU depuis 1 min"
                            } else {
                                "aucune donnée reçue de l'ECU en 10 min"
                            }
                            DataLogger.stop()
                        }
                    }
                }
            } catch (e: Exception) {
                DataLogger.error = "Écriture interrompue : ${e.message ?: "erreur"}"
                if (DataLogger.queue === q) {
                    DataLogger.stopReason = "erreur d'écriture"
                    DataLogger.stop()
                }
            }
            DataLogger.fire()
        }
    }
}
