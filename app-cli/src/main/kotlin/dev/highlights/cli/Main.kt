package dev.highlights.cli

import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.subcommands

fun main(args: Array<String>) = HighlightsCli()
    .subcommands(ProcessCommand(), AnalyzeCommand(), ExportCommand(), MontageCommand(), ClipCommand(), ReactionsCommand(), MusicCommand(), ScoreCommand(), StatsCommand(), EveningCommand(), RecapCommand(), SearchCommand(), PublishCommand(), VeriteCommand(), ControleCommand(), NewGameCommand(), TasteCommand(), MusicFeelCommand(), ThumbnailCommand(), PreviewCommand(), ProbeCommand(), EncodersCommand(), DoctorCommand())
    .main(args)
