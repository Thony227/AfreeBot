# Ermite Kyubi — cerveau visuel PC

Cette partie prépare un essai de **UI-TARS 1.5 7B**, modèle spécialisé dans la compréhension et l'interaction avec les interfaces graphiques. Le modèle de base est sous licence Apache-2.0. La variante GGUF Q4_K_M pèse 4,68 GB et son projecteur visuel environ 1 GB. Il est volontairement choisi pour tester une vraie architecture GUI, pas pour minimiser le poids.

**Avertissement important : ByteDance indique officiellement que les performances des modèles GGUF quantifiés ne sont pas garanties et recommande plutôt un déploiement cloud ou vLLM avec suffisamment de GPU.** Le Q4_K_M ici n'est donc qu'un candidat expérimental : aucune qualité de perception ne doit être présumée avant un test comparatif sur des captures AFree. Le dépôt UI-TARS a été archivé le 9 novembre 2026. Sources : [modèle UI-TARS](https://huggingface.co/ByteDance-Seed/UI-TARS-1.5-7B) · [quantification GGUF](https://huggingface.co/mradermacher/UI-TARS-1.5-7B-GGUF) · [avertissement officiel GGUF](https://github.com/bytedance/UI-TARS/blob/main/README_v1.md).

## Prérequis

- Windows 11, Python 3.11 ou plus récent.
- 16 GB de RAM : le modèle peut être chargé en mémoire CPU, mais les performances ne sont pas garanties.
- Environ 6 GB libres pour le modèle et son projecteur visuel.
- La GTX 1050 4 GB ne peut pas héberger confortablement l'ensemble du modèle et du projecteur ; le script force le calcul CPU pour éviter un faux démarrage par manque de VRAM.
- Téléphone et PC connectés au même réseau Wi-Fi privé.
- llama.cpp installé : `winget install llama.cpp`.

Le premier démarrage télécharge environ 5,7 GB depuis Hugging Face. Le modèle tourne sur le PC ; le téléphone ne télécharge pas ces poids. Prévoir une inférence lente sur CPU. Si la qualité Q4 est insuffisante, on ne l'utilisera pas pour guider les actions : il faudra tester un modèle non quantifié via une machine GPU adaptée.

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
