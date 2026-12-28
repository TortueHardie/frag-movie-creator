package dev.highlights.core.video

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PartPlanTest : FunSpec({
    test("parties d'une minute qui se suivent sans trou ni double, chacune lue depuis deux secondes plus tôt") {
        val plan = PartPlan.of(5.0, 200.seconds, 1000)!!
        plan.count shouldBe 4
        (0..2).map { plan.frames(it) } shouldBe listOf(0..299, 300..599, 600..899)
        plan.frames(3).first shouldBe 900
        (0..3).map { plan.from(it) } shouldBe listOf(0.seconds, 58.seconds, 118.seconds, 178.seconds)
        plan.length(0) shouldBe 61.seconds
        plan.length(1) shouldBe 63.seconds
        // La dernière va jusqu'au bout, même si la durée annoncée est trop courte.
        plan.length(3) shouldBe null
    }

    test("grandes images : parties plus courtes, pour que la mémoire reste bornée ; trop grandes : d'un trait") {
        PartPlan.of(30.0, 10.minutes, 60_000)!!.framesPerPart shouldBe 26 * 30
        PartPlan.of(30.0, 10.minutes, 1_000_000) shouldBe null
    }

    test("d'un trait : capture courte, ou cadence qui ne tombe pas sur des secondes rondes") {
        PartPlan.of(5.0, 100.seconds, 1000) shouldBe null
        PartPlan.of(0.3, 10.minutes, 1000) shouldBe null
        PartPlan.of(0.5, 10.minutes, 1000)!!.framesPerPart shouldBe 30
    }
})
