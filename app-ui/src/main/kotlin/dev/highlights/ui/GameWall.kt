package dev.highlights.ui

import dev.highlights.pipeline.FoundMoment
import dev.highlights.pipeline.MadeKind
import dev.highlights.pipeline.MadeVideo
import java.nio.file.Path
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import kotlin.time.Duration

/**
 * Une carte du mur : une partie, ou une séance de clips. [files] : ses sessions, celles dont la vidéo est là s'il y en a
 * (un clip perdu faisait échouer l'ouverture de toute sa séance). [group] : séance dépliée dont cette carte est un clip.
 */
data class GameCard(val row: LibraryRow, val group: Path? = null) {
    val items: List<LibraryItem> = when (row) {
        is LibraryRow.Single -> listOf(row.item)
        is LibraryRow.Clips -> row.items.filter { it.sourceExists }.ifEmpty { row.items }
    }
    val files: List<Path> get() = items.map { it.sessionFile }
    val kills: Int get() = items.sumOf { it.kills }
    val profileId: String get() = items.first().profileId
    val playedAt: Instant get() = items.minOf { it.playedAt }
    val duration: Duration get() = items.fold(Duration.ZERO) { acc, i -> acc + i.duration }
    val playable: Boolean get() = items.any { it.sourceExists }
}

/**
 * Mur des parties : celles dont on peut faire un montage devant ([cards]), le reste rangé à part ([aside]). Mesuré sur la
 * vraie bibliothèque du 31/12 : 104 analyses sur 118 n'avaient aucun kill et 89 plus de vidéo, elles noyaient les 14 utiles.
 */
data class GameWall(val cards: List<GameCard>, val aside: List<GameCard>) {
    companion object {
        /**
         * [fresh] : parties analysées en fond et pas encore ouvertes, toujours devant (une nouvelle partie ne doit pas
         * disparaître). Sans aucune partie à kills (jeu dont on ne lit pas les kills), toutes celles qui ont leur vidéo.
         * [open] : séances de clips dépliées, un clip par carte.
         */
        fun of(library: List<LibraryItem>, fresh: Set<Path>, open: Set<Path> = emptySet()): GameWall {
            val all = LibraryRows.of(library).map { GameCard(it) }
            val playable = all.filter { it.playable }
            val front = playable.filter { c -> c.kills > 0 || c.files.any { it in fresh } }.ifEmpty { playable }
            val cards = front.flatMap { c -> if (c.row is LibraryRow.Clips && c.row.key in open) c.items.map { GameCard(LibraryRow.Single(it), c.row.key) } else listOf(c) }
            return GameWall(cards, all - front.toSet())
        }

        /**
         * Choix au lancement : les parties du dernier montage kills et celles jouées depuis (14 montages sur 15 de
         * l'utilisateur réunissent plusieurs parties, souvent celles du montage d'avant plus les nouvelles). Sans montage
         * encore fait : la dernière partie.
         */
        fun start(library: List<LibraryItem>, videos: List<MadeVideo>): Set<Path> {
            val games = library.filter { it.sourceExists && it.kills > 0 }.sortedByDescending { it.playedAt }
            val last = videos.firstOrNull { it.kind == MadeKind.KILLS && it.sources.isNotEmpty() }
            val again = last?.let { v -> sourcesOf(v, games) + games.filter { it.playedAt > v.madeAt } }.orEmpty()
            return again.ifEmpty { games.take(1) }.map { it.sessionFile }.toSet()
        }

        /** Analyses encore là des captures de [video], une par capture. */
        fun sourcesOf(video: MadeVideo, library: List<LibraryItem>): List<LibraryItem> {
            val wanted = video.sources.map(::identity).toSet()
            return library.filter { it.sourceExists && identity(it.source) in wanted }.distinctBy { identity(it.source) }
        }

        /** Windows ne distingue pas la casse, et le rapport garde le chemin tel qu'il était écrit. */
        private fun identity(path: Path) = path.toAbsolutePath().normalize().toString().lowercase()

        /** Mois de la partie la plus récente, pour le raccourci « Décembre ». */
        fun monthOf(card: GameCard, zone: ZoneId = ZoneId.systemDefault()): YearMonth = YearMonth.from(card.playedAt.atZone(zone))

        /** La plus grosse série de ces analyses : son image représente la partie. */
        fun best(files: List<Path>, streaks: Map<Path, List<FoundMoment>>): FoundMoment? = files.flatMap { streaks[it].orEmpty() }.maxWithOrNull(compareBy({ it.kills.size }, { it.rank }))
    }
}

/** Une case d'une grille à largeur fixe : [span] colonnes. */
internal data class Cell<T>(val value: T, val span: Int)

/** Range [cells] en lignes de [columns] colonnes, dans l'ordre ; une case trop large pour la fin de ligne passe à la suivante. */
internal fun <T> packRows(cells: List<Cell<T>>, columns: Int): List<List<Cell<T>>> {
    val rows = mutableListOf<MutableList<Cell<T>>>()
    var used = columns
    for (cell in cells) {
        val span = cell.span.coerceAtMost(columns)
        if (used + span > columns) {
            rows += mutableListOf<Cell<T>>()
            used = 0
        }
        rows.last() += cell.copy(span = span)
        used += span
    }
    return rows
}
