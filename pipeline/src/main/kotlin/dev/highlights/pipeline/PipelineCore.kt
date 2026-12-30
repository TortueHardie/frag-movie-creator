package dev.highlights.pipeline

import dev.highlights.pipeline.HighlightPipeline.Companion.SUPPORTED_EXTENSIONS
import dev.highlights.core.i18n.Message
import dev.highlights.core.InputException
import dev.highlights.core.config.LoadedConfig
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.IntroOutroSettings
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.MontageStyle
import dev.highlights.core.model.MontageStyles
import dev.highlights.core.model.PlatformProfile
import dev.highlights.core.model.SelectionTarget
import dev.highlights.core.profile.GameProfile
import dev.highlights.core.profile.ProfileRepository
import dev.highlights.core.session.Session
import dev.highlights.scoring.ScoringEngine
import dev.highlights.scoring.MomentEdits
import dev.highlights.montage.LyricsReader
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.extension
import kotlin.io.path.isReadable
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile

private val log = KotlinLogging.logger {}

/**
 * Ce que toutes les étapes du pipeline partagent : profils, réglages résolus depuis la configuration, plateformes, styles,
 * dossier temporaire de chaque job, sélection des moments.
 */
internal class PipelineCore(
    val config: LoadedConfig,
    val ffmpeg: FfmpegService,
    private val scoring: ScoringEngine,
    @Volatile var profiles: ProfileRepository,
) {
    val thumbnails = Thumbnails(ffmpeg)

    /** Styles de montage kills (`config/montage-styles.yaml`), relus à chaque appel : une modification du fichier compte aussitôt. */
    val montageStyles: MontageStyles get() = config.loadMontageStyles()

    /** Options complétées par leur style ([MontageOptions.style]), s'il y en a un. */
    fun styled(options: MontageOptions): MontageOptions = options.style?.let { options.withStyle(montageStyle(it)) } ?: options

    /** Style [id], ou une erreur qui liste ceux qui existent. */
    fun montageStyle(id: String): MontageStyle = montageStyles.let { all ->
        all.byId(id) ?: throw InputException(Message("error.montageStyle.unknown", "id" to id, "known" to all.styles.joinToString { it.id }))
    }

    fun platform(id: String?): PlatformProfile? = id?.let {
        config.platforms[it] ?: throw InputException(Message("error.platform.unknown", "id" to it, "known" to config.platforms.keys.joinToString()))
    }

    /** `whisper-cli` des sous-titres, cherché à chaque export : un programme déposé en cours de route est pris. */
    private val whisperCli: Path?
        get() = WhisperLocator.locate(config.app.whisper.cli?.let { config.resolve(it) }, config.baseDir)

    /** `llama-completion` qui choisit les répliques sous-titrées, cherché à chaque export comme `whisper-cli`. */
    private val llamaCli: Path?
        get() = LlamaLocator.locate(config.app.llama.cli?.let { config.resolve(it) }, config.baseDir)

    /** Réseau qui sépare les morceaux en pistes ; null tant qu'il n'est pas téléchargé. */
    val songModel: Path?
        get() = ModelPacks.SONGS.downloads.single().takeIf { ModelPacks.installed(it, config.baseDir) }?.let { config.baseDir.resolve(it.target) }

    /** De quoi lire les paroles d'un morceau : le programme et le premier modèle whisper présent parmi ceux du profil ; null sinon. */
    fun lyricsReader(profile: GameProfile): LyricsReader? {
        val captions = profile.edit.story.captions
        val model = (listOfNotNull(captions.model) + captions.fallbackModels + ModelPacks.SUBTITLES.downloads.first().target).map { config.resolve(it) }.firstOrNull { it.exists() }
        return LyricsReader(whisperCli ?: return null, model ?: return null)
    }

    /**
     * Réglages d'édition du profil, table d'étalonnage résolue depuis le dossier de configuration (comme les modèles
     * d'images du HUD) : le rendu ne connaît que des chemins absolus.
     */
    fun gradedEdit(profile: GameProfile): EditSettings {
        val edit = profile.edit
        val story = edit.story
        return edit.copy(
            grade = edit.grade.copy(lut = edit.grade.lut?.let { config.resolve(it).toString() }),
            story = story.copy(
                music = story.music.copy(file = story.music.file?.let { config.resolve(it).toString() }),
                captions = story.captions.copy(
                    // Premier modèle téléchargé ; aucun : le modèle demandé, que l'export signale absent.
                    model = (listOfNotNull(story.captions.model) + story.captions.fallbackModels).map { config.resolve(it) }
                        .let { models -> models.firstOrNull { it.exists() } ?: models.firstOrNull() }?.toString(),
                    vadModel = story.captions.vadModel?.let { config.resolve(it).toString() },
                    vocabulary = config.app.whisper.names + story.captions.vocabulary,
                    cli = whisperCli?.toString(),
                    pick = story.captions.pick.copy(
                        model = story.captions.pick.model?.let { config.resolve(it).toString() },
                        cli = llamaCli?.toString(),
                    ),
                    speakers = story.captions.speakers.copy(model = story.captions.speakers.model?.let { config.resolve(it).toString() }),
                ),
                sfx = story.sfx.copy(
                    whooshFile = story.sfx.whooshFile?.let { config.resolve(it).toString() },
                    impactFile = story.sfx.impactFile?.let { config.resolve(it).toString() },
                    whooshDir = story.sfx.whooshDir?.let { config.resolve(it).toString() },
                    impactDir = story.sfx.impactDir?.let { config.resolve(it).toString() },
                ),
            ),
        )
    }

    suspend fun probe(file: Path): MediaInfo {
        validateInput(file)
        return ffmpeg.probe(file)
    }

    /** Réglages des cartes d'ouverture et de fin d'app.yaml, ou du profil [profileId] s'il en a ; null : aucun. */
    fun introSettings(profileId: String? = null): IntroOutroSettings? =
        profileId?.let { runCatching { profiles.byId(it) }.getOrNull()?.intro } ?: config.app.intro

    /**
     * Recalcule la sélection depuis la timeline de la session, sans réanalyser (instantané).
     * Les segments recouvrant un segment décoché restent décochés ; les moments retouchés ou ajoutés à la main restent
     * tels quels ([MomentEdits.preserveManual]).
     */
    fun reselect(session: Session, threshold: Double?, target: SelectionTarget?, requiredEvent: String? = null): Session {
        val policy = profiles.byId(session.profileId).selection.let { s ->
            s.copy(threshold = threshold ?: s.threshold, target = target ?: s.target, requiredEvent = requiredEvent)
        }
        val fresh = scoring.select(session.timeline, policy, session.media.path)
        return session.copy(highlights = MomentEdits.preserveManual(session.highlights, fresh))
    }

    /**
     * [reselect] sur plusieurs captures à la fois : la cible est partagée entre elles. Seuil, marges et cible viennent
     * du profil de la première session, comme pour l'export.
     */
    fun reselectAll(sessions: List<Session>, threshold: Double?, target: SelectionTarget?, requiredEvent: String? = null): List<Session> {
        if (sessions.size <= 1) return sessions.map { reselect(it, threshold, target, requiredEvent) }
        val policy = profiles.byId(sessions.first().profileId).selection.let { s ->
            s.copy(threshold = threshold ?: s.threshold, target = target ?: s.target, requiredEvent = requiredEvent)
        }
        val fresh = scoring.selectAcross(sessions.map { it.timeline to it.media.path }, policy)
        return sessions.zip(fresh) { session, highlights ->
            session.copy(highlights = MomentEdits.preserveManual(session.highlights, highlights))
        }
    }

    fun validateInput(file: Path) {
        if (!file.isRegularFile()) throw InputException(Message("error.input.notFound", "file" to file))
        if (!file.isReadable()) throw InputException(Message("error.input.unreadable", "file" to file))
        if (file.extension.lowercase() !in SUPPORTED_EXTENSIONS) {
            throw InputException(Message("error.input.unsupported", "name" to file.fileName.toString(), "expected" to SUPPORTED_EXTENSIONS.joinToString()))
        }
    }

    /** Dossier temporaire propre à un job : supprimé en cas de succès, conservé en cas d'échec pour le diagnostic. */
    suspend fun <T> withJobDir(block: suspend (Path) -> T): T {
        val dir = config.workDir.resolve("job-${UUID.randomUUID()}").createDirectories()
        val result = try {
            block(dir)
        } catch (e: Throwable) {
            if (e !is CancellationException) log.info { "Fichiers temporaires conservés pour diagnostic : $dir" }
            throw e
        }
        @OptIn(ExperimentalPathApi::class)
        runCatching { dir.deleteRecursively() }.onFailure { log.warn { "Suppression impossible de $dir : ${it.message}" } }
        return result
    }
}
