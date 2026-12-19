# AfreeBot (AutoLiker)

Application Android native (Kotlin, zéro dépendance externe) qui like automatiquement les vidéos de l'app AFree (`com.arround.afree`) en pilotant son interface avec un `AccessibilityService` : appuis et glissements envoyés par `dispatchGesture()`, avec des durées, positions et trajectoires tirées de lois aléatoires.

Aucun appel réseau, aucun token, aucun accès aux données d'AFree : uniquement des gestes tactiles.

## Installation en 6 étapes

1. **Compiler** : `./gradlew assembleDebug` (JDK 17 + SDK Android 35), ou télécharger l'APK debug depuis l'artefact de la CI GitHub (onglet *Actions*).
2. **Installer** l'APK : `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
3. **Activer le service** : ouvrir AutoLiker → *Activer le service d'accessibilité* → AutoLiker → activer (sur Android 13+, si l'option est grisée : Paramètres → Applications → AutoLiker → ⋮ → *Autoriser les paramètres restreints*).
4. **Exempter de la batterie** : bouton *Exempter de l'optimisation batterie*, puis autoriser.
5. **Régler le ciblage** (voir ci-dessous) : éditer `Targets.kt` avec les identifiants de votre version d'AFree, puis recompiler. Faites d'abord un essai avec **Mode simulation** activé : le journal montre ce que le bot ferait, sans appuyer.
6. **Lancer** : choisir l'onglet **Shorts** ou **Vidéos**, puis appuyer sur **Commencer** dans AutoLiker. AFree s'ouvre et le bot enchaîne regarder, liker, défiler ; quand l'écran ne change plus (fin de la liste), il actualise en tirant vers le bas. Une notification affiche le compteur et un bouton pause ; le bot reprend après un redémarrage s'il était démarré.

## Ciblage : le seul fichier à ajuster

`app/src/main/java/fr/tonorg/autoliker/Targets.kt` contient les viewId, libellés et coordonnées de repli (0.88 / 0.70 de la largeur / hauteur). La procédure de découverte des viewId avec `adb shell uiautomator dump` est documentée en commentaire en tête du fichier. **Les viewId fournis sont des candidats génériques, non vérifiés** : sans eux, le bot retombe sur les libellés puis sur les coordonnées de repli.

## Modes

- **Shorts** : appuie sur le cœur (position mesurée sur capture : 0.905 / 0.426), glisse vers le haut, et quand l'écran ne change plus appuie sur le bouton d'actualisation en haut à droite (puis tire vers le bas en dernier recours).
- **Vidéos** : ouvre une vignette du fil, regarde, like, revient (action globale *Retour*), fait défiler le fil et l'actualise en tirant vers le bas. La position du like dans le lecteur vidéo (`VIDEO_LIKE_*` dans `Targets.kt`) n'est **pas vérifiée** : elle demande une capture d'une vidéo ouverte.

## Comportement

| Aspect | Modèle |
|---|---|
| Visionnage avant décision | lognormale, bornée par `watchMinMs`/`watchMaxMs`. Vitesse réglable : **Lent** (médiane 9 s, la spec d'origine), **Normal** (4 s, défaut à la première utilisation), **Rapide** (1,5 s) |
| Like | probabilité configurable (0,68 par défaut) ; un bouton déjà « liké » n'est jamais retouché |
| Sessions / pauses | 3 à 26 min / 1 à 45 min (configurables) |
| Plage horaire | 8 h → 23 h par défaut, passage de minuit géré |
| Ratés | 4 % : appui à côté, appui doublé (puis vérification), retour arrière |
| Appuis | durée 55–175 ms, décalage aléatoire, trajectoire courbe |
| Glissements | courbe quadratique en 3 segments qui accélèrent (le doigt est lâché à pleine vitesse, indispensable pour changer de Short), amplitude et départ variables ; un second glissement est tenté si l'écran n'a pas changé |

Les temporisations viennent toutes de `Human.kt` (gaussienne tronquée ou lognormale, graine injectable pour les tests).

## Choix techniques et écarts à la spec

- **Export du journal** : `FileProvider` appartient à AndroidX, ce qui contredit « zéro dépendance externe ». J'ai écrit un `ContentProvider` minimal en lecture seule (`LogProvider`, dans `Logger.kt`).
- **Unités de temps** : les temporisations sont des paramètres de lois (médiane, sigma, bornes), jamais des délais fixes.
- **Reprise au démarrage** : Android relance lui-même un service d'accessibilité activé ; `BootReceiver` journalise le redémarrage et notifie si le service a été désactivé.
- **Détection de blocage** : empreinte du texte affiché, comparée sur trois cycles (inactive en mode simulation).
- **Tests** : JUnit 4 est utilisé uniquement en `testImplementation` (hors APK).

## Tests

`./gradlew test` (tests JVM purs sur `Human` et la plage horaire).

## Avis

Usage personnel. L'automatisation de l'interface d'une application tierce peut être contraire à ses conditions d'utilisation : à votre charge.

## Licence

MIT
