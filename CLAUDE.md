# CODEMAP — Highlights (carte pour l'IA, pas pour un humain)

État cartographié : v1.5.1 + branche `montage-references` (2026-10-02) ; VALORANT HD revérifié le 2026-11-23 (partie entière 3440x1440). Les symboles sont plus stables que les numéros de ligne :
chercher par nom (Grep). Si un symbole cité ici n'existe plus, la carte est périmée sur ce point → relire le code et
mettre cette carte à jour.

## 0. Quoi
App Windows (Kotlin/JVM 21, Gradle multi-modules) : captures de gameplay (Outplayed/OBS/ShadowPlay) → détection des
meilleurs moments → montages vidéo via FFmpeg (process externe). 3 sorties :
1. **highlights simple** (moments bout à bout, fondu) ; 2. **highlights story** (façon YouTube : jump cuts, accroche,
punch-in, secousse, sous-titres whisper, SFX, musique de fond) ; 3. **montage kills** (TikTok, calé sur une musique :
tempo/sections/drop, ralentis, rampes, whip pan, raccords sur la pose de l'arme).
2 frontends sur le même moteur `HighlightPipeline` : CLI Clikt (`app-cli`) et bureau Compose (`app-ui`, MSI).
Code, KDoc, logs, commits, README et `docs/` **en français** ; tout texte que l'utilisateur lit (interface, erreurs, textes YouTube, textes
incrustés) passe par les bundles `core/src/main/resources/i18n/messages*.properties` (anglais = base, français…). Package racine `dev.highlights.*`.

## 1. Commandes
- Tests : `.\gradlew.bat test` (kotest FunSpec + JUnit5). Les `*IT.kt` et tests vidéo sont `enabledIf = { TestMedia.available }`
  (FFmpeg requis, vidéos synthétiques générées par `ffmpeg/src/testFixtures/.../TestMedia.kt`). Un module : `:montage:test`.
- CLI : `.\gradlew.bat :app-cli:installDist` → `app-cli\build\install\app\bin\app.bat` ; ou `:app-cli:run --args="..."`.
- UI dev : `.\gradlew.bat :app-ui:run` (lit `config/` du projet via `-Dhighlights.config`).
  Piloter l'app sans souris ni computer-use : `:app-ui:run -Pbridge` (+ `-PuserHome=<dossier>` : préférences isolées, pas d'analyse du dossier surveillé de l'utilisateur) + skill `.claude/skills/drive-app` (curl sur le pont, voir §4 app-ui `bridge/`).
- Installeur : `:app-ui:packageMsi`, `:app-ui:portableZip` (WiX 3 ; FFmpeg téléchargé si absent).
  Licence GPL-3.0-or-later (`LICENSE`) ; livrés aussi `THIRD_PARTY_NOTICES.md`, `licenses/`, `ffmpeg/VERSION.txt` (tâche `ffmpegVersion`).
  Nouvelle dépendance d'exécution → l'ajouter à `THIRD_PARTY_NOTICES.md` et à la table de `checkThirdPartyNotices` (app-ui/build.gradle.kts), sinon l'installeur ne se construit pas.
- Version : `highlights.version` dans `gradle.properties` ; release = tag `v<version>` → `.github/workflows/installeur.yml`
  (+ `installeur-verif.yml` : cycle install/maj/réinstall/désinstall). `upgradeUuid` (app-ui/build.gradle.kts) ne change JAMAIS.
- Shell : Windows. Bash tool = Git Bash. Heredocs avec accents français cassent → écrire via Write / fichier python.

## 2. Modules et dépendances (settings.gradle.kts, conventions dans build-logic/)
```
core  ← ffmpeg, analysis, analysis-vision, analysis-ml, scoring, editing
editing ← export (api core+editing), montage (api core+editing+export)
publish (api core) : YouTube (OAuth bureau + envoi reprenable + textes), sans dépendance au montage
pipeline (api core, ffmpeg, scoring, editing, export, montage, publish) ← assistant (+ analysis-vision en compilation) ← app-cli, app-ui
analysis / analysis-vision / analysis-ml : runtimeOnly dans app-cli, app-ui, tests pipeline (ServiceLoader, pas de dépendance de compilation)
```
Plugins de convention : `highlights.kotlin-library` (kotlin jvm + serialization, toolchain 21, kotest), `highlights.kotlin-app`,
`highlights.compose-app`. Versions : `gradle/libs.versions.toml` (Kotlin 2.4.20, coroutines, kotlinx-serialization, kaml,
kotlin-logging+logback, Clikt 5, Compose 1.12 + material3, onnxruntime, kotest 6.2).
IGNORER les dossiers `*/bin/` (sorties IDE, copies périmées des sources) et `build/`, `output/`, `music sample/`.

