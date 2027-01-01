package dev.highlights.ui

import dev.highlights.pipeline.MadeKind
import dev.highlights.pipeline.MadeVideo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.minutes

class GameWallTest : FunSpec({
    fun game(day: Int, kills: Int, exists: Boolean = true) = LibraryItem(
        sessionFile = Path("s/$day.json"), source = Path("D:/Video/$day.mp4"), profileId = "valorant", analyzedAt = Instant.parse("2026-12-31T00:00:00Z"),
        recordedAt = Instant.parse("2026-12-%02dT20:00:00Z".format(day)), duration = 40.minutes, events = mapOf("kill" to kills), sourceExists = exists,
    )
    fun montage(madeDay: Int, vararg sources: Path) = MadeVideo(
        listOf(Path("v.mp4")), MadeKind.KILLS, Instant.parse("2026-12-%02dT23:00:00Z".format(madeDay)), null, null, "valorant", sources.toList(), emptyList(),
    )

    test("devant : les parties à kills dont la vidéo est là, et les nouvelles ; le reste est rangé à part") {
        val library = listOf(game(5, 12), game(4, 0), game(3, 20, exists = false), game(2, 0), game(1, 7))
        val wall = GameWall.of(library, fresh = setOf(Path("s/2.json")))
        wall.cards.map { it.kills } shouldBe listOf(12, 0, 7)
        wall.aside.flatMap { it.files } shouldBe listOf(Path("s/4.json"), Path("s/3.json"))
    }

    test("aucune partie à kills : toutes celles qui ont leur vidéo") {
        GameWall.of(listOf(game(2, 0), game(1, 0, exists = false)), emptySet()).cards.flatMap { it.files } shouldBe listOf(Path("s/2.json"))
    }

    test("séance de clips : un clip perdu n'en fait plus partie, dépliée elle donne une carte par clip") {
        fun clip(minute: Int, exists: Boolean = true) = LibraryItem(
            Path("D:/Video/c$minute.mp4"), Path("s/c$minute.json"), "valorant", Instant.parse("2026-12-31T00:00:00Z"),
            Instant.parse("2026-12-20T20:%02d:00Z".format(minute)), 1.minutes, mapOf("kill" to 2), exists, clip = true,
        )
        val library = listOf(clip(6), clip(3, exists = false), clip(0))
        val card = GameWall.of(library, emptySet()).cards.single()
        card.files shouldBe listOf(Path("s/c6.json"), Path("s/c0.json"))
        card.kills shouldBe 4
        val open = GameWall.of(library, emptySet(), open = setOf(card.row.key)).cards
        open.map { it.files.single() } shouldBe card.files
        open.map { it.group }.distinct() shouldBe listOf(card.row.key)
    }

    test("choix de départ : les parties du dernier montage kills encore là, et celles jouées depuis") {
        val library = listOf(game(9, 10), game(6, 11), game(5, 12), game(4, 9))
        // Chemin du rapport écrit autrement (casse) : la même capture pour Windows.
        GameWall.start(library, listOf(montage(7, Path("d:/video/5.MP4"), Path("D:/Video/1.mp4")))) shouldBe setOf(Path("s/9.json"), Path("s/5.json"))
        GameWall.start(library, emptyList()) shouldBe setOf(Path("s/9.json"))
        GameWall.start(listOf(game(3, 0)), emptyList()).shouldBeEmpty()
    }

    test("lignes du mur : une case trop large passe à la ligne suivante") {
        packRows(listOf(Cell("a", 1), Cell("b", 1), Cell("c", 2), Cell("d", 1)), 3).map { r -> r.map { it.value } } shouldBe listOf(listOf("a", "b"), listOf("c", "d"))
    }

    test("gros chiffre : où que la langue place le nombre") {
        bigCount("213 kills", androidx.compose.ui.unit.TextUnit.Unspecified).text shouldBe "213 kills"
        bigCount("영상 3개", androidx.compose.ui.unit.TextUnit.Unspecified).text shouldBe "영상 3개"
    }
})
