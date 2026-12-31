package dev.highlights.vision

import dev.highlights.core.model.CropRegion
import dev.highlights.core.video.ZoneFrame
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.math.hypot

class KillIconTest : FunSpec({
    val params = KillIconParams(CropRegion(0.470640, 0.729861, 0.058140, 0.138889))
    val size = KillIconReader.SIZE
    val reader = KillIconReader(params, size / 200.0)

    fun frame(light: (Int, Int) -> Int) = ZoneFrame(size, size, ByteArray(size * size) { light(it % size, it / size).toByte() })
    fun radius(x: Int, y: Int) = hypot(x - (size - 1) / 2.0, y - (size - 1) / 2.0) / 0.75

    /** Anneau de 4 px de référence sur un fond uni. */
    fun ring(radius: Double, ground: Int = 60, light: Int = 240) = frame { x, y -> if (radius(x, y) in radius - 2..radius + 2) light else ground }

    test("anneau reconnu quel que soit le rayon du skin") {
        listOf(69.0, 74.0, 78.0).forEach { reader.share(ring(it)) shouldBeGreaterThan 0.9 }
    }

    test("décor sans anneau : bord droit, rayures, disque clair, anneau décentré") {
        reader.share(frame { x, _ -> if (x < 60) 220 else 40 }) shouldBeLessThan 0.2
        reader.share(frame { x, y -> if ((x + y) % 16 < 4) 230 else 40 }) shouldBeLessThan 0.4
        reader.share(frame { x, y -> if (radius(x, y) < 72) 230 else 40 }) shouldBeLessThan 0.1
        reader.share(frame { x, y -> if (radius(x + 20, y) in 70.0..74.0) 230 else 40 }) shouldBeLessThan 0.4
    }

    test("verdict : icône vue, absente, ou cachée par un flash") {
        reader.verdict(List(20) { 0.1 } + List(4) { 0.9 }, blinded = 0) shouldBe IconSeen.YES
        reader.verdict(List(22) { 0.1 } + List(2) { 0.9 }, blinded = 0) shouldBe IconSeen.NO
        reader.verdict(List(24) { 0.0 }, blinded = 15) shouldBe IconSeen.UNREADABLE
        // Kill à la dernière seconde de la vidéo : trop peu d'images pour conclure.
        reader.verdict(List(5) { 0.0 }, blinded = 0) shouldBe IconSeen.UNREADABLE
        reader.blinded(frame { _, _ -> 250 }) shouldBe true
        reader.blinded(ring(72.0)) shouldBe false
    }

    test("aucun kill écarté quand l'icône ne se lit pas dans la capture") {
        withoutIcon(listOf(IconSeen.YES, IconSeen.NO, IconSeen.YES, IconSeen.UNREADABLE), 0.5) shouldBe setOf(1)
        withoutIcon(listOf(IconSeen.YES, IconSeen.NO, IconSeen.NO, IconSeen.NO), 0.5) shouldBe emptySet()
        withoutIcon(listOf(IconSeen.NO, IconSeen.NO), 0.5) shouldBe emptySet()
        withoutIcon(emptyList(), 0.5) shouldBe emptySet()
    }
})
