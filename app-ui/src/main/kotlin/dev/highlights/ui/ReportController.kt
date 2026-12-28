package dev.highlights.ui

import io.github.oshai.kotlinlogging.KotlinLogging
import dev.highlights.ui.AppController.Companion.REPORT_STAMP
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.pipeline.ProblemReport
import dev.highlights.pipeline.SystemInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.name

private val log = KotlinLogging.logger {}

/**
 * Ce dont le rapport de problème a besoin, remplaçable en test : [crashLog] null = pas de proposition après plantage
 * (tests : le vrai dossier des journaux n'est pas lu), [memory] = mémoire disponible (null : pas de contrôle).
 */
class ReportEnvironment(
    val logsDir: Path = CrashLog.DEFAULT_DIR,
    val crashDirs: () -> List<Path> = { emptyList() },
    val redactor: dev.highlights.pipeline.Redactor = dev.highlights.pipeline.Redactor.forThisMachine(),
    val version: String = System.getProperty("jpackage.app-version") ?: "dev",
    val system: () -> List<String> = { emptyList() },
    val windows: () -> String = { System.getProperty("os.name") },
    val totalMemory: () -> Long = { 0 },
    val memory: () -> Long? = { null },
    val crashLog: CrashLog? = null,
    /** Dossier proposé pour enregistrer le ZIP. */
    val saveDir: () -> Path? = { null },
) {
    companion object {
        /** L'application installée (ou lancée en développement) : vrais journaux, vraie machine. */
        fun forThisApp(): ReportEnvironment {
            // Dossier de l'exécutable installé : la JVM y écrit ses hs_err quand elle est lancée depuis le raccourci.
            val appDir = System.getProperty("jpackage.app-path")?.let { Path.of(it).parent }
            val crashDirs = { dev.highlights.pipeline.ProblemReport.defaultCrashDirs(appDir) + CrashLog.DEFAULT_DIR }
            val version = System.getProperty("jpackage.app-version") ?: "dev"
            return ReportEnvironment(
                crashDirs = crashDirs,
                version = version,
                system = { dev.highlights.pipeline.SystemInfo.describe(version, I18n.locale.toLanguageTag()) },
                windows = dev.highlights.pipeline.SystemInfo::windowsVersion,
                totalMemory = dev.highlights.pipeline.SystemInfo::totalMemory,
                // -Dhighlights.availableMemory=<Mo> simule une machine à court de mémoire (vérifier le message).
                memory = {
                    System.getProperty("highlights.availableMemory")?.toLongOrNull()?.let { it shl 20 }
                        ?: dev.highlights.pipeline.SystemInfo.availableMemory()
                },
                crashLog = CrashLog(CrashLog.DEFAULT_DIR, crashDirs),
                // Le Bureau (FileSystemView suit sa redirection vers OneDrive), sinon le dossier personnel.
                saveDir = { runCatching { javax.swing.filechooser.FileSystemView.getFileSystemView().homeDirectory.toPath() }.getOrNull() },
            )
        }
    }
}

/** Signaler un problème : contenu du rapport, enregistrement, plantage au lancement précédent. */
internal class ReportController(private val app: AppController) {
    private val _state get() = app._state
    private val backend get() = app.backend
    private val platform get() = app.platform
    private val reportEnv get() = app.reportEnv
    private val scope get() = app.scope
    private val state get() = app.state

    /** Fichiers du rapport en préparation, déjà expurgés ; écrits tels quels par [saveReport]. */
    @Volatile
    private var reportEntries: List<ProblemReport.Entry> = emptyList()
    private var reportJob: Job? = null
    @Volatile
    private var reportWindows: String = ""

    fun openReport() = startReport(context = null, error = null)

    fun reportError() {
        val error = state.value.error ?: return
        _state.update { it.copy(error = null) }
        startReport(context = error.title, error = error)
    }

    fun reportCrash() {
        val crash = state.value.crash ?: return
        reportEnv.crashLog?.acknowledge()
        _state.update { it.copy(crash = null) }
        startReport(context = crash.summary.substringBefore('\n').take(120), error = null)
    }

    fun dismissCrash() {
        reportEnv.crashLog?.acknowledge()
        _state.update { it.copy(crash = null) }
    }

    /**
     * Exception non gérée ailleurs que dans un traitement (Main) : déjà notée par [CrashLog.record], elle est proposée
     * au signalement tout de suite si l'interface tient encore.
     */
    fun onUncaughtException() {
        val crash = runCatching { reportEnv.crashLog?.pending() }.getOrNull() ?: return
        _state.update { if (it.report == null) it.copy(crash = crash) else it }
    }

