package fr.tonorg.autoliker

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.ImageView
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

    private lateinit var startButton: Button
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var statusHint: TextView
    private lateinit var statActions: TextView
    private lateinit var statLikes: TextView
    private lateinit var statRefresh: TextView
    private lateinit var serviceRow: TextView
    private lateinit var serviceButton: Button
    private lateinit var logView: TextView

    private val refresh = object : Runnable {
        override fun run() {
            refreshStatus()
            refreshLog()
            ui.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BotConfig.load(this)
        Logger.init(this)
        window.statusBarColor = color(R.color.bg)
        window.navigationBarColor = color(R.color.bg)
        setContentView(buildContent())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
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
    // Helpers de style
    // ------------------------------------------------------------------------------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun color(id: Int): Int = resources.getColor(id, theme)

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fill)
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun gradient(from: Int, to: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(from, to)).apply {
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color(R.color.card), 24, color(R.color.card_stroke))
        elevation = dp(3).toFloat()
        setPadding(dp(20), dp(20), dp(20), dp(20))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(16) }
    }

    private fun title(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(color(R.color.gold))
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.08f
        setPadding(0, 0, 0, dp(8))
    }

    private fun body(text: String, sizeSp: Float = 15f, c: Int = color(R.color.text)): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(c)
        }

    private fun secondaryButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setTextColor(color(R.color.text))
        stateListAnimator = null
        minHeight = dp(50)
        background = rounded(color(R.color.button), 16, color(R.color.card_stroke))
        setPadding(dp(14), dp(10), dp(14), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    // ------------------------------------------------------------------------------------
    // Construction de l'écran
    // ------------------------------------------------------------------------------------

    private fun buildContent(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(28))
        }

        // En-tête : logo + nom.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_logo)
            layoutParams = LinearLayout.LayoutParams(dp(60), dp(60))
        })
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        names.addView(TextView(this).apply {
            text = "Ermite Kyubi"
            textSize = 27f
            setTextColor(color(R.color.text))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        names.addView(body("LE SOUFFLE DU KYŪBI • AUTOMATISATION AFree", 11f, color(R.color.text_dim)))
        header.addView(names)
        col.addView(header)

        // Carte d'état + bouton Commencer.
        val state = card()
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(10) }
        }
        statusText = TextView(this).apply {
            textSize = 20f
            setTextColor(color(R.color.text))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        statusRow.addView(statusDot)
        statusRow.addView(statusText)
        state.addView(statusRow)
        statusHint = body("", 13f, color(R.color.text_dim)).apply { setPadding(0, dp(4), 0, dp(12)) }
        state.addView(statusHint)

        startButton = Button(this).apply {
            isAllCaps = false
            textSize = 18f
            setTextColor(Color.WHITE)
            letterSpacing = 0.03f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            stateListAnimator = null
            minHeight = dp(58)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener { onStartStop() }
        }
        state.addView(startButton)
        state.addView(secondaryButton("Tester un like maintenant") {
            val service = BotService.instance
            when {
                service == null -> Toast.makeText(this, "Activez d'abord le service d'accessibilité", Toast.LENGTH_LONG).show()
                service.started -> Toast.makeText(this, "Arrêtez le bot avant de tester", Toast.LENGTH_SHORT).show()
                else -> service.testLike()
            }
        })

        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        statActions = statBlock(stats, "Actions")
        statLikes = statBlock(stats, "Likes")
        statRefresh = statBlock(stats, "Actualisations")
        state.addView(stats)
        col.addView(state)

        // Carte Préparation.
        val setup = card()
        setup.addView(title("01  •  PRÉPARATION"))
        serviceRow = body("")
        setup.addView(serviceRow)
        serviceButton = secondaryButton("Activer le service d'accessibilité") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        setup.addView(serviceButton)
        setup.addView(secondaryButton("Exempter de l'optimisation batterie") { requestBatteryExemption() })
        col.addView(setup)

        // Carte Réglages.
        val settings = card()
        settings.addView(title("02  •  CONFIGURATION"))
        settings.addView(body("Onglet à traiter", 14f))
        settings.addView(modeSelector())
        settings.addView(body("Vitesse", 14f))
        settings.addView(speedSelector())
        settings.addView(Switch(this).apply {
            text = "Mode simulation (journalise sans appuyer)"
            setTextColor(color(R.color.text))
            isChecked = BotConfig.dryRun
            setPadding(0, dp(4), 0, dp(8))
            setOnCheckedChangeListener { _, on ->
                BotConfig.dryRun = on
                BotConfig.save(this@MainActivity)
            }
        })
        settings.addView(slider("Force du glissement", 1, 5, BotConfig.swipeStrength, { "$it / 5" }) {
            BotConfig.swipeStrength = it
        })
        settings.addView(slider("Probabilité de like", 0, 100, (BotConfig.likeProbability * 100).toInt(), { "$it %" }) {
            BotConfig.likeProbability = it / 100.0
        })
        settings.addView(slider("Session min", 1, 60, BotConfig.sessionMinutesMin, { "$it min" }) {
            BotConfig.sessionMinutesMin = it
            if (BotConfig.sessionMinutesMax < it) BotConfig.sessionMinutesMax = it
        })
        settings.addView(slider("Session max", 1, 120, BotConfig.sessionMinutesMax, { "$it min" }) {
            BotConfig.sessionMinutesMax = it
            if (BotConfig.sessionMinutesMin > it) BotConfig.sessionMinutesMin = it
        })
        settings.addView(slider("Pause min", 1, 60, BotConfig.pauseMinutesMin, { "$it min" }) {
            BotConfig.pauseMinutesMin = it
            if (BotConfig.pauseMinutesMax < it) BotConfig.pauseMinutesMax = it
        })
        settings.addView(slider("Pause max", 1, 180, BotConfig.pauseMinutesMax, { "$it min" }) {
            BotConfig.pauseMinutesMax = it
            if (BotConfig.pauseMinutesMin > it) BotConfig.pauseMinutesMin = it
        })
        settings.addView(slider("Début de la plage active", 0, 23, BotConfig.activeStartHour, { "$it h" }) {
            BotConfig.activeStartHour = it
        })
        settings.addView(slider("Fin de la plage active", 1, 24, BotConfig.activeEndHour, { "$it h" }) {
            BotConfig.activeEndHour = it
        })
        settings.addView(slider("Visionnage min", 1, 20, (BotConfig.watchMinMs / 1000L).toInt().coerceAtLeast(1), { "$it s" }) {
            BotConfig.watchMinMs = it * 1000L
            if (BotConfig.watchMaxMs < BotConfig.watchMinMs) BotConfig.watchMaxMs = BotConfig.watchMinMs
        })
        settings.addView(slider("Visionnage max", 5, 90, (BotConfig.watchMaxMs / 1000L).toInt().coerceAtLeast(5), { "$it s" }) {
            BotConfig.watchMaxMs = it * 1000L
            if (BotConfig.watchMinMs > BotConfig.watchMaxMs) BotConfig.watchMinMs = BotConfig.watchMaxMs
        })
        col.addView(settings)

        // Carte Journal.
        val logs = card()
        logs.addView(title("03  •  JOURNAL D’ACTIVITÉ"))
        logView = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(color(R.color.log_bg), 14)
            setTextColor(color(R.color.text_dim))
            setTextIsSelectable(true)
        }
        logs.addView(logView)
        logs.addView(secondaryButton("Exporter le journal") { exportLog() })
        col.addView(logs)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(color(R.color.bg))
            isFillViewport = true
            addView(col, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // Targeting SDK 35 : l'application est dessinée sous les barres système, on ajoute les marges.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(
                insets.systemWindowInsetLeft,
                insets.systemWindowInsetTop,
                insets.systemWindowInsetRight,
                insets.systemWindowInsetBottom,
            )
            insets
        }
        return scroll
    }

    private var modeShorts: Button? = null
    private var modeVideos: Button? = null

    /** Deux boutons exclusifs : Shorts (cœur + défilement) ou Vidéos (ouvrir, liker, revenir). */
    private fun modeSelector(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(10))
        }
        fun make(label: String, mode: Int): Button = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.WHITE)
            stateListAnimator = null
            minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (mode == BotConfig.MODE_SHORTS) rightMargin = dp(6) else leftMargin = dp(6)
            }
            setOnClickListener {
                if (BotConfig.mode != mode) {
                    BotConfig.mode = mode
                    BotConfig.save(this@MainActivity)
                    refreshModeButtons()
                    // Si le bot tourne, on le relance pour qu'il bascule sur le bon onglet.
                    val service = BotService.instance
                    if (service != null && service.started) service.startBot()
                }
            }
        }
        modeShorts = make("Shorts", BotConfig.MODE_SHORTS)
        modeVideos = make("Vidéos", BotConfig.MODE_VIDEOS)
        row.addView(modeShorts)
        row.addView(modeVideos)
        refreshModeButtons()
        return row
    }

    /** Quatre boutons exclusifs : Lent, Normal, Rapide et Très rapide. Recrée l'écran pour rafraîchir les curseurs. */
    private fun speedSelector(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(10))
        }
        val labels = listOf("Lent", "Normal", "Rapide", "Très rapide")
        labels.forEachIndexed { i, label ->
            row.addView(Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 14f
                setTextColor(Color.WHITE)
                stateListAnimator = null
                minHeight = dp(48)
                background = if (BotConfig.speed == i) gradient(color(R.color.pink), color(R.color.orange), 14)
                else rounded(color(R.color.card_stroke), 14)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) leftMargin = dp(6)
                }
                setOnClickListener {
                    if (BotConfig.speed != i) {
                        BotConfig.applySpeed(i)
                        BotConfig.save(this@MainActivity)
                        recreate()
                    }
                }
            })
        }
        return row
    }

    private fun refreshModeButtons() {
        val shorts = BotConfig.mode == BotConfig.MODE_SHORTS
        modeShorts?.background = if (shorts) gradient(color(R.color.pink), color(R.color.orange), 14) else rounded(color(R.color.card_stroke), 14)
        modeVideos?.background = if (!shorts) gradient(color(R.color.pink), color(R.color.orange), 14) else rounded(color(R.color.card_stroke), 14)
    }

    /** Ajoute un bloc "valeur + libellé" à la rangée de statistiques et renvoie la vue de la valeur. */
    private fun statBlock(row: LinearLayout, label: String): TextView {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val value = TextView(this).apply {
            text = "0"
            textSize = 24f
            setTextColor(color(R.color.text))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        box.addView(value)
        box.addView(body(label, 11f, color(R.color.text_dim)).apply { gravity = Gravity.CENTER })
        row.addView(box)
        return value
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
            setPadding(0, dp(10), 0, dp(8))
        }
        val label = body("$title : ${fmt(initial.coerceIn(min, max))}", 14f)
        val bar = SeekBar(this).apply {
            this.max = max - min
            progress = initial.coerceIn(min, max) - min
            progressTintList = ColorStateList.valueOf(color(R.color.orange))
            thumbTintList = ColorStateList.valueOf(color(R.color.orange))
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
    // Actions
    // ------------------------------------------------------------------------------------

    private fun onStartStop() {
        val service = BotService.instance
        if (service == null) {
            val msg = if (isServiceEnabled()) {
                "Le service démarre, réessayez dans quelques secondes"
            } else {
                "Activez d'abord le service d'accessibilité Ermite Kyubi"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            if (!isServiceEnabled()) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        if (service.started) {
            service.stopBot()
        } else {
            BotConfig.save(this)
            service.startBot()
            // Le bot ramène AFree au premier plan ; on laisse l'écran à AFree dès maintenant.
            val launch = packageManager.getLaunchIntentForPackage(Targets.PACKAGE)
            if (launch != null) {
                startActivity(launch)
            } else {
                Toast.makeText(this, "AFree (${Targets.PACKAGE}) est introuvable sur ce téléphone", Toast.LENGTH_LONG).show()
            }
        }
        refreshStatus()
    }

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
        val service = BotService.instance
        val enabled = isServiceEnabled()
        val connected = service != null
        val started = service?.started == true

        serviceRow.text = when {
            connected -> "✓ Service d'accessibilité actif"
            enabled -> "… Service activé, connexion en cours"
            else -> "✗ Service d'accessibilité désactivé"
        }
        serviceRow.setTextColor(color(if (connected) R.color.green else if (enabled) R.color.amber else R.color.red))
        serviceButton.visibility = if (connected) View.GONE else View.VISIBLE

        val dot = when {
            !connected -> R.color.red
            !started -> R.color.amber
            else -> R.color.green
        }
        statusDot.background = rounded(color(dot), 6)
        statusText.text = when {
            !connected -> "Service inactif"
            !started -> "Prêt à démarrer"
            else -> "En cours : ${BotService.statState}"
        }
        statusHint.text = when {
            !connected -> "Activez Ermite Kyubi dans les réglages d'accessibilité."
            !started -> "Choisissez Shorts ou Vidéos, puis Commencer : AFree s'ouvre et le bot démarre."
            BotConfig.dryRun -> "Mode simulation : rien n'est touché, tout est journalisé."
            else -> "Ne touchez pas l'écran pendant que le bot travaille."
        }

        if (started) {
            startButton.text = "■  Arrêter"
            startButton.background = gradient(color(R.color.red), Color.parseColor("#8E1B00"), 18)
        } else {
            startButton.text = "▶  Commencer"
            startButton.background = gradient(color(R.color.pink), color(R.color.orange), 18)
        }
        startButton.alpha = if (connected) 1f else 0.6f

        statActions.text = BotService.statActions.toString()
        statLikes.text = BotService.statLikes.toString()
        statRefresh.text = BotService.statRefreshes.toString()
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
