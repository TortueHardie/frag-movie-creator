package dev.highlights.montage

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.math.PI
import kotlin.math.sin

class SongWaveTest : FunSpec({
    fun tone(hz: Double, seconds: Int = 1) = ShortArray(48_000 * seconds) { i -> (sin(2 * PI * hz * i / 48_000) * 16_000).toInt().toShort() }

    test("onde en deux couleurs : une basse va dans les graves, un aigu dans le reste, au bon instant") {
        // Une seconde à 50 Hz puis une à 4 kHz.
        val w = MusicPcm(48_000, tone(50.0) + tone(4000.0)).bands()
        w.low.size shouldBe 2 * SongWave.PER_SECOND
        fun mean(a: FloatArray, from: Int, to: Int) = (from until to).sumOf { a[it].toDouble() } / (to - from)
        val s = SongWave.PER_SECOND
        mean(w.low, s / 4, s) shouldBeGreaterThan 2 * mean(w.high, s / 4, s)
        mean(w.high, s + s / 4, 2 * s) shouldBeGreaterThan 0.5
        mean(w.low, s + s / 4, 2 * s) shouldBeLessThan 0.05
        w.low.max() shouldBe 1f
        w.high.max() shouldBe 1f
        // Presque pas de graves : ils restent bas, un souffle ne devient pas une grosse caisse.
        MusicPcm(48_000, tone(4000.0)).bands().low.max().toDouble() shouldBeLessThan 0.1
    }

    test("silence et morceau vide : pas de division par zéro") {
        MusicPcm(48_000, ShortArray(48_000)).bands().low.max() shouldBe 0f
        MusicPcm(48_000, ShortArray(0)).bands().low.size shouldBe 0
    }
})
