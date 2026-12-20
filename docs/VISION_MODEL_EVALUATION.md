# Évaluation du cerveau visuel Ermite Kyubi

## Objectif

Le bot doit interpréter la capture courante, pas reconnaître une disposition mémorisée. Chaque détection est valable uniquement pour la frame qui l'a produite. Aucun rectangle ne devient une coordonnée persistante.

## Candidat écarté — Salesforce/GPA-GUI-Detector

- Checkpoint : environ 40,6 MB ; export ONNX FP32 : environ 81 MB.
- Le modèle ne renvoie qu'une classe générique `icon`.
- Le test avec son propre exemple d'écran a produit plusieurs grandes régions et des descriptions Florence-2 vagues ou erronées.

Conclusion : utile comme détecteur générique, mais insuffisant comme base du cerveau visuel Ermite Kyubi. Il n'est plus utilisé dans l'APK.

## Architecture retenue pour l'évaluation — Microsoft OmniParser V2

<Entity value="OmniParser V2" category="software" disambig="système de parsing visuel d'interfaces graphiques"/> associe deux composants entraînés pour travailler ensemble :

1. **icon_detect_v3** : détecteur YOLOv9-E de régions interactives, livré en TorchScript. Il renvoie des rectangles et des scores, pas le rôle de chaque icône.
2. **icon_caption** : Florence-2 base fine-tuné pour décrire les icônes. Le checkpoint publié pèse environ 1,08 GB.

Les deux composants sont annoncés MIT. Le modèle est entraîné pour les interfaces web et mobiles ; Microsoft publie une moyenne de 39,6 sur ScreenSpot Pro et des latences mesurées sur des GPU haut de gamme, pas sur un Samsung A21s. Ces chiffres ne prouvent donc pas ses performances sur notre téléphone. <Cite refs={["turn721963view0","turn205036search0","turn205036search5"]}/>

- Projet : https://github.com/microsoft/OmniParser
- Modèles : https://huggingface.co/microsoft/OmniParser-v2.0

## Pipeline d'évaluation ajouté

- `.github/workflows/export-gui-model.yml` télécharge le détecteur officiel `icon_detect_v3` depuis la révision `refs/pr/37`.
- Export ONNX FP32 à 1280 × 1280, sans quantification.
- Vérification ONNX Checker, passe d'inférence ONNX Runtime CPU et comparaison numérique des sorties TorchScript/ONNX.
- Construction d'une APK expérimentale qui embarque le détecteur ONNX.
- `.github/workflows/evaluate-omniparser-captioner.yml` charge le Florence-2 complet, associe les régions détectées aux descriptions d'icônes et conserve uniquement les résultats d'évaluation dans l'artefact.

## Intégration Android en cours

- Runtime : ONNX Runtime Android 1.32.0.
- Détecteur YOLOv9-E complet en FP32 chargé depuis les assets, puis copié dans le stockage privé de l'application.
- Prétraitement letterbox officiel, ancré en haut à gauche ; décodage des trois échelles et NMS.
- Les régions détectées sont dessinées sur la miniature des yeux, qui montre maintenant l'écran entier.
- Le détecteur seul ne peut pas distinguer un Like d'une actualisation. Le captioner n'est pas encore intégré au cycle Android et aucune action ne doit être autorisée sur la seule présence d'une région.

## Critères avant activation d'actions automatiques

1. Vérifier la parité PyTorch/ONNX et les sorties exactes du modèle.
2. Mesurer les détections et descriptions sur plusieurs captures réelles AFree : Shorts, lecteur, cœur contour, cœur rempli, actualisation, menus et écrans inconnus.
3. Mesurer faux positifs, faux négatifs, latence et mémoire sur le vrai téléphone.
4. Associer chaque description à une région et à un contrôle interactif de la frame courante.
5. N'autoriser une action que si le rôle et l'état sont suffisamment certains, puis vérifier le résultat après action.
6. En cas de doute, s'abstenir.

## Décision actuelle

On privilégie la qualité de compréhension, pas le poids minimal. OmniParser V2 est le meilleur candidat identifié jusqu'ici, mais il ne sera pas déclaré fonctionnel avant validation sur les écrans AFree réels et sur le téléphone.
