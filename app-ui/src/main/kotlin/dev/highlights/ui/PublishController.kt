package dev.highlights.ui

import dev.highlights.montage.ThumbnailStyle
import dev.highlights.export.OutputNamer
import dev.highlights.core.i18n.tr
import dev.highlights.pipeline.YouTubePublisher
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.name

private val log = KotlinLogging.logger {}

/** Publication YouTube : textes, miniature, connexion, envoi. */
internal class PublishController(private val app: AppController) {
    private val _state get() = app._state
    private val backend get() = app.backend
    private val platform get() = app.platform
    private val scope get() = app.scope
    private val state get() = app.state

    private fun youtube() = backend?.pipeline?.youtube(platform::browse)

    fun openPublish(video: Path) {
        val yt = youtube() ?: return
        _state.update {
            it.copy(publish = PublishUiState(video, api = yt.apiEnabled, configured = !yt.apiEnabled || yt.configured, connected = yt.connected, thumbnail = OutputNamer.thumbnailOf(video)))
        }
        scope.launch {
            try {
                val suggested = withContext(Dispatchers.IO) { yt.suggest(video) }
                _state.update { s -> s.copy(publish = s.publish?.takeIf { it.video == video }?.withSuggestion(suggested)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(publish = null) }
                app.reportFailure(tr("ui.error.publish"), e)
            }
        }
    }

    fun closePublish() = _state.update { it.copy(publish = null) }

    fun updatePublish(change: (PublishUiState) -> PublishUiState) =
        _state.update { s -> s.copy(publish = s.publish?.let(change)) }

    fun resetPublishText() = updatePublish { p -> p.suggested?.let(p::withSuggestion) ?: p }

    fun publishToYouTube() {
        val publish = state.value.publish ?: return
        if (!publish.canPublish) return
        val yt = youtube() ?: return
        val metadata = publish.metadata()
        _state.update { it.copy(publish = null, lastUpload = null) }
        app.runTask(tr("ui.job.upload", "name" to publish.video.name)) { progress ->
            if (!yt.connected) progress.update(0.0, tr("ui.job.youtubeLogin"))
            val uploaded = yt.upload(publish.video, metadata, progress)
            _state.update { it.copy(lastUpload = uploaded) }
        }
    }

    fun youtubeLogout() {
        val yt = youtube() ?: return
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { yt.logout() } }
                .onFailure { log.warn { "Déconnexion YouTube : ${it.message}" } }
            _state.update { s -> s.copy(publish = s.publish?.copy(connected = false)) }
        }
    }

    fun openYouTubeUpload() {
        val video = state.value.publish?.video ?: return
        platform.browse(YouTubePublisher.UPLOAD_PAGE)
        platform.reveal(video)
    }

    fun copyToClipboard(text: String) = platform.copy(text)

    fun makeThumbnail() {
        val video = state.value.publish?.video ?: return
        val p = backend?.pipeline ?: return
        updatePublish { it.copy(thumbnailBusy = true) }
        scope.launch {
            try {
                val made = withContext(Dispatchers.IO) { p.miniature(video, ThumbnailStyle.DEFAULT) }
                _state.update { s -> s.copy(publish = s.publish?.takeIf { it.video == video }?.copy(thumbnail = made, thumbnailBusy = false)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updatePublish { it.copy(thumbnailBusy = false) }
                app.reportFailure(tr("ui.error.thumbnail"), e)
            }
        }
    }
}
