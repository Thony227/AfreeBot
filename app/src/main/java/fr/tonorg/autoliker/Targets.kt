package fr.tonorg.autoliker

/**
 * Toutes les constantes de ciblage de l'application AFree, au même endroit.
 *
 * C'est LE fichier à ajuster : le reste du code n'a pas à être modifié.
 *
 * ## Procédure de découverte des viewId (service déjà activé)
 *
 * Les identifiants ci-dessous ([LIKE_VIEW_IDS]) sont des candidats génériques, pas des valeurs
 * vérifiées : il faut les remplacer par ceux de votre version d'AFree.
 *
 * 1. Branchez le téléphone en USB (débogage USB activé) et vérifiez la connexion :
 *      `adb devices`
 * 2. Le service d'accessibilité d'AutoLiker étant déjà activé, ouvrez AFree sur une vidéo, bouton
 *    like visible à l'écran.
 * 3. Exportez la hiérarchie de l'écran courant :
 *      `adb shell uiautomator dump /sdcard/window_dump.xml`
 *      `adb pull /sdcard/window_dump.xml .`
 *    (Si la commande échoue avec une erreur de type "UiAutomation not connected" ou "already
 *    registered", désactivez brièvement le service dans les réglages d'accessibilité, refaites le
 *    dump, puis réactivez-le.)
 * 4. Cherchez le bouton like dans le dump :
 *      `grep -n -i -E 'like|aime|coeur|cœur|heart' window_dump.xml`
 *    Chaque ligne correspond à un nœud avec ses attributs `resource-id="..."`, `text="..."`,
 *    `content-desc="..."` et `bounds="[x1,y1][x2,y2]"`.
 * 5. Recopiez les `resource-id` du bouton (ex. `com.arround.afree:id/xxx`) dans [LIKE_VIEW_IDS],
 *    et les `text` / `content-desc` (en minuscules) dans [LIKE_LABELS].
 * 6. Calculez la position de repli : récupérez la taille d'écran avec `adb shell wm size`
 *    (ex. 1080x2400), puis prenez le centre des `bounds` du bouton :
 *      FALLBACK_X_FRACTION = ((x1 + x2) / 2) / largeur
 *      FALLBACK_Y_FRACTION = ((y1 + y2) / 2) / hauteur
 * 7. Relevez aussi le libellé / l'état du bouton une fois la vidéo likée (nouveau `content-desc`,
 *    `selected="true"` ou `checked="true"`) et ajoutez-le à [LIKED_HINTS] : c'est ce qui évite de
 *    "dé-liker" une vidéo déjà likée.
 */
object Targets {

    /** Nom de paquet de l'application cible. */
    const val PACKAGE = "com.arround.afree"

    /** ViewId candidats du bouton like, essayés dans l'ordre (à remplacer, voir procédure ci-dessus). */
    val LIKE_VIEW_IDS: List<String> = listOf(
        "com.arround.afree:id/like_button",
        "com.arround.afree:id/btn_like",
        "com.arround.afree:id/iv_like",
        "com.arround.afree:id/like",
    )

    /**
     * Libellés candidats (en minuscules) : un nœud dont le texte ou la description contient l'un
     * d'eux est candidat. La comparaison est insensible à la casse.
     */
    val LIKE_LABELS: List<String> = listOf(
        "j'aime",
        "j’aime",
        "aimer",
        "like",
        "aime",
        "cœur",
        "coeur",
    )

    /**
     * Indices (en minuscules) qu'une vidéo est DÉJÀ likée : si le nœud trouvé en contient un
     * (ou est sélectionné / coché), le bot ne touche pas au bouton pour ne pas annuler le like.
     */
    val LIKED_HINTS: List<String> = listOf(
        "unlike",
        "liked",
        "je n'aime plus",
        "je n’aime plus",
        "retirer",
        "aimé",
    )

    /**
     * Position de repli du bouton like dans l'onglet SHORTS, en fraction de l'écran (0.0 à 1.0).
     * Mesuré sur une capture 1080x2400 : cœur centré en (977, 1023).
     */
    const val FALLBACK_X_FRACTION = 0.905
    const val FALLBACK_Y_FRACTION = 0.426

    /** Barre d'onglets Shorts / Vidéos / Chaînes (capture 1080x2400 : y = 2050). */
    const val TAB_Y_FRACTION = 0.854
    const val TAB_SHORTS_X_FRACTION = 0.167
    const val TAB_VIDEOS_X_FRACTION = 0.5

    /** Bouton d'actualisation en haut à droite des Shorts (capture : centre en (971, 210)). */
    const val SHORTS_REFRESH_X_FRACTION = 0.90
    const val SHORTS_REFRESH_Y_FRACTION = 0.088

    /**
     * Onglet VIDÉOS : positions (fraction de la hauteur) du centre des vignettes à ouvrir ;
     * l'une d'elles est choisie au hasard. Mesuré : cartes centrées vers y = 430 et y = 1215.
     */
    val VIDEO_CARD_Y_FRACTIONS: DoubleArray = doubleArrayOf(0.18, 0.51)
    const val VIDEO_CARD_X_FRACTION = 0.5

    /**
     * Onglet VIDÉOS, une fois la vidéo ouverte : repli du bouton like.
     * NON VÉRIFIÉ (aucune capture du lecteur) : à ajuster avec la procédure ci-dessus.
     */
    const val VIDEO_LIKE_X_FRACTION = 0.905
    const val VIDEO_LIKE_Y_FRACTION = 0.60

    /** Taille plausible (en pixels, largeur ET hauteur) d'un nœud candidat au bouton like. */
    const val MIN_NODE_PX = 40
    const val MAX_NODE_PX = 220

    /** Amplitude (en pixels) du décalage aléatoire appliqué à chaque appui. */
    const val TAP_JITTER_PX = 9.0

    /** Garde-fous de parcours de l'arbre d'accessibilité. */
    const val MAX_NODES = 1_500
    const val MAX_DEPTH = 40
}
