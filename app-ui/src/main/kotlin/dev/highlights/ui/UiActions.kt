package dev.highlights.ui

import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.OutputFormat
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Ce que les écrans peuvent demander ; [AppController] y répond. */
interface UiActions {
    fun chooseSource()
    /** Ajoute des captures à celles déjà choisies : un seul montage pour toutes. */
    fun addSources()
    fun removeSource(path: Path)
    fun chooseSession()
    fun dropFiles(paths: List<Path>)
    fun reloadConfig()
    fun openProfilesFolder()
    fun editProfile()

    fun setProfile(id: String?)
    fun toggleFormat(format: OutputFormat)
    /** Plateforme visée à l'export (null : les formats cochés). */
    fun setPlatform(id: String?)
    fun setStyle(style: EditStyle)
    fun setMomentMode(mode: MomentMode)
    fun setTargetMode(mode: TargetMode)
    fun setDurationText(text: String)
    fun setTopNText(text: String)
    fun setThreshold(value: Double)
    fun chooseOutputDir()
    fun openOutputDir()

    fun analyze()
    fun export()
    /** Clip « meilleur moment » du moment [key] : une vidéo 9:16 de 15 à 30 s (voir [dev.highlights.pipeline.MomentClips]). */
    fun clipMoment(key: String)
    fun cancelJob()

    fun toggleSegment(id: String)
    fun setAllSegments(enabled: Boolean)
    fun selectSegment(id: String?)
    /** Retouche : déplace le début (ou la fin si [end]) du moment [id] de [delta], dans les bornes du profil. */
    fun nudgeSegment(id: String, end: Boolean, delta: Duration)
    /** Ajoute à la main un moment centré sur [at] dans la capture [entry] (index dans la session ouverte). */
    fun addSegmentAt(entry: Int, at: Duration)
    /** Fait monter ([delta] < 0) ou descendre le moment [id] dans l'ordre du montage. */
    fun moveSegment(id: String, delta: Int)
    fun previewClip(id: String)
    fun previewVertical(id: String)
    fun regenerateVerticalPreview()

    fun openMontage()
    fun closeMontage()
    fun chooseMusic()
    /** Dossier de musiques où le montage choisit la sienne. */
    fun chooseMusicLibrary()
    fun updateMontage(change: (MontageUiState) -> MontageUiState)

    // Cartes d'ouverture et de fin (logo, pseudo, fond).
    fun setIntroEnabled(enabled: Boolean)
    fun openIntro()
    fun closeIntro()
    fun updateIntro(change: (dev.highlights.core.model.IntroOutroSettings) -> dev.highlights.core.model.IntroOutroSettings)
    fun chooseIntroLogo()
    fun chooseIntroImage()
    /** Carte montrée en aperçu : l'ouverture ou la fin ([outro]), dans [format]. */
    fun setIntroPreview(format: OutputFormat, outro: Boolean)
    /** Réglages d'export des highlights (préréglage, miniature…) ; la sélection est recalculée si la durée visée change. */
    fun updateExportSettings(change: (SettingsState) -> SettingsState) {}
    fun createMontage()

    /** File des traitements (voir [JobQueue]) : annuler, avancer/reculer un traitement en attente, ouvrir un résultat. */
    fun cancelQueuedJob(id: Long) {}
    fun moveQueuedJob(id: Long, delta: Int) {}
    fun openJobResult(id: Long) {}
    fun showJobError(id: Long) {}
    fun clearFinishedJobs() {}
    /** Fermeture demandée avec des traitements en file : quitter quand même, ou rester. */
    fun confirmQuit() {}
    fun cancelQuit() {}
    /** Aperçus de quelques variantes du montage au lieu du rendu final (voir [VariantsUiState]). */
    fun previewMontage() {}
    /** Rend en pleine qualité la variante [index] des aperçus, et enregistre ce choix. */
    fun renderVariant(index: Int) {}
    fun closeVariants() {}