    /** Rassemble le contenu en fond (diagnostic FFmpeg : quelques secondes), puis montre le résumé. */
    private fun startReport(context: String?, error: ErrorInfo?) {
        if (state.value.report != null) return
        _state.update { it.copy(report = ReportUiState(context = context?.let(reportEnv.redactor::redact))) }
        val s = state.value
        reportJob = scope.launch {
            try {
                val entries = withContext(Dispatchers.IO) { collectReport(s, error) }
                reportEntries = entries
                val items = entries.groupBy { it.part }.map { (part, list) -> ReportItem(part, list.map { it.name.substringAfterLast('/') }, list.sumOf { it.size }) }
                    .sortedBy { it.part.ordinal }
                _state.update { st -> st.copy(report = st.report?.copy(loading = false, items = items)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error(e) { "Préparation du rapport de problème impossible" }
                _state.update { st -> st.copy(report = st.report?.copy(loading = false, failed = e.localizedMessage ?: e.toString())) }
            }
        }
    }

    private suspend fun collectReport(s: UiState, error: ErrorInfo?): List<ProblemReport.Entry> {
        reportWindows = runCatching { reportEnv.windows() }.getOrDefault("")
        val p = backend?.pipeline
        val config = s.config
        val system = runCatching { reportEnv.system() }.getOrElse { listOf(it.toString()) } + SystemInfo.appState(
            configFile = (config as? ConfigStatus.Ready)?.configFile,
            configProblem = (config as? ConfigStatus.Failed)?.message,
            profiles = (config as? ConfigStatus.Ready)?.profiles.orEmpty().map { "${it.id} (${it.displayName})" },
            currentProfile = app.currentProfileId(),
            sources = s.sources.size,
            sessions = s.session?.entries?.size ?: 0,
            job = s.job?.let { "${it.title} (${I18n.percent(it.fraction)})" },
        )
        val diagnostics = SystemInfo.diagnostics(p)
        val texts = buildList {
            add(Triple("system.txt", ProblemReport.Part.SYSTEM, system.joinToString("\n")))
            add(Triple("diagnostics.txt", ProblemReport.Part.DIAGNOSTICS, diagnostics))
            error?.let { add(Triple("shown-error.txt", ProblemReport.Part.ERROR, (listOf(it.title, it.message) + it.details).joinToString("\n"))) }
        }
        return ProblemReport(reportEnv.redactor).collect(
            ProblemReport.Sources(
                texts = texts,
                logsDir = reportEnv.logsDir,
                crashDirs = reportEnv.crashDirs(),
                sessions = s.session?.entries?.map { it.file }.orEmpty(),
                reports = listOfNotNull(s.lastExport?.report),
            ),
        )
    }

    fun closeReport() {
        reportJob?.cancel()
        reportEntries = emptyList()
        _state.update { it.copy(report = null) }
    }

    /**
     * Enregistre le ZIP où l'utilisateur le veut (Bureau proposé), puis ouvre le ticket prérempli dans le navigateur.
     * L'archive est déjà prête en mémoire : l'écrire est immédiat, d'où l'écriture directe (le navigateur s'ouvre
     * dans la même action, juste après).
     */
    fun saveReport() {
        val report = state.value.report?.takeIf { !it.loading && it.failed == null } ?: return
        val name = "highlights-report-${REPORT_STAMP.format(java.time.LocalDateTime.now())}.zip"
        val chosen = platform.chooseSaveFile(report.saved?.parent ?: reportEnv.saveDir(), name, tr("ui.report.saveTitle")) ?: return
        val target = if (chosen.name.lowercase().endsWith(".zip")) chosen else chosen.resolveSibling("${chosen.name}.zip")
        try {
            ProblemReport(reportEnv.redactor).write(reportEntries, target)
        } catch (e: Exception) {
            log.error(e) { "Rapport de problème non enregistré" }
            return _state.update { it.copy(report = it.report?.copy(failed = e.localizedMessage ?: e.toString())) }
        }
        val url = issueUrl(report.context, target.name)
        _state.update { it.copy(report = it.report?.copy(saved = target, issueUrl = url)) }
        platform.browse(java.net.URI(url))
    }

    private fun issueUrl(context: String?, zipName: String): String {
        val total = reportEnv.totalMemory()
        val facts = listOfNotNull(
            "Highlights ${reportEnv.version}",
            reportWindows.ifEmpty { null },
            total.takeIf { it > 0 }?.let { tr("ui.report.issue.ram", "value" to I18n.decimal(it / (1L shl 30).toDouble(), 0)) },
            I18n.locale.toLanguageTag(),
        ).joinToString(" · ")
        val title = context?.let { tr("ui.report.issue.title", "summary" to it) } ?: tr("ui.report.issue.titleDefault")
        val body = listOf(
            facts, "",
            "### ${tr("ui.report.issue.happened")}", tr("ui.report.issue.happenedHint"), "", "",
            "### ${tr("ui.report.issue.expected")}", "", "",
            "### ${tr("ui.report.issue.steps")}", "1. ", "",
            "---", tr("ui.report.issue.attach", "file" to zipName),
        ).joinToString("\n")
        return ProblemReport.issueUrl(reportEnv.redactor.redact(title), reportEnv.redactor.redact(body))
    }

    fun openIssuePage() {
        state.value.report?.issueUrl?.let { platform.browse(java.net.URI(it)) }
    }

    fun revealReport() {
        state.value.report?.saved?.let(platform::reveal)
    }

    fun openLogsFolder() {
        reportEnv.logsDir.takeIf { it.exists() }?.let(platform::reveal)
    }
}
