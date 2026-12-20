package fr.tonorg.autoliker

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Écran unique, construit entièrement par code (aucun XML de layout).
 * Modifie [BotConfig] et le persiste à chaque changement.
 */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var serviceStatus: TextView
    private lateinit var logView: TextView
    private val refresh = object : Runnable {
        override fun run() {
            refreshStatus()
            refreshLog()
            ui.postDelayed(this, 2_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BotConfig.load(this)
        Logger.init(this)
        setContentView(buildContent())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        ui.post(refresh)
    }

    override fun onPause() {
        ui.removeCallbacks(refresh)
        BotConfig.save(this)
        super.onPause()
    }

    // ------------------------------------------------------------------------------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun buildContent(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }

        col.addView(TextView(this).apply {
            text = "Ermite Kyubi"
            textSize = 24f
        })
        serviceStatus = TextView(this).apply { setPadding(0, dp(4), 0, dp(8)) }
        col.addView(serviceStatus)

        col.addView(button("Activer le service d'accessibilité") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        col.addView(button("Exempter de l'optimisation batterie") { requestBatteryExemption() })

        col.addView(Switch(this).apply {
            text = "Mode simulation (journalise sans appuyer)"
            isChecked = BotConfig.dryRun
            setPadding(0, dp(12), 0, dp(12))
            setOnCheckedChangeListener { _, on ->
                BotConfig.dryRun = on
                BotConfig.save(this@MainActivity)
            }
        })

        col.addView(slider("Probabilité de like", 0, 100, (BotConfig.likeProbability * 100).toInt(), { "$it %" }) {
            BotConfig.likeProbability = it / 100.0
        })
        col.addView(slider("Session min", 1, 60, BotConfig.sessionMinutesMin, { "$it min" }) {
            BotConfig.sessionMinutesMin = it
            if (BotConfig.sessionMinutesMax < it) BotConfig.sessionMinutesMax = it
        })
        col.addView(slider("Session max", 1, 120, BotConfig.sessionMinutesMax, { "$it min" }) {
            BotConfig.sessionMinutesMax = it
            if (BotConfig.sessionMinutesMin > it) BotConfig.sessionMinutesMin = it
        })
        col.addView(slider("Pause min", 1, 60, BotConfig.pauseMinutesMin, { "$it min" }) {
            BotConfig.pauseMinutesMin = it
            if (BotConfig.pauseMinutesMax < it) BotConfig.pauseMinutesMax = it
        })
        col.addView(slider("Pause max", 1, 180, BotConfig.pauseMinutesMax, { "$it min" }) {
            BotConfig.pauseMinutesMax = it
            if (BotConfig.pauseMinutesMin > it) BotConfig.pauseMinutesMin = it
        })

        // Sélecteur de plage horaire : deux curseurs 0-24 h.
        col.addView(slider("Début de la plage active", 0, 23, BotConfig.activeStartHour, { "$it h" }) {
            BotConfig.activeStartHour = it
        })
        col.addView(slider("Fin de la plage active", 1, 24, BotConfig.activeEndHour, { "$it h" }) {
            BotConfig.activeEndHour = it
        })

        col.addView(slider("Visionnage min", 1, 20, (BotConfig.watchMinMs / 1000L).toInt().coerceAtLeast(1), { "$it s" }) {
            BotConfig.watchMinMs = it * 1000L
            if (BotConfig.watchMaxMs < BotConfig.watchMinMs) BotConfig.watchMaxMs = BotConfig.watchMinMs
        })
        col.addView(slider("Visionnage max", 5, 90, (BotConfig.watchMaxMs / 1000L).toInt().coerceAtLeast(5), { "$it s" }) {
            BotConfig.watchMaxMs = it * 1000L
            if (BotConfig.watchMinMs > BotConfig.watchMaxMs) BotConfig.watchMinMs = BotConfig.watchMaxMs
        })

        col.addView(TextView(this).apply {
            text = "30 dernières lignes du journal"
            setPadding(0, dp(16), 0, dp(4))
        })
        logView = TextView(this).apply {
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(logView)
        col.addView(button("Exporter le journal") { exportLog() })

        return ScrollView(this).apply {
            isFillViewport = true
            addView(col, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun button(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }

    private fun slider(
        title: String,
        min: Int,
        max: Int,
        initial: Int,
        fmt: (Int) -> String,
        onChange: (Int) -> Unit,
    ): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val label = TextView(this).apply { text = "$title : ${fmt(initial.coerceIn(min, max))}" }
        val bar = SeekBar(this).apply {
            this.max = max - min
            progress = initial.coerceIn(min, max) - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    val v = p + min
                    label.text = "$title : ${fmt(v)}"
                    if (fromUser) onChange(v)
                }

                override fun onStartTrackingTouch(sb: SeekBar) {}

                override fun onStopTrackingTouch(sb: SeekBar) {
                    BotConfig.sanitize()
                    BotConfig.save(this@MainActivity)
                }
            })
        }
        box.addView(label)
        box.addView(bar)
        return box
    }

    // ------------------------------------------------------------------------------------

    private fun requestBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Déjà exempté de l'optimisation batterie", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName")),
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun isServiceEnabled(): Boolean {
        val setting = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        return setting.contains("$packageName/")
    }

    private fun refreshStatus() {
        val enabled = isServiceEnabled()
        serviceStatus.text = if (enabled) "Service d'accessibilité : activé" else "Service d'accessibilité : désactivé"
        serviceStatus.gravity = Gravity.START
    }

    private fun refreshLog() {
        val lines = Logger.tail(30)
        logView.text = if (lines.isEmpty()) "(journal vide)" else lines.joinToString("\n")
    }

    private fun exportLog() {
        val uri = Logger.exportUri(this)
        if (uri == null) {
            Toast.makeText(this, "Journal vide", Toast.LENGTH_SHORT).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Exporter le journal"))
    }
}
