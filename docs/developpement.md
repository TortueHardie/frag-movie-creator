# Développement

Construire, tester, publier une version, architecture du code. Retour au [README](../README.md).

## Prérequis (développement)

- JDK 21
- FFmpeg : `winget install Gyan.FFmpeg`. Il est détecté automatiquement (PATH puis installation winget) ; sinon
  renseigner `ffmpeg.ffmpegPath` dans `config/app.yaml`. FFmpeg 7 ou plus est conseillé ; une version plus ancienne
  (6 et avant) marche aussi, le graphe de filtres lui est alors passé avec l'option qu'elle comprend.

## Construire et tester

```powershell
.\gradlew.bat test                    # unitaires + intégration (vidéos synthétiques générées par FFmpeg)
.\gradlew.bat :app-cli:installDist    # → app-cli\build\install\app\bin\app.bat
```

### Vérité terrain : prouver qu'un changement de détecteur n'a rien cassé

`verite/<jeu>/*.yaml` liste, pour quelques vraies captures, les vrais kills et morts du joueur avec leurs temps, relevés
image par image et validés par le joueur. Les vidéos ne sont pas dans le dépôt : une capture y est reconnue par son nom,
sa taille et sa durée. `app verite` réanalyse chaque capture avec le code du moment et mesure chaque détecteur :

```powershell
.\gradlew.bat :app-cli:verite "-Pverite=--videos D:\Vidéo"          # réanalyse (longue : une analyse par capture)
& $app verite verite --sessions D:\dev\editor\output\sessions        # mesure les analyses déjà enregistrées (immédiat)
```

Pour chaque capture et chaque détecteur : vrais (retrouvés dans la tolérance), faux (détections sans vrai événement),
manqués, précision, rappel, avec l'instant de chaque faux et de chaque manqué. Une détection ne valide qu'un seul vrai
événement (deux kills à 1 s d'écart demandent deux détections). Les seuils (`thresholds` du fichier) sont l'état mesuré
au moment du relevé : la commande échoue (code 1) si un détecteur passe en dessous, et écrit `verite-rapport.json`.
Les analyses refaites vont dans `-o` (défaut : `%TEMP%\highlights\verite`), avec leur propre mémoire d'analyses : la
bibliothèque de l'utilisateur n'est pas touchée.

**Calage des kills à l'image près.** Une tolérance d'une seconde ne voit pas un kill posé sur la mauvaise balle : le 31/12,
102 kills sur 140 l'étaient sans qu'aucun seuil ne baisse. Quand le fichier a une partie `exact`, `app verite` calcule aussi
l'instant où le montage poserait chaque kill et l'écarte de la première image de l'icône de kill (VALORANT : sous le
réticule). Il échoue si moins de `minWithin` des kills sont dans la tolérance, ou si plus de `maxUnknown` kills n'ont pas d'icône
relevée, et liste les kills décalés, absents du montage
et sans icône relevée (faux kills : résurrection, « Run it Back »). La balle précède l'icône de 0,07 s au plus : c'est la
tolérance. Mesuré sur quatre parties : 63 kills sur 66 en 1.14.1, 66 sur 66 depuis.

```yaml
kinds: []                    # permis quand seuls les instants exacts sont relevés
exact:
  tolerance: 70ms
  minWithin: 1.0
  maxUnknown: 0              # kills sans icône relevée tolérés ; absent = non contrôlé
  kills:
    - { at: "4m37.368s" }
```

### Contrôle d'un montage rendu : chaque kill se voit-il ?

```powershell
& $app controle C:\Users\moi\Videos\Highlights\valorant_2026-11-29_killmontage_8.json
```

`app controle` relit la vidéo (pas le plan) : à l'instant prévu de chaque kill, il cherche quelle image de la capture s'y trouve.
Il signale les kills cachés par un autre plan, décalés de plus de `--tolerance` (70 ms), et, quand la capture a ses instants
`exact`, ceux dont la vraie mort tombe ailleurs. Une image par kill en défaut (montage à gauche, capture à droite) va dans
`-o`, code 1 s'il y en a. Environ une minute pour 115 kills. Il faut les captures d'origine et une vidéo en paysage (16:9 ou
format source) : le recadrage vertical n'est pas lu. Vérifié sur un montage d'avant la 1.14.1 : 6 kills cachés et 6 décalés.

Format d'un fichier :

```yaml
capture: { name: WARDOGS_09-23-2026_20-4-19-983.mp4, sizeBytes: 6911741815, duration: 2708.992s }
profile: wardogs
tolerance: 3s               # écart toléré entre l'instant relevé et l'instant détecté
validated: joueur, 2026-11-18
kinds: [kill, death]        # sortes relevées sans oubli ; les autres (réanimations…) ne comptent pas
events:
  - { at: "07:56", kind: kill, note: "ÉLIMINATION dans le journal" }
thresholds:
  game-events: { kill: { precision: 1.0, recall: 1.0 } }
```

