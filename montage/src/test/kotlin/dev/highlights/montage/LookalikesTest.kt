package dev.highlights.montage

import dev.highlights.core.model.MediaInfo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class LookalikesTest : FunSpec({
    val media = MediaInfo(Path("partie.mp4"), 1, 30.minutes)
    fun g(at: Int) = KillGroup(media, listOf(at.seconds), 0.5, emptyList(), emptyList())
    val laid = listOf(g(100), g(110), g(400), g(800)).mapIndexed { i, x -> x to (i * 2).seconds }

    test("deux kills du même moment côte à côte sont éloignés, les instants ne bougent pas") {
        val spread = Lookalikes.spread(laid, 45.seconds) { true }
        spread.zipWithNext().none { (a, b) -> Lookalikes.alike(a.first, b.first, 45.seconds) } shouldBe true
        spread.map { it.second } shouldBe laid.map { it.second }
        spread.map { it.first }.toSet() shouldBe laid.map { it.first }.toSet()
    }

    test("kills mis à la main : rien ne bouge") {
        Lookalikes.spread(laid, 45.seconds) { false } shouldBe laid
    }
})