## 3. Flux principaux
`HighlightPipeline` est la porte d'entrée ; le travail est dans `DetectorRunner`, `ExportJobs`, `ReactionJobs`, `MontageJobs`, `MontageMemory`, `PipelineCore`.

### 3a. Analyse (`HighlightPipeline.analyze` / `analyzeAll`)
1. `validateInput` (extensions `SUPPORTED_EXTENSIONS`) → `profiles.resolve(file, forcedId)` (match `pathContains`+`priority`, sinon `default`).
2. Mémoire : `AnalysisLibrary.fingerprint(profile)` (window+audio+detectors+params canonisés, + `ANALYSIS_VERSION`) et
   `stamp(file)` (taille, mtime). Si trouvé → `reuse` : recharge la session, `reselect` seulement.
3. `ffmpeg.probe` → `MediaInfo`. `WindowGrid(size, hop, duration)`.
4. `runDetectors` : `DetectorRegistry.create(type,id,params)` pour chaque `DetectorConfig.enabled` ; un `AnalysisContext`
   par détecteur (media, grid, ffmpeg, workDir, progress, configDir, **FrameSampler partagé**, `AudioTracks`) ;
   `prepare()` de tous (abonnements vidéo) → `frames.runAll()` lancé → `analyze()` sous `Semaphore(parallelism)`.
   Échec d'un détecteur → `SignalTrack.missing` si `continueOnDetectorError`. Phases (`runPhase`) : les détecteurs
   `fallbackFor: <id>` ne tournent (nouveau FrameSampler) que si le signal de `<id>` est `isMissing` ; ceux avec
   `dependsOn: [ids]` tournent en dernier et reçoivent les événements de ces détecteurs dans `AnalysisContext.events`.
5. `ScoringEngine.score` (PercentileNormalizer + WeightedSumFusion) → `ScoredTimeline` ; `select` → `List<Highlight>`.
6. `Session` → `SessionStore.save(outputDir/sessions/<nom>.session.json)` (écriture atomique .tmp+move) ; `library.record`.
Multi-captures : triées par `MediaInfo.RECORDING_ORDER`, puis `reselectAll` (cible partagée sur la soirée).

### 3b. Export highlights (`HighlightPipeline.export` → `Exporter.export`)
`profile.gradedEdit()` (résout lut/music/captions/sfx relatifs à la config) + surcharges `ExportOptions` →
`DefaultEditPlanner.plan` (clips enabled, ordre, fps/hauteur plafonnés à la source, fondu ≤ 1/3 du plus court) →
si `EditStyle.STORY` : `StoryPlanner.plan` (+ `CaptionTranscriber` whisper si modèle présent → `withCaptions`) →
`OutputNamer.reserve` (jamais d'écrasement : suffixes _2,_3 ; refus d'écrire sur une source) →
`SourceCutter.prepare` (pré-découpe `-c copy` des extraits, économise la RAM FFmpeg) →
par format : `StoryRenderBuilder.build` ou `RenderCommandBuilder.build` → filter graph écrit dans un script
(`ffmpeg.filterScriptOption()` : `-/filter_complex` FFmpeg 7+ ou `-filter_complex_script`) → `runWithSoftwareFallback`
(rejoue sans `-hwaccel` si échec) → `.part.mp4` puis move → `ExportReport` JSON.

