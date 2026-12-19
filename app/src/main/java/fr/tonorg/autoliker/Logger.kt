package fr.tonorg.autoliker

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Journal d'actions : un fichier circulaire de 2 Mo dans le stockage privé de l'application,
 * une ligne horodatée par action (type, coordonnées, durée, résultat).
 *
 * Les écritures passent par un thread dédié pour ne jamais bloquer le thread principal.
 * Quand le fichier dépasse 2 Mo, on conserve uniquement la moitié la plus récente.
 * Le logcat est alimenté en plus quand l'application est débogable (build debug).
 */
object Logger {

    private const val TAG = "AutoLiker"
    private const val FILE_NAME = "autoliker.log"
    private const val MAX_BYTES = 2L * 1024L * 1024L

    @Volatile private var file: File? = null
    @Volatile private var debug = false

    private val io: ExecutorService by lazy { Executors.newSingleThreadExecutor() }

    /** À appeler une fois (idempotent) avant toute journalisation. */
    fun init(context: Context) {
        val app = context.applicationContext
        if (file == null) file = File(app.filesDir, FILE_NAME)
        debug = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    /** Chemin du fichier de journal (créé à la demande). */
    fun logFile(context: Context): File {
        init(context)
        return file!!
    }

    /** Écrit une ligne : `date type x= y= dur= result=`. Les coordonnées peuvent être absentes. */
    fun log(type: String, x: Float?, y: Float?, durMs: Long, result: String) {
        val now = System.currentTimeMillis()
        val xs = if (x == null) "-" else String.format(Locale.ROOT, "%.1f", x)
        val ys = if (y == null) "-" else String.format(Locale.ROOT, "%.1f", y)
        val body = "$type x=$xs y=$ys dur=${durMs}ms result=$result"
        if (debug) Log.d(TAG, body)
        val target = file ?: return
        io.execute {
            try {
                val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.ROOT).format(Date(now))
                target.appendText("$stamp $body\n", Charsets.UTF_8)
                if (target.length() > MAX_BYTES) compact(target)
            } catch (e: Exception) {
                if (debug) Log.w(TAG, "écriture du journal impossible", e)
            }
        }
    }

    /** Renvoie les [count] dernières lignes du journal (la plus récente en dernier). */
    fun tail(count: Int = 30): List<String> {
        val target = file ?: return emptyList()
        return try {
            io.submit(Callable {
                if (!target.exists()) {
                    emptyList<String>()
                } else {
                    RandomAccessFile(target, "r").use { raf ->
                        val len = raf.length()
                        val start = maxOf(0L, len - 64L * 1024L)
                        raf.seek(start)
                        val buf = ByteArray((len - start).toInt())
                        raf.readFully(buf)
                        val lines = String(buf, Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
                        // Si on a coupé en plein milieu d'une ligne, la première est partielle : on l'écarte.
                        val clean = if (start > 0 && lines.isNotEmpty()) lines.drop(1) else lines
                        clean.takeLast(count)
                    }
                }
            }).get()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Attend la fin des écritures en cours puis renvoie l'URI de partage du journal
     * (servi par [LogProvider]), ou `null` si le journal est vide ou absent.
     */
    fun exportUri(context: Context): Uri? {
        val f = logFile(context)
        try {
            io.submit(Callable { f.exists() && f.length() > 0L }).get()
        } catch (e: Exception) {
            return null
        }
        if (!f.exists() || f.length() == 0L) return null
        return Uri.parse("content://${context.packageName}.logs/$FILE_NAME")
    }

    /** Ne garde que la moitié la plus récente du fichier, alignée sur une fin de ligne. */
    private fun compact(f: File) {
        val keep = MAX_BYTES / 2L
        val kept: ByteArray = RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            val start = maxOf(0L, len - keep)
            raf.seek(start)
            val buf = ByteArray((len - start).toInt())
            raf.readFully(buf)
            var off = 0
            if (start > 0L) {
                while (off < buf.size && buf[off] != '\n'.code.toByte()) off++
                off++
            }
            if (off >= buf.size) ByteArray(0) else buf.copyOfRange(off, buf.size)
        }
        f.writeBytes(kept)
    }
}

/**
 * Mini ContentProvider en lecture seule qui expose le journal pour l'export (ACTION_SEND).
 *
 * Remplace androidx.core.content.FileProvider afin de respecter la contrainte "zéro dépendance
 * externe" : FileProvider appartient à AndroidX et n'existe pas dans le SDK Android seul.
 */
class LogProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = "text/plain"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val ctx = context ?: return null
        val f = Logger.logFile(ctx)
        val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        cursor.addRow(arrayOf<Any>("autoliker.log", if (f.exists()) f.length() else 0L))
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw FileNotFoundException("lecture seule")
        val ctx = context ?: throw FileNotFoundException("pas de contexte")
        val f = Logger.logFile(ctx)
        if (!f.exists()) throw FileNotFoundException("journal absent")
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
