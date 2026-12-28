package dev.highlights.pipeline

import dev.highlights.core.userMessage
import dev.highlights.core.i18n.Message
import dev.highlights.core.HighlightsException
import dev.highlights.core.analysis.AnalysisContext
import dev.highlights.core.analysis.DetectorRegistry
import dev.highlights.core.analysis.SignalEvent
import dev.highlights.core.analysis.SignalTrack
import dev.highlights.core.model.AudioTracks
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.WindowGrid
import dev.highlights.core.profile.DetectorConfig
import dev.highlights.core.profile.GameProfile
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.video.FrameSampler
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.file.Path

private val log = KotlinLogging.logger {}

/**
 * Détecteurs d'un profil sur une capture : décodage partagé, phases (secours, dépendances), échec toléré.
 */
internal class DetectorRunner(
    private val core: PipelineCore,
    private val detectors: DetectorRegistry,
) {
    private val config = core.config
    private val ffmpeg = core.ffmpeg

    suspend fun runDetectors(
        profile: GameProfile,
        media: MediaInfo,
        grid: WindowGrid,
        workDir: Path,
        progress: ProgressReporter,
        warnings: MutableList<Message>,
    ): List<Pair<DetectorConfig, SignalTrack>> {
        val enabled = profile.detectors.filter { it.enabled }
        if (enabled.isEmpty()) throw HighlightsException(Message("error.profile.noDetector", "id" to profile.id))
        val tracks = AudioTracks.of(media.audio, profile.audio)
        log.info { "Pistes audio : ${tracks.describe()}" }
        val steps = enabled.associate { it.id to progress.child(it.id, 1.0 / enabled.size) }

        // Les détecteurs de secours (fallbackFor) attendent le signal qu'ils remplacent : ils ne tournent que s'il est
        // absent, pour ne pas compter deux fois les mêmes événements ni décoder la vidéo pour rien. Seuls les signaux
        // remplaçables sont lus d'abord (base d'Outplayed : un instant) ; les secours nécessaires tournent ensuite en
        // même temps que tous les autres, décodage vidéo et analyse audio en parallèle, au lieu d'attendre leur fin.
        val (dependents, independent) = enabled.partition { it.dependsOn.isNotEmpty() }
        val (fallbacks, others) = independent.partition { cfg -> cfg.fallbackFor != null && enabled.any { it.id == cfg.fallbackFor } }
        val replaceable = fallbacks.mapNotNull { it.fallbackFor }.toSet()
        val (targets, rest) = others.partition { it.id in replaceable }
        val first = if (targets.isEmpty()) emptyList() else runPhase(targets, media, grid, workDir, steps, tracks, warnings)
        val missing = first.filter { it.second.isMissing }.map { it.first.id }.toSet()
        val (needed, skipped) = fallbacks.partition { it.fallbackFor in missing }
        skipped.forEach { steps.getValue(it.id).complete() }
        needed.forEach { log.info { "${it.fallbackFor} sans signal : ${it.id} prend le relais" } }
        val second = runPhase(rest + needed, media, grid, workDir, steps, tracks, warnings)
        // Les détecteurs qui lisent les événements d'autres détecteurs passent en dernier, avec ces événements.
        val done = (first + second).associateBy { it.first.id }
        val third = if (dependents.isEmpty()) emptyList() else runPhase(dependents, media, grid, workDir, steps, tracks, warnings) { cfg ->
            cfg.dependsOn.mapNotNull { done[it]?.second }.flatMap { it.events }.sortedBy { it.at }
        }
        val results = (first + second + third).associateBy { it.first.id }
        return enabled.mapNotNull { results[it.id] }
    }

    /** Lance [configs] ensemble : une seule passe de décodage vidéo partagée, au plus `parallelism` à la fois. */
    private suspend fun runPhase(
        configs: List<DetectorConfig>,
        media: MediaInfo,
        grid: WindowGrid,
        workDir: Path,
        steps: Map<String, ProgressReporter>,
        tracks: AudioTracks,
        warnings: MutableList<Message>,
        events: (DetectorConfig) -> List<SignalEvent> = { emptyList() },
    ): List<Pair<DetectorConfig, SignalTrack>> {
        val instances = configs.map { it to detectors.create(it.type, it.id, it.detectorParams()) }
        val semaphore = Semaphore(config.app.analysis.parallelism)

        // Chaque détecteur déclare d'abord ses besoins (zones vidéo, cadence) : la capture n'est ensuite décodée
        // qu'une fois pour tous ceux qui lisent des images. Une préparation en échec est relancée dans son détecteur,
        // pour être traitée comme n'importe quelle autre panne (continueOnDetectorError).
        val frames = FrameSampler(ffmpeg, media)
        val contexts = instances.map { (cfg, _) ->
            AnalysisContext(media, grid, ffmpeg, workDir, steps.getValue(cfg.id), config.baseDir, frames, tracks, events(cfg))
        }
        val preparations = instances.mapIndexed { i, (_, detector) -> runCatching { detector.prepare(contexts[i]) } }

        return coroutineScope {
            // Les passes vidéo partagées démarrent tout de suite, hors du sémaphore : le décodage recouvre
            // l'analyse audio au lieu d'attendre son tour.
            launch { frames.runAll() }
            instances.mapIndexed { i, (cfg, detector) ->
                val step = contexts[i].progress
                async {
                    semaphore.withPermit {
                        val track = try {
                            preparations[i].getOrThrow()
                            detector.analyze(contexts[i])
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (!config.app.analysis.continueOnDetectorError) throw e
                            log.error(e) { "Détecteur ${cfg.id} en échec, poursuite sans ce signal" }
                            SignalTrack.missing(cfg.id, grid.count, Message("notice.detector.failed", "detail" to e.userMessage()))
                        }
                        step.complete()
                        track.note?.let { warnings += Message("notice.detector", "id" to cfg.id, "note" to it) }
                        cfg to track
                    }
                }
            }.awaitAll()
        }
    }
}