### 3c. Montage kills (`HighlightPipeline.killMontage`)
`MontageOptions` surchargent `profile.montage` (bloc `settings = base.copy(...)`) →
`MusicAnalyzer.analyze` (+ `fromStart`), ou si `music` est un dossier `MusicLibrary.load` puis `MusicChoice.rank` après l'inspection des kills → `KillGrouping.groups(sessions)` (kills groupés par `mergeGap`, rounds/ace/clutch,
style) → `KillInspector.inspect` (`ShotLocator` recale sur l'attaque du tir ; `FlickMeter` flick + direction) →
`MatchCutter.inspect` (pose de l'arme `aim`/`rest`, `WeaponTemplate` arme en main ; groupes `MontagePlanner.placeable` seulement) ; ces deux-là passent par `InspectionCache` → `MontagePlanner.best`
(variantes échelle×dropShift notées par `MontageScorer`) → `ScopeCuts.apply` (raccords sur la pose, retiming) →
morceau séparé en pistes (facultatif, `SongSeparation`, `SongPartsStore`) : `SongPins` → `SongIntents.propose` → `IntentLayout.plan` →
`KillMontageExporter.export` (`MontageRenderBuilder.build`, `MontageReport` JSON avec `MontageScore`).
Aperçus (`HighlightPipeline.montagePreviews`) : même préparation (`planMontage(…, count = n)`, privée, derrière `planKillMontage`), `MontageVariants.distinct` au lieu
de `best`, `PreviewProxies.prepare` (passages réduits de toutes les variantes, une fois) puis chaque variante rendue en aperçu
(`MontageExportRequest.preview` + `proxies`, `onReady` à chaque aperçu prêt) dans `<sortie>/apercus` + `*_variantes.json` ;
puis `killMontage` avec `MontageOptions.pick` (`VariantPick`) rend la variante n en pleine qualité (empreinte vérifiée) et écrit `*.choix.json`.

### 3d. UI
`app-ui/Main.kt main()` → `Installation.setup()` (FFmpeg livré → prop `highlights.ffmpeg.dir` ; recopie config livrée vers
`%APPDATA%\Highlights\config` via manifeste SHA-256 sans écraser les fichiers modifiés) → `AppController` (implémente
`UiActions`, expose `StateFlow<UiState>` ; montage, bibliothèque, goûts, publication, surveillance et rapport dans leurs `*Controller`) → composables purs (`App`, `HomeView` (menu, partie ouverte), `GamesView` (mur des parties), `SearchView` (moments), `VideosView`, `StatsView`, `TasteView`, `SettingsView`, `Controls` (boutons et puces maison : ne pas importer ceux de Material), `SidePanel`, `SessionViews`, `MomentsFlow`, `ReactionFlow`, `MontageFlow`, `Dialogs`).
Traitements lourds (analyse, export, montage, aperçus, dossier surveillé, soirée) dans une file (`JobQueue`, un à la fois) ; `runTask` ne garde que les tâches immédiates (lecture, ouverture, envoi YouTube). Sauvegarde session différée (`scheduleSave`). Dossier surveillé :
`FolderWatcher.poll` toutes les 5 s, fichier stable 15 s → `analyzeInBackground`.

## 4. Index par fichier
Le détail (fichiers, symboles, réglages, mesures) est dans [`docs/codemap.md`](docs/codemap.md), non chargé d'office.
Il est long (~110 000 caractères) : ne pas le lire en entier. Chercher le symbole par Grep, ou repérer le titre
`### <module>` (Grep `^###`) et lire seulement la partie utile (Read avec `offset`/`limit`).
Parties : core, ffmpeg, analysis, analysis-vision, analysis-ml, scoring, editing, export, montage, publish, pipeline, assistant, app-cli, app-ui.

## 5. Configuration (`config/`)
- `app.yaml` → `AppConfig`. Installée : `%APPDATA%\Highlights\config`, sortie `~/Videos/Highlights` (filtre au packaging).
- `profiles/{apex,default,lol,valorant,cs2,wardogs,fortnite,marathon}.yaml` → `GameProfile`. Sections : `id, displayName, match{pathContains, priority}, window{size,hop}, audio{mix,game,mic}, detectors[], selection, edit{style, story, grade, vertical{reference, hud[]}, formats…}, montage{…}`.
  YAML strict : une clé inconnue = `ConfigException`. Profils : wardogs (ocr-log + icônes + gate hud-template, pose `aim`), valorant (outplayed-events avec offsets −390 ms, killfeed en secours et `kill-confirm` toujours, `replay` (gate : replay regardé dans le jeu écarté ; partie du 29/11, `verite/valorant/VALORANT 2026-11-29 23-09-00.yaml`), `matchCut.pose: rest`, weapon ammo_icon, `vertical` : recadrage sous le bandeau du haut + bandeau `topbar` replacé, mesuré en 16:9, test `ValorantVerticalTest`), cs2 (killfeed `outline` + `player` : kills/morts/assistances (pseudo appris + récompense du chat) ; `vertical` : bandeau, killfeed, mini-carte et vie/munitions replacés, mesuré en 854x480), lol (audio+voix+rires, kills et morts par outplayed-events seulement : 10/10 et 17/17, `verite/lol/`), fortnite (hud-template « KNOCKED! » → `knock`, puis hud-counter `dependsOn: [knocks]` : `elimination` au compteur, `kill` à la mise à terre que l'élimination achève ; vérité 31/31 et 33/33), apex (ocr-log sur la notification sous le réticule : `kill` = KNOCKED DOWN (mise à terre = kill, choix du joueur), ELIMINATED/SQUAD WIPE en `finish` écartés par `finishes` s'ils achèvent une mise à terre, `maxDrop: 1` notifications empilées ; 9:16 compteur + killfeed en haut à gauche, vie + arme en bas sous la notification ; ni ace ni clutch ; vérité `verite/apex/` avec `lead: 30s` : 47/56 et 35/36), marathon (ocr-log sur le fil de récompenses sous le réticule : `kill` = « COUREUR À TERRE » (mise à terre = kill, choix du joueur), lignes « [ASSISTANCE] » écartées par une règle sans type, `maxDrop: 2`, jeu en français ou en anglais (`verite/marathon/`), zone mesurée en 21:9), default.
- `export-presets.yaml` : préréglages d'export (tiktok, shorts, complet ; `--preset`, puces). Choix du joueur (20/11) : durée = maximum,
  miniature pour tous, `complet` au format `source` (21:9 reste 21:9).
- `templates/<jeu>/*.png` (modèles HUD), `models/yamnet.onnx` + `yamnet_class_map.csv` ; `models/ggml-*.bin` (whisper) hors dépôt et hors installeur.
- Chemins relatifs dans les profils → résolus par `LoadedConfig.resolve` (dans `gradedEdit`, `killMontage` pour `matchCut.weapon.template`, et `ctx.configDir` pour les détecteurs).

## 6. Recettes « où toucher »
- **Nouveau détecteur** : classe `XxxParams` @Serializable + `SignalDetector` + `SignalDetectorFactory(type="...")` dans un module analysis* ; ligne dans son fichier `META-INF/services/...SignalDetectorFactory` ;
  référencer `type` dans un profil. Lecture d'images : s'abonner à `ctx.frames` dans `prepare()`, jamais lancer son propre FFmpeg vidéo. Ne jamais réencoder.
  Si le calcul d'un détecteur existant change : incrémenter `AnalysisLibrary.ANALYSIS_VERSION`.
- **Nouveau réglage de montage kills (exposé UI+CLI)** : champ dans la data class de `core/model/Montage.kt` (défaut + KDoc + `require`) → usage dans `montage/` →
  `MontageOptions` + bloc `base.copy(...)` de `MontageJobs.planMontage` → `MontageUiState` + `MontageController.createMontage` + `Dialogs.MontageDialog` (+ `MusicPrefs` si mémorisé par musique) →
  option dans `MontageCommand` (Commands.kt) → si un style peut le poser : champ de `MontageStyle`, `withStyle`, `StyleKnobs` → docs/montage-kills.md → tests (`MontagePlannerTest`, `MontageRenderBuilderTest`, `KillMontageIT`).
- **Réglage highlights/story** : `Settings.kt`/`Story.kt` → `StoryPlanner`/`StoryRenderBuilder` ou `RenderCommandBuilder` ; chemins de fichiers à résoudre dans `gradedEdit`.
- **Nouveau critère de note** : `MontageScore` (nullable pour compat des anciens rapports) + `MontageScore.criteria()` + `MontageScorer.WEIGHTS` + `MontageScorer.score` + `criteria()` de `ScoreCommand`
  (les goûts appris et l'historique `taste-history.json` le prennent alors en compte tout seuls ; un critère absent d'un vieux choix sort de sa moyenne).
- **Texte affiché à l'utilisateur** : jamais en dur. Clé dans `messages.properties` (anglais naturel pour joueurs) ET `messages_fr.properties`,
  puis `tr("ui.zone.nom", "arg" to v)` dans l'interface, `Message("error.zone.nom", …)` dans une exception ou un avertissement (traduit à
  l'affichage). Clés : `ui.<écran>.*`, `error.*`, `notice.*` (avertissements de session), `progress.*`, `youtube.*`, `video.*` (textes
  incrustés), `format.*`, `event.*`. Placeholders nommés `{nom}` ; nombres → `count` pour le pluriel. `BundlesTest` + `HardcodedTextTest` vérifient.
- **Changement de format de session** : `Session.CURRENT_VERSION`, `ignoreUnknownKeys` déjà actif ; défauts obligatoires pour les nouveaux champs.
- **Changement d'un détecteur ou de la sélection** : `app verite` avant/après (docs/developpement.md « Vérité terrain ») ; un seuil de
  `verite/` qui baisse doit être justifié, pas juste abaissé.
- **Sélection des moments** : `ThresholdMomentSelector` (+ `SegmentExtension`) ; appelé aussi à chaud par `reselect` (UI seuil/durée sans réanalyse).

## 7. Invariants / pièges
- Les sources ne sont jamais modifiées ni écrasées (`ensureNotSource`, contrôle dans `KillMontageExporter`). Sorties jamais écrasées (`OutputNamer`).
- Timeline : `ScoredTimeline.total.size == grid.count` (require). NaN = absent ; un signal absent redistribue son poids.
- `MontagePlan` : slots contigus (require). Kills tombent sur des temps : toute modif de vitesse/retiming doit conserver `outputLength` du slot. Chaque plan est coupé en nombre d'images (`trim=end_frame`, puis `setpts=N/(fps*TB)`), jamais par durée : `trim=duration` gardait des images en trop.
- Pistes audio désignées par rôle, jamais par index en dur (sauf `AudioLayout`/`stream` explicites).
- Zones HUD en coordonnées normalisées + `reference`/`referenceWidth/Height` + `anchor` → `ScreenGeometry`.
- Graphe de filtres toujours via fichier script (commande trop longue sinon) ; nombres formatés `Locale.ROOT`.
- Hwaccel : toujours un repli logiciel en cas d'échec.
- Avertissement « 0 % » du gate HUD vu dans la sortie de tests : il vient des tests (vidéos synthétiques), pas d'un bug en vraie capture.
- `TODO.md` : pistes encore ouvertes seulement (à juger sur un rendu, à valider sur de vraies données, détection, idées) ; une piste faite en sort, sa description va dans `docs/`.

## 8. Conventions de travail
- Commits en français, infinitif, une ligne (« Raccorder les coupes visée sur visée »). Une branche par fonctionnalité (noms FR en kebab, ex. `montage-arme-en-main`),
  mergée dans master par commit de merge (« Merge branch '…' »). Merge sur master seulement si branche complète + tests verts. Commit/merge seulement sur demande.
- Textes utilisateur : bundles i18n (§6), jamais de littéral dans `app-ui` ni d'exception métier en texte brut, ni d'argument de `Message` en texte lisible (`HardcodedTextTest`).
- Commentaires/KDoc en français, qui expliquent le pourquoi (mesures réelles citées). Garder ce style et cette densité.
- Tests kotest `FunSpec({ test("…") { … } })`, noms de tests en français ; `shouldBe` ; tests d'intégration conditionnés à FFmpeg.
- Après une nouvelle fonctionnalité : mettre à jour la page de `docs/` concernée (le README reste court : présentation, installation, liens ; n'y ajouter qu'une ligne si la fonction change ce qu'il présente) (et TODO.md si concerné) et la carte (`docs/codemap.md` pour le détail, ce fichier pour les règles) si un fichier/symbole/flux change.
- Ce fichier est chargé dans chaque session : le garder court, le détail va dans `docs/codemap.md`.
