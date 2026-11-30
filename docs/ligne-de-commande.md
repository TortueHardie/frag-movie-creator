# Ligne de commande et configuration

Commandes, fichiers produits et fichiers de configuration. Retour au [README](../README.md).

## Ligne de commande

```powershell
$app = ".\app-cli\build\install\app\bin\app.bat"

& $app doctor                                     # état de l'installation (voir installation.md)
& $app encoders                                   # encodeurs utilisables sur cette machine
& $app probe "D:\Videos\Outplayed\League of Legends\partie.mp4"   # pistes audio, résolution, durée
& $app music D:\Musique\son.mp3 --max 60s --clips 12         # tempo, sections, drop et grille de coupes d'un montage
& $app music D:\Musique\TikTok                         # analyse d'avance chaque musique d'un dossier (bibliothèque)
& $app publish output\partie_killmontage_9x16.mp4 --dry-run   # titre, description et tags proposés pour YouTube
& $app thumbnail output\partie_killmontage_9x16.mp4           # miniature YouTube d'une vidéo exportée
& $app stats --games                                  # statistiques par soirée, partie par partie
& $app gouts                                         # goûts appris des choix de variantes (voir montage-kills.md)
& $app search --clutch --montage D:\Musique            # moments cherchés dans toutes les parties, et leur montage
& $app process "D:\Videos\...\partie.mp4"         # analyse + montage
& $app process partie.mp4 --profile valorant --duration 5m --format 16:9,9:16
& $app process partie1.mp4 partie2.mp4 partie3.mp4 --top 10   # toute une soirée : un seul montage, parties dans l'ordre joué
& $app analyze partie.mp4                         # analyse seule → output\sessions\partie.session.json
& $app export output\sessions\partie.session.json # ré-export après avoir passé "enabled": false sur des segments
& $app export output\sessions\partie1.session.json output\sessions\partie2.session.json   # ré-export de plusieurs parties
```

Options globales : `--config <app.yaml>`, `-v` (logs détaillés : commandes FFmpeg et stderr).
Journal : `%USERPROFILE%\.highlights\logs\highlights.log`.

Sans installation : `.\gradlew.bat :app-cli:run --args="process D:\chemin\partie.mp4"`.

## Sorties

Dans `outputDir` (par défaut `output\` à la racine du projet) :

- `lol_2026-09-17_highlights.mp4` et `lol_2026-09-17_highlights_9x16.mp4` ;
- `lol_2026-09-17_highlights.json` : timestamps, score et contribution de chaque signal pour les segments retenus et ignorés ;
- `sessions\<source>.session.json` : timeline complète des scores, relue par `export` (et plus tard par l'interface).

Un fichier existant n'est jamais écrasé (suffixe `_2`, `_3`…), et les sources ne sont jamais modifiées.

## Configuration

- `config/app.yaml` : FFmpeg, dossiers, préférence d'encodeur, parallélisme.
- `config/montage-styles.yaml` : styles du montage kills (`--style`, puces de la fenêtre de montage) et style par défaut.
- `config/export-presets.yaml` : préréglages d'export (`--preset`, puces de la barre d'export et de la fenêtre de montage).
- `config/profiles/*.yaml` : un fichier par jeu. Il définit les fenêtres d'analyse, les détecteurs (type, poids, normalisation, paramètres), la sélection (seuil, marges, durée cible) et le montage. Le profil est choisi d'après le chemin du fichier (`match.pathContains`), sinon c'est `default`. `--profile` force un profil.

Pistes audio : un détecteur demande un rôle (`role: game`, `role: mic`…) et non un numéro de piste ; l'index reste
possible (`stream: 2`) quand la capture sort de l'ordinaire. Quand une piste manque (pas de micro séparé), son poids est
redistribué. `app probe` montre les pistes d'un fichier et le rôle déduit pour chacune.

Zones d'image (`hud-template`, `ocr-log`, `edit.vertical`) : les coordonnées sont normalisées (0..1). En déclarant la
capture sur laquelle elles ont été mesurées (`referenceWidth` et `referenceHeight`, ou `vertical.reference`), elles sont
converties pour un autre format d'écran ; `anchor` (`left`, `center`, `right`, `auto`) dit à quel bord l'élément est
accroché, ce qui est deviné par défaut d'après sa position.