Captures relevées par jeu : VALORANT, WARDOGS, Apex, CS2 (1), Fortnite (1), League of Legends (2 parties entières),
Marathon (3 clips de 20 s, jeu en anglais). Les vidéos de CS2 et de Fortnite ne sont plus sur le PC du joueur (28/12) :
leurs vérités ne peuvent plus être remesurées sans les retélécharger. Celles de LoL et de Marathon sont dans d'autres dossiers que
`D:\Vidéo` : donner un `--videos` pour chacun (dossiers des captures Outplayed).

## Construire l'installeur

```powershell
.\gradlew.bat :app-ui:packageMsi     # → app-ui\build\compose\binaries\main\msi\Highlights-<version>.msi
.\gradlew.bat :app-ui:portableZip    # → app-ui\build\distributions\Highlights-<version>-portable.zip
```

Sur une machine neuve, il ne manque que [WiX 3](https://github.com/wixtoolset/wix3/releases) (utilisé par `jpackage`
pour écrire un MSI) : FFmpeg est téléchargé par le build s'il n'est pas déjà là. Le MSI (≈ 340 Mo) contient tout :
Java, FFmpeg, le modèle YAMNet, les profils et les modèles d'images.

**Publier une version** : augmenter `highlights.version` dans `gradle.properties`, puis pousser un tag `v<version>`
(`git tag v1.2.0 && git push origin v1.2.0`). Le workflow `.github/workflows/installeur.yml` construit le MSI et le ZIP
portable sur une machine Windows neuve, lance les tests, installe puis désinstalle le MSI produit avant de le publier
dans une release GitHub. En parallèle, `installeur-verif.yml` rejoue le cycle complet : installation, mise à jour vers
une version plus récente, réinstallation de la même version, désinstallation.

Le numéro de version doit augmenter d'une release à l'autre : c'est lui qui déclenche le remplacement de l'ancienne
installation (le code de mise à niveau, `upgradeUuid` dans `app-ui/build.gradle.kts`, ne doit lui jamais changer).

- **Configuration** : au premier lancement, la config livrée est copiée dans `%APPDATA%\Highlights\config`, où les
  profils se modifient (puis « Recharger » dans l'application). Une mise à jour de l'application apporte les nouveaux
  fichiers et remplace ceux qui n'ont pas été retouchés ; les profils modifiés sont conservés.
- **Montages** : écrits dans `Vidéos\Highlights` (`outputDir` dans `app.yaml` ; `~/` désigne le dossier de l'utilisateur).
- **FFmpeg** : celui de l'installeur est utilisé en priorité (sauf `ffmpeg.ffmpegPath` dans `app.yaml`). À la
  construction, il est pris dans `-PffmpegDir=<dossier contenant bin\ffmpeg.exe>`, sinon dans l'installation winget
  `Gyan.FFmpeg`, sinon téléchargé (9.0.1 stable, Windows 64 bits, GPL ; `-PffmpegUrl` pour changer d'archive et
  `-PffmpegSha256` pour figer son empreinte). Sa licence (GPL) est livrée à côté, dans `resources\ffmpeg`.
- **whisper-cli** (sous-titres) : livré dans `resources\whisper` (whisper.cpp b5454 et ses bibliothèques, ~20 Mo
  compressés). À la construction, l'archive est téléchargée depuis GitHub et refusée si son empreinte n'est pas celle
  épinglée dans `app-ui/build.gradle.kts` ; `-PwhisperZip=<archive>` évite le téléchargement. Les modèles ne sont pas
  dans l'installeur : l'application les télécharge à la demande (voir « Sous-titres de la voix »).
- **Version** : `highlights.version` dans `gradle.properties`. À augmenter à chaque nouvel installeur, sinon Windows
  refuse la mise à jour ; l'ancienne version est remplacée automatiquement.
- Pour qu'une application installée lise la config du projet : variable d'environnement `HIGHLIGHTS_CONFIG=D:\...\config\app.yaml`.

### Pont de pilotage (outils de développement)

```powershell
.\gradlew.bat :app-ui:run -Pbridge
.\gradlew.bat :app-ui:run -Pbridge -PuserHome=D:/tmp/maison   # préférences isolées : pas de dossier surveillé repris
```

Démarre aussi un petit serveur HTTP local (127.0.0.1, port au hasard, jeton au hasard, tous deux dans
`~/.highlights/control-bridge.json`) qui permet à un outil, par exemple une session Claude, de piloter l'application
sans prendre la souris ni le clavier : état de l'interface en JSON (`/state`), actions du contrôleur (`/action`, les
boîtes de dialogue de fichiers recevant des chemins), captures des fenêtres rendues par Skia même quand elles sont
cachées (`/screenshot`), arbre d'accessibilité (`/tree`), clics et frappes remis directement à la fenêtre (`/click`,
`/type`, `/key`, `/scroll`), fin du journal (`/logs`). Mode d'emploi : `.claude/skills/drive-app/SKILL.md`.

