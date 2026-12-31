package dev.highlights.montage

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

class DrumHitsTest : FunSpec({
    // Les frappes de « DRIP » entre 6 et 9 s, et les kills que l'utilisateur y a tapés (31/12).
    val hits = listOf(6388, 6763, 7138, 7388, 7763, 8138, 8388, 8888).map { DrumHit(it.milliseconds, true) }

    test("un kill tapé tombe sur la frappe visée, en avance ou en retard") {
        fun hit(ms: Int) = DrumHits.nearest(hits, ms.milliseconds, tapped = true)?.at
        listOf(6792 to 6763, 7120 to 7138, 7419 to 7388, 8434 to 8388, 8173 to 8138, 7395 to 7388)
            .forEach { (tap, at) -> hit(tap) shouldBe at.milliseconds }
    }

    test("aucune frappe à portée : rien ; une frappe forte passe devant une faible un peu plus proche") {
        DrumHits.nearest(hits, 8650.milliseconds, tapped = true) shouldBe null
        DrumHits.nearest(hits, 7000.milliseconds) shouldBe null
        val two = listOf(DrumHit(1000.milliseconds, true), DrumHit(1050.milliseconds, false))
        DrumHits.nearest(two, 1030.milliseconds)?.at shouldBe 1000.milliseconds
        DrumHits.nearest(two, 1050.milliseconds)?.at shouldBe 1050.milliseconds
    }

    test("écoute au ralenti : le retard du doigt compte pour moins de musique") {
        DrumHits.nearest(hits, 7265.milliseconds, tapped = true, speed = 0.5) shouldBe null
        DrumHits.nearest(hits, 7405.milliseconds, tapped = true, speed = 0.5)?.at shouldBe 7388.milliseconds
    }
})
