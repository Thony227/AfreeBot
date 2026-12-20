# Évaluation du cerveau visuel Ermite Kyubi

## Objectif

Le bot doit interpréter la capture courante, pas reconnaître une disposition mémorisée. Chaque détection est valable uniquement pour la frame qui l'a produite. Aucun rectangle ne devient une coordonnée persistante.

## Candidat 1 — Salesforce/GPA-GUI-Detector

- Dépôt modèle : https://huggingface.co/Salesforce/GPA-GUI-Detector
- Licence annoncée : MIT.
- Checkpoint PyTorch : `model.pt`, SHA-256 attendu : `dd404f25b7f329998c7ed97a67827a174dd626dc2683f6844ab33a5219c05f71`.
- Taille annoncée du checkpoint : environ 40,6 MB.
- Modèle de détection YOLO entraîné pour localiser les régions d'interface interactives.
- Export d'évaluation obtenu : ONNX FP32, entrée 1280 px, sans quantification, environ 81 MB.
- Métadonnées du modèle exporté : une seule classe, `icon`.

### Résultat de l'inspection du premier export

Le modèle ne sait pas nommer le rôle de l'icône : il renvoie une région générique `icon`. Il peut donc aider à localiser des éléments interactifs, mais **ne peut pas à lui seul distinguer le cœur Like de l'actualisation**. Il ne sera pas intégré comme cerveau unique.

### Limite importante

Un détecteur de régions interactives donne des rectangles et des scores. Il ne garantit pas qu'un rectangle est le cœur Like plutôt que l'actualisation, le profil ou une autre commande. La détection de région doit donc être associée à une compréhension sémantique : OCR, arbre d'accessibilité courant et, si nécessaire, modèle de description d'icônes.

## Candidat 2 — Microsoft OmniParser V2

OmniParser combine un détecteur de régions interactives et un modèle de description d'icônes basé sur Florence-2. C'est une architecture plus proche de la compréhension recherchée. Le checkpoint du captioner Florence-2 publié pour OmniParser V2 pèse environ 1,08 GB. Les poids du détecteur `icon_detect_v3` et du captioner sont annoncés MIT ; vérifier séparément la licence et les conditions de chaque composant avant redistribution.

- Projet : https://github.com/microsoft/OmniParser
- Modèles : https://huggingface.co/microsoft/OmniParser-v2.0

## Pipeline d'évaluation ajouté

Le workflow `.github/workflows/export-gui-model.yml` télécharge le checkpoint GPA, vérifie son SHA-256, exporte le modèle complet en ONNX FP32 et valide le graphe avec ONNX Checker. Une passe CPU ONNX Runtime est également ajoutée au dernier script d'export. L'artefact obtenu précédemment n'est pas intégré à l'APK.

## Critères avant intégration Android

1. Vérifier les classes et les sorties exactes du modèle exporté.
2. Mesurer les détections sur plusieurs captures réelles AFree : Shorts, lecteur, cœur contour, cœur rempli, actualisation, menus et écrans inconnus.
3. Mesurer faux positifs, faux négatifs, latence et mémoire sur le téléphone cible.
4. Vérifier la parité PyTorch/ONNX.
5. N'autoriser une action que si l'élément est identifié sur la frame courante, son rôle est suffisamment certain et l'état après action est confirmé.
6. En cas de doute, s'abstenir.

## Décision actuelle

GPA-GUI-Detector est un candidat de détection à tester, pas un cerveau complet. Aucun APK ne doit embarquer ce modèle avant les tests de précision et de compatibilité Android. La taille seule ne constitue pas un critère de sélection.