    /** Frise du plan de montage ([MontagePlanState]) : l'ouvrir (plan calculé aussitôt), la fermer. */
    /** Recalcule le plan avec les corrections posées, sans réanalyser (inspection des kills en cache). */
    fun replanMontage() {}
    /** Corrige un groupe : [kills], ses désignations « capture@instant » ([dev.highlights.montage.KillRef]). */
    fun editMontageKill(kills: List<String>, edit: KillEdit) {}
    /**
     * Épingle le groupe [kills] sur le temps du morceau le plus proche de [musicSeconds] (instant dans le morceau, en
     * secondes : le pont le passe tel quel) et replanifie aussitôt.
     */
    fun pinMontageKill(kills: List<String>, musicSeconds: Double) {}
    /** Retire toutes les corrections. */
    fun resetMontagePlan() {}
    /**
     * Calage à l'image d'un kill de la frise ([KillTimingUi]) : l'ouvrir ([kill] : sa désignation « capture@instant »),
     * avancer de [delta] images, choisir l'image [index], décaler le kill de [frames] images par rapport à son temps,
     * appliquer (et replanifier), revenir à la détection, écarter le kill, fermer.
     */
    fun openKillTiming(kill: String) {}
    fun stepKillFrame(delta: Int) {}
    fun pickKillFrame(index: Int) {}
    fun shiftKillBeat(frames: Int) {}
    fun applyKillTiming() {}
    fun clearKillTiming() {}
    fun excludeTimedKill() {}
    fun closeKillTiming() {}
    /**
     * « Kill ici » à l'écoute ([KillTimingUi.cursor]) : déplacer le curseur de [millis] ms, le placer à [seconds] de la
     * capture, saisir l'instant, écouter image et son (depuis 1 s avant si [fromBefore] ; rejouer arrête), poser le
     * curseur sur l'image montrée. Le lecteur du panneau : [killTimingPlayer].
     */
    fun stepKillMs(millis: Int) {}
    fun seekKillTiming(seconds: Double) {}
    fun setKillTimingText(text: String) {}
    fun playKillTiming(fromBefore: Boolean) {}
    fun markKillHere() {}
    /**
     * Repères du panneau de calage, au curseur : début ([start]) ou fin du plan du kill, début d'une section, fin d'une
     * section sans kill ou à garder entière ([keep]). Sur la frise : retirer une borne de plan ([kill] : sa désignation)
     * ou une section ([index] dans la liste). Chacun replanifie.
     */
    fun markKillCut(start: Boolean) {}
    fun markSectionStart() {}
    fun markSectionEnd(keep: Boolean) {}
    fun clearKillCut(kill: String, start: Boolean) {}
    fun removeMontageRange(index: Int) {}
    /** Oublie les longueurs de plan apprises des coupes (`kill-cuts.json` mis de côté). */
    fun resetLengths() {}
    /**
     * « Kill sur ce moment de la musique » : l'outil d'écoute du morceau ([MusicDropUi.target]) pour le kill [kill] ;
     * « Poser le kill ici » ([confirmMusicDrop]) l'épingle à l'instant du curseur, exactement.
     */
    fun openKillOnMusic(kill: String) {}
    /** Oublie ce qui a été appris des kills posés sur la musique (`kill-pins.json` mis de côté). */
    fun resetPins() {}
    /**
     * « Sur la musique » ([MusicEditorUi], étape 3 du parcours) : ouvrir, fermer, zoom de [factor] autour de la tête de
     * lecture ; écoute (bascule, arrêt, aller à [seconds], avancer de [count] temps, écouter autour, vitesse) ;
     * [editorPosition] : secondes entendues en ce moment, lues par la frise à chaque image (null sans écoute).
     */
    fun openMusicEditor() {}
    fun closeMusicEditor() {}
    fun zoomEditor(factor: Double) {}
    fun toggleEditorPlayback() {}
    fun stopEditorPlayback() {}
    fun seekEditor(seconds: Double) {}
    fun stepEditorBeats(count: Int) {}
    fun listenEditorAround(seconds: Double) {}
    fun setEditorSpeed(speed: Double) {}
    fun editorPosition(): Double? = null
    /** Sur quoi se calent les repères ([EditorSnap]) ; choisir un repère, une plage ou un kill ([key], null : aucun). */
    fun setEditorSnap(snap: String) {}
    fun selectEditor(key: String?) {}
    /** « Kill ici » (touche K) : ajoute un kill sans en retirer ; un repère [kind] à [seconds] ([free] : Alt, sans calage). */
    fun tapEditorKill() {}
    /** « Coupe ici » (touche C) : pareil pour les coupes. */
    fun tapEditorCut() {}
    fun addEditorMark(kind: String, seconds: Double, free: Boolean) {}
    /** Une plage sans kill de [from] à [to] secondes ; en 3b aussi, entre deux plans. */
    fun addEditorShowcase(from: Double, to: Double, free: Boolean) {}
    /** Lâcher après un glisser ([EditorMove]) ; ralenti d'un kill ou transition d'une coupe ; flèches ; retirer. */
    fun moveEditor(kind: String, key: String?, seconds: Double, free: Boolean) {}
    fun toggleEditorOption(key: String) {}
    fun nudgeEditor(direction: Int) {}
    fun removeEditorMark(key: String) {}
    /** 3b : retirer un plan, son repère avec. */
    fun removeEditorClip(kill: String) {}
    /** Repères « kill » en trop ([dev.highlights.montage.ExtraMarks]) ; tout remettre en auto ; annuler, rétablir. */
    fun setEditorExtras(mode: String) {}
    fun resetEditorAuto() {}
    fun undoEditor() {}
    fun redoEditor() {}
    fun previewEditedMontage() {}
    /** Oublie ce qui a été appris des placements de l'étape 1 (`kill-layout.json` mis de côté). */
    fun resetLayoutTaste() {}
    /** 3a → 3b : les plans se construisent autour des repères ; 3b → 3a : revenir aux repères. */
    fun placeEditorClips() {}
    fun backEditorToKills() {}
    /** Parcours du montage ([MontageStep]) : aller à une étape, suivante, précédente, tout en auto, musique changée. */
    fun goMontageStep(step: String) {}
    fun nextMontageStep() {}
    fun previousMontageStep() {}
    /** Arrête le premier calcul du plan et revient au choix de la musique. */
    fun cancelMontagePlan() {}
    fun montageAllAuto() {}
    fun montageMusicChanged() {}
    val killTimingPlayer: dev.highlights.ui.player.VideoPlayer? get() = null
    /** Oublie les calages appris (`kill-timing.json` mis de côté, comme les goûts). */
    fun resetTiming() {}
    /**
     * Outil de la drop du morceau du plan ([MusicDropUi]) : ouvrir (clic sur « DROP »), placer le curseur à [seconds]
     * du morceau, le déplacer de [millis] ms ou de [beats] temps, saisir l'instant, écouter (depuis 2 s avant si
     * [fromBefore] ; rejouer arrête), poser le curseur à l'instant entendu, « La drop est ici » (retenue pour ce morceau
     * et plan recalculé), revenir à la détection, fermer.
     */
    fun openMusicDrop() {}
    fun seekMusicDrop(seconds: Double) {}
    fun stepMusicDrop(millis: Int) {}
    fun stepMusicDropBeat(beats: Int) {}
    fun setMusicDropText(text: String) {}
    fun playMusicDrop(fromBefore: Boolean) {}
    fun markMusicDropHere() {}
    fun confirmMusicDrop() {}
    fun clearMusicDrop() {}
    fun closeMusicDrop() {}
    /** Oublie la drop posée d'un morceau ([key] : sa clé, vue des goûts). */
    fun forgetMusicDrop(key: String) {}
    /** Oublie ce qui a été appris des drops posées (`drop-learning.json` mis de côté ; les drops posées restent). */
    fun resetDropLearning() {}

