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
`MusicAnalyzer.analyze` (+ `fromStart`), ou si `music` est un dossier `MusicLibrary.load` puis `MusicChoice.rank` après l'inspection des kills → `MontagePlanner.groups(sessions)` (kills groupés par `mergeGap`, rounds/ace/clutch,
style) → `KillInspector.inspect` (`ShotLocator` recale sur l'attaque du tir ; `FlickMeter` flick + direction) →
`MatchCutter.inspect` (pose de l'arme `aim`/`rest`, `WeaponTemplate` arme en main ; groupes `MontagePlanner.placeable` seulement) ; ces deux-là passent par `InspectionCache` → `MontagePlanner.best`
(variantes échelle×dropShift notées par `MontageScorer`) → `ScopeCuts.apply` (raccords sur la pose, retiming) →
`KillMontageExporter.export` (`MontageRenderBuilder.build`, `MontageReport` JSON avec `MontageScore`).
Aperçus (`HighlightPipeline.montagePreviews`) : même préparation (`planMontage(…, count = n)`, privée, derrière `planKillMontage`), `MontageVariants.distinct` au lieu
de `best`, `PreviewProxies.prepare` (passages réduits de toutes les variantes, une fois) puis chaque variante rendue en aperçu
(`MontageExportRequest.preview` + `proxies`, `onReady` à chaque aperçu prêt) dans `<sortie>/apercus` + `*_variantes.json` ;
puis `killMontage` avec `MontageOptions.pick` (`VariantPick`) rend la variante n en pleine qualité (empreinte vérifiée) et écrit `*.choix.json`.

### 3d. UI
`app-ui/Main.kt main()` → `Installation.setup()` (FFmpeg livré → prop `highlights.ffmpeg.dir` ; recopie config livrée vers
`%APPDATA%\Highlights\config` via manifeste SHA-256 sans écraser les fichiers modifiés) → `AppController` (implémente
`UiActions`, expose `StateFlow<UiState>`) → composables purs (`App`, `HomeView` (menu, partie, réglages), `SidePanel` (morceaux de réglages), `SessionViews`, `LibraryView`, `MomentsFlow`, `ReactionFlow`, `MontageFlow`, `Dialogs`).
Traitements lourds (analyse, export, montage, aperçus, dossier surveillé, soirée) dans une file (`JobQueue`, un à la fois) ; `runTask` ne garde que les tâches immédiates (lecture, ouverture, envoi YouTube). Sauvegarde session différée (`scheduleSave`). Dossier surveillé :
`FolderWatcher.poll` toutes les 5 s, fichier stable 15 s → `analyzeInBackground`.

## 4. Index par fichier (main)

### core (`core/src/main/kotlin/dev/highlights/core/`)
- `Errors.kt` : `HighlightsException(text: Message)` > `ConfigException`, `InputException` ; `message` = anglais (journaux), `localizedMessage` = langue de
  l'interface ; constructeur `String` = texte brut non traduit (Google, tests) ; `Throwable.userMessage()`.
- `i18n/I18n.kt` : `I18n.locale`, `setLanguage(tag?)` (null = Windows ; `-Dhighlights.lang` prioritaire, `fr` dans tous les tests via build-logic),
  `forceLanguage/withLanguage` (tests, captures), `resolve` (pt_BR → pt → en), `available()` (fichiers `messages_<tag>` scannés sur le classpath,
  nom = `language.name`), `text/textOrNull(key, args, locale)` (`{nom}` remplacés, inconnus laissés tels quels ; pluriel `clé.one/few/many/other`
  choisi par `count`), `decimal/fixed/percent/duration/date(value, patternKey)`, `parseDuration` (champs de durée : format `duration.*` de toute langue ou forme technique), `bundle(tag)`, pseudo-langue `en-XA` (`Pseudo.expand`) ;
  `tr(key, "arg" to v)`. `i18n/PluralRule.kt` : familles CLDR (`plural.rule` du fichier). `i18n/Message.kt` : `Message(key, args)` traduit
  à l'affichage (`text()`, `english()`), `Message.raw(texte)`, sérialisé en JSON (`MessageSerializer`, texte nu relu en raw).
- `analysis/SignalDetector.kt` : `SignalDetector{id; prepare(ctx); analyze(ctx): SignalTrack}`, `SignalDetectorFactory{type; create; availability()}`,
  `AnalysisContext`, `SignalTrack(detectorId, raw: DoubleArray par fenêtre, NaN = pas de donnée; events; note; segments)`,
  `SignalEvent(at, kind, confidence)`, `SignalSegment(range, kind)`, `DetectorParams.decode(serializer){default}` (YAML libre → data class du détecteur).
- `analysis/DetectorRegistry.kt` : `fromServiceLoader()`, `create`, `availability`.
- `config/AppConfig.kt` `LlamaSettings` (`llama.cli` d'app.yaml ; `llama: {}` dans app.yaml : une section vide de clés se lit null et casse le chargement, test `ShippedConfigTest`) → `pipeline/WhisperLocator.kt` `LlamaLocator` (`<config>/llama/llama-completion.exe`, PATH ; `ProgramLocator` commun avec `WhisperLocator` : configuré > `<config>/whisper` > livré `WhisperLocator.BUNDLED_DIR` (`highlights.whisper.dir`, posé par `Installation.setup`) > PATH), posé dans `CaptionPick.cli` par `gradedEdit` (avec `pick.model`, `speakers.model` résolus).
- `config/PublishSettings.kt` : `PublishSettings(youtube)`, `YouTubeSettings` (clientSecretFile/clientId/clientSecret, privacy `YouTubePrivacy`, categoryId, madeForKids, tags, language, titleTemplate, descriptionTemplate, shortsHashtag, notifySubscribers).
- `config/AppConfig.kt` : `AppConfig(ffmpeg, outputDir="../output", profilesDir, workDir, analysis{parallelism, continueOnDetectorError}, encoder{preference, videoArgs, audioBitrate}, publish)`,
  `LoadedConfig.resolve(path)` (relatif au dossier d'app.yaml, `~/` = home), `outputDir/profilesDir/workDir(%TEMP%/highlights)`,
  `ConfigYaml` (kaml strictMode, BOM toléré) `.load/.decodeFile`.
- `dsp/Fft.kt` : `Fft.transform`, `RealFft(n).power/magnitude`.
- `ffmpeg/Ffmpeg.kt` : `FfmpegCommand`, `StdoutHandler{Discard, Lines, Binary}`, `FfmpegResult`, `FfmpegException`,
  interface `FfmpegService{probe, run, runProbe, filterScriptOption}`, `EncoderProfile`, `EncoderSelector{select()}`, `FfmpegProgressParser`.
- `ffmpeg/Hwaccel.kt` : `Hwaccel.resolve("auto"|"none"|nom)`.
- `model/AudioTracks.kt` : `AudioRole{MIX,GAME,MIC,CHAT}` (CHAT = voix des coéquipiers), `AudioLayout(mix,game,mic,chat)` (imposé par profil), `AudioTracks.of(streams, layout)`
  (ordre : layout > déclaré par l'enregistreur `AudioStream.source` > titres `roleOfTitle` (mots en début de mot, toutes langues) > écoute `AudioStream.content` > nombre de pistes ; copies et pistes muettes sans rôle),
  `indexOf(role)`, `mixIndices()` (mix complet, sinon pistes qu'aucune autre ne contient : « Default Mix » de FTHRClips contient ses pistes d'application), `describe()` et `explanation` en `Message` (finissent dans « aucun moment retenu »), `roleName(role)`.
  `MediaInfo.kt` : `AudioStream.source: AudioSourceKind{SYSTEM,MICROPHONE,APPLICATION}`, `AudioStream.content: TrackContent(active, contains, duplicateOf)`.
  Remplis par `ffmpeg/RecorderSidecar.kt` (`<clip>.mp4.fthr-audio.json` de FTHRClips, lu par `FfprobeParser`) et `pipeline/TrackListener.kt` (écoute à l'analyse : 4 × 15 s, énergies 20 ms, copie/contenance par moindres carrés positifs).
- `model/Highlight.kt` : `Highlight(id, source, range, peak, score, contributions, enabled, events, origin: MomentOrigin{DETECTED,ADJUSTED,ADDED}, order: Int?)` (`manual` = retouché/ajouté, ids « m001 »), `ScoredTimeline(grid, total, contributions, events, excluded, segments)`, `TimelineEvent`, `TimelineSegment`.
- `model/MediaInfo.kt` : `MediaInfo(path, sizeBytes, duration, creationTime, container, video, audio ; recordedAt calculé : creationTime > nom daté > date du fichier)`, `reliableTime` (métadonnées ou nom daté),
  `nameTime(nom)` (Outplayed MM-dd-yyyy_H-m-s, OBS yyyy-MM-dd HH-mm-ss, ShadowPlay yyyy.MM.dd - HH.mm.ss, + clips ci-dessous), `RECORDING_ORDER`, `VideoStream`, `AudioStream(audioIndex, title…)` ;
  `isClip` / `isClip(nom, durée)` (nom d'un logiciel de clips ou < `CLIP_MAX` 5 min) ; `recordedAt` d'un clip daté de sa sauvegarde = heure du nom − durée (avant `creationTime`).
- `model/RecordingNames.kt` : `RecordingNames.parse(nom, zone)` → `NamedTime(at, recorder ; start(durée))`, `Recorder{OUTPLAYED,OBS,SHADOWPLAY,SHADOWPLAY_REPLAY (.DVR),FTHR (_clip_from_ddMMMyyyy_HH-mm-ss, mois anglais ou français, heure de fin),FTHR_RECORDING (FTHR_recording_yyyy-MM-dd_HH-mm-ss, heure du début, sans le jeu ; FTHR : clip ou partie à la durée),MEDAL (MedalTV…yyyyMMddHHmmss, forme non documentée)}`
  (`clips`, `nameMarksEnd` : l'heure du nom est la FIN du clip). Test `RecordingNamesTest`.
- `model/Settings.kt` : `SelectionPolicy`, `SelectionTarget(topN|totalDuration|all, exactement un)`, `EditSettings` (style, story, order, transition,
  loudnessLufs, audio, audioStreams, formats, sourceHeight, landscape, vertical, grade, fps; `audioIndices(tracks)`), `AudioSelection`,
  `GradeSettings(lut, saturation, contrast, vignette, vibrance, brightness)`, `ClipOrder`, `TransitionSettings`, `OutputFormat{SOURCE,LANDSCAPE "16:9",VERTICAL "9:16"}`, `ClipOrder{CHRONOLOGICAL,SCORE,MANUAL}` (`DefaultEditPlanner.order` ; MANUAL par défaut à l'export si un moment coché a un `order`),
  `FrameSize`, `VerticalSettings(size, cropRegion, hud, reference)`, `HudOverlay`, `OverlayTarget`, `CropRegion` (coords normalisées 0..1).
- `model/ExportPreset.kt` : `ExportPreset(id, platform | format, length, highlightsStyle, montageStyle, thumbnail ; name/shownDescription = clés `preset.<id>`)`, `ExportPresets` ;
  fichier `config/export-presets.yaml` (`AppConfig.exportPresets`, `LoadedConfig.loadExportPresets`).
- `model/Platform.kt` : `SafeArea(top, bottom, left, right ; width, centerY)`, `PlatformProfile(name, format, maxDuration, loudnessLufs, maxBitrate, fps, safeArea ; applyTo(EditSettings))`,
  `DEFAULTS` (tiktok, shorts, reels, youtube), `parseBitrate` ; `LoadedConfig.platforms` = DEFAULTS + `AppConfig.platforms` ; `EncoderProfile.withMaxBitrate`.
  `EditSettings.safeArea/maxBitrate` : textes (Captions.drawText/drawLabel, MontageRenderBuilder.drawText) centrés dans la largeur utile et bornés en y ; sortie inchangée sans plateforme.
- `model/Story.kt` : `EditStyle{SIMPLE,STORY}`, `StorySettings{jumpCuts, coldOpen, punchIn, shake, transition, sfx, music, captions, labels, slowMo, scenes, fadeOut}` et sous-classes ; `CaptionSettings.wordByWord/pick: CaptionPick/speakers: SpeakerSettings` (sous-titres choisis, mot à mot, une couleur par ami ; le montage des réactions force `wordByWord = false`).
- `model/Montage.kt` : `MontageSettings` (voir §6) + `MontageLength, CutSettings, ShotAlign, KillStyle, SlowAudio, EffectDensity{SOBER,BALANCED,HEAVY},
  MontageOrder{BUILD_UP,CHRONOLOGICAL}, ZoomEffect, FlashEffect, WhipPanEffect, ColorBoost (couleurs boostées → `GradeSettings`), MotionBlur (`shutter` → tmix, `cuts` → flou radial), WeaponHud, PoseKind{AIM,REST}, MatchCut, SlowMotionEffect, SpeedRampEffect, TextEffect, GameAudio{FULL,KILLS}, MontageAudio`.
- `model/IntroOutro.kt` : `IntroOutroSettings` (enabled, intro/outro, introLength 1 s/outroLength 1,5 s, `animation: CardAnimation{RISE,FLASH,ZOOM,NONE}`, logo, name, `CardBackground{COLOR,IMAGE,BLUR}`, color, image, font, textColor ; `hasContent`) :
  section `intro:` d'`AppConfig` et de `GameProfile` (prioritaire), posée résolue dans `EditSettings.intro` (`@Transient`, jamais lue dans `edit:`) par le pipeline.
- `model/ScreenGeometry.kt` : `RegionAnchor{LEFT,CENTER,RIGHT,AUTO}`, `ScreenGeometry.rescale/forVideo` (zones HUD mesurées en 21:9 → 16:9 etc.), `aspectLabel`.
- `model/Webcam.kt` : `WebcamSettings` (`EditSettings.webcam` : enabled (allumée par le pipeline si une webcam est trouvée), band, corner `WebcamCorner` (posé par chaque profil livré : coin libre du HUD), size, margin, aspect, crop, border (4 px)/borderColor, radius (coins arrondis du 16:9), offset, audioSync ; `bandHeight(format, h)`), `WebcamFeed(file, stream, offset, duration, width, height, sync)` (instant t de la capture = t + offset dans la webcam), `WebcamSync{SAME_FILE,TIME,AUDIO,NONE}`, `WebcamChoice{Auto, File, Resolved}` (`parse`).
- `model/TimeRange.kt`, `model/WindowGrid.kt` (`count`, `rangeOf`, `centerOf`, `indicesCovering`).
- `profile/GameProfile.kt` : `GameProfile(id, displayName, match, window, audio, detectors, selection, edit, montage)` (`name` / `localizedName(id)` = `profile.<id>` traduit, sinon displayName : interface, titres YouTube), `DetectorConfig(id, type=id, enabled,
  role SCORE|GATE, weight, eventBoost, eventBoosts, normalization, fallbackFor, params: YamlNode)` (fallbackFor validé dans `GameProfile.init`), `NormalizationConfig(low/highPercentile, minSpread, maxValue)`.
- `profile/ProfileRepository.kt` : `loadDirectory`, `resolve`, `byId`, `fileOf`, `DEFAULT_ID="default"`.
- `progress/Progress.kt` : `ProgressReporter{update, child(label, weight), complete}`, `ProgressTracker`, `EtaEstimator`, `ProgressSnapshot`.
- `serialization/` : `SerialDuration` (texte "1500ms", "2s", "1m30s"), `SerialPath`, `SerialInstant`, `Durations.parseOrNull/format/ffmpegSeconds`, `toTimecode`, `roundTo`.
- `session/Session.kt` : `Session(version=1, createdAt, media, profileId, timeline, highlights, warnings (anglais), notices: List<Message>)`,
  `shownWarnings` (notices, sinon anciens warnings en raw), `SessionStore.save/load/json`. `SignalTrack.note` est un `Message`.
- `video/FrameSampler.kt` : décodage vidéo partagé. `subscribe(FrameSpec.keyframes(i)|fps(f,hw), zones: List<FrameZone>, label, progress, onReset, onFrame)` →
  `Subscription.await()`. Pixels gris par zone sur stdout FFmpeg (ou `FrameZone.color` : expression `geq` sur RVB, un octet/pixel) ;
  `keyframeInterval()` mémoïsé ; repli logiciel (onReset).

### ffmpeg
- `ProcessFfmpegService` : implémente `FfmpegService` (ProcessBuilder, stderr ring buffer, annulation = kill process, détecte l'option de script de filtres).
- `FfmpegLocator.locate(tool, configured)` : config > prop `highlights.ffmpeg.dir` (livré) > PATH > winget Gyan.FFmpeg.
- `FfmpegEncoderSelector` : essaie `encoder.preference` par un vrai encodage test ; `checkAll()` ; `EncoderPresets.defaultVideoArgs/isHardware`.
- `FfprobeParser.parse` : JSON ffprobe → `MediaInfo`.
- testFixtures `dev.highlights.testing.TestMedia` : `available`, `requireFfmpeg()`, `generate(...)` vidéos synthétiques avec salves audio.

### analysis (détecteurs audio + Outplayed ; déclarés dans `META-INF/services/dev.highlights.core.analysis.SignalDetectorFactory`)
- `audio/AudioLoudnessDetector.kt` — type **`audio-loudness`** : ebur128 momentané, raw = contraste local/global en LU. Params `role, stream, fallbackStream, titleContains, optional, localBaseline, localContrastWeight, floorLufs`.
- `audio/GameSoundsDetector.kt` + `GameSounds.kt` — type **`game-sounds`** (branche `montage-onetaps`) : piste du jeu 48 kHz en flux ; `shots` (attaques les plus fortes → events `shot`, manque les rafales) et `sounds` (gabarits `TemplateMatcher`, ex. `templates/valorant/headshot.wav`, seuil 0,7).
- `audio/VoiceActivityDetector.kt` — type **`voice-activity`** : silencedetect → segments `speech`. Params `role, optional, silenceDb…`.
- `outplayed/OutplayedEventsDetector.kt` — type **`outplayed-events`** : events (kill, death, assist, headshot…) lus dans la base IndexedDB d'Overwolf.
  Params `database, kinds (map type→nom), offsets`. `OutplayedLibrary.load/find` (par chemin puis nom), `LevelDbSnapshot` (lecteur LevelDB maison + `Snappy`), `V8Deserializer`.

### analysis-vision
- `HudTemplateDetector.kt` — type **`hud-template`** : correspondance de modèles d'images du HUD. `HudMode{EVENTS,PRESENCE}`, `Sampling{AUTO,KEYFRAMES,FPS}`,
  `MatchMethod{ncc, bright}`, `TemplateSpec(name, kind, file, region, anchor, threshold, scales, minConsecutive, brightness, minContrast…)`.
  Mode presence + `role: gate` = détection « en jeu » ; `invert: true` = « en jeu » tant que l'élément n'est PAS vu (jamais vu : rien d'exclu) : détecteur `replay` de valorant.yaml (barre de lecture du replay, rappel de la touche T).
- `OcrLogDetector.kt` — type **`ocr-log`** : OCR Windows d'un journal à l'écran (Wardogs) ou d'une notification empilée (Apex, `maxDrop`), `rules` → kinds, `credits` (`LogCredit` : notification en retard/en rafale datée de la dernière ligne `to` et comptée par ligne `to` depuis le kill précédent), `finishes` (`LogFinish` : ligne `finish` qui achève une ligne `hit` ouverte écartée, sinon devient un `hit` ; `all` referme tout), fusion avec icônes (`icons: HudTemplateParams`) via `EventFusion` ;
  `notice: NoticeParams` (libellé sous l'icône, 2e zone OCR agrandie ×2, ses `rules`) corrige ou écarte le type de chaque icône avant la fusion (`NoticeLabels.relabel`).
  Wardogs : `downed` = « EN ATTENTE DE RÉANIMATION » (à terre, pas une mort).
- `KillfeedDetector.kt` — type **`killfeed`** : kills/morts du joueur lus dans le killfeed par la couleur de ses lignes (jaune VALORANT, zone `FrameZone.color`).
  `KillfeedParams` (region, `scale` en px lus par px de référence, forme du cadre en px de référence, `maxGap`, `deathSpacing`, `kinds`, `offset`), `KillfeedRole{KILL,DEATH}`,
  `FeedReader.rows` (composantes 8-connexes après comblement `bridge` ; forme `FrameShape` : hauteur d'une ligne, trait du haut, cadres étroits pleins ;
  colonne `victimWidth` au bord droit = mort si collée au bord ; kill avec du jaune côté victime = « soi → soi », écarté),
  `FeedTracker` (suivi : colonnes communes + bord gauche le plus proche, ne fait que monter ; nouvelle ligne = événement ; `known` : lignes des images clés d'avant un passage relu suivies d'une image clé à l'autre, pas recopiées, image clé antérieure à la dernière image relue ignorée : doublé du 29/11).
  Réglé sur 4 parties (scripts d'évaluation hors dépôt) : changer un seuil demande de revalider sur de vraies captures.
  Basse définition (hauteur < `fillBelow` 720) : `FrameShape.solid`, aplat jaune pur du portrait (`fillColor`, `fill*`), vu `fillMinSeen` 2 s,
  suivi en attente oublié après `fillPendingGap` (`FeedTracker.pendingGap`), toute la vidéo décodée (pas de `keyframeScan`). Mesuré sur 2 parties 854x480.
  Utilisé par valorant.yaml en `fallbackFor: game-events`.
  Durée de vie des lignes (`lineLife` 5,3 s, `LineExpiry`, aussi dans `TeamTracker`) : un suivi apparu il y a plus longtemps n'est plus repris
  (nouvelle ligne à la place d'une effacée) ; `planReview(lineLife)` propage l'instant d'apparition sur les images clés (`Review.origins`, `FeedTracker.known(firsts)`).
  HD revérifiée le 22/11 sur 3 clips Outplayed réels 21:9 (`verite/valorant/Valorant_01-*.yaml`, `output/revue/valorant-hd/`) : `minHeight` 30, `minFill` 0,12.
  Partie entière 3440x1440 (23/11, `verite/valorant/FTHR_*.yaml`) : `maxInside` 0,42 (intérieur du cadre à `insideMargin` du bord : lampes et néons jaunes écartés, `FeedReader.inside`).
- `KillfeedOutline.kt` — mode **`outline`** du `killfeed` (CS2, profil cs2.yaml) : `OutlineParams`, `OutlineReader` (ligne entière
  encadrée de la couleur du joueur = kill, fond plein = mort ; paires de traits finissant au même bord droit, `bridge` 16),
  `RowReader` (interface commune avec `FeedReader`). `FeedTracker(newLineGrowth)` : rapprochement par hauteur et ligne qui
  s'allonge = nouvelle ligne (null = VALORANT inchangé). Mesuré sur une capture 480p : `verite/cs2/`. `FeedRow.edge` : bord gauche
  pour lire le texte (le plus à gauche des deux traits ; `left` reste celui du suivi). `FeedTracker.add` rend le numéro de suivi de chaque ligne, `appearanceTracks()`.
- `KillfeedPlayer.kt` — kill ou assistance (`OutlineParams.player: PlayerParams`) : `PlayerName` (pseudo du joueur appris = premier mot le plus fréquent
  en tête des lignes encadrées, canal le plus clair `BRIGHTEST` ; `score` calé sur le début du premier mot), `RewardLines` (lignes « +$ » vertes du chat,
  `RewardParams`), `LineSample`, `lineImage` ; `KillfeedDetector.assists` → `KillfeedRole.ASSIST` (kind `assist`).
- `KillfeedTeams.kt` — type **`killfeed-teams`** : morts des alliés (`ally-death`, le joueur compris) et des adversaires (`enemy-death`) à la couleur de la victime
  (colonne juste avant son portrait : sarcelle = équipe du joueur, rouge = adversaire ; classes en un octet par `geq`) ; `TeamRowReader` (bandes coupées au pas des lignes,
  côté tueur de l'autre couleur exigé : écarte menu d'achat et résumé de combat ; nom de la victime neutre ; cercle de Phoenix « Run it Back »
  → `ally-run-it-back`/`enemy-run-it-back` au lieu d'une mort), `TeamTracker`. Rouge large (`RED`) puis, pour une bande de hauteur impossible, relue au rouge franc (`enemyStrict` = `RED_STRICT` (b−g > −22), classe `PixelClass.DULL` = rouge pas franc : murs orange) ; lignes de texte blanc entre deux lignes de pixels de la même équipe comblées (`textRows` : incrustation « Erreur de tir » sur la 4e ligne). `TeamRounds.withoutRevived` (`killStyle.revivedEvent`) retire la mort du joueur
  correspondante, appelé en tête de `MontagePlanner.groups` et de `Statistics.game`. `round-start` (`RoundBarParams` : barres de vie alliées pleines, `roundStarts`),
  `clutch-banner` (`BannerParams` : mot « CLUTCH » du bandeau de fin de round, gabarit `templates/valorant/banner_clutch.png`, `bannerAppearances`) →
  `KillStyle.roundStartEvent/clutchBannerEvent`, utilisés par `TeamRounds.clutchTimes` (bandeau = clutch annoncé de plus). valorant.yaml : `teams`, `fallbackFor: game-events`, 5 img/s. Mesuré en 480p et sur 3 clips HD réels (22/11 ; `matchTolerance` 20, `lineLife`).
- `KillfeedHeadshot.kt` — type **`killfeed-headshot`** : icône du tir à la tête des lignes du joueur (sans Outplayed ; `dependsOn` kills), relit 2 s par kill,
  ligne trouvée par `feedSetup` (zone + lecteur partagés avec `KillfeedDetector`), début de la victime rouge, gabarit `templates/valorant/killfeed_headshot.png` ;
  `HeadshotIcon.score/victimStart/pick`. Profil valorant : `headshot-icon` (le son `headshot-sound` est éteint).
- `RewardsLog.kt` : `RewardsLog.classify/fuzzyDistance/rows`, `LogTracker` (suivi de lignes, minSightings, `maxDrop` : lignes poussées vers le bas), `LogCredits.apply`, `LogFinishes.apply`, `EventFusion.fuse`, `NoticeRead`, `NoticeLabels.relabel` (libellé le plus proche dans [before, after] : son type, "" = icône écartée, rien = icône inchangée).
- `TemplateMatcher.kt` : `GrayImage`, `PreparedTemplate`, `TemplateMatcher.match` (NCC), `BrightTemplate/BrightMatcher`.
- `WindowsOcr.kt` : lance `resources/.../windows-ocr.ps1` (Windows.Media.Ocr) par lots ; `WindowsOcr.supported`.
- `AmmoCounterDetector.kt` — type **`ammo-counter`** : compteur de munitions du HUD relu à 60 img/s autour de chaque kill (`ctx.events`, `dependsOn`) via `frames.extractRange` → events `hud-shot` ; `changes` (paliers : affichage stable `minPlateau` qui change, palier sans blanc `minDigits` = compteur absent, ignoré), `refills` (recharge animée du Combat à mort, zone `TEAL`, ignorée), `windows`.
- `HudChangeDetector.kt` — type **`hud-change`** (assistant nouveau jeu) : compteur du HUD comparé sans lire ses chiffres ; `ChangeTracker` (nouvelle image stable jamais vue depuis le zéro = kill, revoir le zéro = nouvelle partie), `UnitsFinder` (colonne des unités : bloc clair qui varie, le plus à droite).
- `HudCounterDetector.kt` — type **`hud-counter`** : nombre du HUD (éliminations Fortnite) lu par modèles de chiffres (`digit_0..9.png`, chiffre + 1 px de marge, largeur variable)
  calé à droite (`CounterReader` : unités sur les `slack` dernières colonnes, dizaines juste à gauche), puis `CounterDecoder` (Viterbi : reste, +1..`maxStep`, remise à 0 = nouvelle partie)
  → un événement `kind` par unité gagnée. Réglé sur une vidéo 480p (31/31). Utilisé par fortnite.yaml (`game-events`).
  `knocks: KnockSettings` (avec `dependsOn` sur le détecteur des mises à terre) : `KnockPairing.pair` rattache chaque +1 à la plus ancienne mise à terre libre
  (30 s avant) → `kind` à l'instant de la mise à terre, +k d'un coup = k au compteur (mises à terre absorbées), mises à terre libres = kills ; `eliminationKind` au compteur.
  `CounterReader.readPair` (clés brutes, pour l'assistant), `load` tolère des chiffres absents (jamais vus par l'assistant).
- `RoundScoreDetector.kt` — type **`round-score`** : score des rounds dans la barre du haut (VALORANT, zones 16:9 854x480 centrées) ; `ScoreReader` (nombre composé des chiffres `templates/valorant/score/digit_N.png`, toute la largeur de la zone),
  `gapSlack` (écart entre deux chiffres essayé à ±1 px : deux chiffres en 1440p), `ScoreDecoder` (Viterbi sur les couples, un round à la fois ; `jumpCost` : saut vers n'importe quel score sans round compté, replay) → events `round-won`, `round-lost`, `score-reset` (score de départ émis à la première image).
- `FrameSampling.kt` : `chooseSampling` (images clés vs fps selon intervalle mesuré).

### analysis-ml
- `AudioEventDetector.kt` — type **`audio-events`** : YAMNet ONNX (`config/models/yamnet.onnx` + class map) sur le micro 16 kHz → segments/events `laughter`, `shout`.
- `LogMelStream.kt` (log-mel en flux, patchs 96×64), `YamnetClassifier.kt` (ONNX Runtime). Test de référence vs TensorFlow (`src/test/resources/yamnet/*.f32`).

### scoring
- `Normalization.kt` : `PercentileNormalizer` (low pct→0, high pct→1, minSpread, maxValue).
- `Fusion.kt` : `NormalizedSignal`, `WeightedSumFusion` (moyenne pondérée des signaux non-NaN + boosts d'events × confiance + multiplication par gates ; total non plafonné ; events hors jeu retirés).
- `MomentSelector.kt` : `ThresholdMomentSelector.select/selectAcross` (seuil ou `requiredEvent`, merge, pre/postRoll, min/maxClip, réactions → bonus, cible top/durée/all).
- `SegmentExtension.kt` : étend un moment pour ne pas couper `keepWhole` (≤ maxExtension).
- `HighlightMerge.preserveDisabled` : garde décochés les moments recouvrant un moment décoché.
- `MomentEdits.kt` : retouches à la main, pures : `adjust` (bornes ± delta, capture et minClip/maxClip), `add` (moment centré, score/événements lus dans la timeline),
  `preserveManual` (appelé par `reselect/reselectAll` : retouches gardées, détectés qui les recouvrent écartés, rang manuel repris), `move`, `nextManualId`.
- `ScoringEngine` : façade `score / select / selectAcross`.

### editing
- `EditPlan.kt` : `PlannedClip`, `EditPlan(clips, settings, fade)`, `DefaultEditPlanner`.
- `RenderCommandBuilder.kt` : rendu simple (une entrée par clip, xfade, loudnorm, recadrage 9:16 + HUD crop-and-replace, grade). `geometry`, `outputSize`, `pixelScale` (pixels de sortie par pixel de capture), `cropBox`, `crosshair` (réticule = centre de la capture, en fractions du cadre de sortie, décalé en 9:16 selon `cropRegion`), `grade`, `buildPreview`.
- `ZoomCrop.kt` : zoom animé (`scale` eval=frame + `crop`) qui garde fixe un point (réticule) ; jamais `(iw-w)/2` dans ce crop (iw figé à la première image : le zoom s'ancrait en haut à gauche). Utilisé par `MontageRenderBuilder` (zoom, flou radial) et `StoryRenderBuilder` (punch, secousse).
- `HudPin.kt` : HUD 9:16 (`vertical.hud`, rectangles `RenderCommandBuilder.hudTargets`) recollé fixe après les effets qui bougent l'image. `videoChain(pinHud = true)` ne colle pas le HUD : il l'empile sous l'image dans la même trame (`vstack`, mêmes ralentis/gels) ; `HudPin` découpe l'image (zoom, flous) et recolle les morceaux. Jamais le HUD dans l'image qui zoome (bloc du bas VALORANT en double sinon). Appelé par `MontageRenderBuilder` (pre `tpad`, motion zoom+tmix+flou vectoriel) et `StoryRenderBuilder` (motion = `framing`), quand le plan a déjà la taille du montage.
- `IntroOutroCards.kt` : cartes d'ouverture et de fin, étage ajouté en fin de graphe par les trois builders (`append` sur la vidéo et le son
  non normalisé → concat, `asetpts=N/SR/TB` sur le son du montage sinon concat refuse au hasard), `CardRequest.of(edit, w, h, stills, leadIn, introLength)`, `fades` selon l'animation (flash : `fade … color=white`, vidéo comprise), `outroLength` + `append(…, outroMusic)` (montage et story : musique prolongée par `asplit`, éteinte sur la fin ; simple : muette),
  `CardStill` (image floutée : `stills` = meilleur moment / dernier), `MusicLeadIn` (montage : amorce de la musique avant `musicStart`), `beatLength` (temps entiers),
  `layout` (zone sûre, logo lu par ImageIO, pseudo `VideoFonts.forText` + `Captions.fit`), `preview` (PNG). Test : `IntroOutroIT` (montage).
- `WebcamLayout.kt` : webcam en incrustation dans les graphes (`input` : entrée décalée de `WebcamFeed.offset`, noir devant si elle commence après ; `target` : bandeau 9:16 / coin 16:9 ; `piece` : recadrage, liseré, `tpad` infini ; `radius`/`round` : coins arrondis du 16:9 par deux masques calculés une fois puis répétés (`loop`, `maskedmerge` pour le liseré, `alphamerge`), jamais un `geq` par image ; `forClip` : plan d'une capture sans webcam en plein cadre, sans bandeau). Rendu simple : collée dans `videoChain`. Story et montage : empilée sous la trame avec le HUD (`videoChain(webcam=)`), sortie par `detach` avant `HudPin`, mise à la longueur du plan par `finish`, posée sur la vidéo concaténée par `overlay` : zoom, flous, whip, flash, couleurs ne la touchent pas. Bandeau 9:16 : `geometry` recadre le jeu sur la hauteur restante (`pad` dessous), `hudBoxes`, `zoomFocus`, `pixelScale` le suivent ; `settingsFor` descend la zone sûre des textes sous le bandeau (appelé par `Exporter` et `KillMontageExporter` par format). Requêtes : `webcams: Map<Path, WebcamFeed>`.
- `SourceCuts.kt` : `SourceCut`, `CutInput`, `SourceCuts.input`, `SourceCutter.prepare` (MIN_CUTS=12 ; découpe si ≥ ; vérif espace disque).
- `story/StoryPlanner.kt` : `StoryShot`, `ShotRole{COLD_OPEN,OPENING,JUMP}`, `StoryPlan`, `plan()` (accroche → scènes → `liveRanges` jump cuts → `decorate` punch/shake/slow/labels), `streakLabels`, `withCaptions`.
- `story/StoryRenderBuilder.kt` : graphe story (framing zoom/shake, slowVideo, SFX générés `WHOOSH_SOURCE_*`/`IMPACT_SOURCE_*` ou `SfxBank` dossiers, musique `musicVolume`, `envelope`).
- `story/Captions.kt` : parse sortie whisper, `clean` (garder ce qui recouvre de la voix), `readable`, `drawText` (drawtext, emphasis jaune, cri rouge ; trop large → deux lignes à la taille nominale, `lines`), `transcriptionFilter`.
- `story/CaptionWords.kt` (sous-titres mot à mot, `CaptionSettings.wordByWord`, story seulement) : `sentences` (phrases depuis les mots datés : coupe sur . ! ? …, le tiret « - » d'une autre voix, pause > `PAUSE` 700 ms ; > `MAX_WORDS` 14 coupée à la virgule), `spread` (filtre de FFmpeg : mots au prorata), `clean` (moitié des mots dans la parole détectée, sons, hallucinations, `ignore`), `respell` (instants gardés), `timed` (`HOLD` 600 ms, `MIN_SHOWN` 1,2 s). `Caption.words: List<CaptionWord>`, `Caption.voice` (ami reconnu), `shifted/mapTimes` ; `Captions.drawText` → `drawWords` (mise en page de la phrase entière, chaque mot à sa place dès son instant − `WORD_LEAD`, pop autour de son centre), `colorOf` (joueur blanc, `speakers.colors[voice]`, sinon `friendColor`). Test `CaptionWordsTest`.
- `story/TextMeasure.kt` : largeur de texte AWT pour ajuster la taille, `canDisplay` (glyphes présents dans la police).
- `story/VideoFonts.kt` : **choix de la police de tout texte incrusté** (`forText(configurée, texte)`) : la police du profil
  si elle a tous les caractères (Impact : latin + cyrillique), sinon repli Windows selon l'écriture (`JAPANESE` Yu Gothic Bold,
  `KOREAN` Malgun Gothic Bold, `CHINESE` Microsoft YaHei Bold, `HEAVY_LATIN`/`HEAVY_UI`) ; idéogrammes seuls → langue de
  l'interface. Appelé par `Captions.drawText/drawLabel` et `MontageRenderBuilder.drawText` ; `drawtextPath`. Test : `TextFontsIT`
  (montage, rend chaque langue, images dans `montage/build/text-fonts`).

### export
- `Exporter.kt` : `ExportRequest`, `ExportResult(videos, report, duration, encoder)`, `export`, `preview` (PNG par format), `thumbnail`, `clipPreview`.
- `CaptionPicker.kt` : répliques à sous-titrer (`CaptionPick` : `model` GGUF, `every` 12 s, `gpuLayers`, `timeout`, `cli` posé par `LlamaLocator`) : `prompt` (ChatML, transcription numérotée ME/FRIEND n + événements `EVENT_WORDS`, à l'instant à l'écran), `schema` (JSON contraint, `maxItems`), `parse`, `byRule` (repli : cri 3, mot fort 2, ±`NEAR_EVENT` 4 s d'un kill 2 ; ≥ 2), `maxLines`, cache `pick_<clé>.json` (`VERSION`) ; `llama-completion` GPU puis `-ngl 0`. Appelé par `Exporter.pickLines` (après `FriendVoices`) → `ExportReport.captions` (`ReportCaptions/ReportCaption`). Test `CaptionPickerTest`.
- `FriendVoices.kt` : une couleur par ami sur la piste `chat` : `KaldiFbank` (80 bandes, réglages WeSpeaker), `SpeakerEmbedder` (ONNX `wespeaker-voxceleb-resnet34-LM.onnx`, 256 valeurs), `VoiceClusters` (agglomératif lien moyen cosinus, `threshold` 0,5, ≤ `maxFriends` 4, groupe < 3 s fusionné ; plus bavard = 0), phrases < `STRONG` 1 s au centre le plus proche → `Caption.voice`. `SpeakerSettings` (`CaptionSettings.speakers`). Test `FriendVoicesTest`.
- `ChatVoice.kt` : prises de parole de la piste `chat` (niveau seul). `CaptionTranscriber` sous-titre aussi les coéquipiers (`captions.friends`, `friendColor`, `Caption.speaker: Speaker{PLAYER,FRIEND}`, `Captions.stack` relève une phrase dite pendant celle du joueur).
- `CaptionTranscriber.kt` (mot à mot : `lines` = `CaptionWords` sur la transcription, `CLI_VERSION` 2) : `whisper-cli` si `CaptionSettings.cli` (posé par `gradedEdit` via `pipeline/WhisperLocator.kt` : `whisper.cli` d'app.yaml > `<config>/whisper/whisper-cli.exe` > PATH ; `engine: ffmpeg` l'écarte), sinon/en échec filtre FFmpeg `whisper` ; cache par clé (media, range, piste, réglages, modèle ; cli : `CLI_VERSION`, faisceau, amorce, VAD). `WhisperCli.kt` : audio 16 kHz extrait par FFmpeg, `arguments` (`-bs`, `--prompt` = `prompt(vocabulary)` ≤ `MAX_PROMPT` ; mot à mot : `-ojf`, sans `-ml` ni `--vad` (instants par jeton non recalés par la VAD de whisper 1.7.5) ; sinon `-ml -sow`, `--vad -vm`), `segments` (JSON → lignes du filtre, + `words` datés, fichier lu en ISO-8859-1 puis redécodé : jetons à cheval sur un « é »), `words(tokens)`. `CaptionSettings` : `vocabulary` (+ `AppConfig.whisper.names`), `spelling` (`Captions.respell`, tout moteur), `beamSize`, `vadModel` (Silero), `context` (8 s), `fallbackModels` (premier modèle présent, `gradedEdit`), `engine`. `Exporter.passages` : moments d'une capture à moins de 2 × `context` lus d'un bloc. Mesures : `output/revue/sous-titres-precis/LOG.md`. Sans piste du rôle `captions.role` (MIC) : `captions.withoutMic` null (auto) = seulement si la timeline a de la voix dans l'extrait, true = toujours, false = jamais ; sur le son complet, `captions.ignore` (répliques du jeu, phrase entière) et `Captions.withoutRecurring` (dans `Exporter`). `Captions.clean` : sons entre astérisques, textes sans lettre, `withoutRepeats` (10 s), segment > 8 s ramené à la parole ; `readable(captions, speech)` : fin ≤ fin de parole + 250 ms, 3 s au plus (`MAX_SHOWN`) ; morceau trop court pour être lu fusionné avec le précédent (`MERGE_MAX_CHARS` 36).
- `OutputNamer.kt` : `reserve(dir, game, date, formats, kind="highlights"|"killmontage")` → `<game>_<date>_<kind><suffix>.mp4` + `.json`, `tempFor`, `slug`,
  `thumbnailFor(video)` (`<nom>_miniature[_N].png`, jamais d'écrasement), `thumbnailOf(video)` (la plus récente).
- `ExportReport.kt` : rapport JSON des highlights (`ReportHighlight.peakSeconds/events` pour la miniature).

### montage (montage kills)
- Clip « meilleur moment » : `core/model/Clip.kt` (`ClipSettings`, `EditSettings.clip`) ; `pipeline/MomentClips.kt` (`ClipOptions`, `MomentClips.pick` : plus de kills puis score, cochés d'abord ; `window` : dichotomie sur la longueur de la fenêtre, `StoryPlanner` sans rendu, durée story dans [min, max] ; `settings` : story, vertical, accroche à 1 moment) ;
  `HighlightPipeline.clip` → `Exporter.export` (`ExportRequest.kind` = `clip_<id>`, sans musique) ; CLI `ClipCommand` (`app clip`), app `clipMoment` (bouton dans `RetouchBar` de SessionViews). Test `MomentClipsTest`.
- Rythme rapide par partie : `core/model/Montage.kt` `FastParts` (`MontageSettings.fastParts`, défaut actif) ; `montage/FastSections.kt` (`of` : sections ≥ drop, intensité ≥ `minIntensity`, quel que soit le tempo (`minBpm` accepté, ignoré), rien si `cuts.singleBeat` ; `calmBreaks`/`withCalmBreaks` : creux de `calmBars` mesures à `calmDb` sous le niveau fort coupés en sections BREAKDOWN, `Rhythm.music` = musique découpée, utilisée par `MontagePlanner.layout` pour tout le plan ; garde-fou dans `MontagePlanner.plan` : plan rapide sous `length.min` → refait sans parties rapides ; `Rhythm` : cuts et réglages de `forFast`, sans ralenti ni rampe) →
  `CutGrid.build/select(fast)` (cadence et minBeats par section ; drop rapide : plan qui s'ouvre sur la drop) → `MontagePlanner.layout/assign` (`need`/`minRestOf` par section, plan de la drop compris) → `MontageClip.fastPart` → zoom d'approche (`MontageRenderBuilder`), rapport `fastPart`.
  `MontageOptions.fastParts`, `--no-fast-parts`, case `ui.montage.fastParts`. Tests `FastSectionsTest` ; les tests de mécanique du planificateur posent `earlierDefaults()` (montage/src/test).
- Défauts du 18/11 : couleurs, vitrine actives ; `WhipPanEffect.whoosh` 0 (`DEFAULT_WHOOSH` quand on le demande : `--whoosh`, case, `--whoosh-dir`) ; `default: cinematique` ; `--no-showcase`. Test `MontageDefaultsTest`.
- Peu de kills : `MontageSettings.minKills` (3) → `PlannedMontage.fewKills` / `fewKillsNotice` → `MontageExportRequest.notices` → `MontageReport.notices` et `ExportResult.notices` (CLI `printExport` « ! … », app : sous le résultat dans `SessionViews`).
- Styles de montage : `core/model/MontageStyle.kt` (`MontageStyle` : réglages nullables, nom `style.<id>` traduit sinon `displayName` ; `MontageStyles(default, styles)`),
  fichier `config/montage-styles.yaml` lu par `LoadedConfig.loadMontageStyles()` (`AppConfig.montageStyles`), `HighlightPipeline.montageStyles/montageStyle(id)` ;
  `MontageOptions.style` + `MontageOptions.withStyle` (pipeline/MontageStyles.kt : le style ne remplit que les options null, `oneTaps` est nullable) ; CLI `montage --style <id>|none` (défaut = `default` du fichier) ;
  UI `MontageStyleUi.kt` (`StyleKnobs`, `chooseStyle`, `trackedFrom` : cases modifiées à la main dans `MontageUiState.touched`, gardées au changement de style ; `resetToStyle`),
  `MontageStylePicker` en haut de `MontageDialog`, détail replié sous `MontageUiState.advanced`.
- `MusicLibrary.kt` : `MusicLibrary(cacheDir).load(ffmpeg, dir)` (analyses gardées en JSON par musique, `StoredMusic` en µs, échecs gardés aussi,
  invalidées par taille/date/`MusicAnalyzer.VERSION`), `files(dir)`, `AUDIO_EXTENSIONS` ; `MusicChoice.rank(groups, musics, settings, fromStart)`
  (plan par musique, en parallèle, `value` = note × groupes gardés / max − `recency`), `recency` (`RECENT_PENALTY` 0,03 sur les `RECENT_DEPTH` 3 derniers montages),
  `settingsFor`, `prepare` ; `MusicCandidate` ; `MusicHistory` (`outputDir/sessions/music-history.json`, `recent/record`, alimenté par `killMontage`).
- `MusicAnalyzer.kt` : `VERSION` (à incrémenter si l'analyse change ; 6 : `MusicFeatures`), `analyze(ffmpeg, file)` (décode 22050 Hz mono) / `analyzeSamples` ; mel → onset → `estimateTempo` (+ `halvesTempo` : tempo lu > 140 ramené à la noire si aucune bande, `bandEnvelopes`, ne bat entre deux temps lus et que la noire est aussi nette ; seule « Lose Yourself » sur 19 musiques) → `trackBeats` (DP) → accents, `detectSections` (novelty timbre+volume, alignées mesures),
  `findDrop`, `classify` (`SectionKind` INTRO/BUILD_UP/DROP/BREAKDOWN/BODY/OUTRO), `fromStart`. Modèle `MusicAnalysis(beats, bpm, downbeatPhase, beatAccent, halfAccent, sections, dropBeat, salience)`, `strength(beat)` (max attaque/saillance), `hits()`, `beatTime()`, `Intensity{LOW,MID,HIGH}` ; `MusicAnalyzer.salience` (montée du volume face aux temps voisins × niveau local, `SALIENT` 0,4) + `timbreChanges` (spectre mel centré, écart au temps d'avant ≥ 3× l'habitude, durable) → `MusicAnalysis.salience` = max des deux ; rapport `MontageReportClip.onMusicMoment`.
- `CutGrid.kt` : `CutSlot(startBeat, endBeat, section, dropBeat)`, `build` (tuiles par section, puissances de 2, `tileAccelerating` en montée ; longueur `sectionBeats` ← `cadence(intensité)` continue low→mid→high ; `tileOnNotes` : cadence de la section, chaque coupe calée `leadBeats` avant la note saillante la plus proche), `select` (échelle + fenêtre selon cible),
  `window` (fenêtres notées puis la mieux notée qu'`accept` retient ; pénalité `DROP_LEAD_WEIGHT` si moins de `cuts.dropLead` avant la drop).
- `MontagePlanner.kt` : `KillGroup(media, kills, score, protectedSegments, voiceSegments, traits, outcome, style, aim)` (`rank = kills + score/10 + style`), `KillTraits(headshot, flick, shift, direction)`,
  `FlickDirection`, `Aim`, `RoundOutcome`, `SpeedSegment/SpeedKind`, `MontageClip` (`toOutput`, `outputKills`, `slow`, `ramps`), `PlanVariant`, `MontagePlan` (slots contigus obligatoires).
  Clutch réel sans Outplayed : `TeamRounds.clutchTimes/clutches` (morts `killStyle.allyDeathEvent/enemyDeathEvent`, `teamSize`, `clutchMinEnemies` 1 ; seul face à ≥ 1, équipe adverse éliminée) → mêmes instants qu'un clutch annoncé ; `Statistics` les dit connus dès qu'une partie a des `ally-death`.
  Clutch : `killStyle.clutchEvent` (valorant : « clutch » d'Outplayed) → `announcedClutch` (groupe dont le dernier kill précède l'annonce, sans kill ni mort entre, ≤ roundGap) remplace la déduction.
  `MontagePlanner.groups / rounds / outcome / style / targetDuration / placeable / best / plan / layout / arbitrate / aimFit / assign / pairUp / clipFor / slowCurve / isStrong / allowsSlow`.
  `assign` : un multi-kill ne prend sur la cellule voisine que les temps qui lui manquent (`share` : sur la suivante puis la précédente ; `keeps`/`spare` : le reste garde la moitié de sa longueur), sinon la cellule entière (`grow`).
  `pairUp` recompte seulement les coupes touchées par un échange ; `placeable` = groupes que le plan peut placer (au plus autant de multi-kills et de kills seuls que de temps dans `maxDuration`, égalités de rank comprises).
  Chronologique : `layout` essaie les fenêtres (`accept`) jusqu'à celle où `assign` met sur la drop le meilleur groupe (± `ORDER_TOLERANCE`) sans en perdre.
  Constantes de réglage fin : `MIN_KEPT, MONOTONY_PENALTY, RAMP_COST, OFF_BEAT_DISCOUNT, MIN_CLIP_SHARE, TARGET_STEP, MATCH_BONUS, MATCH_VALUE, ORDER_TOLERANCE, MIN_GAIN, SCALES, DROP_SHIFTS`.
- `MontagePlanner.split` (appelé par `killMontage` après `KillInspector`) : multi-kill étalé (> `splitGap`) → plusieurs parties, même rang, issue au dernier. `need` ne réserve la place du ralenti que sur la drop (`onDrop`) ou en effets HEAVY.
- Rythme rapide : `MontageSettings.forFast` / `FastMontage` (cadence `calm`/`mid`/`cut` ; zoom d'approche vers le réticule avant le kill, `zoomApproach` → `ZoomEffect.approach`) (un kill par plan, plans d'un temps via `cuts.singleBeat`, contexte 0,2 s + 0,15 s, ni ralenti ni rampe, échanges écartés par `skipDeathWithin` dans `MontagePlanner.groups`) ; `MontageOptions.fast`, `--fast` (montage, search), case « Rythme rapide ».
- Montage des morts : `MontageSettings.forFails` / `FailMontage` (préréglage : `killEvent` = mort, `anchorEvents` = « downed » si `downedAsDeath`, classements de kill coupés, HEAVY, ni raccord ni jump cut) ;
  `MontagePlanner.groups` ancre aussi sur `anchorEvents` ; `failSlows`/`failStrength` : ralenti sur `FailMontage.slowShare` (1/3) des morts, échange (`KillGroup.trade`, kill < `tradeWindow` avant) +1, drop +0,75, intensité ×0,5, ouverture +0,25 ; `clipFor` ajoute l'image figée (`SpeedKind.FREEZE`, `FREEZE_SOURCE` étirée, son coupé dans `slowAudio`) ; `FailLabels.kt` (`available` : `video.fail.*` ou `fails.labels`, `assign` : empreinte capture+instant, jamais deux fois de suite) → texte dans `MontageRenderBuilder` et `MontageReportClip.failText` ;
  `MontageOptions.fails`, kind « fails », `error.montage.noDeaths` ; CLI `--fails` seulement (retiré de l'application le 19/11 : jugé sans usage par le joueur).
- Vidéo des réactions (01/12, ce que l'application rend désormais) : `pipeline/ReactionVideo.kt` (`ReactionCut{BEST_OF,FULL}`, `ReactionVideoOptions`, `ReactionVideoPlan` ; `ReactionVideo.settings` (story, effets coupés, `CaptionPick.all`, musique facultative), `bestOf` (réaction ± `preRoll`/`postRoll`), `full` (premier au dernier événement ± `EDGE`, sans `excluded`, événements gardés = kills/morts/HS/aides/réactions), `fit` (moins fortes retirées sous la durée ; `ReactionMontage.bestOfMax` 3 min par défaut), `withVoice`) ;
  `HighlightPipeline.reactionVideo/planReactionVideo` (micro relu : `MicLevels.voice` → segments `speech`, `ReactionFinder`) → `Exporter.export` (kind `reactions`/`reactions_full`) ; `Exporter.transcribe` : `pick.all` = toutes les répliques. CLI `ReactionsCommand.kt` (`app reactions … --full --music --max --plan`).
  Musique : `ReactionVideo.musicVolumes` (sonie `ebur128` du morceau et du micro → 12 LU sous la voix, −8 dB pendant, `HighlightPipeline.leveledMusic`) ; éclats de voix annotés `speech` (`ReactionVideo.annotate`, pas `shout` : tout sortait en rouge) ; miniature `ReactionVideo.thumbnailMoments` (réaction la plus forte + phrase du joueur, `ReportCaption.source/sourceSeconds`, `Thumbnails.makeFrom`).
  Sous-titres longs : `WhisperCli.LONG` 2 min → `-mc 0` (boucles de whisper ; clé de cache « mc0 » seulement pour eux), `-pp` lu par `TranscriptionProgress` (élément de contexte, posé par `Exporter.transcribeAll`) ; amis filtrés par `captions.ignore` ; `StoryRenderBuilder.maxOfAll` (max en arbre, FFmpeg refuse ~100 `max` en chaîne ; aussi `MontageRenderBuilder`).
  UI : `MontageUiState.reactionCut/reactionMusic/reactionPlan` (`ReactionPlanUi`), `wholeGame`/`reactionSteps()` (FULL saute l'étape 2), `reactionOptions` (MontageFlow.kt), `MontageFlowController.planReactions`, `AppController.createReactionVideo`. Test `ReactionVideoTest`.
- Montage des réactions sur la musique (branche `montage-reactions`, CLI `--reaction-montage` seulement depuis le 01/12) : `core/model/ReactionMontage.kt` (`ReactionMontage`, champ `MontageSettings.reactionMontage`, extension `MontageSettings.forReactions` :
  `killEvent` = « reaction », `reactions` = true, ni ralenti, ni gel, ni rampe, ni raccord, ni whip, ni `fastParts`, classements de kill coupés) ;
  `montage/Reactions.kt` : `MicLevels.measure` (piste MIC décodée en 16 kHz, dB par 100 ms ; null sans micro séparé), `ReactionFinder.find` (éclats ≥ médiane de la voix + `rise`,
  creux ≤ 200 ms, + segments `laughter`/`shout` de YAMNet, `merge`, cause = événement du jeu ≤ `causeWindow` avant, `strength`, `spaced`), `Reactions.annotate` (événement + segment
  ajoutés à la chronologie, en mémoire) / `rescore` (score du groupe = force) / `of` / `describe` ; `montage/ReactionRender.kt` : `source` (jeu + micro `amix` pondéré, branché
  dans `MontageRenderBuilder`), `transcribe` (whisper par plan, appelé par `KillMontageExporter.render`, pas en aperçu), `captionFilters` (`MontageRenderRequest.captions`).
  `CaptionTranscriber.transcribe(…, voice, shouts, …)` (surcharge par segments). Pipeline : `MontageOptions.reactionMontage`, `findReactions` dans `planMontage`, kind « reactions »,
  `PlannedMontage.reactions` → `MontageExportRequest.reactions/captionCache` → `MontageReport.reactions` (`MontageReportReaction`). Erreurs `error.montage.noMicTrack/noReactions`.
  CLI `--reaction-montage`, case `MontageUiState.reactionMontage` (`ui.montage.reactionMontage`) ; écart minimal `ReactionMontage.spacing` (0s = aucun) ← `MontageOptions.reactionSpacing` (false), `--no-reaction-spacing`, case `MontageUiState.reactionSpacing` (`ui.montage.reactionSpacing`, visible sous « Réactions ») ; `forReactions` coupe aussi `fails` (jamais d'image figée). Tests : `ReactionMontageTest`.
- Bandeau du score des rounds : `RoundScoreBanner.kt` (`RoundScore.at(events, at)` = compte des `round-won`/`round-lost` depuis le dernier `score-reset` ; `RoundScores.from(sessions)` → `forClip` (score au premier kill du plan) ;
  `RoundScoreBanner.top/filters`, branché après `KillCounter.filters` dans `MontageRenderBuilder` si `TextEffect.roundScore`) ; `MontageExportRequest.roundScores` → `MontageRenderRequest.roundScores` ; `MontageOptions.roundScore`, `--round-score`, case du dialogue (`MontageUiState.roundScoreKnown`).
- `OneTaps.kt` (branche `montage-onetaps`) : `OneTaps.select` (kills d'une balle à la tête, `strict` si headshots connus ; `countsShots` = le profil a `ammo-counter`/`game-sounds`, `HighlightPipeline.SHOT_SOURCES`, sinon `error.onetaps.noShotSource` ; `Selection.notice` sous `oneTaps.few`, repris par `PlannedMontage.oneTapsNotice`) ; réglages `MontageSettings.forOneTaps` / `OneTapMontage` (`min` 1 s : pas d'étirement).
- Morts : `KillStyle.deathKinds` = `deathEvent` (+ `downedEvent` « downed » si `downedAsDeath`, faux par défaut), lu par `MontagePlanner.groups` (rounds, `skipDeathWithin`), `Statistics.game` et `Statistics.sources(sessions, kinds)`.
- Kill confirmé à l'image : détecteur `kill-confirm` (type `killfeed`, toujours actif, 30 img/s, événements `feed-kill`) → `KillStyle.confirmEvent` ; `MontagePlanner.groups` associe chaque kill à la confirmation la plus proche (`CONFIRM_WINDOW` 0,8 s), `hudShots(…, confirmed)` cherche la balle qui tue jusqu'à `CONFIRM_AFTER` (0,12 s) après elle, sinon `fatal` = confirmation − `CONFIRM_LAG`.
- Kills à la capacité : `AbilityKills.find/remove` (`MontageSettings.skipAbilityKills`, valorant.yaml) : `KillTraits.shots` = 0 ET aucune `hud-shot` brute de `BEFORE` 1 s avant à `AFTER` 0,3 s après (doublé à 0,4 s : balles toutes attribuées au premier) ;
  appliqué dans `HighlightPipeline.withoutAbilityKills` sur les groupes de `killMontage` (pas avec `onlyKills` ; kills forcés/épinglés gardés ; stats et recherche intactes) ; `forFails` le coupe. `MontageOptions.skipAbilityKills`, `--ability-kills/--skip-ability-kills`, case `MontageUiState.skipAbilityKills` (si `abilityKillsKnown` : profil avec `ammo-counter`).
- Balles d'un kill : `MontagePlanner.hudShotCounts` (événements `hud-shot` du compteur de munitions, préférés) ou `shotCounts` (tirs entendus) → `KillTraits.shots`.
- Ouverture vitrine : `ShowcaseOpening` (`montage.showcase`) → `MontagePlanner.showcase` (dernière étape de `killMontage` ; plans `MontageClip.showcase` sans kill ajoutés devant, place réservée par `planning` = maxDuration − length) ; `MontageScorer.score` ne les voit que dans `opening` ; rapport `showcase` ; `MontageOptions.showcase`, `--showcase`, case de `MontageDialog`.
- Plans coupés dans l'attente : `CutSettings.jumpCuts/jumpMinBeats/jumpBack` → `MontagePlanner.jumpCuts` (appelé par `killMontage` après `ScopeCuts.apply` ; `jumpBefore`/`jumpAfter`) : `SpeedSegment(kind = SpeedKind.JUMP, factor = ∞)`, portion non montrée (sautée par `speedParts`, `CameraMotion.sourceAt`) ; `KillGroup.calm` (passage sans autre kill ni mort, recalculé par `split`) borne le saut ; rapport `jumpCut`.
- Kills au contretemps : `CutSettings.offbeatKills` → `MontagePlanner.clipFor` (contretemps `MusicAnalysis.isSyncopated`, `SYNCOPATION` 1,2, mieux noté que le temps retenu) → `MontageClip.anchorHalf`/`anchorOutput(music)` ; le scoreur compte ces contretemps comme des temps (`sync`, `accent`), rapport `offbeat`.
- Plans d'un temps : `CutSettings.singleBeat` → `MontagePlanner.singleBeat` (temps ≥ minLead+minTail), `MontageClip.leadIn` (kill sur `slot.startBeat`, coupe avancée dans `MontageRenderBuilder.leads`, pas de whip ni de raccord `ScopeCuts` sur ces plans). `MusicPace` + `MusicChoice.pace` : bonus aux musiques à plans courts.
- `CameraMotion.kt` : `CameraMotion.measure` (rotation de la caméra sur chaque plan, décodage 256 px, `FlickMeter.motions`) → `MotionTrack` ; `VectorBlur.sigmas/sourceAt/filters` (flou orienté `gblur@vbN` piloté par `sendcmd`) ; mesuré dans `KillMontageExporter` en même temps que la pré-découpe, passé par `MontageRenderRequest.motion`.
- `SourceFrames.kt` : `SourceFrames.read` (plusieurs `FrameZoneSpec` d'une portion de source en un décodage : `split` + `pad` + `vstack`, mêmes octets que zone par zone), `PARALLELISM` (4 décodages courts à la fois, mesuré sur de vraies soirées).
- `InspectionCache.kt` : inspections gardées d'un montage à l'autre (`<workDir>/cache/kills`, un `.json.gz` par capture, oublié si taille/date changent) : `kill/putKill` (KillInspector), `aim/putAim` (MatchCutter, poses en doubles bruts), clés = tout ce dont la mesure dépend ; `VERSION` à incrémenter si KillInspector ou MatchCutter changent.
- `KillInspector.kt` : `inspect` (cache `InspectionCache`), `ShotLocator.locate/rises`, `FlickMeter.motions/speeds/direction/score/shift`.
- `MatchCutter.kt` : `MatchCutter.inspect(only = MontagePlanner.placeable)/read/footage/pose` (une lecture `SourceFrames` visée + arme par groupe quand les fenêtres d'avant/après sont alignées à l'image près, sinon deux ; `Footage.slice` reproduit le compte d'images de FFmpeg), `Pose` (ressemblances mémorisées), `HeldPose`, `WeaponTemplate.score/matches` (sommes cumulées), `ScopeCut`, `ScopeCuts.apply/count/aimCurve/restCurve/runs/similarity/compatible/aimStart/aimEnd/speeds/cut/retimeTail/retimeHead/disarm/symmetry`.
- `MontageRenderBuilder.kt` : graphe FFmpeg du montage : `build`, `sourceCuts`, `flashes`, `whips`/`whipStages` (+ souffle `whip.whoosh` × `audio.musicGain` via `StoryRenderBuilder.placeSfx`, fichiers `whip.sounds` → `MontageRenderRequest.whooshFiles` (`SfxBank.list`) sinon `WHOOSHES` ; `whooshes` = souffle par plan pour le rapport `whip`/`whoosh`), `zooms`, `cutBlurStages` (flou radial des coupes : `MotionBlur.cutFrames` images de chaque côté, 3 à 60 img/s, au plus `cutShare` du plan ; vérifié sur rendu final WARDOGS : 6 images par coupe, 8,5 % du montage ; test `CutBlurIT`), `leads` (preBeatFrames), `bleeds`, `speedParts`, `slowAudio`, `envelope`, `volumeExpression`.
- `MontageEdits.kt` : corrections de l'utilisateur. `KillRef(capture, at)` (« partie.mp4@3:12.450 » : `toString` à la ms, `parse/of/clock/precise`, `matches` à `TOLERANCE` 1 s, `exactly` pour la frise ; une désignation vise UN kill, le plus proche : `MontageEdits.designated`), `MontagePin{Drop, At(music)}`,
  `MontageConstraints(excluded, forced, pins ; clear/exclude/force/pin)`, `MontageEdits.apply` (kills exclus retirés via `withTraits`, `KillGroup.forced/pin`, erreurs `error.montage.edit.*`),
  `check(plan, groups)` (appelé par `MontagePlanner.plan` dès qu'un groupe est `kept` : erreur nommant le kill si une contrainte n'est pas tenue), `nearestBeat`.
  Dans le planificateur : plancher et `placeable` gardent les `kept` ; `layout` n'accepte que les fenêtres qui contiennent la drop/les temps épinglés ;
  `assign` BUILD_UP met l'épinglé sur la drop, les épinglés sur leur cellule, puis les forcés restés dehors remplacent le moins bon groupe non imposé ;
  CHRONOLOGICAL : épinglé sur la drop = `best`, les moins bons d'avant lui cèdent leur place ; `pairUp` ne déplace pas les épinglés ; `clipFor` ancre sur le temps épinglé.
- `KillCounter.kt` : compteur de kills à l'écran (`TextEffect.killCounter: KillCounterMode{OFF,CLIP,MONTAGE}`) : `marks(clips, i, outKills, length, mode)` (nombre tenu jusqu'au kill suivant ;
  cumul : total d'avant affiché dès le début du plan ; ACE sur le dernier kill d'un groupe `outcome.ace`), `filters` (drawtext ; 9:16 en haut à droite dans `safeArea`, à gauche si `rightCornerTaken(vertical)`),
  une ligne dans `MontageRenderBuilder.build` ; `MontageOptions.killCounter`, `--kill-counter`, `KillCounterPicker` (dialogue) ; texte `video.counter.ace`.
- `MontageScorer.kt` : `MontageScore(total, sync, accent, restraint, variety, fill, pacing, coverage, opening, lull, action, details)` (+ `criteria()` par nom) ; critère null = exclu de la moyenne ;
  `WEIGHTS` (public, poids d'origine), `total(criteria, weights)` ; les poids viennent de `plan.settings.scoreWeights ?: WEIGHTS`.
- Ressenti des musiques (branche `ressenti-musique`) : `MusicFeel.kt` : `FeelVote` (GOOD/TOO_FAST/NOT_FAST_ENOUGH, `feel(hadFast)`), `MusicFeelStore`
  (`outputDir/sessions/music-feel.json`, `StoredFeels`/`FeelEntry` par clé `nom|taille` (`keyOf`), mesures gardées), `MusicFeels.resolve` (dit > appris si `LearnedFeel.active`
  et prédiction ≥ `CONFIDENT` > AUTO), `MusicFeelLearner` (régression logistique déterministe, `leaveOneOut`, actif à `MIN_SONGS` 8, `MIN_PER_KIND` 3, `MIN_ACCURACY` 0,8) ;
  mesures `MusicFeatures` (`MusicAnalyzer.features`, `percussiveShare`, gardées dans `StoredMusic`) ; `core/model/Montage.kt` `MusicFeel` + `FastParts.feel/fastIntensity`
  (`FastSections.threshold` ; CALM → `of` null) ; `MusicChoice.rank(feels)` (`withFeel`, `feel` : `FEEL_BONUS` si `cuts.singleBeat`) ; pipeline `musicFeelStore`, `rateMusic`,
  `setMusicFeel`, `musicFeels()` → `MusicFeelState`, `ExportResult.fastShots/musicFeel` ; CLI `MusicFeelCommand.kt` (`musique-ressenti [MUSIQUE fast|calm|auto]`),
  rappel dans `printExport` ; UI `MusicFeelQuestion` (SessionViews, sous le résultat), action `rateMusicFeel`, `UiState.musicFeels` ; jeu de départ en test
  `montage/src/test/resources/ressenti/music-feel-seed.json` (jamais dans les données de l'utilisateur) ; tests `MusicFeelTest`.
- Goûts appris (branche `apprendre-choix`) : `Taste.kt` : `TasteHistory` (`outputDir/sessions/taste-history.json`, `StoredTaste(choices, edits)`, `record`, `reset` = mis de côté en
  `taste-history.reset-<instant>.json`), `TasteChoice` (critères de chaque variante proposée + index choisi), `TasteEdit` (corrections de l'éditeur + `groups: List<TasteGroup>` : sortes et action de chaque groupe proposé, `GroupTasteLearner.record`),
  `TasteLearner.learn` (préférence par paires Bradley-Terry, `SHARPNESS` 30, rappel `REGULARIZATION` vers l'origine, poids bornés ×`MIN_FACTOR`..×`MAX_FACTOR`, somme constante,
  actif à partir de `MIN_CHOICES` 10) → `LearnedTaste`. `MontageSettings.learnTaste` (true par défaut, sans effet sous `MIN_CHOICES`) → `HighlightPipeline.withTaste` → `TasteLearner.applyTo` pose `MontageSettings.scoreWeights` ; seul `taste-history.json` est relu (mis de côté : `.reset-*`, `.qa-finale` ignorés) ;
  `killMontage` enregistre le choix (`--pick`) et les contraintes (`recordTaste`) ; `HighlightPipeline.taste()` → `TasteState` ; CLI `TasteCommand.kt` : `gouts [--reset --history]`.
  `GroupTaste.kt` (branche `gouts-editeur`) : `GroupTrait` (multiKill, headshot, oneTap, flick, ace, clutch ; `of(group)` ; « échangé » retiré au choix du joueur), `GroupAction`, `GroupTasteLearner.learn`
  (moyenne ±1/0 par sorte − moyenne de tous, `PRIOR` 4, ×`GAIN` 1,5, ±`MAX_BONUS` 0,75 kill, nul sous `MIN_BONUS` 0,2, groupe ±`MAX_TOTAL` 1, `MIN_EDITS` 5, `MIN_ACTIONS` 3) → `LearnedGroupTaste.applyTo`
  pose `KillGroup.taste` (ajouté à `rank`) dans `planMontage` après `MontageEdits.apply` (`groupTaste`, si `learnTaste`) ; `TasteState.groups`.
  UI : `TasteView.kt` (`TasteUiState`, `UiState.taste`, bouton de `LibraryView`), actions `showTaste/closeTaste/askResetTaste/cancelResetTaste/confirmResetTaste`, clés `ui.taste.*`.
- `Thumbnail.kt` : miniature YouTube. `ThumbnailStyle{SOBER,VIVID,BIG_TEXT}` (zoom, `GradeSettings`, texte), `ThumbnailMoment`, `ThumbnailPicker` (`fromMontage/fromHighlights`, `strength` kills+3 ace+2 clutch+0,3 HS+0,5 drop, `contenders` à `TIE` près, `label` via `video.*`),
  `ThumbnailFrames` (10 img/s de −0,4 à +1,2 s, `sharpness` variance du laplacien, `readability` ×1,2 après le kill × luminosité/80, `DARK` écarté), `ThumbnailRenderer.filter/render` (crop centré + punch-in, `RenderCommandBuilder.grade`, `drawtext` mesuré par `TextMeasure`, police `VideoFonts.forText`).
- `KillMontageExporter.recordingDate(sessions)` : date du montage = `MediaInfo.recordedAt` de la première partie (sinon analyse), jamais le rendu ; `YouTubePublisher.facts` prend la date des captures du rapport (nom de fichier en repli).
- `KillMontageExporter.kt` : `MontageExportRequest(musicChoice, preview)`, `MontageReport(+Section, +Clip, +Music ; musicCandidates, signature, preview)`, `export` (aperçu → `MontagePreview`), `recordingDate`.
- Aperçus de variantes (branche `montage-apercu-variantes`) : `MontageVariants.kt` (`distinct` : variantes de `best` classées comme lui, la 1 = celle
  de `best`, suivantes à `distance` ≥ `MIN_DISTANCE` 0,25 de toutes les retenues, choix glouton donc liste pour n = début de celle pour n+1 ;
  `ranked`, `distance` = max(clips (plus longue sous-suite commune), coupes à un temps près, passage de la musique), `signature` = empreinte du montage fini) ;
  `MontagePreview.kt` (`edit` : petit côté 360 px, `plan` : sans flou par vecteurs, flou radial des coupes (`cuts = false`, le final le garde) ni minterpolate, `ENCODER` x264 ultrafast, `format` vertical d'abord,
  `frames` : images de vignette animée) ; `MontageChoice.kt` (`MontageVariantsFile` `*_variantes.json` et `MontageChoiceRecord` `*.choix.json`, versionnés,
  formats documentés en KDoc). `MontagePlanner.SCALES/DROP_SHIFTS/MIN_CLIP_SHARE/MIN_GAIN` sont `internal` pour `MontageVariants`.
- `PreviewProxies.kt` (branche `apercus-proxies`) : copies réduites des passages lus par les aperçus (`<workDir>/cache/proxies/<capture>_<hauteur>/`,
  `index.json` + `p_<début>_<fin>.mp4`), `-copyts` (horodatages de la capture image pour image), son copié, image clé / 0,5 s ; `height` (pixels de
  capture que l'aperçu montre, via `RenderCommandBuilder.pixelScale` : 640 pour WARDOGS 9:16, null si < 25 % de gain, VALORANT 480p), `PAD`/`MERGE_GAP`,
  `sweep` (capture modifiée/disparue, `VERSION`), `MAX_BYTES` (moins récemment servis effacés), `usage` ; `ProxySources.apply(plan, fps)` → plan dont les
  clips servis ont un `MediaInfo` à la taille du proxy (même chemin : rapport et contrôle des sources inchangés) + `SourceCuts` vers les passages ;
  géométrie (recadrage, HUD, zoom) en coordonnées relatives, donc juste sur le proxy. `HighlightPipeline.previewProxies`. Le rendu final lit toujours les captures.

### publish (`dev.highlights.publish`)
- `YouTubeText.kt` : `VideoKind`, `VideoFacts` (jeu, date, durée, taille, kills, headshots, multiKills, aces, clutches, moments, musique), `YouTubeMetadata` (+ `problems()` = refus prévisibles de YouTube),
  `YouTubeText.suggest/values/fill/hook/detail/hashtags/tags/tagsLength/parseSchedule` ; modèles `{jeu} {date} {accroche} {kills} {headshots} {detail} {moments} {duree} {musique} {hashtags} {titre}`.
- `GoogleAuth.kt` : `OAuthClient(.fromFile client_secret JSON)`, `GoogleEndpoints` (remplaçables en test), `GoogleAuth` (loopback 127.0.0.1 + PKCE, `accessToken/login/logout`, jeton `StoredToken` ; portée `youtube.upload` seule).
- `YouTubeClient.kt` : `upload` reprenable (session + morceaux multiples de 256 Kio, 308/Range, 5xx → reprise, 401 → rafraîchit une fois), `UploadedVideo(id, url, studio)`.
- Tests : `YouTubeUploadTest` (faux Google `HttpServer` : navigateur, jetons, 503 au milieu), `YouTubeTextTest`.

### pipeline
- `HighlightPipeline.kt` (captures effacées depuis l'analyse : écartées de `search` et des groupes de `killMontage`) : `AnalyzeOptions, ExportOptions, MontageOptions, AnalysisOutcome(reused), ProcessOutcome, BatchOutcome` ;
  méthodes `probe, analyze, analyzeAll, export, preview, reselect, reselectAll, thumbnail, clipPreview, killMontage (music = fichier ou dossier), loadMusicLibrary, process, processAll, reloadProfiles, resolveProfile` ;
  `ExportOptions.platform` / `planKillMontage` (tout `killMontage` jusqu'au plan, sans rendu → `PlannedMontage(plan, candidates)` ; `killMontage` l'appelle puis rend), `MontageOptions.constraints` (`MontageConstraints`),
  `MontageOptions.platform` (format, loudness, débit, zone sûre ; montage : maxDuration plafonnée ; highlights trop long → InputException avant rendu ; fichier `…_<kind>_<plateforme>`),
  `platforms` ; `montagePreviews(sessions, music, options, count)` → `MontagePreviews(variantsFile, VariantPreview…)`, `MontageOptions.pick` (`VariantPick(index, variantsFile)`),
  `latestVariantsFile`, `PREVIEW_DIR` (« apercus ») ; `MontageOptions.fromStartMusics` (réglage « depuis le début » par musique en mode bibliothèque) ; `ExportResult.music` = musique utilisée ;
  `library`, `previewDir`, `withJobDir` (workDir/job-UUID, gardé si échec).
- `ExportPresets.kt` : `ExportPresetRules.resolve` (préréglage vérifié contre plateformes et styles), `ExportOptions/AnalyzeOptions/MontageOptions.withPreset`
  (ne remplit que les null ; un format choisi écarte la plateforme du préréglage) ; `HighlightPipeline.exportPresets/exportPreset(id)`.
  CLI : `--preset` (`presetOption`, `presetNamed`) sur export, process, montage, search ; `export` n'applique pas la durée (moments de la session gardés).
- `ModelPacks.kt` (paquets de sous-titres téléchargés dans l'application) : `ModelPackId{SUBTITLES (large-v3 q5, Silero, WeSpeaker ~1,1 Go), LINES (llama.cpp b12647 Vulkan + Qwen 2.5 7B ~4,7 Go)}`, `ModelDownload` (url, cible relative au dossier de config, SHA-256 et taille épinglés, `unzip`/`keep`/`installedFile`), `ModelPacks.status/installed` (bonne taille), `ModelDownloader.install` (`.part` + `Range` : reprise, empreinte avant déplacement, place libre vérifiée, annulation garde le `.part`) ; `HighlightPipeline.modelPacks/downloadModels/missingModelPacks(sessions, style)` (story + sous-titres du profil). Test `ModelDownloaderTest` (faux serveur). whisper-cli livré : tâche `downloadWhisper` (app-ui, b5454 épinglé, `-PwhisperZip`) → `resources/whisper`.
- `Pipelines.kt` : câblage manuel (pas de DI) `Pipelines.ffmpeg(config)`, `Pipelines.create(config)`.
- `ConfigLocator.locate` : explicite > env `HIGHLIGHTS_CONFIG` > prop `highlights.config` > `./config/app.yaml` > `<install>/config/app.yaml`.
- `AnalysisLibrary.entries()` recompte les événements d'une session réécrite depuis son comptage (`LibraryEntry.eventsCountedAt`, `countEvents`) : la bibliothèque affiche les kills de la partie.
- `AnalysisLibrary.kt` : index `outputDir/sessions/library.json` (`LibraryEntry`), `find/contains/record/entries/forget` (oublie : entrée + `*.session.json`, jamais une capture), `fingerprint`, `stamp`, `ANALYSIS_VERSION`.
- `FolderWatcher.kt` : `poll(isKnown)` → fichiers stables depuis `settle` ; `writing()` (une capture s'écrit encore : soirée pas finie) ; `temporary` (FTHRClips `….partial.<jeton>.mp4`, dossiers `.fthr-…` ignorés).
- `Recap.kt` (récap de soirée) : `RecapOptions`, `RecapText` (`video.recap.*` : intercalaire, fin), `RecapReport` ; `HighlightPipeline.eveningRecap(evening, options, progress)`
  (`reselectAll` → `export` de chaque partie → `RecapRenderer` du module export : `EveningRecap.kt`, `RecapCard/RecapPart/RecapTimeline`, `cardFilter`,
  deux-points gardés hors de `Captions.sanitize`), `eveningOf(sessionFiles)` (parties telles quelles, sans dédoublonnage) ; `RecapCommand.kt` (`recap [SESSION…] --date --game --style -f --platform -o`) ;
  action `recapEvening(date, profileId)` (bouton de `StatsView`, dans la file) ; `Evening.games` ; tests `RecapIT`, `RecapCardTest`.
- `Evenings.kt` (montage de soirée) : `Evening(date, game, profileId, sessionFiles, sources, kills, end)`, `EveningPlanner.of(GameStats)` (= `Statistics.evenings`), `style(choix, défaut du fichier)` (`NO_STYLE` = « none »),
  `due(evenings, done, now, quiet, minKills, eligible, busy)`, `nextCheck` ; `EveningHistory` (`outputDir/sessions/evening-montages.json`, `done/record`, échecs retenus aussi).
  `HighlightPipeline.evenings()`, `eveningMontage(evening, music, options, progress)` (= `killMontage` des sessions, puis `eveningHistory.record`), `eveningHistory`.
- `Thumbnails.kt` : `Thumbnails(ffmpeg).make(video, style)` (rapport à côté de la vidéo via `reportOf`, aussi utilisé par `YouTubePublisher` ; moment le plus lisible parmi `contenders` ; 1280x720 ou 1080x1920), `makeAll` ;
  `HighlightPipeline.miniature(video, style)`, `ExportOptions/MontageOptions.thumbnail` (null : aucune) → `ExportResult.thumbnails`. CLI `--thumbnail`/`--thumbnail-style`, `ThumbnailCommand` (`app thumbnail`). UI : exports avec miniature sobre, `PublishUiState.thumbnail/thumbnailBusy`, action `makeThumbnail`, `ThumbnailRow` (PublishDialog).
- `YouTubePublisher.kt` : `HighlightPipeline.youtube(browse)` → `apiEnabled` (`publish.youtube.api`, false par défaut : envoi manuel, `UPLOAD_PAGE`), `configured` (app.yaml `publish.youtube` ou `client_secret*.json` déposé dans le dossier de config), `connected`,
  `facts(video)` (probe + rapport JSON du même dossier qui liste la vidéo dans `outputs`), `suggest`, `login/logout`, `upload` ; jeton `~/.highlights/youtube-token.json`.
- `Webcams.kt` : `Webcams(ffmpeg).setup(medias, choice, offset, edit, layout)` → `WebcamSetup(edit (webcam allumée), feeds par capture, notices notFound/partial)` ; appelé par `HighlightPipeline.export`, `montageRequest`, `preview`, `webcamFor` (aperçu de l'app). `find` : `Resolved` tel quel, `File`, ou `Auto` = `secondStream` (ffprobe) puis `candidates` (même dossier, `isWebcamName`) choisis par recouvrement des heures ; `timeOffset` (recordedAt fiables) puis `refine` (son : `envelope` attaques 10 ms, `audioLag` corrélation normalisée ± `SEARCH` 5 s, `MIN_CORRELATION`, `MIN_MARGIN`). `ExportOptions.webcam/webcamOffset`, `MontageOptions.webcam/webcamOffset`.
- `Clips.kt` (clips courts, branche `clips-courts`) : `ClipRepeats.remove(sessions)` (clips datés qui se chevauchent : événements déjà vus par un clip plus ancien du même profil retirés, même sorte à `TOLERANCE` 1,5 s, appariés un à un ;
  appelé par `analyzedGames` (stats, soirées, recherche) et en tête de `planMontage`), `withoutRepeatedMoments` (récap) ; `PlaySession(games ; clips, start, end, kills)`, `PlaySessions.of(games, CLIP_GAP 45 min)`
  (partie entière seule, clips d'un même jeu à la suite ensemble). `EveningStats.parts/clips` (`killsPerGame` = kills par séance), `Evening.parts`, récap : un carton par séance (`RecapPiece`, `RecapText.clipsTitle/clipsSubtitle`, `RecapReport.Game.clips`).
  Tests `ClipsTest`, `ClipsEveningIT` (4 clips FTHRClips synthétiques → stats, montage de soirée, récap) ; `RealRecordingsCheck` (vraies captures en lecture seule, `REAL_RECORDINGS_DIR`).
- `Statistics.kt` : `GameStats` (kills, deaths?, headshots?, multiKills, aces, clutches, bestRound?, rounds?, clip ; kd, headshotRate), `EveningStats` (date, game, games ; taux sur les parties où c'est connu),
  `Statistics.game(session, settings, file, game, deathSources, headshotSources, outdated, clutchSources)` (clutches null = inconnus) (règles du montage : `MontagePlanner.groups/rounds`, rendus publics), `sources`, `evenings` (6 h, par jeu), `distinctGames` (chevauchement > 50 % seulement entre horaires fiables `GameStats.reliableTime`, ou `sameCapture` : même source, ou même taille + durée ; jamais entre deux clips ; clip dans une partie à `CLIP_MARGIN` 2 min près = morceau de la partie, la partie reste). Plus de plancher de 5 min (`MIN_GAME` retiré).
  `HighlightPipeline.statistics()` : entrées de `library` ≥ 5 min, dédoublonnées, profils sans kill écartés ; `outdated` = empreinte de la bibliothèque ≠ `AnalysisLibrary.fingerprint(profil)` ;
  `refreshOutdated(progress)` les réanalyse (`reuse = false`).
- `LibrarySearch.kt` : `MomentQuery(game, from, to, minKills, ace, clutch, allHeadshots ; matches)`, `FoundMoment` (groupe de kills d'une partie), `MomentPick(kills par capture ; keeps(group) à 1 s près)`.
  `HighlightPipeline.search(query)` (mêmes parties que `statistics`, via `analyzedGames`) ; `MontageOptions.onlyKills` filtre les groupes de `killMontage`.
- `IntroOutroSupport.kt` : `resolve(config, profile, enabled, override, animation)` (application > profil > app.yaml ; chemins résolus ; `error.intro.*`),
  `reserved` (place dans la durée max d'une plateforme), `preview` ; `HighlightPipeline.introPreview/introSettings`, `ExportOptions/MontageOptions.intro/introSettings`.
- `Diagnostics.kt` : `run(file?)` → sections (environnement, FFmpeg, encodeurs, détecteurs, profils, capture) ; `render()`.
- `ProblemReport.kt` : rapport de problème (ZIP, rien d'envoyé). `ISSUES_URL` (seule ligne à changer si le dépôt est renommé), `issueUrl(title, body)` (≤ `MAX_URL` 2000, corps raccourci par la fin),
  `Part` (rubriques du résumé), `Sources(texts, logsDir, crashDirs, sessions, reports)` → `collect` → `Entry` déjà expurgées → `write` (.part puis move).
  N'entrent que les fichiers `accepted` (log/txt/json, `*.log.N`, jamais `isSecret` : client_secret*, *token*, control-bridge.json) ; journaux = leur fin (`MAX_LOG_BYTES` 2 Mo) ; `hs_err_pid*` et `crash-*.txt` de moins de 30 j, 3 au plus.
  `Redactor(homes, userNames)` : dossier personnel (toutes écritures : `\`, `/`, `\\` du JSON, casse ignorée) → `~`, tout autre `X:\Users\<nom>` → `~`, jetons/secrets/e-mails masqués, puis nom d'utilisateur → `<user>` ; `forThisMachine()`.
- `SystemInfo.kt` : `windowsVersion` (build via `ver`), `graphics` (CIM, délai 15 s), `totalMemory/availableMemory`, `describe` (system.txt), `appState`, `diagnostics(pipeline)` ; `HighlightPipeline.diagnostics()`.

### assistant (`dev.highlights.assistant`) — assistant « nouveau jeu »
- `NewGameAssistant` : `scan(request, workDir, progress)` (candidats `template`/`colorLine`/`counter`/`ocr` construits sur les kills marqués, tous
  dans un profil d'essai `assistant-essai` d'une config copiée, une seule analyse ; `Hit`, `CandidateResult(sample, sheet)`), `choose(scan, verdicts)`
  (précision des vignettes jugées, max vrais − faux, au moins un kill marqué retrouvé), `write` (jamais par-dessus un profil ou un modèle), `profile`
  (en-tête + son + détecteur `game-events`/`killfeed` + fin de `default.yaml`), `preview`. `KillMark(at, box)`, `NewGameRequest`, `CueMethod`.
- `DigitLearner.kt` : chiffres d'un compteur appris sur la vidéo (`learn` → `LearnedCounter(region, digits)` : zone lue à 2 img/s sur la grille paire, `unitsRight`,
  graines = formes binaires exactes des unités (≥ 15 images), groupes (moyennes proches, puis formes qui alternent ≥ 10 fois), relecture `CounterReader.readPair`
  avec un modèle par groupe, `steadyValues`, `bestLabelings` (ordre du compteur + 3 × `fontLikeness` polices grasses, essai exhaustif), puis 2 tours de
  `recut` (images calmes) + `fillGaps` (chiffre jamais regroupé : entre v et v+2) sur 10 affectations, gardée = meilleure `objective` du décodage).
  `NewGameAssistant.learnedCounter` en fait le candidat compteur (`hud-counter`, `templates/<id>/chiffres/digit_N.png`), sinon `counter` (`hud-change`).
- `Candidates.kt` : `Candidate` (bloc YAML + fichiers, `detectorType` lu dans le YAML), `LineColor.find/expression` (teinte r−g, g−b apparue au kill), `measureLine` (hauteur de ligne → tailles `outline`).
- `Frames.kt` (`FrameGrabber.at`, `RgbFrame`, `PixelBox`), `ContactSheet.write` (planche numérotée par méthode).
- Mesure : `output/revue/assistant-nouveau-jeu/LOG.md` (CS2 et Fortnite refaits depuis 3 kills, `app verite`) ; chiffres appris : `output/revue/assistant-chiffres/LOG.md`.

### app-cli (`dev.highlights.cli`)
- `Main.kt` → `HighlightsCli` (+ sous-commandes). `CliSupport.kt` : `PipelineCommand` (options globales `--config`, `-v`, crée le pipeline), `ConsoleProgress`, `LogFiles`.
- `Commands.kt` : `process, analyze, export, montage, music, preview, probe, doctor, encoders, score` ; `ClipCommand.kt` : `clip SESSION [--moment --platform -o]` ; `NewGameCommand.kt` : `nouveau-jeu VIDEO --game --mark t[@x,y,l,h] [--box --id --answers-from --work]` ; `PublishCommand.kt` : `publish VIDEO [--title --description(-file) --tags --privacy --category --language --kids --no-notify --publish-at --dry-run] | --login | --logout`. Options montage :
  `--variants N --pick N --variants-file` (aperçus puis choix), `--music --max --fill --chronological --effects --no-hook --from-start --no-zoom --no-flash --flash-every-cut --no-whip --no-whoosh --whoosh-dir --showcase --colors --no-motion-blur --fast --onetaps --plan --exclude --force --drop --pin --no-match-cut --no-rounds --ability-kills --skip-ability-kills --no-slowmo --no-ramp --no-text --kill-counter --balance --reactions --game-audio --style --out`.
  `--platform` : `export`, `process`, `montage`. `--intro/--no-intro` et `--intro-animation` (cartes d'ouverture et de fin) : `export`, `process`, `montage` (test `IntroOptionsTest`). `WebcamOptions.kt` : `--webcam FICHIER|auto`, `--webcam-offset` (signé) sur `process`, `export`, `montage`, `preview`. `StatsCommand.kt` : `stats [--game --games --last]`. `TasteCommand.kt` : `gouts [--reset --history]`. `MusicFeelCommand.kt` : `musique-ressenti [MUSIQUE fast|calm|auto]`. `EveningCommand.kt` : `soiree [--date --game --music --list -f --platform --style -o]`. `SearchCommand.kt` : `search [--game --from --to --last --min-kills --ace --clutch --headshots --limit --onetaps --montage MUSIQUE --max --platform --colors -o]`.
  Communes : `-c/--config`, `-v/--verbose`, `-f/--format`, `-p/--profile`, `-o/--out`, `--style`, `--music`, `--top|--duration|--all`, `--kills`, `--threshold`, `--reanalyze` ;
  `music` : `--max --clips` ; `preview` : `--at`.
  Options lues sans lancer le pipeline (tests `CommandOptionsTest`, `CommandLineParser.parseAndRun`) : `MontageCommand.montageOptions(constraints)`
  (toute nouvelle option de montage s'y ajoute) et `constraints()` (--exclude/--force/--pin/--drop), `ExportCommand.exportOptions()`, `SearchCommand.query(since)/montageOptions(pick)`.
  Codes de sortie (`PipelineCommand.execute`) : 1 erreur expliquée, 2 FFmpeg, 3 inattendue, 130 interruption ; erreur de saisie Clikt = 1.
- Vérité terrain : `GroundTruth.kt` (`GroundTruth` YAML : `capture{name,sizeBytes,duration}`, `profile`, `tolerance`, `lead` (avance permise : détection avant le relevé, Apex), `validated`, `kinds`,
  `events{at,kind,note}`, `thresholds` détecteur→sorte→`Threshold(precision,recall)` ; `TruthScoring.score/match` : paires 1-1 les plus
  proches d'abord, `DetectorScore` précision/rappel null si incalculables) ; `VeriteCommand.kt` (`app verite [VERITE…] --videos DIR | --sessions DIR -o`,
  réanalyse avec `outputDir` = `-o` pour ne pas toucher la bibliothèque, code 1 sous un seuil, `verite-rapport.json`) ; tâche Gradle
  `:app-cli:verite -Pverite="--videos D:\Vidéo"`. Fichiers de vérité : `verite/<jeu>/*.yaml` (vidéos hors dépôt), lus par `GroundTruthTest`.
- Logs : `~/.highlights/logs/highlights.log` (logback.xml).

### app-ui (`dev.highlights.ui`)
- `Main.kt` (fenêtre, `Installation.setup`), `AppController.kt` (`Backend`, `UiActions`, toute la logique ; `withProfileDefaults`), `UiState.kt`
  (`UiState, ConfigStatus, SourceInfo, LibraryItem, WatchState, TargetMode, MomentMode{BEST,KILLS}, SettingsState, JobState, SessionEntry, Segment, SessionState, ErrorInfo, ImagePreview, MontageUiState`).
- Publication : `PublishUiState` (UiState.kt, `withSuggestion/metadata/problems/canPublish`), `PublishDialog.kt`, actions `openPublish/updatePublish/resetPublishText/publishToYouTube/youtubeLogout/editConfig/browse`,
  `openYouTubeUpload/copyToClipboard` (mode manuel, par défaut : `PublishUiState.api` false), `UiState.lastUpload` ; `Platform.browse/copy` (défaut vide pour les faux).
- Aperçus de variantes : `VariantsView.kt` (`VariantsUiState`, `VariantCard`, `VariantsWindow` : une carte par variante, vignette animée, Lire = lecteur du système,
  « Rendre celle-ci » ; `PreviewVariantsButton` dans `MontageDialog`), actions `previewMontage/renderVariant/closeVariants` (défauts vides dans `UiActions`),
  `UiState.variants` ; `AppController.montageOptions` (options communes au montage et aux aperçus), `pendingVariants` ; `VariantsUiState.partial` :
  la fenêtre s'ouvre dès le premier aperçu prêt (`total`/`pending`, `variantsFile` null tant que tous ne sont pas faits).
- Webcam : `WebcamSection.kt` (`WebcamMode{OFF,AUTO,FILE}`, `WebcamUiState` dans `SettingsState.webcam` : `choice`, `offset` ; section sous les réglages, `WebcamPreviewWindow` 9:16 + 16:9), actions `setWebcamMode/chooseWebcamFile/setWebcamOffset/previewWebcam/dismissWebcamPreview`, `UiState.webcamPreview/busyWebcamPreview` ; passé à `ExportOptions` et `montageOptions`.
- Recherche : `SearchView.kt` (`SearchState` : moments chargés une fois, filtres, `unpicked`, `results/picked` ; `SearchPeriod`), actions `showSearch/closeSearch/updateSearch/toggleMoment/montageFromSearch`
  (ouvre les parties via `openSessions(files, then)` puis `openMontage` avec `MontageUiState.pick`).
- Nouveau jeu : `NewGameView.kt` (`NewGameState`, `NewGameMarkUi`, `NewGameResultUi` ; cadre tracé à la souris sur l'image), `NewGameController.kt` (logique, dernier balayage gardé),
  actions `showNewGame/closeNewGame/chooseNewGameVideo/updateNewGame/showNewGameFrame/setNewGameBox/addNewGameMark/removeNewGameMark/scanNewGame/toggleNewGameVerdict/createNewGameProfile`
  (défauts vides dans `UiActions`), `UiState.newGame`, bouton dans `LibraryView`.
- Statistiques : `StatsView.kt` (`StatsState` : games, jeu choisi, `evenings/gameNames/shown`), actions `showStats/closeStats/setStatsGame`, `UiState.stats` (remplace la liste des analyses).
- Écran principal (refait le 30/11, branche `refonte-accueil`) : `HomeView.kt` (`NavRail` : menu Parties/Stats/Recherche/Goûts/Réglages, `NavItem`/`UiState.navItem()`, `JobsSummary` en bas → `JobsDrawer` (file, `App(jobsOpenAtStart)` pour les captures) ;
  `PendingGameView` (captures pas encore analysées : `SourceSection`, `ProfilePicker`, « Analyser ») ; `GameView` (partie ouverte : courbe, `MakeCard` ×3 → `openMontage`/`openReactionMontage`/`openMoments`, `ExportResultCard`) ;
  `SettingsView` (`UiState.settingsOpen` : `ConfigLine`, `OutputDirSettings`, `IntroSection`, `WatchCard`, `WebcamSection`, `ModelsSection`)). Actions `showGames/showSettings`. Ordre dans `App` : réglages > recherche > nouveau jeu > stats > goûts > partie > captures > liste.
- Meilleurs moments : `MomentsFlow.kt` (`MomentsStep{WHAT,MOMENTS,FINISHING,PREVIEW}`, `UiState.moments`, `MomentsFlowWindow`/`MomentsFlowContent` : préréglages `ExportBarPresets`, style, `FormatSettings` ; `MomentTargetSettings` + `TimelineCard` + `SegmentList` ; `IntroSection` + miniature ; aperçu puis `export()`), actions `openMoments/closeMoments/goMomentsStep`.
- Montage des réactions dans l'application : `ReactionFlow.kt` (`ReactionStep{WHAT,REACTIONS,SOUND,PREVIEW}` dans `MontageUiState.reactionStep`, `ReactionsUi` (`MontageUiState.found`), `FoundReaction`, `visibleReactions` (écart minimal appliqué par `ReactionFinder.spaced` si `reactionSpacing`), `withChosen` (`MontageUiState.chosen` → `pick` = `MomentPick` des débuts de réaction), `strongest` ;
  `ReactionFlowContent` choisi par `MontageFlowWindow` quand `reactionMontage`) ; `MontageFlowController.goReaction/loadReactions/toggleReaction/chooseReactions` (next/back aiguillés) ; pipeline `HighlightPipeline.listReactions` → `ReactionsFound(games: GameReactions(media, reactions?), spacing, perClip)` (`ReactionsFound.kt`) ;
  actions `openReactionMontage/toggleReaction/chooseReactions/playReaction` (`AppController.REACTION_LEAD`). `WhatStep` du montage kills : plus que Mes kills / One taps ; `WhereCard`, `FormatsCard`, `MusicChoiceCard` partagés.
- Vues : `App.kt` (layout, drop de fichiers), `SidePanel.kt` (`ConfigLine, HelpMenu, SourceSection, ProfilePicker, FormatSettings, MomentTargetSettings, OutputDirSettings, PlatformPicker`), `SessionViews.kt` (`JobCard, TimelineCard, SegmentList`),
  `LibraryView.kt` (analyses enregistrées + `WatchCard` + `ForgetDialog`, actions `askForget/confirmForget/cancelForget`, `UiState.forget` ; `LibraryItemRow`),
  `LibraryClips.kt` (`LibraryRows.of` : clips d'une séance en une ligne `LibraryRow.Clips`, `ClipsRow` dépliable ; `LibraryItem.clip`, `UiState.openClipGroups`, actions `openLibraryItems/toggleLibraryItems/toggleClipGroup` ; `StatsView.ClipSessionRow` ; test `LibraryRowsTest`),
  `MomentRetouch.kt` (retouches de la session ouverte : `montageOrder`, `nudge`, `add`, `move` ; actions `nudgeSegment/addSegmentAt/moveSegment`, barre `RetouchBar` de `SessionViews`), `Dialogs.kt` (`ErrorDialog, VerticalPreviewWindow, MontageDialog`), `Theme.kt` (`Palette`, `HighlightsTheme`, `UiFonts` : famille système de Windows (SystemFont) pour zh/ja/ko).
- `Platform.kt` (`DesktopPlatform` : FileDialog/JFileChooser, open/reveal/edit), `Installation.kt`, prefs : `WatchPrefs.kt` (`~/.highlights/watch.json`), `MusicPrefs.kt` (`~/.highlights/music.json` : fromStart par musique, dossier `library` + `useLibrary` ; ajouter un Path à un Set avec `plusElement`, un Path est itérable).
- Premier lancement : `Recorders.kt` (`RecorderKind` OUTPLAYED/OBS/SHADOWPLAY/FTHR/MEDAL, `RecorderDetector.detect` : réglages lus sans écrire, dossier par défaut sinon ; `RecorderEnvironment` (`forThisMachine` : USERPROFILE/APPDATA/registre par `reg query` ; `fake(root)` ← `-Dhighlights.recorders.root`, `:app-ui:run -PrecordersRoot=`), `Ini`, `WindowsRegistry.parse`, `RecordingScan.videos`),
  `FirstRun.kt` (`FirstRunPrefsStore` `~/.highlights/first-run.json`, `SetupUiState` (`step`, `game`, `montageGame`)/`SetupRecorder`/`SetupGame`/`SetupStep` (RECORDER, GAMES, LANGUAGE, FIRST), `FirstMontage.mostPlayed/pick` (jeu le plus joué, reconnu d'abord, ou imposé ; sa dernière soirée, `GAP` 3 h, `MAX` 5), `FirstRunController` : `showIfNew` (appelé par `reloadConfig` : ni dossier surveillé ni analyse), `show/chooseGame/setStep/finish/startFirstMontage`),
  `FirstRunView.kt` (assistant à la place de toute la fenêtre si `UiState.setup` : `StepTrail`, une vue par étape, conseils de l'enregistreur dans l'étape 1 ; FTHR : dossier `Recordings`) ; `AppController.watchFrom`, `firstMontage` (analyse en file bloquante puis `openMontage`) ; menu « ? » `ui.header.setup` ; actions `showSetup/closeSetup/chooseSetupFolder/chooseOtherSetupFolder/setSetupWatch/setSetupStep/chooseSetupGame/startFirstMontage/openRecorderSite/chooseSetupVideo` ; textes `ui.setup.*`. Tests `RecordersTest`, `FirstRunIT`, captures `30_premier_lancement*`.
- Sous-titres téléchargeables : `ModelsView.kt` (`ModelPackUi`, `ModelsPrompt`, `ModelsPrefsStore` `~/.highlights/models.json` (`dontAsk`), `ModelsController` : `refresh` (au chargement de la config et après chaque téléchargement), `download` (dans la file, une fois), `ask` (appelé par `AppController.export` avant `exportNow` : question si un paquet manque), `confirm` (téléchargements puis export derrière dans la file)/`skip`/`cancel` ; `ModelsSection` dans `SettingsView`, `ModelsPromptDialog` dans App.kt) ; `UiState.models/modelsPrompt` ; actions `downloadModels/toggleModelsPack/setModelsDontAsk/confirmModelsPrompt/skipModelsPrompt/cancelModelsPrompt` ; textes `ui.models.*`, `error.models.*`.
- Ouverture et fin : `IntroView.kt` (`IntroUiState`, `IntroPrefsStore` `~/.highlights/intro.json`, `IntroController` délégué par `AppController`,
  `IntroSection` dans `SettingsView` et le parcours des meilleurs moments, `IntroDialog` avec aperçu), actions `setIntroEnabled/openIntro/closeIntro/updateIntro/chooseIntroLogo/chooseIntroImage/setIntroPreview`,
  `UiState.introCards/introCustom/introDialog`, `Platform.chooseImage`.
- Parcours du montage (20/11, remplace `MontageDialog` et la fenêtre de l'éditeur) : `MontageFlow.kt` : `MontageStep` (WHAT, MUSIC, ON_MUSIC, FINISHING, PREVIEW), `MontageFlowController`
  (`loadKills` : kills des parties + vignettes `MontageUiState.flowKills/flowThumbs` ; `loadSong` : `FlowSong` (crêtes, tempo, drop) ; `go/next/back/allAuto/musicChanged` ; l'éditeur s'ouvre en entrant dans l'étape 3,
  un dossier de musiques y choisit d'abord son morceau (fin de `replanMontage`)), `MontageFlowWindow/MontageFlowContent` (fil d'Ariane, barre du bas, `YourMontage` = panneau vivant, étapes `WhatStep/MusicStep/FinishingStep/PreviewStep`,
  étape 3 = `MusicMontageContent(embedded = true)`). État : `MontageUiState.step/reached/gameName/flowKills/flowThumbs/song/planDirty/thumbnailStyle`. `PLAN_KNOBS` (⟳ : matchCut, rounds, skipAbilityKills ; cartes de début et de fin).
  Actions `goMontageStep/nextMontageStep/previousMontageStep/montageAllAuto/montageMusicChanged`, 3b : `removeEditorClip/addEditorShowcase` (`MusicEditorController.removeClip/addShowcase`, `putOnMark` : à `MARK_REACH` 400 ms d'un repère = remplacer/échanger, plus loin = déplacer ou ajouter).
  Retirés de l'application (gardés par les styles et la CLI) : `buildUp`, `fast`, `fastParts`, `whip`, `showcase`, `slowMotion` (champs de `MontageUiState` et de `StyleKnobs`). Outil de la drop sans plan (`MusicDropController.open`, étape 2).
  Textes `ui.flow.*` (vouvoiement, courts). Tests : `UiSnapshotTest.renderFlow` (`06_montage*`, `12_plateforme`, `19_prereglages_montage`), `MusicMontageTest`.
- Plan de montage (données, sans la frise retirée le 20/11) : `MontageTimeline.kt` (`MontagePlanState`, `PlanView.of(PlannedMontage)`, `PlanGroup.mark`, `KillEdit` + `MontageConstraints.edit`, `MontageConstraints.pinAt` (épingle sur un temps, instant du morceau), `PlanView.beatNear/musicAt/pinMarks` → `PinMark`,
  `MontagePlanEntry` (une ligne dans `MontageDialog`), `MontagePlanWindow` (fenêtre à part, ouverte depuis App.kt quand `montage.plan` != null), `MontagePlanContent`) ;
  `MontageUiState.constraints/plan` ; actions `openMontagePlan/closeMontagePlan/replanMontage/editMontageKill(kills, KillEdit)/pinMontageKill(kills, musicSeconds)` (épingle + replanifie ; glisser sur un temps, ou le pont)`/resetMontagePlan`
  (`AppController.montageOptions` : mêmes options pour la frise et le rendu ; toute correction replanifie aussitôt si la frise est ouverte : `replanIfOpen`) ; test `MontageTimelineTest` (captures `build/ui-snapshots/montage_plan*.png`, `montage_plan_pin_{avant,glisser,apres}` ; `MontagePlanContent(previewDrag)` fige un glisser).
- Calage d'un kill à l'image (branche `kill-calage-image`) : `MontageConstraints.anchors` (instant choisi dans la capture) / `beatShifts` (kill ± son temps,
  `MontageEdits.MAX_ANCHOR` 1 s, `MAX_BEAT_SHIFT` 250 ms) → `MontageEdits.apply` (`anchored` : kill remplacé, `KillGroup.retimed` garde l'instant détecté = désignation,
  `detectedOf`), `KillGroup.beatShift` → `MontagePlanner.clipFor` (`anchorTime` = temps + décalage, coupes sur les temps ; `MontageClip.beatShift`, `anchorOutput`),
  `check` (`error.montage.edit.beatShiftMissed`). `KillTraits.source` (détecteur + recalage, posé par `groups`, hors clé d'`InspectionCache`).
  Apprentissage `montage/KillTiming.kt` : `TimingHistory` (`<sortie>/sessions/kill-timing.json`, une correction par kill), `KillTimingLearner` (`sourceOf`, `learn` :
  source par profil `MIN_SOURCE` 8 / `MAX_SOURCE_SPREAD` 40 ms / ±`MAX_SOURCE_OFFSET` 200 ms, morceau `MIN_SONG` 3 / 30 ms / ±120 ms, `MIN_OFFSET` 10 ms ;
  `applyTo` jamais sur un kill calé à la main ; `record`) → `LearnedTiming` ; `MusicAnalysis.killShift` (posé par `planMontage`). `KillFrames.around` (images JPEG
  ±0,5 s, instants `-copyts`+`showinfo`, cache `<workDir>/cache/kill-frames`) ← `HighlightPipeline.killFrames`. Pipeline : `timingHistory`, `recordTaste` enregistre les calages,
  `TasteState.timing`. CLI `--anchor`, `--beat-shift`, `gouts --reset-timing`. UI `KillTimingView.kt` (`KillTimingUi` dans `MontagePlanState.timing`, `KillTimingController`,
  `KillTimingPanel` : focus clavier sur le panneau, image entière 640 dp sans zoom du réticule, `TimingTasteCard` dans `TasteView`) ; clic sur un trait de kill = calage (`PlanKill.source/retimed/byHand`, `PlanClip.beatShift`) ;
  actions `openKillTiming/stepKillFrame/pickKillFrame/shiftKillBeat/applyKillTiming/clearKillTiming/excludeTimedKill/closeKillTiming/resetTiming`. Tests `KillTimingTest`, capture `montage_kill_timing`.
  « Kill ici » à l'écoute : `KillTimingUi.cursor` (prime sur l'image choisie, borné à `allowed` = détection ± `MAX_ANCHOR`), `wave/waveStart/waveLength` ← `HighlightPipeline.killAudio` (`KillAudio`, ±`KILL_AUDIO_HALF` 2 s,
  `MusicPcm.decode(from, length)`, piste `0:a:0` comme le lecteur), lecteur propre au panneau (`KillTimingController.players` → `VideoPlayer`, `UiActions.killTimingPlayer`, `VideoSurface` pendant l'écoute ; suivi par `frame.pts`, arrêt à curseur + `AFTER`),
  `TimeWaveform`/`WaveMark`/`WaveZone` (MusicDropView.kt, communs avec la drop) ; actions `stepKillMs/seekKillTiming/setKillTimingText/playKillTiming/markKillHere` ; test d'écoute réelle dans `VideoPlayerTest`.
- « Montage sur la musique » (mode automatique) : `app-ui/MusicMontageView.kt` : `MusicEditorUi` (`MontageUiState.editor`, partage `MontageUiState.plan` avec la frise ; crêtes du morceau entier `PEAKS`, `beats`, `notes` = frappes ≥ 0,5,
  `sections` `SongSection`, vue `from/to`, lecture, `selected`, `drag: EditorDrag(kind KILL|NEW|DROP, key, at, snap, over)`, `magnet`), `MusicEditorController` (`open` : plan + `musicDropTool` (drop posée appliquée) ;
  `zoom/scroll/center`, `toggle/seek/listenAround` (`DropPlayback`), `snap` (note ou temps à `SNAP` 70 ms, Alt/aimant coupé : tel quel), `drag/drop` → `pushed` (épingle exacte du groupe, épinglé sur le même temps poussé au temps libre à `PUSH_GAP` 2), `remove`, `resetAuto`),
  `MusicMontageWindow/MusicMontageContent` (morceau entier, piste zoomée, vignettes en rangées gloutonnes `MAX_ROWS` 4 puis réduites, liste des non utilisés glissable, barre du kill choisi). Ouvert par `chooseMusic` (hors bibliothèque) et `MontagePlanEntry` ;
  `App.kt` : l'éditeur ou la frise. Actions `openMusicEditor/closeMusicEditor/zoomEditor/scrollEditor/centerEditor/toggleEditorPlayback/seekEditor/listenEditorAround/toggleEditorMagnet/selectEditorKill/dragEditor/dropEditor/removeEditorKill/resetEditorAuto/previewEditedMontage`.
  Deux étapes (`EditorStep`) : KILLS = `MusicEditorUi.layout` (`LaidKill(key, at)`, rempli par `planned(view)` depuis le plan automatique ; `auto`, `groups`), glisser/ajouter/retirer sans plan ni contrainte ni poussée ;
  `placeClips` → `MontageConstraints.layout` (kill → instant du morceau ; CLI `--kill-at`) → pipeline `KillLayout.plan` (montage/KillLayout.kt : temps de chaque kill, coupe sur le temps qui frappe entre deux kills, `LEAD_BEATS`/`TAIL_BEATS`, `clipFor` épinglé exact ; jamais de refus ;
  kills à moins d'un temps : `merged` (même capture, écart réel à `MERGE_TOLERANCE` 150 ms : un seul plan) sinon (et dès que deux kills sont trop proches pour couper sur un temps en gardant `minLead` + `minTail`) coupe entre deux temps : `LEAD_SHARE` 60 % de l'écart avant le second, au plus `minLead` (`MIN_SHOWN` 25 ms après le précédent, `SNAP_TO_BEAT` 5 ms ; avant le 20/11 la coupe tombait sur le kill) ; `clipFor` arrondit l'épingle au temps le plus proche dans son plan ; plan court : jusqu'à la chute + `DEATH_TAIL` 0,15 s pour le précédent, `SHOT_LEAD` 0,05 s avant le tir pour le suivant (`KillTraits.shift` > 0 : tir |shift| avant le kill ; < 0 : chute |shift| après), la chute d'abord via `withCuts` (grille augmentée, `MusicAnalysis.virtualBeats`, ignorés par `PinLearner.record`)) ;
  `MontageEdits.apply` : avec `layout`, seuls les groupes posés restent, épinglés et forcés. CLIPS = plans construits (vue sur le passage), `backToKills`. Hook `AppController.replanMontage` → `musicEditor.planned`.
  Tests `MusicMontageTest` (captures `music_editor_kills*`, `music_editor_clips`), `KillLayoutTest`. Réarrangement des plans à la main : étape suivante.
  Repères d'intention (étape 1 depuis le 20/11, remplace la pose de kills nommés dans l'écran) : `montage/MusicIntents.kt` (`IntentKind` KILL/MULTI/CUT/SLOW/TRANSITION, `IntentMark`, `IntentRange` vitrine, `ExtraMarks`, `MusicIntents(marks, showcase, extras, fixed)` = `MontageConstraints.intents` ;
  `IntentLayout.propose(plan)` (proposition → `PlannedMontage.proposal` → `PlanView.proposal`), `assign` (fixed, puis multi-kills sur MULTI/repères à ≤ `CLUSTER_BEATS` 1, puis meilleurs groupes sur les repères forts, `DROP_BONUS` ; restes = extras), `plan` → `KillLayout.plan(…, KillLayout.Intents(cuts, fillers, slows, transitions, pool))`
  (coupes imposées, vitrine `fillerClip` par `shotBeats` : chaque plan un passage différent, un groupe déjà pris redonne un passage plus tôt ; plage de vitrine qui recouvre des kills coupée autour d'eux par `fillerPieces`, jamais abandonnée, ralenti seulement aux repères, `MontageClip.transitionIn`, `MontagePlan.byIntents` → `MontageRenderBuilder.whips` ; pas d'ouverture vitrine en plus). Pipeline : branche `intents` de `plans()`.
  UI : `MusicEditorUi.intents/proposal/tool (EditorTool)/strengths`, `extraMarks()`, `EditorDragKind.MARK/SHOWCASE_START/SHOWCASE_END`, `MusicEditorController.addMark/setTool/setExtras/putOnMark/markOwners`, `EditorDragKind.SHOWCASE_MOVE` (libellé de la vitrine sous la forme d'onde : toute la plage) ; gestes des poignées liés à leur identité, jamais à la position affichée (`rememberUpdatedState`, `key(m.id)`), test `EditorDragTest` (vrais gestes, `runDesktopComposeUiTest`), `IntentToolbar/IntentsTrack/IntentsBar/IntentPanel` ;
  actions `setEditorTool/addEditorMark/setEditorExtras` ; étape 2 : glisser un kill = `fixed` (+ `forced`), retirer = `excluded`. CLI `--mark`, `--showcase-at`, `--extra-marks`, `--put`. `recordIntents` (pipeline) → `LayoutExample` (+ cuts/slows/transitions/showcase).
  Tests `IntentLayoutTest`, `MusicMontageTest` (captures `music_editor_kills`, `_move`, `_add`, `_over`, `music_editor_clips`).
  Apprentissage du placement (étape 1) : `montage/LayoutTaste.kt` (`KillContext`, `LayoutExample` auto/final/moved/added/removed, `LayoutHistory` `<sortie>/sessions/kill-layout.json`,
  `LayoutTasteLearner.learn` (`MIN_MONTAGES` 3, `MIN_CHOSEN` 8, une de côté par montage, `MIN_AGREEMENT` 0,75) → `LearnedLayout` : `killShift` (après l'écart du morceau, avant `PinLearner`), `accentBonus` (max avec les pins), `perClipFactor` (densité, ×`length.perClip`) dans `planMontage` ; `contexts`) ;
  `HighlightPipeline.recordLayout(planned, auto, final)` (+ `TasteEdit` exclus/forcés → `GroupTasteLearner`), appelé par `MusicEditorController.placeClips` via `AppController.recordLayout` (`lastPlanned` = plan de la proposition) ;
  `TasteState.layout`, carte `LayoutTasteCard` (MusicMontageView.kt, clés `ui.taste.layout.*`), `resetLayoutTaste`, CLI `gouts --reset-layout`. Test `LayoutTasteTest` (démo à goût caché → `montage/build/layout-taste/demo.md`).
- Kill sur un instant du morceau : `MontagePin.At(music)` est EXACT : `MontagePlanner.clipFor` (`pinShift` = instant − temps le plus proche, prioritaire sur `beatShift`/`killShift`), `MontageEdits.check` (`PIN_TOLERANCE` 2 ms),
  `PlanView.pinMarks` à l'instant exact. UI : `MusicDropUi.target/targetAt/pinned` (outil d'écoute du morceau en mode kill), `MusicDropController.openForKill` (curseur = place actuelle du kill), `confirm` → `pinAt`, `clear` → retire l'épingle ;
  bouton `ui.killTiming.onMusic` du panneau de calage, action `openKillOnMusic`. Apprentissage `montage/MusicPins.kt` : `PinHistory` (`<sortie>/sessions/kill-pins.json`, `PinExample` : écart au temps, force du temps et moyenne du plan),
  `PinLearner` (`MIN_PINS` 8 ; écart : |phase| ≤ 0,35 temps, `MAX_SPREAD` 30 ms, 10..120 ms, une de côté meilleure que « sur le temps » → `killShift` des morceaux sans le leur ; accents : part prévue une de côté ≥ 0,75 → `CutSettings.accentBonus` dans `anchorScore`).
  Pipeline `pinHistory`, `recordTaste`, `TasteState.pins` ; CLI `gouts --reset-pins` ; action `resetPins`. Tests `MusicPinsTest` (tableau `montage/build/pin-learning.md`).
- Repères (« Couper ici », sections) : `montage/MontageMarkers.kt` : `ClipCut` (`MontageConstraints.cuts`, `cut/clearCut`), `CaptureRange` + `RangeKind{SKIP,KEEP}` (`MontageConstraints.ranges`, `addRange/removeRange`, `parse`),
  `MontageEdits.apply` (kills dans une section SKIP écartés ; `KillGroup.cut/skips/keeps`, `marked`), `ClipMarkers.fit` (appelé en fin de `MontagePlanner.clipFor` : bornes de la source, partie avant/après le kill
  re-cadencée `SpeedKind.RAMP` dans `MIN_FACTOR` 0,5..`MAX_FACTOR` 2 ; sinon `MontageClip.markerMiss`, refusé par `MontageEdits.check` sur le plan retenu ; `edited` compte `marked`), pas de `jumpCuts` ni de vitrine sur un groupe `marked`.
  Apprentissage : `CutHistory` (`<sortie>/sessions/kill-cuts.json`, `CutPreference`), `ClipLengthLearner` (`MIN_CUTS` 8, `MAX_SPREAD` 300 ms, bornes 0,2..4 s ; `record(plan, profil)`) → `CutSettings.preferredLead/preferredTail` (`@Transient`, posés par `planMontage`)
  → `clipFor.preferred` (`PREFERRED_WEIGHT` 0,2). Pipeline `cutHistory`, `recordTaste`, `TasteState.lengths`. CLI `--cut/--skip/--keep`, `gouts --reset-cuts`. UI : `KillTimingUi.sectionStart/killHereAllowed` (curseur libre, « Kill ici » seulement à ±1 s),
  `KillMarkers`, `MarkerChips` (frise), actions `markKillCut/markSectionStart/markSectionEnd/clearKillCut/removeMontageRange/resetLengths`. Tests `MontageMarkersTest`, `MontageTimelineTest`.
- Drop posée à la main (branche `kill-calage-reglages`) : `montage/MusicDrop.kt` : `MusicDropStore` (`<sortie>/sessions/music-drops.json`, clé `MusicFeelStore.keyOf`, `set(music, null)` oublie, `forget(key)`, `reset` mis de côté),
  `MusicDrops.apply` (temps détecté le plus proche amené sur l'instant, voisins atténués sur `REALIGN_BEATS` 8 ; `boundaryAt` : frontière à moins de `MOVE_BEATS` 16 déplacée, sinon section coupée ; `classify`),
  `MusicAnalysis.dropByHand` (jamais enregistré ; `MusicAnalyzer.fromStart` ne la remplace pas), `MusicPcm` (mono 16 bits 48 kHz en mémoire : `decode`, `peaks`, `indexOf`), `DropTime` (`m:ss.mmm` : `format/parse`).
  Pipeline : `musicDropStore` appliqué au chargement des musiques de `planMontage`, `setMusicDrop`, `musicDropTool` → `MusicDropTool(pcm, detected, byHand)`, `TasteState.drops`.
  CLI `montage --drop-at 1:23.456|auto` (`DropAtChoice`), `gouts --reset-drops`. UI `MusicDropView.kt` : `MusicDropUi` dans `MontagePlanState.drop`, `MusicDropController`, `DropPlayback` (son sur `AudioSink`, position = trames jouées),
  `MusicDropPanel` (marque DROP cliquable, `PlanView.musicPath/dropByHand` ; clavier : Espace, R, ← →, Maj+← →, M, Entrée, Échap), `DropsTasteCard` dans `TasteView` ;
  actions `openMusicDrop/seekMusicDrop/stepMusicDrop/stepMusicDropBeat/setMusicDropText/playMusicDrop/markMusicDropHere/confirmMusicDrop/clearMusicDrop/closeMusicDrop/forgetMusicDrop`. Tests `MusicDropTest`, capture `montage_music_drop`.
  Apprentissage `montage/DropLearning.kt` : `DropExamples` (`<sortie>/sessions/drop-learning.json`, un `DropExample` par morceau : temps détecté, posé, reste en ms, `DropFeatures` de chaque temps ; `reset` mis de côté),
  `DropFeatures.of` (8 mesures par temps : montée, creux avant, attaque, saillance, début de section, intensité, premier temps, règle), `DropLearner.learn` → `LearnedDrop` (écart régulier : `MIN_SONGS` 5, `MIN_AGREEMENT` 0,8,
  `MAX_BEATS` 16, reste ±`MAX_RESIDUAL` 120 ms à `MAX_RESIDUAL_SPREAD` 30 ms ; choix réappris : softmax sur les temps, départ = règle, `leaveOneOut` à `HIT_BEATS` 1, actif à `MIN_MODEL_SONGS` 6 s'il bat la règle),
  `LearnedDrop.dropFor` (modèle puis écart) → `MusicDrops.apply(byHand = false)` → `MusicAnalysis.dropLearned` ; pipeline : drop posée d'abord, sinon apprise (si `learnTaste`), `setMusicDrop` (suspend) enregistre l'exemple,
  `forgetMusicDrop`, `TasteState.learnedDrop`. CLI `gouts --reset-drop-learning`, UI `resetDropLearning`, marque `ui.montagePlan.dropLearned`. Test `DropLearningTest` (biais cachés, tableau `montage/build/drop-learning.md`).
- Montage des soirées : `WatchPrefs.evenings: EveningAuto(enabled=false, delay 60 min, minKills 5, arrived)` ; `WatchState.evenings/eveningDelayText/montaging/montageFraction/lastEvening/eveningProblem` ;
  `AppController.checkEvenings` (appelé par la boucle du dossier surveillé, relit la bibliothèque seulement à `eveningCheckAt`) → `montageEvening` (musique = `MusicPrefs.library`,
  formats/plateforme des réglages) → `Platform.notify` (DesktopPlatform : `TrayIcon.displayMessage`, clic = ouvre la vidéo) ; `EveningView.kt` (`EveningAutoSection`, une ligne dans `WatchCard`) ;
  actions `setEveningMontage/setEveningDelay/setEveningMinKills/setEveningStyle/openLastEvening` (`EveningAuto.style`, `WatchState.eveningStyles`) ; `AppController(clock)`.
- File des traitements : `JobQueue.kt` (`QueuedJob(id, title, blocking, auto, status JobStatus, fraction…, result, error, details)`, `submit/cancel/move/clearFinished/cancelAll`, un à la fois,
  échec sans bloquer la suite ; `submit(auto = false)` se place derrière le dernier manuel en attente (`manualSlot`), devant les automatiques : dossier surveillé, soirées ; libellé `ui.jobs.auto` dans `JobsView.JobTitle`) ; `AppController.enqueue` (bloquant : analyse, réanalyse → `UiState.job` avec `queueId`, l'écran attend ; sinon libre), `describeFailure`,
  `watchJobs`/`queuedEvenings` (dossier surveillé, soirées) ; `UiState.jobs`, `quitConfirm` ; `JobsView.kt` (`JobsCard` bornée : 360 dp et `weight(1f, fill = false)` dans App, attente et finis qui défilent ; `QuitDialog`), le clip 9:16 aussi passe par la file ; actions `cancelQueuedJob/moveQueuedJob/openJobResult/showJobError/clearFinishedJobs/confirmQuit/cancelQuit`,
  `requestQuit()` (Main) ; tests `JobQueueTest`, capture `16_file_des_traitements`.
- Préréglages d'export : `ExportPresetUi.kt` (`choosePreset/presetTrackedFrom/resetToPreset` pour `SettingsState` et `MontageUiState`, `PresetKnob`,
  `ExportPresetPicker` + case miniature ; `ExportBarPresets` dans l'étape 1 de `MomentsFlow`, `MontagePresets` en haut de `MontageDialog`) ; action `updateExportSettings`
  (resélectionne si la durée change), `UiState.presets` (`ConfigStatus.Ready.presets`), `SettingsState/MontageUiState.preset/presetTouched/thumbnail`. Test : `ExportPresetUiTest`.
- Langue : `LanguagePrefs.kt` (`~/.highlights/language.json`, lu dans `main` avant la fenêtre ; `LanguagePicker` en bas du `NavRail`), action
  `setLanguage`, `UiState.language` (la racine de `App` est sous `key(language)` : tout se recompose dans la nouvelle langue).
- Pont de pilotage (dev seulement) `bridge/` : `ControlBridge` (HttpServer 127.0.0.1, port+jeton dans `~/.highlights/control-bridge.json` ; `enabled` = `-Dhighlights.bridge=true`
  posée par `:app-ui:run -Pbridge` ET pas de `jpackage.app-path` ; routes /state /actions /action /wait /windows /screenshot /tree /click /scroll /type /key /logs),
  `BridgeJson` (UiState → JSON par kotlin-reflect, args JSON → paramètres, `update*` = champs à changer via `copy`), `BridgePlatform` (dialogues de fichiers
  répondus par `paths`, open/reveal/browse notés pendant une action pilotée), `BridgeWindows` (capture `SkiaLayer.screenshot`, arbre d'accessibilité AWT de Compose,
  événements AWT `dispatchEvent`, jamais Robot). Branché dans `Main.kt` (`ControlBridge.platform` + `startIfEnabled`), sans toucher aux composables.
  Garde-fou de construction : `createDistributable` vérifie que `Highlights.cfg` ne pose pas `highlights.bridge`. Test : `ControlBridgeTest`.
- Lecteur intégré `player/` : `VideoPlayer` (moteur : deux FFmpeg, images RGBA réduites par `DecodeSize.fit` ≤ 1280×720 + PCM 48 kHz ; file de commandes
  `Open/Play/Pause/Toggle/Seek/Scrub/EndScrub/Stop/Lagging`, glissements fusionnés ; `PlaybackClock` = son maître (retenu jusqu'à la 1re image) puis horloge murale ; image > 1,5 trame en retard sautée ;
  `playbackFps` (≤ 60, divisée par 2 au-delà de `PIXEL_BUDGET` 24 Mpx/s : le goulot est la copie/le dessin côté JVM) ; retard > 1 s → reprise à cadence moitié ;
  `SyncMeter`/`SyncStats` ; `BitmapRing` 8 images Skia recyclées ; `-hwaccel auto` puis repli logiciel), `AudioSink`/`JavaSoundSink` (null = muet),
  `PlayerController` (dans `AppController` : moteur sur `Backend.ffmpeg`, sans lui `platform.open` ; recopie `UiState.player` à 0,5 s près),
  `PlayerWindow.kt` (`VideoPlayerWindow`, `VideoSurface` : image lue en phase de dessin). Actions `videoPlayer` (propriété), `playVideo, scrubSource/scrubSourceEnd`
  (frise : `TimelineCard(playhead)`, relâcher le glissement lance la lecture : `scrubSourceEnd(play)` → `VideoPlayer.endScrub(play)`), `playerToggle/Seek/Scrub/ScrubEnd, closePlayer`. Branché : `VariantsView` « Lire », `ExportResultCard`, `JobsView`, `previewClip`. Test : `VideoPlayerTest`.
- Signaler un problème : `ReportDialog.kt` (`ReportDialog`, `CrashDialog`, `MemoryDialog`), menu « ? » `HelpMenu` en bas du `NavRail` (signaler, dossier des journaux), bouton dans `ErrorDialog`.
  `AppController` : `ReportEnvironment` (logsDir, crashDirs, redactor, version, system, mémoire ; `forThisApp()` passé par `Main`, le défaut des tests ne touche à rien de réel),
  actions `openReport/reportError/reportCrash/dismissCrash/closeReport/saveReport/openIssuePage/revealReport/openLogsFolder` ; `UiState.report` (`ReportUiState`, `ReportItem`), `UiState.crash`.
  `CrashLog.kt` : exception non gérée → `crash-<date>.txt` + `crash-pending` (Main : `record` puis `onUncaughtException`), `hs_err` plus récent que `crash-checked` ; proposé au lancement suivant.
  `Platform.chooseSaveFile` (FileDialog SAVE ; pont : `paths`).
- Mémoire : `withMemory(task, needed)` avant analyse/export/montage/réanalyse (`MEMORY_ANALYSIS` 1 Go, `MEMORY_EXPORT`/`MEMORY_MONTAGE` 1,5 Go disponibles), `UiState.memoryWarning`,
  actions `retryMemoryCheck/startDespiteMemory/dismissMemoryWarning` ; `OutOfMemoryError` attrapée dans `runTask`. `-Dhighlights.availableMemory=<Mo>` simule une machine à court.
  JVM du lanceur : `-Xms64m -XX:MaxRAMPercentage=25 -XX:G1PeriodicGCInterval=30000` (app-ui/build.gradle.kts ; mesures et raisons dans docs/installation.md, « Configuration requise »).
- Tests : `UiStateTest`, `InstallationTest`, `UiSnapshotTest` (rendu composables en fr, `en/`, `long/` = pseudo-langue, puis `<tag>/` pour chaque autre langue livrée), `HardcodedTextTest`
  (texte d'interface en dur, exceptions métier en texte brut), `ProblemReportUiTest` (plantages, rapport par le contrôleur), `AppControllerIT` (parcours complet, FFmpeg requis).

## 5. Configuration (`config/`)
- `app.yaml` → `AppConfig`. Installée : `%APPDATA%\Highlights\config`, sortie `~/Videos/Highlights` (filtre au packaging).
- `profiles/{apex,default,lol,valorant,cs2,wardogs,fortnite}.yaml` → `GameProfile`. Sections : `id, displayName, match{pathContains, priority}, window{size,hop}, audio{mix,game,mic}, detectors[], selection, edit{style, story, grade, vertical{reference, hud[]}, formats…}, montage{…}`.
  YAML strict : une clé inconnue = `ConfigException`. Profils : wardogs (ocr-log + icônes + gate hud-template, pose `aim`), valorant (outplayed-events avec offsets −390 ms, killfeed en secours et `kill-confirm` toujours, `replay` (gate : replay regardé dans le jeu écarté ; partie du 29/11, `verite/valorant/VALORANT 2026-11-29 23-09-00.yaml`), `matchCut.pose: rest`, weapon ammo_icon, `vertical` : recadrage sous le bandeau du haut + bandeau `topbar` replacé, mesuré en 16:9, test `ValorantVerticalTest`), cs2 (killfeed `outline` + `player` : kills/morts/assistances (pseudo appris + récompense du chat) ; `vertical` : bandeau, killfeed, mini-carte et vie/munitions replacés, mesuré en 854x480), lol (audio+voix+rires), fortnite (hud-template « KNOCKED! » → `knock`, puis hud-counter `dependsOn: [knocks]` : `elimination` au compteur, `kill` à la mise à terre que l'élimination achève ; vérité 31/31 et 33/33), apex (ocr-log sur la notification sous le réticule : `kill` = KNOCKED DOWN (mise à terre = kill, choix du joueur), ELIMINATED/SQUAD WIPE en `finish` écartés par `finishes` s'ils achèvent une mise à terre, `maxDrop: 1` notifications empilées ; 9:16 compteur + killfeed en haut à gauche, vie + arme en bas sous la notification ; ni ace ni clutch ; vérité `verite/apex/` avec `lead: 30s` : 47/56 et 35/36), default.
- `export-presets.yaml` : préréglages d'export (tiktok, shorts, complet ; `--preset`, puces). Choix du joueur (20/11) : durée = maximum,
  miniature pour tous, `complet` au format `source` (21:9 reste 21:9).
- `templates/<jeu>/*.png` (modèles HUD), `models/yamnet.onnx` + `yamnet_class_map.csv` ; `models/ggml-*.bin` (whisper) hors dépôt et hors installeur.
- Chemins relatifs dans les profils → résolus par `LoadedConfig.resolve` (dans `gradedEdit`, `killMontage` pour `matchCut.weapon.template`, et `ctx.configDir` pour les détecteurs).

## 6. Recettes « où toucher »
- **Nouveau détecteur** : classe `XxxParams` @Serializable + `SignalDetector` + `SignalDetectorFactory(type="...")` dans un module analysis* ; ligne dans son fichier `META-INF/services/...SignalDetectorFactory` ;
  référencer `type` dans un profil. Lecture d'images : s'abonner à `ctx.frames` dans `prepare()`, jamais lancer son propre FFmpeg vidéo. Ne jamais réencoder.
  Si le calcul d'un détecteur existant change : incrémenter `AnalysisLibrary.ANALYSIS_VERSION`.
- **Nouveau réglage de montage kills (exposé UI+CLI)** : champ dans la data class de `core/model/Montage.kt` (défaut + KDoc + `require`) → usage dans `montage/` →
  `MontageOptions` + bloc `base.copy(...)` de `HighlightPipeline.killMontage` → `MontageUiState` + `AppController.createMontage` + `Dialogs.MontageDialog` (+ `MusicPrefs` si mémorisé par musique) →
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
- Après une nouvelle fonctionnalité : mettre à jour la page de `docs/` concernée (le README reste court : présentation, installation, liens ; n'y ajouter qu'une ligne si la fonction change ce qu'il présente) (et TODO.md si concerné) et **cette carte** si un fichier/symbole/flux change.
