package dev.highlights.cli

import com.github.ajalt.clikt.core.BadParameterValue
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.multiple
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.path
import dev.highlights.core.progress.ProgressTracker
import dev.highlights.core.serialization.Durations
import dev.highlights.core.serialization.toTimecode
import dev.highlights.core.session.SessionStore
import dev.highlights.montage.ThumbnailStyle
import dev.highlights.pipeline.Pipelines
import dev.highlights.pipeline.ReactionCut
import dev.highlights.pipeline.ReactionVideoOptions

/**
 * `app reactions SESSION… [--full] [--music FICHIER] [--plan]` : vidéo des réactions (voir [ReactionVideoOptions]) :
 * best-of des réactions au micro, ou partie entière sans ses temps morts ; sous-titres, aucun effet, musique facultative.
 */
class ReactionsCommand : PipelineCommand("reactions") {
    private val sessionFiles by argument("SESSION", help = "Fichiers .session.json analysés").path(mustExist = true, canBeDir = false).multiple(required = true)
    private val full by option("--full", help = "La partie entière, temps morts coupés (défaut : best-of des réactions)").flag()
    private val music by option("--music", help = "Musique de fond (facultative : sans elle, le son de la partie seul)").path(mustExist = true, canBeDir = false)
    private val noSpacing by option("--no-reaction-spacing", help = "Garder des réactions rapprochées (aucun écart minimal)").flag()
    private val max by option("--max", help = "Durée maximale du best-of (ex. 90s, 3m) : les réactions les moins fortes sortent")
    private val formats by formatsOption()
    private val platform by option("--platform", help = "Plateforme visée : tiktok, shorts, reels, youtube")
    private val out by option("-o", "--out").path(canBeFile = false)
    private val thumbnail by option("--thumbnail", help = "Écrit aussi une miniature à côté de la vidéo").flag()
    private val thumbnailStyle by thumbnailStyleOption()
    private val planOnly by option("--plan", help = "Affiche la durée et les moments prévus, sans rendre").flag()

    override fun help(context: Context) =
        "Vidéo des réactions : best-of de tes réactions au micro, ou la partie entière sans ses temps morts ; sous-titres, aucun effet à l'écran, musique facultative."

    override fun run() {
        val progress = ConsoleProgress()
        val pipeline = Pipelines.create(env.config)
        val sessions = sessionFiles.map(SessionStore::load)
        if (planOnly) {
            val plan = execute {
                try {
                    pipeline.planReactionVideo(sessions, reactionOptions(), ProgressTracker(listener = progress).root)
                } finally {
                    progress.finish()
                }
            }
            echo("${plan.moments} moment(s), ${plan.shots} plan(s), ${plan.duration.toTimecode()} (temps morts retirés : ${plan.removed.toTimecode()})")
            return
        }
        val result = execute {
            try {
                pipeline.reactionVideo(sessions, reactionOptions(), ProgressTracker(listener = progress).root)
            } finally {
                progress.finish()
            }
        }
        printExport(result)
    }

    /** Options lues sur la ligne de commande, sans rien lancer (testées seules). */
    internal fun reactionOptions() = ReactionVideoOptions(
        cut = if (full) ReactionCut.FULL else ReactionCut.BEST_OF,
        spacing = !noSpacing,
        music = music,
        formats = formats,
        platform = platform,
        maxDuration = max?.let { Durations.parseOrNull(it) ?: throw BadParameterValue("durée invalide '$it'") },
        outputDir = out,
        thumbnail = thumbnailStyle ?: ThumbnailStyle.DEFAULT.takeIf { thumbnail },
    )
}