    /** Fenêtre de publication d'une vidéo exportée sur YouTube, champs proposés d'après la vidéo. */
    fun openPublish(video: Path)
    fun closePublish()
    fun updatePublish(change: (PublishUiState) -> PublishUiState)
    /** Revient au titre, à la description et aux tags proposés. */
    fun resetPublishText()
    fun publishToYouTube()
    fun youtubeLogout()
    /** Envoi manuel : page d'envoi de YouTube dans le navigateur, vidéo montrée dans l'Explorateur pour l'y glisser. */
    fun openYouTubeUpload()
    fun copyToClipboard(text: String)
    /** Miniature YouTube de la vidéo à publier (habillage par défaut, le vif), écrite à côté d'elle. */
    fun makeThumbnail()
    /** Réponse à la question du rythme rapide sous le résultat d'un montage kills : ressenti de sa musique retenu. */
    fun rateMusicFeel(vote: dev.highlights.montage.FeelVote) {}
    /** Ouvre app.yaml dans l'éditeur (identifiant YouTube, réglages de publication). */
    fun editConfig()
    fun browse(uri: java.net.URI)

    /** Recherche de moments dans les parties analysées, et montage kills des moments cochés. */
    fun showSearch()
    fun closeSearch()
    fun updateSearch(change: (SearchState) -> SearchState)
    fun toggleMoment(key: String)
    fun montageFromSearch()

