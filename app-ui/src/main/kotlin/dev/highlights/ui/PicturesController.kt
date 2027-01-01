package dev.highlights.ui

import dev.highlights.pipeline.HighlightPipeline
import dev.highlights.pipeline.MadeVideo
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/** Clés des images des murs : une série de kills ([SearchState.key]), une partie sans série, une vidéo faite. */
internal object PictureKeys {
    fun game(sessionFile: Path) = "g:$sessionFile"
    /** L'heure du rendu en fait partie : une vidéo effacée puis refaite sous le même nom n'a plus la même image. */
    fun video(video: MadeVideo) = "v:${video.madeAt.toEpochMilli()}:${video.file}"
}

/**
 * Images des murs (parties, moments, vidéos), extraites à la demande et gardées en cache par le pipeline. Deux à la
 * fois : assez pour remplir un écran en quelques secondes, sans voler le processeur à un rendu en cours.
 */
internal class PicturesController(private val app: AppController) {
    private val waiting = ArrayDeque<String>()
    private val asked = mutableSetOf<String>()
    /** Demandées sans résultat (vidéo déplacée, disque débranché) : retentées par [retry]. */
    private val failed = mutableSetOf<String>()
    private var running = 0

    fun want(key: String) {
        synchronized(waiting) {
            // Pas encore de configuration : rien n'est retenu, l'écran redemandera.
            if (app.backend == null || !asked.add(key)) return
            waiting.addLast(key)
            if (running >= WORKERS) return
            running++
        }
        app.scope.launch {
            while (true) {
                val next = synchronized(waiting) { waiting.removeFirstOrNull().also { if (it == null) running-- } } ?: break
                load(next)
            }
        }
    }

    /** Redemande les images manquées : la bibliothèque vient d'être relue, ou une vidéo retrouvée. */
    fun retry() {
        val again = synchronized(waiting) { failed.toList().also { failed.clear(); asked -= it.toSet() } }
        again.forEach(::want)
    }

    private suspend fun load(key: String) {
        val p = app.backend?.pipeline ?: return
        try {
            val picture = withContext(Dispatchers.IO) { p.pictureOf(key, app.state.value) }
            if (picture == null) return synchronized(waiting) { failed += key }
            app._state.update { it.copy(pictures = it.pictures + (key to picture)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn { "Image impossible pour $key : ${e.message}" }
            synchronized(waiting) { failed += key }
        }
    }

    private suspend fun HighlightPipeline.pictureOf(key: String, s: UiState): Path? = when {
        key.startsWith("v:") -> s.madeVideos.firstOrNull { PictureKeys.video(it) == key }
            ?.let { v -> picture(v.file, v.pictureAt.ifEmpty { spread(v.duration ?: 20.seconds) }, VIDEO_WIDTH) }
        key.startsWith("g:") -> s.library.firstOrNull { PictureKeys.game(it.sessionFile) == key && it.sourceExists }?.let { picture(it.source, spread(it.duration), WIDTH) }
        else -> (s.streaks.asSequence() + s.session?.streaks.orEmpty() + s.search?.moments.orEmpty()).firstOrNull { SearchState.key(it) == key }?.let { picture(it, WIDTH) }
    }

    private fun spread(length: Duration) = listOf(0.3, 0.5, 0.7).map { length * it }

    private companion object {
        const val WORKERS = 2
        const val WIDTH = 640
        /** La vidéo choisie se montre en grand. */
        const val VIDEO_WIDTH = 960
    }
}
