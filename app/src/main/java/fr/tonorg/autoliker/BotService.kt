package fr.tonorg.autoliker

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PointF
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import java.util.Calendar

/**
 * Service d'accessibilité : machine à états pilotée par un Handler du thread principal.
 *
 * Cycle : tick → fin de session ? → plage horaire ? → premier plan ? → regarder (durée aléatoire)
 * → like éventuel → glissement → tick. Tous les appels aux API d'accessibilité se font sur le
 * thread principal (Handler(Looper.getMainLooper()) et callbacks de gestes sur ce même Handler).
 *
 * Les gestes passent exclusivement par dispatchGesture() (voir Ui.kt).
 */
class BotService : AccessibilityService() {

    companion object {
        const val ACTION_TOGGLE_PAUSE = "fr.tonorg.autoliker.TOGGLE_PAUSE"
        private const val CHANNEL_ID = "autoliker_status"
        const val NOTIF_ID = 1001

        /** Instance connectée du service (thread principal), ou null si le service n'est pas activé. */
        @Volatile var instance: BotService? = null

        /** Statistiques lisibles par l'écran principal. */
        @Volatile var statState: String = "arrêté"
        @Volatile var statActions: Int = 0
        @Volatile var statLikes: Int = 0
        @Volatile var statRefreshes: Int = 0

        /** Crée le canal de notification (idempotent). */
        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(CHANNEL_ID, "État du bot", NotificationManager.IMPORTANCE_LOW)
                channel.description = "Compteur d'actions et bouton pause"
                nm.createNotificationChannel(channel)
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val watchdogRunnable = Runnable { onWatchdog() }
    private val pauseReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            togglePause()
        }
    }

    private var running = false
    private var receiverRegistered = false

    /** Vrai après un appui sur « Commencer » : sans cela le service reste inactif. */
    var started = false
        private set

    private var refreshes = 0
    private var stuckRefreshes = 0

    /** Retour visuel (anneaux sur les appuis, bandeau de statut). */
    private val overlay by lazy { TouchOverlay(this) }

    /** Dernier événement reçu d'AFree : sert à tolérer une racine d'accessibilité momentanément absente. */
    @Volatile private var lastTargetEvent = 0L

    /** Vrai tant qu'il faut (re)sélectionner l'onglet du mode choisi (au démarrage et après récupération). */
    private var needTab = true

    /** Mode Vidéos : vrai quand une vidéo est ouverte dans le lecteur. */
    private var inPlayer = false
    /** Après un retour depuis Vidéos, actualiser Shorts dès que l'onglet est sélectionné. */
    private var refreshShortsAfterTab = false

    /** Génération courante : incrémentée à chaque récupération pour invalider les callbacks en attente. */
    private var gen = 0

    private var sessionEndAt = 0L
    private var pauseUntil = 0L
    private var offHours = false
    private var watchdogArmed = false

    private var actions = 0
    private var likes = 0
    private var events = 0

    private var lastSignature = 0
    private var lastVisualSignature = 0L
    private var sameScreenCount = 0

    // ---------------------------------------------------------------------------------------
    // Cycle de vie
    // ---------------------------------------------------------------------------------------

    override fun onServiceConnected() {
        super.onServiceConnected()
        BotConfig.load(this)
        Logger.init(this)
        handler.removeCallbacksAndMessages(null)
        gen++
        running = true
        actions = 0
        likes = 0
        events = 0
        sessionEndAt = 0L
        pauseUntil = 0L
        offHours = false
        sameScreenCount = 0
        lastSignature = 0
        lastVisualSignature = 0L
        refreshes = 0
        stuckRefreshes = 0
        instance = this
        ensureChannel(this)
        registerPauseReceiver()
        Logger.log("service", null, null, 0, "connected dryRun=${BotConfig.dryRun} resume=${BotConfig.autoResume}")
        if (BotConfig.autoResume) startBot() else {
            started = false
            updateNotification()
        }
    }

    /** Bouton « Commencer » : lance (ou relance) le cycle. */
    fun startBot() {
        started = true
        // Le workflow demandé commence toujours par Shorts ; le passage à Vidéos
        // est automatique uniquement quand le fil Shorts est réellement bloqué/épuisé.
        BotConfig.mode = BotConfig.MODE_SHORTS
        BotConfig.paused = false
        BotConfig.autoResume = true
        BotConfig.save(this)
        gen++
        handler.removeCallbacksAndMessages(null)
        actions = 0
        likes = 0
        refreshes = 0
        stuckRefreshes = 0
        sessionEndAt = 0L
        pauseUntil = 0L
        sameScreenCount = 0
        lastSignature = 0
        lastVisualSignature = 0L
        needTab = true
        inPlayer = false
        refreshShortsAfterTab = false
        overlay.show()
        val (sw0, sh0) = screenSize()
        Logger.log("screen", null, null, 0, "${sw0}x${sh0} (displayMetrics ${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels})")
        overlay.message("AutoLiker démarre")
        Logger.log("start", null, null, 0, "demandé par l'utilisateur mode=${BotConfig.mode}")
        updateNotification()
        armWatchdog()
        later(Human.settle()) { tick() }
    }

    /**
     * Bouton « Tester un like » : ramène AFree au premier plan, tape UNE fois sur le bouton like
     * (ou sa position de repli) et l'affiche à l'écran. Sans effet pendant que le bot tourne.
     */
    fun testLike() {
        if (started) return
        gen++
        handler.removeCallbacksAndMessages(null)
        overlay.show()
        Logger.log("test", null, null, 0, "début du test de like")
        if (!isTargetForeground()) bringToFront()
        later(Human.settle() + Human.settle()) {
            val (w, h) = screenSize()
            Logger.log("screen", null, null, 0, "${w}x$h (displayMetrics ${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels})")
            if (!isTargetForeground()) {
                overlay.message("AFree n'est pas au premier plan")
                Logger.log("test", null, null, 0, "AFree absent du premier plan")
                handler.postDelayed({ if (!started) overlay.hide() }, 3_000L)
                return@later
            }
            val target = findLikeTarget()
            if (target is LikeTarget.AlreadyLiked) {
                overlay.message("Déjà liké : rien à faire")
                Logger.log("test", null, null, 0, "déjà liké")
                handler.postDelayed({ if (!started) overlay.hide() }, 3_000L)
                return@later
            }
            if (target !is LikeTarget.Found) {
                overlay.message("Bouton like non détecté : aucun appui envoyé")
                Logger.log("test", null, null, 0, "like target not found; safe skip")
                handler.postDelayed({ if (!started) overlay.hide() }, 3_000L)
                return@later
            }
            val x = target.rect.exactCenterX()
            val y = target.rect.exactCenterY()
            overlay.message("Test : appui sur le cœur")
            press(x, y, "test-like:${target.how}") {
                overlay.message("❤ Appui envoyé")
                handler.postDelayed({ if (!started) overlay.hide() }, 3_000L)
            }
        }
    }

    /** Bouton « Arrêter » : annule tout ce qui est en attente. */
    fun stopBot() {
        started = false
        BotConfig.autoResume = false
        BotConfig.save(this)
        gen++
        handler.removeCallbacksAndMessages(null)
        disarmWatchdog()
        overlay.message("AutoLiker arrêté")
        handler.postDelayed({ if (!started) overlay.hide() }, 2_700L)
        Logger.log("stop", null, null, 0, "demandé par l'utilisateur actions=$actions likes=$likes")
        updateNotification()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On ne réagit pas aux événements (le cycle est piloté par le Handler) ; on les compte
        // pour les statistiques écrites dans le journal à chaque fin de session.
        if (event != null) {
            events++
            if (event.packageName?.toString() == Targets.PACKAGE) lastTargetEvent = System.currentTimeMillis()
        }
    }

    override fun onInterrupt() {
        Logger.log("service", null, null, 0, "interrupted")
    }

    override fun onDestroy() {
        running = false
        started = false
        instance = null
        overlay.hide()
        statState = "service désactivé"
        gen++
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            try {
                unregisterReceiver(pauseReceiver)
            } catch (e: IllegalArgumentException) {
                // Déjà désenregistré.
            }
            receiverRegistered = false
        }
        getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        Logger.log("service", null, null, 0, "destroyed actions=$actions likes=$likes")
        super.onDestroy()
    }

    private fun registerPauseReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(ACTION_TOGGLE_PAUSE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pauseReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(pauseReceiver, filter)
        }
        receiverRegistered = true
    }

    // ---------------------------------------------------------------------------------------
    // Planification
    // ---------------------------------------------------------------------------------------

    /** Programme [block] après [delayMs], sauf si le service s'est arrêté ou a été réinitialisé entre-temps. */
    private fun later(delayMs: Long, block: () -> Unit) {
        val g = gen
        handler.postDelayed({
            if (running && g == gen) block()
        }, delayMs.coerceAtLeast(1L))
    }

    /** Prochaine vérification d'état quand le bot ne travaille pas (pause, hors plage, pause manuelle). */
    private fun idleTick(maxMs: Long = Long.MAX_VALUE) {
        disarmWatchdog()
        later(minOf(maxMs, Human.idle())) { tick() }
    }

    private fun armWatchdog() {
        handler.removeCallbacks(watchdogRunnable)
        handler.postDelayed(watchdogRunnable, Human.watchdog())
        watchdogArmed = true
    }

    private fun disarmWatchdog() {
        handler.removeCallbacks(watchdogRunnable)
        watchdogArmed = false
    }

    /** Un geste ou une étape vient d'aboutir : on repousse le watchdog. */
    private fun markProgress() {
        if (running) armWatchdog()
    }

    // ---------------------------------------------------------------------------------------
    // Machine à états
    // ---------------------------------------------------------------------------------------

    private fun tick() {
        if (!running || !started) return
        val now = System.currentTimeMillis()

        if (BotConfig.paused) {
            idleTick()
            return
        }
        if (now < pauseUntil) {
            idleTick(pauseUntil - now)
            return
        }

        // Fin de session → pause.
        if (sessionEndAt == 0L) {
            sessionEndAt = now + Human.session()
            Logger.log("session", null, null, sessionEndAt - now, "start")
        }
        if (now >= sessionEndAt) {
            val pause = Human.pause()
            pauseUntil = now + pause
            sessionEndAt = 0L
            Logger.log("pause", null, null, pause, "session-end actions=$actions likes=$likes events=$events")
            updateNotification()
            idleTick(pause)
            return
        }

        // Plage horaire active.
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (!BotConfig.isActiveHour(hour)) {
            if (!offHours) {
                offHours = true
                Logger.log("sleep", null, null, 0, "hors plage horaire (heure=$hour)")
                updateNotification()
            }
            idleTick()
            return
        }
        if (offHours) {
            offHours = false
            Logger.log("wake", null, null, 0, "dans la plage horaire (heure=$hour)")
            updateNotification()
        }

        if (!watchdogArmed) armWatchdog()

        // Application cible au premier plan ?
        if (!isTargetForeground()) {
            bringToFront()
            later(Human.settle()) { tick() }
            return
        }

        // Sélection de l'onglet du mode (Shorts ou Vidéos), une fois au démarrage et après récupération.
        if (needTab) {
            selectTab()
            return
        }
        // Mode Vidéos : on ouvre d'abord une vignette, puis on regarde dans le lecteur.
        if (BotConfig.mode == BotConfig.MODE_VIDEOS && !inPlayer) {
            if (checkStuck()) return
            openCard()
            return
        }

        updateNotification()
        later(Human.watch()) { act() }
    }

    /** Sélectionne l'onglet demandé en lisant son libellé et son contrôle cliquable actuel. */
    private fun selectTab() {
        val labels = if (BotConfig.mode == BotConfig.MODE_VIDEOS) {
            listOf("vidéos", "videos", "video")
        } else {
            listOf("shorts")
        }
        val target = findClickableLabelRect(labels)
        if (target == null) {
            Logger.log("tab", null, null, 0, "onglet non identifié dans l'arbre d'accessibilité ; aucun appui")
            overlay.message("Onglet non identifié · observation en attente")
            later(Human.settle() + Human.gap()) { tick() }
            return
        }
        needTab = false
        press(target.exactCenterX(), target.exactCenterY(), "tab:accessibility") {
            later(Human.settle()) {
                if (refreshShortsAfterTab && BotConfig.mode == BotConfig.MODE_SHORTS) {
                    refreshShortsAfterTab = false
                    refreshFeed()
                } else {
                    tick()
                }
            }
        }
    }

    /** Mode Vidéos : choisit une vignette parmi les grands contrôles cliquables détectés. */
    private fun openCard() {
        val cards = findVideoCardRects()
        if (cards.isEmpty()) {
            Logger.log("open-video", null, null, 0, "aucune vignette cliquable identifiée ; aucun appui")
            overlay.message("Vignette non identifiée · observation en attente")
            later(Human.settle() + Human.gap()) { tick() }
            return
        }
        val target = cards.minByOrNull { it.top } ?: return
        press(target.exactCenterX(), target.exactCenterY(), "open-video:accessibility") {
            inPlayer = true
            later(Human.settle()) { tick() }
        }
    }

    /** Mode Vidéos : retour au fil (action globale Retour), puis défilement du fil. */
    private fun leaveVideo(w: Int, h: Int) {
        later(Human.gap()) {
            if (BotConfig.dryRun) {
                Logger.log("back[dry]", null, null, 0, "simulated")
            } else {
                val ok = performGlobalAction(GLOBAL_ACTION_BACK)
                Logger.log("back", null, null, 0, if (ok) "ok" else "failed")
            }
            actions++
            markProgress()
            inPlayer = false
            later(Human.settle()) {
                swipe(w, h, true, "feed-scroll") { endCycle() }
            }
        }
    }

    /** Après le like (ou la décision de ne pas liker) : vidéo suivante selon le mode. */
    private fun next(w: Int, h: Int, back: Boolean) {
        if (BotConfig.mode == BotConfig.MODE_VIDEOS) leaveVideo(w, h) else scrollThen(w, h, back)
    }

    /** Fin du visionnage : décide du like, puis glisse vers la vidéo suivante. */
    private fun act() {
        if (BotConfig.paused) { idleTick(); return }
        // Les yeux observent chaque vidéo avant toute décision.
        ScreenVision.observe(this) { result ->
            if (!started) {
                result.getOrNull()?.previewBitmap?.recycle()
                return@observe
            }
            val snapshot = result.getOrNull()
            if (snapshot != null) {
                Logger.log("vision", null, null, 0, "OCR ${snapshot.width}x${snapshot.height} signature=${snapshot.visualSignature} icons=${snapshot.iconCandidates.joinToString { "${it.kind}:${"%.2f".format(it.confidence)}${if (it.kind == VisualIconKind.HEART) ":filled=${it.filled}" else ""}" }}: ${snapshot.describe()}")
                val visualHints = snapshot.iconCandidates.joinToString { candidate ->
                    val state = if (candidate.kind == VisualIconKind.HEART) when (candidate.filled) {
                        true -> " · rempli"
                        false -> " · contour"
                        null -> " · état incertain"
                    } else ""
                    "${candidate.kind} ${(candidate.confidence * 100).toInt()}%$state"
                }
                val visionDetail = listOf(
                    snapshot.describe().ifBlank { "Aucun texte détecté · image analysée" },
                    visualHints
                ).filter { it.isNotBlank() }.joinToString(" · ")
                overlay.vision("YEUX ACTIFS", visionDetail, snapshot.previewBitmap)
                overlay.message("Observation terminée · ${snapshot.lines.size} lignes · ${snapshot.iconCandidates.size} icônes")
            } else {
                Logger.log("vision", null, null, 0, "capture/OCR indisponible")
                overlay.vision("VISION INDISPONIBLE", "Capture OCR impossible · ciblage accessibilité uniquement")
                overlay.message("Vision indisponible · accessibilité")
            }
            actAfterObservation(snapshot)
        }
    }

    private fun actAfterObservation(snapshot: VisionSnapshot?) {
        if (BotConfig.paused) { idleTick(); return }
        var visualDecision: AgentDecision? = null
        if (snapshot != null) {
            val currentControls = captureVisibleControls()
            // PC companion receives this exact full frame asynchronously for diagnostics only.
            // Its model output is never used to authorize a tap or gesture.
            CompanionVisionClient.observe(snapshot, currentControls) { result ->
                handler.post {
                    // A slow CPU-side model may answer after the feed has moved on.
                    // Keep stale diagnostics in the log, but do not present them as current eyes.
                    val isFreshFrame = System.currentTimeMillis() - snapshot.capturedAt < 12_000L
                    if (started) result.onSuccess { observation: PcVisionObservation ->
                        Logger.log(
                            "pc-vision", null, null, 0,
                            "scene=${observation.scene} feedEnd=${observation.feedEnd} " +
                                "elements=${observation.elements} note=${observation.modelNote}"
                        )
                        if (isFreshFrame) overlay.message("Vision PC · ${observation.scene} · ${observation.elements.size} éléments")
                    }.onFailure { error ->
                        Logger.log("pc-vision-error", null, null, 0, error.message ?: "Échec compagnon PC")
                        if (isFreshFrame) overlay.message("PC vision indisponible · ${error.message?.take(90) ?: "erreur"}")
                    }
                }
            }
            val decision = VisualAgent.decide(snapshot, currentControls)
            visualDecision = decision
            Logger.log(
                "agent-decision", null, null, 0,
                "scene=${decision.scene} intent=${decision.intent} confiance=${"%.2f".format(decision.confidence)} " +
                    "controls=${currentControls.size} regions=${snapshot.uiRegions.size} reason=${decision.reason}"
            )
            overlay.vision(
                "AGENT · ${decision.scene}",
                "${decision.intent} · ${(decision.confidence * 100).toInt()}% · régions ${snapshot.uiRegions.size} · ${decision.reason}",
                snapshot.previewBitmap
            )
        }
        if (BotConfig.mode == BotConfig.MODE_SHORTS) {
            if (isEndOfFeed(snapshot)) {
                Logger.log("feed-end", null, null, 0, "message de fin de fil détecté par OCR")
                overlay.vision("FIN DU FIL DÉTECTÉ", "Recherche de la commande d'actualisation")
                refreshFeed()
                return
            }
            if (checkStuck(snapshot)) return
        }
        val (sw, sh) = screenSize()
        val accessibilityTarget = findLikeTarget()
        val agentTarget = if (accessibilityTarget is LikeTarget.NotFound) {
            when (visualDecision?.intent) {
                AgentIntent.SKIP_ALREADY_LIKED -> LikeTarget.AlreadyLiked
                AgentIntent.LIKE -> visualDecision?.let { decision ->
                    val bounds = decision.target
                    val anchor = decision.anchor
                    if (bounds != null && anchor != null) {
                        val match = findClickableForAnchor(anchor, bounds)
                        if (match != null) {
                            Logger.log(
                                "vision-rect", match.tapBounds.exactCenterX(), match.tapBounds.exactCenterY(), 0,
                                "ancre=" + anchor.left + "," + anchor.top + "," + anchor.right + "," + anchor.bottom +
                                    " contrôle=" + match.controlBounds.left + "," + match.controlBounds.top + "," +
                                    match.controlBounds.right + "," + match.controlBounds.bottom + " méthode=" + match.strategy
                            )
                            LikeTarget.Found(match.tapBounds, "visual-agent-" + match.strategy)
                        } else {
                            Logger.log(
                                "vision-rect", anchor.toRect().exactCenterX(), anchor.toRect().exactCenterY(), 0,
                                "cœur détecté mais aucun rectangle cliquable actuel ne contient son centre"
                            )
                            null
                        }
                    } else if (bounds != null) {
                        findClickableRectMatching(bounds)?.let { LikeTarget.Found(it, "visual-agent-semantic-control") }
                    } else null
                }
                else -> null
            }
        } else null
        val visualTarget = if (accessibilityTarget is LikeTarget.NotFound && agentTarget == null && snapshot != null) {
            findVisualLikeTarget(snapshot)
        } else agentTarget
        val target = visualTarget ?: accessibilityTarget
        when (target) {
            is LikeTarget.AlreadyLiked -> next(sw, sh, false)
            is LikeTarget.Found -> {
                val r = target.rect
                like(r.exactCenterX(), r.exactCenterY(), minOf(r.width(), r.height()), target.how, sw, sh)
            }
            is LikeTarget.NotFound -> {
                Logger.log("decision", null, null, 0, "like target not identified; safe skip")
                overlay.message("Like non identifié · aucune action")
                next(sw, sh, false)
            }
        }
    }

    /** Détecte quelques messages explicites de fin de fil, sans se fier à des coordonnées fixes. */
    private fun isEndOfFeed(snapshot: VisionSnapshot?): Boolean {
        if (snapshot == null) return false
        val endPhrases = listOf(
            "aucune vidéo disponible",
            "plus de vidéos",
            "pas d'autres vidéos",
            "no more videos",
            "you're all caught up",
            "you are all caught up",
            "you're up to date"
        )
        return snapshot.lines.any { line ->
            val text = line.value.lowercase().replace('’', '\'')
            val centerY = (line.top + line.bottom) / 2f
            val centerX = (line.left + line.right) / 2f
            centerY in (snapshot.height * 0.18f)..(snapshot.height * 0.84f) &&
                centerX in (snapshot.width * 0.12f)..(snapshot.width * 0.88f) &&
                endPhrases.any { text.contains(it) }
        }
    }

    /**
     * Complément OCR prudent : ne retient qu'un libellé explicite du bouton Like dans la colonne
     * droite, à l'emplacement courant. L'OCR ne fournit jamais de coordonnées mémorisées.
     */
    private fun findVisualLikeTarget(snapshot: VisionSnapshot): LikeTarget? {
        val likedHints = Targets.LIKED_HINTS
        val likeHints = Targets.LIKE_LABELS
        val candidate = snapshot.lines.firstOrNull { line ->
            val label = line.value.lowercase()
            val r = android.graphics.Rect(line.left, line.top, line.right, line.bottom)
            val rightSide = r.centerX() > snapshot.width * 0.68f
            val inVideoArea = r.centerY() in (snapshot.height * 0.15f).toInt()..(snapshot.height * 0.88f).toInt()
            val plausibleSize = r.width() in 8..(snapshot.width * 0.28f).toInt() &&
                r.height() in 8..(snapshot.height * 0.10f).toInt()
            rightSide && inVideoArea && plausibleSize &&
                (likedHints.any { label.contains(it) } || likeHints.any { label.contains(it) })
        }
        if (candidate != null) {
            val label = candidate.value.lowercase()
            if (likedHints.any { label.contains(it) }) {
                Logger.log("vision-like", null, null, 0, "OCR indique un contenu déjà aimé")
                return LikeTarget.AlreadyLiked
            }
            val clickable = findClickableRectContaining(
                (candidate.left + candidate.right) / 2,
                (candidate.top + candidate.bottom) / 2
            )
            if (clickable != null) {
                Logger.log("vision-like", clickable.exactCenterX(), clickable.exactCenterY(), 0, "indice OCR associé à un contrôle cliquable")
                return LikeTarget.Found(clickable, "ocr+clickable")
            }
            Logger.log("vision-like", null, null, 0, "libellé OCR sans contrôle cliquable associé")
        }

        // Le cœur est reconnu sur la capture actuelle. On distingue son contour (non aimé)
        // de sa forme remplie (déjà aimé), puis on exige un contrôle cliquable sous le pictogramme.
        val heart = snapshot.iconCandidates
            .filter { it.kind == VisualIconKind.HEART }
            .singleOrNull()
        if (heart != null) {
            val heartRect = heart.bounds.toRect()
            when (heart.filled) {
                true -> {
                    Logger.log("vision-heart", heartRect.exactCenterX(), heartRect.exactCenterY(), 0,
                        "cœur rempli détecté : vidéo déjà aimée")
                    return LikeTarget.AlreadyLiked
                }
                false -> {
                    val clickable = clickableForVisualIcon(heart)
                    if (clickable != null) {
                        Logger.log("vision-heart", clickable.exactCenterX(), clickable.exactCenterY(), 0,
                            "cœur contour reconnu et associé à un contrôle cliquable")
                        return LikeTarget.Found(clickable, "vision-heart")
                    }
                    Logger.log("vision-heart", heartRect.exactCenterX(), heartRect.exactCenterY(), 0,
                        "cœur contour reconnu, mais aucun contrôle cliquable fiable sous l'icône")
                }
                null -> Logger.log("vision-heart", heartRect.exactCenterX(), heartRect.exactCenterY(), 0,
                    "cœur reconnu, état rempli/contour incertain : aucune bascule")
            }
        }
        return null
    }

    /** Associe une icône visuelle à un contrôle cliquable proche, sans utiliser l'icône seule. */
    private fun clickableForVisualIcon(candidate: VisualIconCandidate): android.graphics.Rect? {
        val iconBounds = candidate.bounds.toRect()
        val cx = iconBounds.centerX()
        val cy = iconBounds.centerY()
        val match = findClickableForAnchor(candidate.bounds) ?: return null
        Logger.log(
            "vision-rect", cx.toFloat(), cy.toFloat(), 0,
            "association icône/contrôle=" + match.controlBounds.left + "," + match.controlBounds.top +
                "," + match.controlBounds.right + "," + match.controlBounds.bottom + " méthode=" + match.strategy
        )
        return match.tapBounds
    }

    /**
     * Détection de blocage : si le contenu de l'écran est identique sur trois cycles de suite
     * (les glissements n'ont rien changé), on tente une récupération. Inactif en mode simulation
     * puisqu'aucun geste n'y est envoyé.
     */
    private fun checkStuck(snapshot: VisionSnapshot? = null): Boolean {
        if (BotConfig.dryRun) return false
        val signature = screenSignature()
        val visualSignature = snapshot?.visualSignature ?: 0L
        val sameAccessibility = signature != 0 && signature == lastSignature
        val sameVisual = snapshot == null || (visualSignature != 0L && visualSignature == lastVisualSignature)
        if (sameAccessibility && sameVisual) sameScreenCount++ else sameScreenCount = 0
        lastSignature = signature
        if (snapshot != null) lastVisualSignature = visualSignature
        if (sameScreenCount >= 3) {
            sameScreenCount = 0
            lastSignature = 0
            lastBeforeStuck = signature
            if (BotConfig.mode == BotConfig.MODE_SHORTS) {
                if (stuckRefreshes < 8) {
                    // Compte chaque tentative, même si la nouvelle liste est visuellement identique.
                    stuckRefreshes++
                    Logger.log("stuck", null, null, 0,
                        "Shorts sans nouveau contenu : actualisation $stuckRefreshes/8")
                    overlay.message("Shorts · actualisation $stuckRefreshes/8")
                    refreshFeed()
                } else {
                    // Huit actualisations sans nouveau Short : pause fixe de 20 minutes.
                    val pauseMs = 20L * 60L * 1000L
                    stuckRefreshes = 0
                    pauseUntil = System.currentTimeMillis() + pauseMs
                    sameScreenCount = 0
                    lastSignature = 0
                    lastVisualSignature = 0L
                    needTab = true
                    Logger.log("workflow-pause", null, null, pauseMs,
                        "8 actualisations Shorts sans contenu à liker : pause 20 minutes puis reprise automatique")
                    overlay.message("Aucun Short disponible · pause 20 min")
                    updateNotification()
                    idleTick(pauseMs)
                }
            } else {
                // La liste Vidéos est épuisée : retour à Shorts, puis actualisation immédiate.
                BotConfig.mode = BotConfig.MODE_SHORTS
                BotConfig.save(this)
                needTab = true
                inPlayer = false
                refreshShortsAfterTab = true
                stuckRefreshes = 0
                lastSignature = 0
                lastVisualSignature = 0L
                Logger.log("workflow", null, null, 0,
                    "Vidéos épuisées : retour à Shorts puis actualisation")
                overlay.message("Vidéos épuisées · retour aux Shorts")
                later(Human.settle()) { tick() }
            }
            return true
        }
        return false
    }

    private var lastBeforeStuck = 0

    /** Tirer pour actualiser, attendre le chargement, puis reprendre le cycle. */
    private fun refreshFeed() {
        val (sw, sh) = screenSize()
        if (BotConfig.dryRun) {
            Logger.log("refresh[dry]", null, null, 0, "simulated")
            markProgress()
            later(Human.settle()) { tick() }
            return
        }
        if (BotConfig.mode == BotConfig.MODE_SHORTS) {
            // Recherche de la flèche en haut à droite sur la capture actuelle.
            ScreenVision.observe(this) { result ->
                if (!started) {
                    result.getOrNull()?.previewBitmap?.recycle()
                    return@observe
                }
                val snap = result.getOrNull()
                val ocrHint = snap?.lines?.firstOrNull {
                    (it.value.contains("actualiser", true) || it.value.contains("rafraîchir", true) ||
                        it.value.contains("refresh", true) || it.value.contains("reload", true)) &&
                    it.left > snap.width * 0.68 && it.top < snap.height * 0.28
                }
                // L'OCR indique où chercher, mais son rectangle de texte n'est jamais cliqué.
                val ocrTarget = ocrHint?.let {
                    findClickableRectContaining((it.left + it.right) / 2, (it.top + it.bottom) / 2)
                }
                val accessibilityTarget = ocrTarget ?: findRefreshControlRect()
                val visualRefresh = snap?.iconCandidates
                    ?.filter { it.kind == VisualIconKind.REFRESH && it.confidence >= 0.74f }
                    ?.singleOrNull()
                    ?.let { clickableForVisualIcon(it) }
                if (visualRefresh != null && accessibilityTarget == null) {
                    Logger.log("vision-refresh", visualRefresh.exactCenterX(), visualRefresh.exactCenterY(), 0,
                        "flèche circulaire reconnue et associée à un contrôle cliquable")
                }
                val target = accessibilityTarget ?: visualRefresh
                if (target == null) {
                    snap?.previewBitmap?.recycle()
                    Logger.log("refresh", null, null, 0, "flèche non identifiée ; aucun appui aveugle")
                    overlay.message("Flèche non identifiée · attente")
                    later(Human.settle() + Human.gap()) { tick() }
                    return@observe
                }
                snap?.previewBitmap?.recycle()
                // Le hash des pixels centraux varie aussi pendant la lecture normale d'une vidéo.
                // On mémorise donc l'arbre d'accessibilité avant le clic et on exige un changement
                // de contenu OCR ou de structure/texte accessible pour confirmer le rechargement.
                val beforeAccessibilitySignature = screenSignature()
                press(target.exactCenterX(), target.exactCenterY(), "refresh-top-right") {
                    later(Human.settle() + Human.gap()) {
                        ScreenVision.observe(this) { after ->
                            val nextSnapshot = after.getOrNull()
                            val afterAccessibilitySignature = screenSignature()
                            val evidence = RefreshEvidence.compare(
                                beforeText = snap?.textSignature ?: 0L,
                                afterText = nextSnapshot?.textSignature ?: 0L,
                                beforeAccessibility = beforeAccessibilitySignature,
                                afterAccessibility = afterAccessibilitySignature,
                                beforePixels = snap?.visualSignature ?: 0L,
                                afterPixels = nextSnapshot?.visualSignature ?: 0L
                            )
                            val changed = evidence.confirmed
                            Logger.log(
                                "refresh-verify", null, null, 0,
                                "confirmé=$changed texte=${evidence.textChanged} accessibilité=${evidence.accessibilityChanged} pixels=${evidence.pixelsChanged}"
                            )
                            if (changed) {
                                refreshes++
                                statRefreshes = refreshes
                                updateNotification()
                                overlay.vision(
                                    "ACTUALISATION CONFIRMÉE",
                                    nextSnapshot?.describe()?.ifBlank { "Nouveau contenu détecté" } ?: "Contenu accessible modifié",
                                    nextSnapshot?.previewBitmap
                                )
                            } else {
                                nextSnapshot?.previewBitmap?.recycle()
                                overlay.vision(
                                    "ACTUALISATION NON CONFIRMÉE",
                                    if (evidence.pixelsChanged) "Vidéo animée, mais fil non confirmé" else "Contenu identique · nouvelle observation nécessaire"
                                )
                            }
                            tick()
                        }
                    }
                }
            }
            return
        }
        Logger.log("refresh", null, null, 0, "actualisation automatique réservée au mode Shorts")
    }

    /**
     * Un cœur contour est liké par un seul appui. Aucun raté/double appui aléatoire :
     * un second appui pourrait retirer le J'aime que l'utilisateur vient de mettre.
     * Le cœur orange est traité en amont comme AlreadyLiked et n'arrive jamais ici.
     */
    private fun like(x: Float, y: Float, size: Int, how: String, w: Int, h: Int) {
        press(x, y, "like:$how", precise = true) {
            later(Human.gap()) {
                val state = findLikeTarget()
                if (state is LikeTarget.AlreadyLiked) {
                    likes++
                    stuckRefreshes = 0
                    Logger.log("verify", x, y, 0, "confirmé · cœur orange après appui")
                    overlay.message("✓ Like confirmé · #$likes")
                } else {
                    Logger.log("verify", x, y, 0, "état non confirmé · aucun second appui envoyé")
                    overlay.message("Appui envoyé · vérification incertaine")
                }
                updateNotification()
                next(w, h, false)
            }
        }
    }

    /** Glissement vers la vidéo suivante (avec retour arrière éventuel), puis retour au tick. */
    private fun scrollThen(w: Int, h: Int, back: Boolean) {
        later(Human.gap()) {
            val before = if (BotConfig.dryRun) 0 else screenSignature()
            swipe(w, h, true, "swipe") {
                // Vérifie que la vidéo a bien changé ; sinon un second glissement, plus franc.
                later(Human.press() + 350L) {
                    val after = if (before == 0) 0 else screenSignature()
                    if (before != 0 && after == before) {
                        Logger.log("swipe-retry", null, null, 0, "écran inchangé : nouveau glissement")
                        overlay.message("↻ Nouveau glissement")
                        swipe(w, h, true, "swipe-retry", strong = true) { afterSwipe(w, h, back) }
                    } else {
                        afterSwipe(w, h, back)
                    }
                }
            }
        }
    }

    private fun afterSwipe(w: Int, h: Int, back: Boolean) {
        if (!back) {
            endCycle()
            return
        }
        // Raté volontaire : retour arrière vers la vidéo précédente, puis nouveau passage à la suivante.
        later(Human.gap()) {
            swipe(w, h, false, "swipe-back") {
                later(Human.gap()) {
                    swipe(w, h, true, "swipe") { endCycle() }
                }
            }
        }
    }

    private fun endCycle() {
        later(Human.gap()) { tick() }
    }

    // ---------------------------------------------------------------------------------------
    // Gestes (journalisation + mode simulation)
    // ---------------------------------------------------------------------------------------

    private fun press(x: Float, y: Float, label: String, precise: Boolean = false, done: () -> Unit) {
        val ms = Human.press()
        if (BotConfig.dryRun) {
            Logger.log("$label[dry]", x, y, ms, "simulated")
            overlay.tap(x, y)
            actions++
            markProgress()
            updateNotification()
            done()
            return
        }
        val g = gen
        val holder = arrayOfNulls<PointF>(1)
        holder[0] = if (precise) tapPrecise(x, y, ms) { ok ->
            if (running && g == gen) {
                val p = holder[0]
                Logger.log(label, p?.x ?: x, p?.y ?: y, ms, if (ok) "ok" else "failed")
                actions++
                if (ok) markProgress()
                updateNotification()
                done()
            }
        } else tap(x, y, ms) { ok ->
            if (running && g == gen) {
                val p = holder[0]
                Logger.log(label, p?.x ?: x, p?.y ?: y, ms, if (ok) "ok" else "failed")
                actions++
                if (ok) markProgress()
                updateNotification()
                done()
            }
        }
        holder[0]?.let { overlay.tap(it.x, it.y) }
    }

    private fun swipe(w: Int, h: Int, up: Boolean, label: String, strong: Boolean = false, done: () -> Unit) {
        if (BotConfig.dryRun) {
            Logger.log("$label[dry]", w / 2f, h / 2f, 0, "simulated")
            actions++
            markProgress()
            updateNotification()
            done()
            return
        }
        val g = gen
        val holder = arrayOfNulls<SwipePlan>(1)
        val callback: (Boolean) -> Unit = { ok ->
            if (running && g == gen) {
                val plan = holder[0]
                val detail = if (plan == null) "" else " -> (${plan.x1.toInt()}, ${plan.y1.toInt()})"
                Logger.log(label, plan?.x0, plan?.y0, plan?.totalMs ?: 0L, (if (ok) "ok" else "failed") + detail)
                actions++
                if (ok) markProgress()
                updateNotification()
                done()
            }
        }
        holder[0] = if (up) swipeUp(h, w, callback, strong) else swipeDown(h, w, callback)
    }

    // ---------------------------------------------------------------------------------------
    // Premier plan, récupération, watchdog
    // ---------------------------------------------------------------------------------------

    private fun isTargetForeground(): Boolean {
        val pkg = withRoot { it.packageName?.toString() }
        if (pkg != null) return pkg == Targets.PACKAGE
        // Racine momentanément indisponible (changement de vidéo) : on se fie aux événements récents d'AFree.
        return System.currentTimeMillis() - lastTargetEvent < 6_000L
    }

    /** Remet l'application cible au premier plan via son intent de lancement. */
    private fun bringToFront() {
        val intent = packageManager.getLaunchIntentForPackage(Targets.PACKAGE)
        if (intent == null) {
            Logger.log("foreground", null, null, 0, "application cible introuvable (${Targets.PACKAGE})")
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
            Logger.log("foreground", null, null, 0, "launch-intent envoyé")
        } catch (e: Exception) {
            Logger.log("foreground", null, null, 0, "échec : ${e.javaClass.simpleName}")
        }
    }

    /** Annule tout ce qui est en attente, remet l'app au premier plan et repart sur un tick. */
    private fun recover() {
        needTab = true
        inPlayer = false
        gen++
        handler.removeCallbacksAndMessages(null)
        bringToFront()
        armWatchdog()
        later(Human.settle()) { tick() }
    }

    private fun onWatchdog() {
        if (!running) return
        watchdogArmed = false
        Logger.log("watchdog", null, null, 0, "aucune progression : récupération")
        recover()
    }

    // ---------------------------------------------------------------------------------------
    // Notification persistante
    // ---------------------------------------------------------------------------------------

    private fun togglePause() {
        BotConfig.paused = !BotConfig.paused
        Logger.log("pause", null, null, 0, if (BotConfig.paused) "manuelle" else "reprise")
        updateNotification()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val state = when {
            !started -> "arrêté"
            BotConfig.paused -> "en pause"
            System.currentTimeMillis() < pauseUntil -> "pause entre sessions"
            offHours -> "hors plage horaire"
            else -> "actif"
        }
        statState = state
        statActions = actions
        statLikes = likes
        statRefreshes = refreshes
        val mode = if (BotConfig.dryRun) " · simulation" else ""
        val toggleLabel = if (BotConfig.paused) "Reprendre" else "Pause"
        val toggleIcon = if (BotConfig.paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val toggle = PendingIntent.getBroadcast(
            this, 0, Intent(ACTION_TOGGLE_PAUSE).setPackage(packageName), flags,
        )
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), flags)
        val action = Notification.Action.Builder(
            Icon.createWithResource(this, toggleIcon), toggleLabel, toggle,
        ).build()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("AutoLiker : $state$mode")
            .setContentText("$actions actions · $likes likes")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(action)
            .build()
        nm.notify(NOTIF_ID, notification)
    }
}