Jamais actif sans `-Pbridge`, ni dans l'application installée : le pont refuse de démarrer sous le lanceur de l'installeur
(MSI ou portable), et `createDistributable` échoue si ce lanceur active la propriété `highlights.bridge`.

## Architecture

| Module | Rôle |
|---|---|
| `core` | Modèle, interfaces (`SignalDetector`, `FfmpegService`, `EncoderSelector`…), config YAML, progression + ETA, session, décodage vidéo partagé (`FrameSampler`), FFT |
| `ffmpeg` | Exécution FFmpeg/ffprobe via ProcessBuilder, détection des encodeurs |
| `analysis` | Détecteurs audio et Outplayed (`audio-loudness`, `voice-activity`, `game-sounds`, `outplayed-events`), enregistrés par `ServiceLoader` |
| `analysis-vision` | Détecteurs d'image (`hud-template`, `killfeed`, `ocr-log` via l'OCR de Windows) |
| `analysis-ml` | Rires et exclamations (`audio-events`, YAMNet via ONNX Runtime) |
| `scoring` | Normalisation par percentiles, fusion pondérée, sélection des moments |
| `editing` | Plan de montage et graphe de filtres FFmpeg (une entrée par clip, xfade, loudnorm, recadrage) |
| `montage` | Montage kills : analyse musicale (tempo, temps, sections, drop), grille de coupes, planification et rendu |
| `export` | Nommage, rendu, rapport JSON |
| `pipeline` | Orchestration par coroutines, indépendante de toute interface |
| `app-cli` | Commandes Clikt |
| `app-ui` | Application de bureau Compose, installeur MSI |

Ajouter un détecteur : implémenter `SignalDetectorFactory`, déclarer la classe dans `META-INF/services/dev.highlights.core.analysis.SignalDetectorFactory`, puis la référencer par son `type` dans un profil.

Un détecteur qui lit des images déclare ses zones dans `prepare()` auprès de `ctx.frames` (`FrameSampler`) plutôt que de lancer son propre FFmpeg : tous ceux qui demandent la même cadence se partagent alors un seul décodage de la capture, et deux zones identiques ne sont découpées qu'une fois.

Le son ne vaut pas la peine d'être partagé : recopier une fois les pistes demandées (essayé le 15/12/2026) n'a rien gagné, ni au repos (1479 s contre 1458 s sur une partie de 2 h 41) ni à deux analyses à la fois (1912 s dans les deux cas) ; la passe vidéo fait 24 min sur 24,5 et la lecture du son se cache derrière. Gagné ensuite : le décodage GPU qui ne rapatrie que les images gardées (voir `FrameSampler`, passe vidéo 24 min → 19 min à deux analyses, détections identiques).

Le 28/12/2026, la même passe est lue en deux parties à la fois, rendues dans l'ordre (`PartPlan`) : un seul décodage n'occupe pas toute la carte (240 s de 3440x1440 en 5 img/s : 34 s d'un trait, 21 s en deux, pas mieux en trois ou quatre). Et les détecteurs qui demandaient un décodage logiciel (`killfeed-teams`, `round-score` : `hwaccel` nul) passent aussi par la carte, avec les pixels exacts du logiciel : les traits ternis en 480p venaient de la conversion de `nv12` en RVB, pas du décodage ; repasser d'abord en `yuv420p` les rend identiques au bit près. Sur VALORANT sans Outplayed, cette passe faisait presque tout le temps d'analyse : 59 s → 47 s sur une capture de 6 min 30, 41 s → 28 s sur 3 min 20, sessions identiques à l'octet près sur trois captures. La carte est alors à son maximum (environ 10 fois le temps réel). Si une partie ne redonne pas les images attendues (capture figée), la passe est relue d'un trait, puis en logiciel.

## Licences livrées

Les composants livrés avec l'installeur (FFmpeg, le runtime Java, YAMNet, les bibliothèques) et leurs licences sont
listés dans [`THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md), textes complets dans [`licenses/`](../licenses/).
L'installeur et la version portable embarquent ces fichiers dans `app/resources`, ainsi que `ffmpeg/VERSION.txt` (la
version exacte du FFmpeg livré, pour en fournir les sources). Une bibliothèque ajoutée sans sa ligne dans les notices
fait échouer la construction de l'installeur (`checkThirdPartyNotices`).