    /** Statistiques des parties analysées, par soirée. */
    fun showStats()

    // Écran de premier lancement (FirstRunView) : défauts vides pour les faux contrôleurs des tests.
    fun showSetup() {}
    fun closeSetup() {}
    fun chooseSetupFolder(folder: Path) {}
    fun chooseOtherSetupFolder() {}
    fun setSetupWatch(watch: Boolean) {}
    fun setSetupStep(step: SetupStep) {}
    fun chooseSetupGame(profileId: String) {}
    fun startFirstMontage() {}
    fun openRecorderSite(kind: RecorderKind) {}
    fun chooseSetupVideo() {}

    // Assistant « nouveau jeu » (NewGameView) : défauts vides pour les faux contrôleurs des tests.
    fun showNewGame() {}
    fun closeNewGame() {}
    fun chooseNewGameVideo() {}
    fun updateNewGame(game: String? = null, time: String? = null) {}
    fun showNewGameFrame() {}
    fun setNewGameBox(x: Double, y: Double, width: Double, height: Double) {}
    fun addNewGameMark() {}
    fun removeNewGameMark(index: Int) {}
    fun scanNewGame() {}
    fun toggleNewGameVerdict(method: String, index: Int) {}
    fun createNewGameProfile() {}
    fun closeStats()
    /** Écran des goûts appris (TasteView) : ouvrir, fermer, oublier (après confirmation). */
    fun showTaste() {}
    fun closeTaste() {}
    fun askResetTaste() {}
    fun cancelResetTaste() {}
    fun confirmResetTaste() {}
    /** Oublie le rythme dit pour un morceau ([key] : sa clé, voir [dev.highlights.montage.FeelEntry]). */
    fun forgetMusicFeel(key: String) {}
    /** Écran « Vidéos » : l'ouvrir, montrer une vidéo en grand, refaire une vidéo (mêmes parties, même morceau). */
    fun showVideos() {}
    fun selectVideo(file: Path) {}
    fun redoVideo(file: Path) {}
    /** Image d'un mur à extraire ([PictureKeys], [SearchState.key]) ; elle arrive dans [UiState.pictures]. */
    fun wantPicture(key: String) {}
    /** Parties de la prochaine vidéo : remplace le choix par ces fichiers de session. */
    fun chooseLibraryItems(sessionFiles: List<Path>) {}
    /** Ouvre les parties choisies et le parcours [kind] : « KILLS », « REACTIONS » ou « MOMENTS ». */
    fun makeFromSelection(kind: String) {}
    /** Captures rangées à part : les montrer ou les cacher ; oublier celles dont la vidéo n'existe plus. */
    fun toggleAside() {}
    fun askTidy() {}
    fun cancelTidy() {}
    fun confirmTidy() {}
    fun setStatsGame(game: String)
    /** Réanalyse les parties analysées avec d'anciens réglages de détection, puis rouvre les statistiques. */
    fun refreshOutdated()
    /** Récap d'une soirée ([date] AAAA-MM-JJ, jeu [profileId]) : intercalaire par partie, moments, bilan ; dans la file. */
    fun recapEvening(date: String, profileId: String) {}

