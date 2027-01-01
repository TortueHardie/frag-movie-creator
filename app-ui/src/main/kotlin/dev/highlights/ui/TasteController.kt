package dev.highlights.ui

import dev.highlights.core.i18n.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Vue « Goûts appris » : ce que l'application a retenu, et chaque oubli. */
internal class TasteController(private val app: AppController) {
    private val _state get() = app._state
    private val backend get() = app.backend
    private val scope get() = app.scope
    private val state get() = app.state

    // ---------------------------------------------------------------- oublis

    fun resetLengths() {
        val p = backend?.pipeline ?: return
        scope.launch {
            val aside = withContext(Dispatchers.IO) { p.cutHistory.reset() }
            loadTaste(resetDone = aside?.fileName?.toString())
        }
    }
    fun resetLayoutTaste() {
        val p = backend?.pipeline ?: return
        scope.launch {
            val aside = withContext(Dispatchers.IO) { p.layoutHistory.reset() }
            loadTaste(resetDone = aside?.fileName?.toString())
        }
    }
    fun resetPins() {
        val p = backend?.pipeline ?: return
        scope.launch {
            val aside = withContext(Dispatchers.IO) { p.pinHistory.reset() }
            loadTaste(resetDone = aside?.fileName?.toString())
        }
    }
    fun resetDropLearning() {
        val p = backend?.pipeline ?: return
        scope.launch {
            val aside = withContext(Dispatchers.IO) { p.dropExamples.reset() }
            loadTaste(resetDone = aside?.fileName?.toString())
        }
    }
    fun forgetMusicFeel(key: String) {
        val p = backend?.pipeline ?: return
        scope.launch {
            withContext(Dispatchers.IO) { p.musicFeelStore.forget(key) }
            loadTaste()
        }
    }
    fun forgetMusicDrop(key: String) {
        val p = backend?.pipeline ?: return
        scope.launch {
            withContext(Dispatchers.IO) { p.forgetMusicDrop(key) }
            loadTaste()
        }
    }

    // ---------------------------------------------------------------- goûts appris

    fun showTaste() {
        _state.update { it.withoutScreens().copy(taste = TasteUiState()) }
        loadTaste()
        // Morceaux les plus montés : comptés dans les vidéos faites.
        app.libraryViews.refreshVideos()
    }

    private fun loadTaste(resetDone: String? = null) {
        val p = backend?.pipeline ?: return
        scope.launch {
            try {
                val taste = withContext(Dispatchers.IO) { p.taste() }
                _state.update { s -> s.copy(taste = s.taste?.copy(state = taste, confirmReset = false, resetDone = resetDone)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(taste = null) }
                app.reportFailure(tr("ui.taste.title"), e)
            }
        }
    }

    fun closeTaste() = _state.update { it.copy(taste = null) }

    fun askResetTaste() = _state.update { s -> s.copy(taste = s.taste?.copy(confirmReset = true, resetDone = null)) }

    fun cancelResetTaste() = _state.update { s -> s.copy(taste = s.taste?.copy(confirmReset = false)) }

    /** Comme `app gouts --reset` : l'historique est mis de côté, pas effacé. */
    fun confirmResetTaste() {
        val p = backend?.pipeline ?: return
        scope.launch {
            val aside = withContext(Dispatchers.IO) { p.tasteHistory.reset() }
            loadTaste(resetDone = aside?.fileName?.toString())
        }
    }

    fun resetTiming() {
        val p = backend?.pipeline ?: return
        scope.launch {
            val aside = withContext(Dispatchers.IO) { p.timingHistory.reset() }
            loadTaste(resetDone = aside?.fileName?.toString())
        }
    }
}
