package dev.highlights.montage

import dev.highlights.core.model.KillPicture
import dev.highlights.core.model.KillStyle
import dev.highlights.core.model.MediaInfo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PictureInspectorTest : FunSpec({
    fun px(r: Int, g: Int, b: Int) = byteArrayOf(r.toByte(), g.toByte(), b.toByte())

    test("contour : le rouge vif compte, un mur orangé, une ombre et du gris non") {
        val image = px(220, 30, 40) + px(200, 130, 70) + px(80, 10, 10) + px(120, 120, 120)
        val even = DoubleArray(4) { 0.25 }
        PictureInspector.outline(image, 0, hue = 0.0, even) shouldBe (250.0 plusOrMinus 1e-9)
        // Contour violet du réglage daltonien.
        val violet = px(200, 30, 230) + px(220, 30, 40)
        PictureInspector.outline(violet, 0, hue = 290.0, DoubleArray(2) { 0.5 }) shouldBe (500.0 plusOrMinus 1e-9)
    }

    test("contour : compte près du réticule, presque pas à la place de la flamme de l'arme, en 16:9 comme en 21:9") {
        val region = KillPicture().region
        for (aspect in listOf(16.0 / 9, 3440.0 / 1440)) {
            val w = PictureInspector.weights(region, aspect, 24, 47)
            w.sum() shouldBe (1.0 plusOrMinus 1e-9)
            // Réticule : colonne 12, ligne 25 ; flamme d'une arme tenue à la hanche : en bas à droite de la zone.
            val target = w[25 * 24 + 12]
            (w[40 * 24 + 21] < target / 20) shouldBe true
            w.max() shouldBe (target plusOrMinus target * 0.05)
        }
    }

    test("lisibilité : nulle sans contour, entière à partir du seuil haut") {
        val p = KillPicture()
        PictureInspector.view(0.0, p) shouldBe 0.0
        PictureInspector.view(p.from, p) shouldBe 0.0
        PictureInspector.view(50.0, p) shouldBe 1.0
        (PictureInspector.view(7.7, p) in 0.4..0.6) shouldBe true
    }

    test("contour vu dans une ou deux images seulement : une flamme ou un éclat, pas l'ennemi") {
        // Mesures réelles, en pour mille : un éclat derrière une fumée, puis un ennemi que l'effet du skin cache en tombant.
        PictureInspector.lasting(listOf(3.9, 0.0, 0.0, 0.0, 0.0)) shouldBe 0.0
        PictureInspector.lasting(listOf(7.6, 6.4, 0.0, 0.0, 0.0)) shouldBe 0.0
        PictureInspector.lasting(listOf(0.1, 1.0, 1.3, 12.8, 39.6)) shouldBe 39.6
        PictureInspector.lasting(emptyList()) shouldBe null
    }

    test("kills où l'ennemi ne se voit pas : écartés s'il en reste assez, jamais ceux gardés à la main") {
        val media = MediaInfo(Path("partie.mp4"), 1, 30.minutes)
        fun g(at: Int, view: Double?, forced: Boolean = false) = KillGroup(media, listOf(at.seconds), 0.5, emptyList(), emptyList(), traits = listOf(KillTraits(view = view)), forced = forced)
        val seen = List(10) { g(100 + 20 * it, 0.5) }
        val hidden = g(20, 0.0)
        val forced = g(40, 0.0, forced = true)
        val unread = g(60, null)
        val p = KillPicture(enabled = true)
        PictureInspector.withoutHidden(seen + hidden + forced + unread, p) shouldBe seen + forced + unread
        PictureInspector.withoutHidden(seen.take(5) + hidden, p) shouldBe seen.take(5) + hidden
        PictureInspector.withoutHidden(seen + hidden, p.copy(dropHiddenAbove = 0)) shouldBe seen + hidden
        PictureInspector.withoutHidden(seen + hidden, KillPicture()) shouldBe seen + hidden
    }

    test("rang : un kill visible passe devant un kill caché, un double kill caché reste devant un kill seul") {
        val style = KillStyle()
        fun bonus(vararg views: Double?) = KillGrouping.style(views.indices.map { (10 + 3 * it).seconds }, views.map { KillTraits(view = it) }, RoundOutcome.NONE, style)
        bonus(1.0) shouldBe (style.pictureBonus plusOrMinus 1e-9)
        bonus(0.0) shouldBe (-style.pictureBonus plusOrMinus 1e-9)
        bonus(null) shouldBe 0.0
        (2 + bonus(0.0, 0.0) > 1 + bonus(1.0)) shouldBe true
    }
})
