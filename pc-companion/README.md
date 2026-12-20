# Ermite Kyubi — cerveau visuel PC

Cette partie utilise **UI-TARS 1.5 7B**, un modèle spécialisé dans la compréhension et l'interaction avec les interfaces graphiques. Il est sous licence Apache-2.0. Le modèle GGUF Q4_K_M pèse environ 4,68 GB et son projecteur visuel environ 1 GB. Il est volontairement plus grand que Florence-2 : le but est de tester un véritable agent GUI, pas de choisir le plus petit modèle. Sources : [modèle UI-TARS](https://huggingface.co/ByteDance-Seed/UI-TARS-1.5-7B) · [quantification GGUF et tailles](https://huggingface.co/mradermacher/UI-TARS-1.5-7B-GGUF).

## Prérequis

- Windows 11, Python 3.11 ou plus récent.
- 16 GB de RAM recommandés.
- Environ 6 GB libres pour le modèle et son projecteur visuel.
- Téléphone et PC connectés au même réseau Wi-Fi privé.
- llama.cpp installé : `winget install llama.cpp`.

Le premier démarrage télécharge environ 5,7 GB depuis Hugging Face. Le modèle tourne sur le PC ; le téléphone ne télécharge pas ces poids.

## Démarrage

1. Ouvre PowerShell dans ce dossier.
2. Exécute `./start-ermite.ps1`.
3. Attends que llama.cpp ait fini de charger le modèle.
4. Vérifie `http://127.0.0.1:9932/health` sur le PC.
5. Le téléphone pourra découvrir le PC via UDP sur le port 9933 et appeler l'API sur le port 9932.

Le serveur llama.cpp reste local au PC sur `127.0.0.1:9931`. Seule l'API compagnon est exposée au réseau privé. Le script ajoute des règles Windows Firewall limitées au profil Private.

## API

- `GET /health` : état du moteur UI-TARS.
- `POST /observe` : reçoit une capture JPEG en base64, ses dimensions et les contrôles d'accessibilité visibles dans la frame courante.

Le modèle doit répondre avec une scène, des rôles, des états et des rectangles normalisés entre 0 et 1000. Le serveur valide le JSON et rejette les coordonnées invalides. Il ne déclenche aucune action.

## Sécurité et limites

- N'expose pas les ports 9931–9933 sur Internet et n'utilise pas de redirection de ports publique.
- Les images restent sur le réseau local entre le téléphone et le PC.
- Les sorties du VLM sont des hypothèses, pas une autorisation de cliquer. L'application Android devra recouper chaque rectangle avec un contrôle d'accessibilité et une région détectée dans la capture actuelle.
- Si le modèle est incertain, l'agent doit s'abstenir.
- Les performances réelles du modèle sur le PC (latence, RAM, GPU) restent à mesurer.
