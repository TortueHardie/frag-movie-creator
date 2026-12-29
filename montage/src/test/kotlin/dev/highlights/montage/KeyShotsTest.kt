package dev.highlights.montage

import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.KillStyle
import dev.highlights.core.model.VideoStream
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class KeyShotsTest : FunSpec({
    val media = MediaInfo(Path("partie.mp4"), 1, 30.minutes, video = VideoStream(0, "h264", 3440, 1440, 60.0))
    var at = 0

    fun head(shots: Int?, view: Double? = 1.0, flick: Double = 0.0) = KillTraits(headshot = true, shots = shots, view = view, flick = flick)
    fun body(shots: Int?, view: Double? = 1.0, flick: Double = 0.0) = KillTraits(shots = shots, view = view, flick = flick)
    fun group(vararg traits: KillTraits, outcome: RoundOutcome = RoundOutcome.NONE): KillGroup {
        at += 60
        val kills = traits.indices.map { at.seconds + 0.5.seconds * it }
        return KillGroup(media, kills, 0.5, emptyList(), emptyList(), traits = traits.toList(), outcome = outcome, style = KillGrouping.style(kills, traits.toList(), outcome, KillStyle()))
    }

    test("l'ordre du joueur, du plus beau au reste") {
        val order = listOf(
            group(head(1), head(1)),
            group(head(2), head(3)),
            group(head(1)),
            group(head(2), head(4)),
            group(head(3)),
            group(head(7)),
            group(body(13), body(8)),
            group(body(9)),
        )
        KeyShots.sorted(order.reversed()) shouldBe order
        order.map(KeyShots::level) shouldBe listOf(7, 6, 5, 4, 3, 2, 1, 0)
    }

    test("un double kill mêlé vaut son plus beau kill, un flick franc fait gagner un niveau") {
        KeyShots.level(group(head(2), body(9))) shouldBe KeyShots.level(group(head(2)))
        KeyShots.level(group(head(2, flick = 0.7))) shouldBe KeyShots.level(group(head(2))) + 1
        KeyShots.level(group(head(1, flick = 0.7), head(1))) shouldBe KeyShots.level(group(head(1), head(1)))
        // Balles inconnues : un tir à la tête, sans plus.
        KeyShots.level(group(head(null))) shouldBe KeyShots.level(group(head(9)))
    }

    test("ace et clutch ne départagent que deux kills du même niveau") {
        val ace = RoundOutcome(ace = true)
        val clean = group(head(2))
        KeyShots.sorted(listOf(group(body(9), outcome = ace), clean)).first() shouldBe clean
        val cleanAce = group(head(2), outcome = ace)
        KeyShots.sorted(listOf(clean, cleanAce)).first() shouldBe cleanAce
    }

    test("au même niveau, le moins de balles") {
        val five = group(head(5))
        KeyShots.sorted(listOf(group(head(8)), five, group(head(null)))).first() shouldBe five
    }

    test("ennemi mal visible ou mort aussitôt après : derrière une simple rafale") {
        val spray = group(body(9))
        val hidden = group(head(1), head(1, view = 0.5))
        val traded = group(head(1), outcome = RoundOutcome(traded = true))
        KeyShots.sorted(listOf(hidden, traded, spray)) shouldBe listOf(spray, traded, hidden)
    }

    test("tir à la tête lointain : après ceux qu'on voit bien, sauf un one tap") {
        val far = group(head(2, view = 0.9))
        val near = group(head(7))
        val farTap = group(head(1, view = 0.9))
        val double = group(body(4), body(4))
        KeyShots.sorted(listOf(double, far, near, farTap)) shouldBe listOf(farTap, near, far, double)
    }

    test("ni tête ni balles connues : le rang, parmi les kills assez lisibles") {
        val single = group(body(null, view = null))
        val double = group(body(null, view = null), body(null, view = null))
        val ace = group(body(null, view = null), outcome = RoundOutcome(traded = true, ace = true))
        KeyShots.sorted(listOf(single, double, ace)) shouldBe listOf(single, double, ace).sortedByDescending { it.rank }
    }
})