    /** Ferme l'analyse ouverte (elle reste enregistrée) et revient à la liste des analyses. */
    fun showLibrary()
    /** Menu de gauche : « Parties » (ferme stats, recherche, goûts, réglages ; sinon revient à la liste), « Réglages ». */
    fun showGames() {}
    fun showSettings() {}
    /** Montage des réactions au micro, son propre parcours ([ReactionStep]) ; cocher une réaction, toutes (« all », « none », « strongest ») ; l'écouter. */
    fun openReactionMontage() {}
    fun toggleReaction(key: String) {}
    fun chooseReactions(mode: String) {}
    fun playReaction(key: String) {}
    /** Parcours « Meilleurs moments » ([MomentsStep]). */
    fun openMoments() {}
    fun closeMoments() {}
    fun goMomentsStep(step: String) {}
    fun openLibraryItem(sessionFile: Path)
    fun toggleLibraryItem(sessionFile: Path)
    fun openLibrarySelection()
    /** Ouvre ensemble les analyses [sessionFiles] (une séance de clips : un seul montage). */
    fun openLibraryItems(sessionFiles: List<Path>) {}
    /** Coche toutes les analyses [sessionFiles], ou les décoche si elles l'étaient toutes. */
    fun toggleLibraryItems(sessionFiles: List<Path>) {}
    /** Déplie ou replie la séance de clips [key] (fichier de session de son premier clip). */
    fun toggleClipGroup(key: Path) {}
    /** Oublier une analyse : demande d'abord confirmation (la vidéo n'est jamais touchée). */
    /** Demande où est passée une capture introuvable de ces analyses, et les y rattache (voir [RelocationController]). */
    fun findCapture(sessionFiles: List<Path>) {}
    fun closeRelocation() {}
    fun askForget(sessionFile: Path)
    fun confirmForget()
    fun cancelForget()
    fun chooseWatchFolder()
    fun stopWatching()
    /** Montage automatique de chaque soirée finie (voir [EveningAuto]). */
    fun setEveningMontage(enabled: Boolean) {}
    /** Délai sans nouvelle partie après lequel la soirée est finie (« 1 h », « 45 min »). */
    fun setEveningDelay(text: String) {}
    fun setEveningMinKills(count: Int) {}
    /** Style du montage de soirée : un identifiant, `none`, ou null (celui par défaut du fichier de styles). */
    fun setEveningStyle(id: String?) {}
    /** Ouvre la vidéo du dernier montage de soirée. */
    fun openLastEvening() {}

    fun open(path: Path)
    fun reveal(path: Path)
    fun dismissError()
    fun dismissImagePreview()

    /** Webcam en incrustation ([WebcamSection]). */
    fun setWebcamMode(mode: WebcamMode) {}
    fun chooseWebcamFile() {}
    fun setWebcamOffset(text: String) {}
    fun previewWebcam() {}
    fun dismissWebcamPreview() {}

    /** Paquets de sous-titres ([SettingsView], [ModelsPromptDialog]). */
    fun downloadModels(id: dev.highlights.pipeline.ModelPackId) {}
    fun toggleModelsPack(id: dev.highlights.pipeline.ModelPackId) {}
    fun setModelsDontAsk(value: Boolean) {}
    /** Télécharge les paquets cochés, puis exporte. */
    fun confirmModelsPrompt() {}
    /** Exporte sans télécharger. */
    fun skipModelsPrompt() {}
    /** Ferme la question sans exporter. */
    fun cancelModelsPrompt() {}

    /** Télécharge la nouvelle version, ferme l'application et l'installe par-dessus. */
    fun installUpdate()
    fun dismissUpdate()

    /** Langue de l'interface ([tag] d'un fichier de traduction, null = celle de Windows), retenue d'un lancement à l'autre. */
    fun setLanguage(tag: String?)

    /** Couleurs de l'interface ([AppTheme.id]), retenues d'un lancement à l'autre. */
    fun setTheme(id: String) {}

    // Signaler un problème : ZIP de diagnostic enregistré par l'utilisateur, puis ticket GitHub prérempli.
    fun openReport()
    /** Depuis la boîte d'erreur : l'erreur affichée entre dans le rapport et le titre du ticket. */
    fun reportError()
    /** Depuis la proposition qui suit un plantage. */
    fun reportCrash()
    fun dismissCrash()
    fun closeReport()
    fun saveReport()
    fun openIssuePage()
    fun revealReport()
    /** Dossier des journaux dans l'Explorateur (menu d'aide). */
    fun openLogsFolder()

    // Mémoire insuffisante pour le traitement demandé.
    fun retryMemoryCheck()
    fun startDespiteMemory()
    fun dismissMemoryWarning()

    // Lecteur intégré (dev.highlights.ui.player) : lit une vidéo dans l'application ; sans FFmpeg, le lecteur du système.
    /** Moteur du lecteur, dont la fenêtre lit les images ; null tant qu'aucune vidéo n'a été ouverte. */
    val videoPlayer: dev.highlights.ui.player.VideoPlayer? get() = null
    fun playVideo(path: Path) {}
    /** Glissement sur la frise de la capture [entry] : son image à [at], lecteur en pause. */
    fun scrubSource(entry: Int, at: Duration) {}
    /** Fin d'un glissement sur la frise : [play] lance la lecture à l'endroit relâché (faux : glissement annulé). */
    fun scrubSourceEnd(play: Boolean = true) {}
    fun playerToggle() {}
    fun playerSeek(at: Duration) {}
    fun playerScrub(at: Duration) {}
    fun playerScrubEnd() {}
    fun closePlayer() {}
}
