package fr.tonorg.autoliker

import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Structured diagnostic returned by the PC visual model. It never contains executable actions. */
internal data class PcVisionElement(
    val role: String,
    val state: String,
    val bounds: List<Int>,
    val confidence: Double,
    val evidence: String
)

internal data class PcVisionObservation(
    val scene: String,
    val feedEnd: Boolean,
    val elements: List<PcVisionElement>,
    val modelNote: String
)

/**
 * Optional LAN bridge to the PC companion. Sends only the current screenshot and current
 * accessibility controls. The response is diagnostic: this class exposes no tap/gesture API.
 */
internal object CompanionVisionClient {
    private const val DISCOVERY_PORT = 9933
    private const val DISCOVERY_REQUEST = "ERMITE_DISCOVER"
    private const val DISCOVERY_PREFIX = "ERMITE_KYUBI|"
    private val executor = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)

    fun observe(
        snapshot: VisionSnapshot,
        controls: List<VisibleControl>,
        callback: (Result<PcVisionObservation>) -> Unit
    ) {
        if (snapshot.screenshotJpeg.isEmpty()) {
            callback(Result.failure(IllegalStateException("Capture JPEG absente")))
            return
        }
        if (!busy.compareAndSet(false, true)) {
            callback(Result.failure(IllegalStateException("Analyse PC déjà en cours")))
            return
        }
        executor.execute {
            val result = runCatching {
                val endpoint = discoverCompanion() ?: error("Compagnon PC introuvable sur le réseau local")
                postObservation(endpoint, snapshot, controls)
            }
            busy.set(false)
            callback(result)
        }
    }

    private fun discoverCompanion(): URL? {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 900
            val request = DISCOVERY_REQUEST.toByteArray(Charsets.UTF_8)
            socket.send(DatagramPacket(
                request, request.size,
                InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT
            ))
            val buffer = ByteArray(512)
            val packet = DatagramPacket(buffer, buffer.size)
            socket.receive(packet)
            val response = String(packet.data, packet.offset, packet.length, Charsets.UTF_8).trim()
            require(response.startsWith(DISCOVERY_PREFIX)) { "Réponse de découverte invalide" }
            val fields = response.split("|")
            require(fields.size == 3)
            val host = fields[1]
            require(isPrivateLanAddress(host)) { "Adresse du compagnon hors réseau privé" }
            val port = fields[2].toInt().also { require(it in 1..65535) }
            return URL("http://$host:$port/observe")
        }
    }

    private fun isPrivateLanAddress(host: String): Boolean {
        // Accept numeric IPv4 only: never resolve a hostname received over unauthenticated UDP.
        if (!host.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return false
        val octets = host.split(".").map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168)
    }

    private fun postObservation(
        endpoint: URL,
        snapshot: VisionSnapshot,
        controls: List<VisibleControl>
    ): PcVisionObservation {
        val controlArray = JSONArray()
        controls.take(80).forEach { control ->
            controlArray.put(JSONObject()
                .put("label", control.label.take(160))
                .put("bbox", JSONArray(listOf(
                    control.bounds.left, control.bounds.top,
                    control.bounds.right, control.bounds.bottom
                )))
                .put("clickable", control.clickable)
                .put("enabled", control.enabled)
                .put("selected", control.selected))
        }
        val payload = JSONObject()
            .put("image_base64", android.util.Base64.encodeToString(snapshot.screenshotJpeg, android.util.Base64.NO_WRAP))
            .put("width", snapshot.width)
            .put("height", snapshot.height)
            .put("accessibility_controls", controlArray)
            .toString()

        val connection = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 4_000
            readTimeout = 190_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            connection.outputStream.use { output ->
                output.write(payload.toByteArray(Charsets.UTF_8))
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            }.orEmpty()
            check(status in 200..299) { "Compagnon HTTP $status: ${responseText.take(180)}" }
            val root = JSONObject(responseText).getJSONObject("observation")
            val elementsJson = root.optJSONArray("elements") ?: JSONArray()
            val elements = (0 until elementsJson.length()).mapNotNull { index ->
                val item = elementsJson.optJSONObject(index) ?: return@mapNotNull null
                val bbox = item.optJSONArray("bbox") ?: return@mapNotNull null
                if (bbox.length() != 4) return@mapNotNull null
                val bounds = (0..3).map { bbox.optInt(it, -1) }
                if (bounds.any { it !in 0..1000 } || bounds[2] <= bounds[0] || bounds[3] <= bounds[1]) {
                    return@mapNotNull null
                }
                PcVisionElement(
                    item.optString("role", "other"),
                    item.optString("state", "unknown"),
                    bounds,
                    item.optDouble("confidence", 0.0).coerceIn(0.0, 1.0),
                    item.optString("evidence", "").take(240)
                )
            }
            PcVisionObservation(
                root.optString("scene", "unknown"),
                root.optBoolean("feed_end", false),
                elements,
                root.optString("model_note", "").take(400)
            )
        } finally {
            connection.disconnect()
        }
    }
}
