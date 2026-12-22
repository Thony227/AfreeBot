package fr.tonorg.autoliker

import android.content.Context

/**
 * Configuration globale, mutable et persistée dans SharedPreferences.
 *
 * Les champs sont lus par [Human] (tirages aléatoires) et par [BotService] ; ils sont modifiés
 * depuis [MainActivity]. Les champs sont @Volatile car le service (thread principal) et les tests
 * peuvent les lire depuis d'autres contextes d'exécution.
 *
 * Cet objet ne touche à Android que dans [load] et [save] : tout le reste est testable en JVM pure.
 */
object BotConfig {

    private const val PREFS = "autoliker_config"

    /** Onglet d'AFree à traiter : Shorts (cœur + glisser) ou Vidéos (ouvrir, liker, revenir). */
    const val MODE_SHORTS = 0
    const val MODE_VIDEOS = 1

    @Volatile var mode: Int = MODE_SHORTS

    /** Médiane du temps de visionnage (ms) et échelle des pauses entre gestes (1.0 = rythme humain posé). */
    @Volatile var watchMedianMs: Long = 9_000L
    @Volatile var gapScale: Double = 1.0

    /** Force du glissement vers la vidéo suivante, de 1 (doux) à 5 (très fort) : distance et vivacité. */
    @Volatile var swipeStrength: Int = 4

    /** Préréglage de vitesse : 0 = Lent, 1 = Normal, 2 = Rapide, 3 = Très rapide. */
    @Volatile var speed: Int = 0

    /** Applique un préréglage de vitesse (médiane de visionnage, bornes, pauses entre gestes). */
    fun applySpeed(level: Int) {
        speed = level.coerceIn(0, 3)
        when (speed) {
            0 -> { watchMedianMs = 9_000L; watchMinMs = 1_500L; watchMaxMs = 30_000L; gapScale = 1.0 }
            1 -> { watchMedianMs = 4_000L; watchMinMs = 1_000L; watchMaxMs = 15_000L; gapScale = 0.7 }
            2 -> { watchMedianMs = 1_500L; watchMinMs = 500L; watchMaxMs = 6_000L; gapScale = 0.45 }
            else -> { watchMedianMs = 900L; watchMinMs = 400L; watchMaxMs = 3_000L; gapScale = 0.30 }
        }
    }

    /** Si vrai : le bot journalise ce qu'il ferait, sans jamais dispatcher de geste. */
    @Volatile var dryRun: Boolean = false

    /** Probabilité (0.0 à 1.0) de liker une vidéo après l'avoir regardée. */
    @Volatile var likeProbability: Double = 0.68

    /** Bornes de durée d'une session de travail, en minutes. */
    @Volatile var sessionMinutesMin: Int = 3
    @Volatile var sessionMinutesMax: Int = 26

    /** Bornes de durée d'une pause entre deux sessions, en minutes. */
    @Volatile var pauseMinutesMin: Int = 1
    @Volatile var pauseMinutesMax: Int = 45

    /**
     * Plage horaire active : le bot travaille de [activeStartHour] (inclus) à [activeEndHour] (exclu).
     * Exemple 8 → 23 : actif de 08:00 à 22:59. Si début > fin, la plage passe minuit (ex. 22 → 6).
     * Si début == fin, le bot est actif 24 h/24.
     */
    @Volatile var activeStartHour: Int = 8
    @Volatile var activeEndHour: Int = 23

    /** Bornes du temps de visionnage avant décision, en millisecondes. */
    @Volatile var watchMinMs: Long = 1_500L
    @Volatile var watchMaxMs: Long = 30_000L

    /** Pause manuelle (bouton de la notification). Volontairement non persistée. */
    @Volatile var paused: Boolean = false

    /** Vrai si l'utilisateur a appuyé sur « Commencer » (et pas sur « Arrêter ») : reprise auto au démarrage. */
    @Volatile var autoResume: Boolean = false

