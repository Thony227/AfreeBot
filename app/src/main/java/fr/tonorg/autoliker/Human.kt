package fr.tonorg.autoliker

import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Type de raté volontaire simulé. */
enum class Slip {
    /** Aucun raté. */
    NONE,

    /** Appui à côté du bouton, puis nouvel appui correct. */
    MISS,

    /** Appui doublé sur le bouton, suivi d'une vérification / correction. */
    DOUBLE,

    /** Retour arrière : glissement vers la vidéo précédente, puis retour à la suivante. */
    BACK,
}

/**
 * Générateur de comportement "humain" : toutes les durées et tous les écarts de position du
 * projet sont tirés ici, jamais codés en dur ailleurs.
 *
 * Objet pur (aucune dépendance Android) : testable en JVM. Le générateur aléatoire est
 * [java.util.Random] avec une graine injectable via [reseed] pour des tests reproductibles.
 * Les durées renvoyées sont en millisecondes, sauf mention contraire.
 */
object Human {

    /** Probabilité d'un raté volontaire. */
    const val SLIP_RATE = 0.04

    // Paramètres des lois de tirage (ce sont des paramètres de distribution, pas des durées fixes).
    private const val WATCH_SIGMA = 0.7

    private val lock = Any()
    private var rnd: Random = Random()

    /** Réinitialise le générateur : graine fixe pour les tests, ou `null` pour une graine aléatoire. */
    fun reseed(seed: Long?) {
        synchronized(lock) { rnd = if (seed == null) Random() else Random(seed) }
    }

    private fun nextDouble(): Double = synchronized(lock) { rnd.nextDouble() }

    private fun nextGaussian(): Double = synchronized(lock) { rnd.nextGaussian() }

    /** Tirage uniforme dans [lo, hi). */
    fun uniform(lo: Double, hi: Double): Double {
        val a = min(lo, hi)
        val b = max(lo, hi)
        return a + (b - a) * nextDouble()
    }

    /** Vrai avec la probabilité [p]. */
    fun chance(p: Double): Boolean = nextDouble() < p

    /**
     * Gaussienne tronquée à [lo, hi] : on retire jusqu'à obtenir une valeur dans l'intervalle,
     * puis on se rabat sur la moyenne ramenée dans l'intervalle (cas extrêmement rare).
     */
    fun gauss(mean: Double, sd: Double, lo: Double, hi: Double): Double {
        val a = min(lo, hi)
        val b = max(lo, hi)
        if (sd <= 0.0) return mean.coerceIn(a, b)
        repeat(16) {
            val v = mean + sd * nextGaussian()
            if (v >= a && v <= b) return v
        }
        return mean.coerceIn(a, b)
    }

    /**
     * Lognormale de médiane [median] et de dispersion [sigma] (écart-type du logarithme),
     * tronquée à [lo, hi] par re-tirage.
     */
    fun lognormal(median: Double, sigma: Double, lo: Double, hi: Double): Double {
        val a = min(lo, hi)
        val b = max(lo, hi)
        val m = median.coerceIn(a, b).coerceAtLeast(1e-9)
        repeat(24) {
            val v = m * exp(sigma * nextGaussian())
            if (v >= a && v <= b) return v
        }
        return m.coerceIn(a, b)
    }

    /**
     * Temps de visionnage avant décision : lognormale de médiane ~9 s, bornée par
     * [BotConfig.watchMinMs] et [BotConfig.watchMaxMs] (queue jusqu'à ~30 s par défaut).
     */
    fun watch(): Long {
        val median = BotConfig.watchMedianMs.toDouble()
        // La borne basse ne dépasse jamais la moitié de la médiane, sinon la loi serait écrasée contre elle.
        val lo = min(BotConfig.watchMinMs.toDouble(), median * 0.5)
        val hi = max(lo, BotConfig.watchMaxMs.toDouble())
        return lognormal(median, WATCH_SIGMA, lo, hi).toLong()
    }

    /** Durée d'un appui : 55 à 175 ms, centrée autour de 100 ms. */
    fun press(): Long = gauss(100.0, 24.0, 55.0, 175.0).toLong()

    /** Délai entre deux actions : 320 à 4500 ms, plutôt court avec une queue longue. */
    fun gap(): Long = lognormal(1_100.0 * BotConfig.gapScale, 0.65, 320.0, 4_500.0).toLong()

    /** Décalage aléatoire symétrique dans [-amplitude, +amplitude] (gaussienne tronquée). */
    fun jitter(amplitude: Double): Double =
        if (amplitude <= 0.0) 0.0 else gauss(0.0, amplitude / 2.5, -amplitude, amplitude)

    /** Vrai si la vidéo doit être likée, selon [BotConfig.likeProbability]. */
    fun likes(): Boolean = nextDouble() < BotConfig.likeProbability

    /** Durée d'une session de travail, bornée par la configuration (gaussienne, en ms). */
    fun session(): Long {
        val lo = BotConfig.sessionMinutesMin.toDouble()
        val hi = max(lo, BotConfig.sessionMinutesMax.toDouble())
        val minutes = gauss((lo + hi) / 2.0, (hi - lo) / 4.5, lo, hi)
        return (minutes * 60_000.0).toLong()
    }

    /** Durée d'une pause entre sessions, bornée par la configuration (lognormale, en ms). */
    fun pause(): Long {
        val lo = max(0.1, BotConfig.pauseMinutesMin.toDouble())
        val hi = max(lo, BotConfig.pauseMinutesMax.toDouble())
        val median = sqrt(lo * hi)
        val sigma = if (hi > lo) ln(hi / lo) / 4.0 else 0.0
        val minutes = lognormal(median, sigma, lo, hi)
        return (minutes * 60_000.0).toLong()
    }

    /** Vrai dans [SLIP_RATE] (4 %) des cas : simule un raté. */
    fun slip(): Boolean = nextDouble() < SLIP_RATE

    /** Choisit le type de raté : 40 % appui à côté, 30 % appui doublé, 30 % retour arrière. */
    fun slipKind(): Slip {
        val r = nextDouble()
        return when {
            r < 0.40 -> Slip.MISS
            r < 0.70 -> Slip.DOUBLE
            else -> Slip.BACK
        }
    }

    /** Décalage (dx, dy) d'un appui raté, en pixels : tombe juste à l'extérieur d'un bouton de taille [size]. */
    fun missOffset(size: Double): Pair<Double, Double> {
        val angle = uniform(0.0, 2.0 * PI)
        val dist = size * gauss(0.9, 0.15, 0.65, 1.3)
        return Pair(cos(angle) * dist, sin(angle) * dist)
    }

    /** Intervalle entre deux vérifications quand le bot est en pause ou hors plage horaire. */
    fun idle(): Long = lognormal(20_000.0, 0.4, 8_000.0, 60_000.0).toLong()

    /** Temps laissé à l'application pour se stabiliser (lancement, retour au premier plan). */
    fun settle(): Long = lognormal(3_500.0, 0.4, 2_000.0, 9_000.0).toLong()

    /** Durée totale d'un glissement : 140 à 330 ms (assez vif pour être pris pour un "fling"). */
    fun swipeMs(): Long = gauss(215.0, 40.0, 140.0, 330.0).toLong()

    /** Intervalle entre les deux appuis d'un appui doublé : 70 à 260 ms. */
    fun doubleGap(): Long = gauss(130.0, 35.0, 70.0, 260.0).toLong()

    /** Délai du watchdog de progression, autour de 75 s (68 à 82 s). */
    fun watchdog(): Long = gauss(75_000.0, 3_000.0, 68_000.0, 82_000.0).toLong()
}