    /** Remet toutes les valeurs par défaut (utilisé par les tests). */
    fun resetDefaults() {
        dryRun = false
        likeProbability = 0.68
        sessionMinutesMin = 3
        sessionMinutesMax = 26
        pauseMinutesMin = 1
        pauseMinutesMax = 45
        activeStartHour = 8
        activeEndHour = 23
        watchMinMs = 1_500L
        watchMaxMs = 30_000L
        paused = false
        autoResume = false
        mode = MODE_SHORTS
        applySpeed(0)
        swipeStrength = 4
    }

    /** Ramène les valeurs dans des plages cohérentes (min <= max, probabilité dans [0, 1]...). */
    fun sanitize() {
        likeProbability = if (likeProbability.isNaN()) 0.68 else likeProbability.coerceIn(0.0, 1.0)
        sessionMinutesMin = sessionMinutesMin.coerceAtLeast(1)
        if (sessionMinutesMax < sessionMinutesMin) sessionMinutesMax = sessionMinutesMin
        pauseMinutesMin = pauseMinutesMin.coerceAtLeast(1)
        if (pauseMinutesMax < pauseMinutesMin) pauseMinutesMax = pauseMinutesMin
        activeStartHour = activeStartHour.coerceIn(0, 24)
        activeEndHour = activeEndHour.coerceIn(0, 24)
        watchMinMs = watchMinMs.coerceAtLeast(200L)
        if (watchMaxMs < watchMinMs) watchMaxMs = watchMinMs
    }

    /** Vrai si [hour] (0 à 23) est dans la plage horaire active. */
    fun isActiveHour(hour: Int): Boolean {
        val start = activeStartHour
        val end = activeEndHour
        return when {
            start == end -> true
            start < end -> hour >= start && hour < end
            else -> hour >= start || hour < end
        }
    }

    /** Charge la configuration depuis les SharedPreferences (valeurs par défaut si absentes). */
    fun load(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        dryRun = p.getBoolean("dryRun", dryRun)
        likeProbability = p.getString("likeProbability", null)?.toDoubleOrNull() ?: likeProbability
        sessionMinutesMin = p.getInt("sessionMinutesMin", sessionMinutesMin)
        sessionMinutesMax = p.getInt("sessionMinutesMax", sessionMinutesMax)
        pauseMinutesMin = p.getInt("pauseMinutesMin", pauseMinutesMin)
        pauseMinutesMax = p.getInt("pauseMinutesMax", pauseMinutesMax)
        activeStartHour = p.getInt("activeStartHour", activeStartHour)
        activeEndHour = p.getInt("activeEndHour", activeEndHour)
        watchMinMs = p.getLong("watchMinMs", watchMinMs)
        watchMaxMs = p.getLong("watchMaxMs", watchMaxMs)
        autoResume = p.getBoolean("autoResume", autoResume)
        mode = p.getInt("mode", mode).coerceIn(MODE_SHORTS, MODE_VIDEOS)
        swipeStrength = p.getInt("swipeStrength", swipeStrength).coerceIn(1, 5)
        if (p.contains("speed")) {
            speed = p.getInt("speed", speed).coerceIn(0, 3)
            watchMedianMs = p.getLong("watchMedianMs", watchMedianMs)
            gapScale = p.getString("gapScale", null)?.toDoubleOrNull() ?: gapScale
        } else {
            // Première utilisation : rythme "Normal" (plus rapide que la spec d'origine, réglable).
            applySpeed(1)
        }
        sanitize()
    }

    /** Persiste la configuration courante. */
    fun save(context: Context) {
        sanitize()
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("dryRun", dryRun)
            .putString("likeProbability", likeProbability.toString())
            .putInt("sessionMinutesMin", sessionMinutesMin)
            .putInt("sessionMinutesMax", sessionMinutesMax)
            .putInt("pauseMinutesMin", pauseMinutesMin)
            .putInt("pauseMinutesMax", pauseMinutesMax)
            .putInt("activeStartHour", activeStartHour)
            .putInt("activeEndHour", activeEndHour)
            .putLong("watchMinMs", watchMinMs)
            .putLong("watchMaxMs", watchMaxMs)
            .putBoolean("autoResume", autoResume)
            .putInt("mode", mode)
            .putInt("swipeStrength", swipeStrength)
            .putInt("speed", speed)
            .putLong("watchMedianMs", watchMedianMs)
            .putString("gapScale", gapScale.toString())
            .apply()
    }
}
