package dev.highlights.vision

import dev.highlights.core.video.ZoneFrame
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class KillfeedTest : FunSpec({
    // Formes à l'échelle de la zone lue (réglages VALORANT réduits de moitié).
    val shape = FrameShape(
        minHeight = 17, maxHeight = 26, minWidth = 30, maxWidth = 200, minFill = 0.15, maxFill = 0.6,
        narrowWidth = 20, narrowFill = 0.3, minTopEdge = 0.6, topRows = 2, deathEdge = 20, selfShare = 0.1,
    )
    val reader = FeedReader(threshold = 60, victimWidth = 60, bridge = 1, shape = shape)
    val yellow = 140.toByte()

    /**
     * Zone 300x120 ; chaque cadre : contour coloré de 38x22 (2 px en haut et en bas, 4 sur les côtés), vide au centre
     * comme derrière un visage. [gap] : colonne manquante dans le trait du haut, comme un contour mal échantillonné.
     */
    fun frame(vararg frames: Pair<Int, Int>, gap: Int? = null, width: Int = 38, side: Int = 4): ZoneFrame {
        val w = 300
        val pixels = ByteArray(w * 120)
        for ((x0, y0) in frames) {
            for (y in y0 until y0 + 22) for (x in x0 until x0 + width) {
                val border = y - y0 < 2 || y0 + 22 - y <= 2 || x - x0 < side || x0 + width - x <= side
                if (border && x != gap) pixels[y * w + x] = yellow
            }
        }
        return ZoneFrame(w, 120, pixels)
    }

    test("un cadre à gauche est un kill, un cadre dans la colonne de la victime une mort") {
        val rows = reader.rows(frame(100 to 20, 250 to 60))
        rows.map { it.role } shouldBe listOf(KillfeedRole.KILL, KillfeedRole.DEATH)
        rows[0].left shouldBe 100
        rows[0].top shouldBe 20
        rows[0].bottom shouldBe 42
    }

    test("un contour percé d'un pixel reste un seul cadre") {
        // Colonne 119 absente partout : sans comblement, deux moitiés de 19 px, trop étroites.
        reader.rows(frame(100 to 20, gap = 119)).map { it.left to it.right } shouldBe listOf(100 to 137)
        FeedReader(60, 60, bridge = 0, shape = shape).rows(frame(100 to 20, gap = 119)).shouldBeEmpty()
    }

    test("un aplat coloré, une tache sans bord supérieur, trop petite ou coupée par le bord ne sont pas des lignes") {
        val w = 300
        val pixels = ByteArray(w * 120)
        // Aplat plein (mur jaune) : remplissage 100 %.
        for (y in 10 until 32) for (x in 50 until 90) pixels[y * w + x] = yellow
        // Tache de 20x6.
        for (y in 40 until 46) for (x in 150 until 170) pixels[y * w + x] = yellow
        // Cadre sans trait du haut (deux montants et le bas).
        for (y in 60 until 82) for (x in 50 until 88) if (x < 54 || x >= 84 || y >= 80) pixels[y * w + x] = yellow
        reader.rows(ZoneFrame(w, 120, pixels)).shouldBeEmpty()
        reader.rows(frame(0 to 60)).shouldBeEmpty()
    }

    test("un cadre étroit compte s'il est plein (fond du portrait), pas s'il est vide (icône)") {
        // 24 px de large, sous minWidth : montants de 6 px, rempli à 59 %.
        reader.rows(frame(100 to 20, width = 24, side = 6)).map { it.role } shouldBe listOf(KillfeedRole.KILL)
        // Même taille, montants d'un pixel : rempli à 25 %.
        reader.rows(frame(100 to 20, width = 24, side = 1)).shouldBeEmpty()
    }

    test("partie 3440x1440 : lampe et enseigne du décor écartées par l'intérieur du cadre, vrai kill et vraie mort gardés") {
        // Zones lues telles quelles (500x175, jaune du joueur) : réglages VALORANT de la capture.
        val dir = java.nio.file.Path.of("src/test/resources/killfeed-hd")
        val params = KillfeedParams(
            region = dev.highlights.core.model.CropRegion(0.709302, 0.076389, 0.290698, 0.243056),
            referenceWidth = 3440, referenceHeight = 1440, anchor = dev.highlights.core.model.RegionAnchor.RIGHT,
        )
        fun read(name: String, p: KillfeedParams) = GrayImage.load(dir.resolve(name)).let {
            feedSetup("t", p, 3440, 1440).reader.rows(ZoneFrame(it.width, it.height, it.pixels)).map { r -> r.role }
        }
        val before = params.copy(maxInside = null)
        read("lampe_11m07s8.png", before) shouldBe listOf(KillfeedRole.KILL)
        read("enseigne_2m49s4.png", before) shouldBe listOf(KillfeedRole.KILL)
        read("lampe_11m07s8.png", params).shouldBeEmpty()
        read("enseigne_2m49s4.png", params).shouldBeEmpty()
        read("kill_4m38s2.png", params) shouldBe listOf(KillfeedRole.KILL)
        read("mort_5m50s6.png", params) shouldBe listOf(KillfeedRole.DEATH)
    }

    test("panneau « ÉLIMINÉ PAR » : un cadre hors des emplacements des lignes n'est ni un kill ni une mort") {
        // Zones lues telles quelles (500x175) après une mort, parties des 01/12 et 13/12 en 3440x1440 : capuche jaune de
        // Miks, veste de Killjoy (le panneau change de hauteur), bannière dorée au bord droit.
        val dir = java.nio.file.Path.of("src/test/resources/killfeed-hd")
        val without = KillfeedParams(
            region = dev.highlights.core.model.CropRegion(0.709302, 0.076389, 0.290698, 0.243056),
            referenceWidth = 3440, referenceHeight = 1440, anchor = dev.highlights.core.model.RegionAnchor.RIGHT,
        )
        val slots = without.copy(slots = FeedSlots(top = 18, pitch = 52, height = 46))
        fun read(name: String, p: KillfeedParams) = GrayImage.load(dir.resolve(name)).let {
            feedSetup("t", p, 3440, 1440).reader.rows(ZoneFrame(it.width, it.height, it.pixels)).map { r -> r.role }
        }
        for ((name, role) in listOf(
            "panneau_miks.png" to KillfeedRole.KILL, "panneau_killjoy_bas.png" to KillfeedRole.KILL,
            "panneau_killjoy_haut.png" to KillfeedRole.KILL, "panneau_banniere.png" to KillfeedRole.DEATH,
        )) {
            read(name, without) shouldBe listOf(role)
            read(name, slots).shouldBeEmpty()
        }
        // Vraies lignes gardées, jusqu'à la sixième.
        for (name in listOf("kill_4m38s2.png", "mort_5m50s6.png", "kills_4e_et_6e_lignes.png")) read(name, slots) shouldBe read(name, without)
        read("kills_4e_et_6e_lignes.png", slots).size shouldBe 2
    }

    test("emplacements des lignes : mêmes bornes à toutes les échelles, un cadre rétréci y tient, un cadre décalé non") {
        val slots = FeedSlots(top = 18, pitch = 52, height = 46)
        slots.holds(9, 32, 0.5) shouldBe true
        slots.holds(139, 160, 0.5) shouldBe true
        slots.holds(9, 26, 0.5) shouldBe true // traits du bas perdus (2580x1080)
        slots.holds(10, 33, 0.5) shouldBe true // 1720x720
        slots.holds(136, 159, 0.5) shouldBe false // Killjoy, panneau haut
        slots.holds(155, 175, 0.5) shouldBe false // panneau coupé par le bas de la zone
        slots.holds(0, 16, 0.5) shouldBe false // décor au-dessus de la première ligne
        slots.holds(18, 64, 1.0) shouldBe true
    }

    test("une mort est collée au bord droit ; une ligne jaune des deux côtés n'est pas un kill") {
        // Centrée dans la colonne de la victime mais finie 37 px avant le bord : une icône qui passe.
        reader.rows(frame(225 to 20)).shouldBeEmpty()
        // Joueur tueur et victime (ultime de Clove) : seule la mort reste.
        reader.rows(frame(100 to 20, 250 to 20)).map { it.role } shouldBe listOf(KillfeedRole.DEATH)
    }

    test("basse définition : l'aplat plein du portrait est la ligne, le décor collé au bord droit n'en est pas une") {
        // Réglages 480p : ligne de 16 px, aplat de 10x8 mesuré (rempli à 80 %), colonne de la victime de 40 px.
        val solid = FeedReader(
            threshold = 60, victimWidth = 40, bridge = 0,
            shape = FrameShape(6, 18, 4, 26, minFill = 0.45, maxFill = 1.0, minTopEdge = 0.0, deathEdge = 13, selfShare = 0.1, solid = true),
        )
        val w = 334
        val pixels = ByteArray(w * 118)
        fun block(x0: Int, y0: Int, width: Int, height: Int) {
            for (y in y0 until y0 + height) for (x in x0 until x0 + width) pixels[y * w + x] = yellow
        }
        block(151, 41, 8, 10) // aplat d'un kill (partie du 22/09 en 854x480, 903,5 s)
        block(318, 7, 10, 13) // aplat d'une mort, fini 6 px avant le bord
        block(328, 60, 6, 14) // bordure dorée d'une capacité, collée au bord
        val rows = solid.rows(ZoneFrame(w, 118, pixels))
        rows.map { it.role to it.left } shouldBe listOf(KillfeedRole.KILL to 151, KillfeedRole.DEATH to 318)
        // Le lecteur de pleine définition ne prend pas ces aplats pleins pour des cadres (remplissage au-dessus de maxFill).
        reader.rows(ZoneFrame(w, 118, pixels.copyOf())).shouldBeEmpty()
    }

    fun tracker() = FeedTracker(tolerance = 6, minSightings = 3, maxGap = 1200.milliseconds, deathSpacing = 10.seconds)
    fun at(i: Int): Duration = 200.milliseconds * i
    fun kill(x: Int, y: Int) = FeedRow(KillfeedRole.KILL, y, y + 22, x, x + 37)

    test("une ligne qui monte quand une plus ancienne disparaît reste le même kill") {
        val t = tracker()
        repeat(5) { t.add(at(it), listOf(kill(100, 10))) }
        repeat(5) { t.add(at(5 + it), listOf(kill(100, 10), kill(120, 46))) }
        // La première disparaît, la seconde monte à sa place.
        repeat(5) { t.add(at(10 + it), listOf(kill(120, 10))) }
        t.appearances() shouldBe listOf(KillfeedRole.KILL to at(0), KillfeedRole.KILL to at(5))
    }

    test("une nouvelle ligne à la même position horizontale, sous la précédente, est un nouveau kill") {
        val t = tracker()
        repeat(4) { t.add(at(it), listOf(kill(100, 10))) }
        repeat(4) { t.add(at(4 + it), listOf(kill(100, 10), kill(100, 46))) }
        t.appearances().size shouldBe 2
    }

    test("une ligne masquée un instant n'est pas comptée deux fois ; vue trop peu, elle est écartée") {
        val t = tracker()
        repeat(4) { t.add(at(it), listOf(kill(100, 10))) }
        repeat(4) { t.add(at(4 + it), emptyList()) }
        repeat(4) { t.add(at(8 + it), listOf(kill(100, 10))) }
        t.add(at(20), listOf(kill(30, 60)))
        t.add(at(21), listOf(kill(30, 60)))
        t.appearances() shouldBe listOf(KillfeedRole.KILL to at(0))
    }

    test("basse définition : une tache vue un instant n'absorbe pas la vraie ligne apparue plus haut") {
        // Partie du 22/09 en 480p à 30 img/s, 4,57 s : tache en bas de la zone ; 5,37 s, premier kill ; 7,53 s, second
        // kill sous lui, encore au-dessus de la tache disparue.
        fun pending(gap: Duration) = FeedTracker(tolerance = 4, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds, pendingGap = gap)
        val noise = FeedRow(KillfeedRole.KILL, 110, 117, 133, 139)
        val first = FeedRow(KillfeedRole.KILL, 42, 52, 144, 152)
        val second = FeedRow(KillfeedRole.KILL, 77, 87, 137, 144)
        fun feed(t: FeedTracker) {
            t.add(at(0), listOf(noise))
            repeat(10) { t.add(at(4 + it), listOf(first)) }
            repeat(10) { t.add(at(14 + it), listOf(first, second)) }
        }
        pending(500.milliseconds).also(::feed).appearances() shouldBe listOf(KillfeedRole.KILL to at(4), KillfeedRole.KILL to at(14))
        // Sans délai propre aux lignes en attente (pleine définition) : le second kill prend la date de la tache.
        pending(3.seconds).also(::feed).appearances() shouldBe listOf(KillfeedRole.KILL to at(0), KillfeedRole.KILL to at(4))
    }

    test("une seule mort par round : la ligne réapparue après l'écran de mort est ignorée") {
        val t = tracker()
        val death = FeedRow(KillfeedRole.DEATH, 10, 32, 250, 290)
        repeat(4) { t.add(at(it), listOf(death)) }
        repeat(10) { t.add(at(4 + it), emptyList()) }
        repeat(4) { t.add(at(14 + it), listOf(death)) }
        repeat(4) { t.add(at(100 + it), listOf(death)) }
        t.appearances() shouldBe listOf(KillfeedRole.DEATH to at(0), KillfeedRole.DEATH to at(100))
    }

    test("passages relus : de l'image clé qui précède une nouvelle ligne à une seconde après celle qui la montre") {
        val times = (0..20).map { (2 * it).seconds }
        val kill = FeedRow(KillfeedRole.KILL, 10, 32, 100, 138)
        val below = FeedRow(KillfeedRole.KILL, 36, 58, 120, 158)
        val other = FeedRow(KillfeedRole.KILL, 10, 32, 140, 178)
        fun plan(vararg at: Pair<Int, List<FeedRow>>): List<Review> {
            val rows = times.indices.map { i -> at.firstOrNull { it.first == i }?.second ?: emptyList() }
            return planReview(times, rows, end = 41.seconds, tolerance = 6, lookback = 5.seconds, tail = 1.seconds)
        }
        // Ligne vue sur trois images clés : seule son apparition est relue, et la suite jusqu'à la deuxième pour la confirmer.
        plan(5 to listOf(kill)) shouldBe listOf(Review(8.seconds, 11.seconds, emptyList()))
        plan(5 to listOf(kill), 6 to listOf(kill), 7 to listOf(kill)) shouldBe listOf(Review(8.seconds, 11.seconds, emptyList(), confirm = 13.seconds))
        // La confirmation s'arrête où commence le passage suivant.
        plan(5 to listOf(kill), 6 to listOf(kill), 7 to listOf(kill, below)).map { Triple(it.start, it.stop, it.confirm) } shouldBe
            listOf(Triple(8.seconds, 11.seconds, 12.seconds), Triple(12.seconds, 15.seconds, 15.seconds))
        // Une seconde ligne en dessous, juste après : relue aussi, dans le même passage.
        plan(5 to listOf(kill), 6 to listOf(kill, below)) shouldBe listOf(Review(8.seconds, 13.seconds, emptyList()))
        // Une ligne qui monte quand la plus ancienne disparaît ne coûte rien.
        plan(5 to listOf(kill), 6 to listOf(kill, below), 7 to listOf(below.copy(top = 10, bottom = 32))).last().stop shouldBe 13.seconds
        // Masquée par un flash sur une image clé : reconnue à la suivante.
        plan(5 to listOf(kill), 7 to listOf(kill)).size shouldBe 1
        // Une autre ligne à la même hauteur, bord gauche ailleurs : nouvelle, avec l'ancienne connue.
        plan(5 to listOf(kill), 8 to listOf(other)) shouldBe
            listOf(Review(8.seconds, 11.seconds, emptyList()), Review(14.seconds, 17.seconds, listOf(10.seconds to listOf(kill))))
        // Bords de la capture.
        plan(0 to listOf(kill), 20 to listOf(other)) shouldBe
            listOf(Review(Duration.ZERO, 1.seconds, emptyList()), Review(38.seconds, 41.seconds, emptyList()))
        plan().shouldBeEmpty()
    }

    test("un kill arrivé à la place quittée par le précédent est nouveau dès sa première image clé") {
        // Partie du 09/12, 43 min 08 : premier kill en 2e ligne, monté en 1re, le second arrive en 2e avec le même bord gauche.
        val second = FeedRow(KillfeedRole.KILL, 36, 58, 100, 138)
        val first = second.copy(top = 10, bottom = 32)
        val times = (0..12).map { it.seconds }
        val rows = times.indices.map {
            when (it) {
                in 2..4 -> listOf(second)
                5 -> listOf(first)
                6, 7 -> listOf(first, second)
                8, 9 -> listOf(first)
                else -> emptyList()
            }
        }
        planReview(times, rows, end = 13.seconds, tolerance = 6, lookback = 4.seconds, tail = 200.milliseconds, lineLife = 5300.milliseconds)
            .map { it.start } shouldBe listOf(1.seconds, 5.seconds)
    }

    test("deux lignes de même bord gauche gardent chacune leur suivi, même à un pixel près") {
        // Partie du 09/12, 43 min 09 : la 1re ligne lue un pixel plus près du bord gauche de la 2e.
        val first = FeedRow(KillfeedRole.KILL, 10, 32, 100, 138)
        val second = first.copy(top = 36, bottom = 58, left = 101)
        val t = FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds, expiry = LineExpiry(5300.milliseconds))
        for (i in 0..9) t.add((200 * i).milliseconds, listOf(first))
        for (i in 10..14) t.add((200 * i).milliseconds, listOf(first, second))
        for (i in 15..24) t.add((200 * i).milliseconds, listOf(first.copy(left = 101), second))
        // La 1re disparaît, la 2e monte à sa place : toujours deux kills.
        for (i in 25..34) t.add((200 * i).milliseconds, listOf(second.copy(top = 10, bottom = 32)))
        t.appearances() shouldBe listOf(KillfeedRole.KILL to Duration.ZERO, KillfeedRole.KILL to 2.seconds)
    }

    test("ligne illisible sur deux images clés et juste après la seconde : le passage remonte quand même") {
        // Partie du 29/12, 8 min 56 : ligne apparue à 536,4 s, soudée à une lampe orange à 536,565 et de 537,5 à 537,8 s.
        val kill = FeedRow(KillfeedRole.KILL, 35, 58, 220, 260)
        val shown = listOf(536.4.seconds..536.5.seconds, 536.9.seconds..537.5.seconds, 537.8.seconds..539.seconds)
        val (review, frames) = readFromAppearance(Review(537.565.seconds, 538.8.seconds, emptyList()), 1.seconds, Duration.ZERO, 6) { from, length ->
            (0 until (length / 40.milliseconds).toInt()).map { from + (40 * it).milliseconds }.map { t -> t to if (shown.any { t in it }) listOf(kill) else emptyList() }
        }
        val first = frames.first { it.second.isNotEmpty() }.first
        (first in 536.4.seconds..536.45.seconds) shouldBe true
        (review.start <= first - 800.milliseconds) shouldBe true
    }

    test("ligne illisible sur l'image clé qui suit son apparition : le passage remonte jusqu'à elle") {
        // Partie du 29/12 : ligne apparue à 1660,72 s, illisible sur l'image clé de 1661,565 s (changement de vue), lue à la
        // suivante ; le passage partait de 1661,565 s et datait le kill de 1661,6 s.
        val kill = FeedRow(KillfeedRole.KILL, 61, 84, 220, 260)
        val old = FeedRow(KillfeedRole.KILL, 35, 58, 150, 190)
        fun frames(from: Duration, length: Duration, shown: Duration) = (0 until (length / 40.milliseconds).toInt()).map { from + (40 * it).milliseconds }
            .map { at -> at to if (at >= shown && at !in 1661.55.seconds..1661.58.seconds) listOf(old, kill) else listOf(old) }
        val review = Review(1661.565.seconds, 1662.8.seconds, listOf(1659.565.seconds, 1660.565.seconds, 1661.565.seconds).map { it to listOf(old) })
        val asked = mutableListOf<Duration>()
        suspend fun run(shown: Duration, floor: Duration = Duration.ZERO): Duration {
            asked.clear()
            val (r, seen) = readFromAppearance(review, 1.seconds, floor, 6) { from, length -> asked += from; frames(from, length, shown) }
            val t = FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds)
            r.known.forEach { (at, rows) -> t.known(at, rows) }
            seen.forEach { (at, rows) -> t.add(at, rows) }
            return t.appearances().single().second
        }
        (run(1660.72.seconds) - 1660.72.seconds < 40.milliseconds) shouldBe true
        // Jusqu'à un intervalle entier sans la ligne avant sa première image.
        asked shouldBe listOf(1661.565.seconds, 1660.565.seconds, 1659.565.seconds)
        // Apparue pendant le passage : un seul intervalle de plus. Et jamais avant la fin du passage précédent.
        (run(1662.1.seconds) - 1662.1.seconds < 40.milliseconds) shouldBe true
        asked shouldBe listOf(1661.565.seconds, 1660.565.seconds)
        run(1660.72.seconds, floor = 1661.565.seconds)
        asked shouldBe listOf(1661.565.seconds)
    }

    test("ligne peu nette devant un mur de sable : les images d'après le passage la confirment") {
        // Partie du 01/12 (3440x1440), kill à 1020,2 s : images clés toutes les secondes, cadre lu sur 2 des 10 images
        // du premier passage (1020,26 et 1021,06 s), puis sur toutes.
        val row = FeedRow(KillfeedRole.KILL, 35, 57, 238, 307)
        val times = (0..12).map { 1015.26.seconds + it.seconds }
        val rows = times.map { if (it > 1020.2.seconds && it < 1025.1.seconds) listOf(row) else emptyList() }
        val review = planReview(times, rows, end = 1100.seconds, tolerance = 6, lookback = 4.seconds, tail = 1.seconds, lineLife = 5300.milliseconds).single()
        fun kills(until: Duration): List<Pair<KillfeedRole, Duration>> {
            val t = FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds, expiry = LineExpiry(5300.milliseconds))
            var at = review.start
            while (at < until) {
                val seen = if (at > 1021.seconds || at in 1020.2.seconds..1020.3.seconds) listOf(row) else emptyList()
                if (at < review.stop - 250.milliseconds) t.add(at, seen) else t.confirm(at, seen)
                at += 200.milliseconds
            }
            return t.appearances()
        }
        kills(1021.2.seconds).shouldBeEmpty()
        kills(review.confirm) shouldBe listOf(KillfeedRole.KILL to 1020.26.seconds)
    }

    test("les images de confirmation n'ouvrent pas de nouvelle ligne, même pour une ligne restée plus que sa durée de vie") {
        // Partie du 26/12 : écran « DÉFAITE », la ligne du kill de 2072 s encore affichée 5,4 s après, à côté de la mort.
        val kill = FeedRow(KillfeedRole.KILL, 10, 32, 100, 138)
        val t = FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds, expiry = LineExpiry(5300.milliseconds))
        for (i in 0..25) t.add((200 * i).milliseconds, listOf(kill))
        for (i in 26..40) t.confirm((200 * i).milliseconds, listOf(kill))
        t.appearances() shouldBe listOf(KillfeedRole.KILL to Duration.ZERO)
    }

    test("une ligne connue avant le passage relu est suivie sans être comptée") {
        val t = FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds)
        val kill = FeedRow(KillfeedRole.KILL, 10, 32, 100, 138)
        val below = FeedRow(KillfeedRole.KILL, 36, 58, 120, 158)
        t.known(8.seconds, listOf(kill))
        repeat(5) { t.add(9.seconds + (200 * it).milliseconds, listOf(kill, below)) }
        t.appearances() shouldBe listOf(KillfeedRole.KILL to 9.seconds)
    }

    test("une ligne connue qui monte d'une image clé à l'autre n'absorbe pas le kill suivant arrivé à son ancienne place") {
        // Lignes mesurées sur la partie du 29/11 (3440x1440, zone 500x175) : premier kill d'un doublé en 2e ligne sur
        // l'image clé de 385,33 s, monté en 1re ligne à 386,33 s ; second kill à 387,53 s en 2e ligne, plus à gauche.
        val first = FeedRow(KillfeedRole.KILL, 35, 57, 223, 291)
        val firstUp = FeedRow(KillfeedRole.KILL, 9, 31, 223, 290)
        val second = FeedRow(KillfeedRole.KILL, 35, 57, 197, 266)
        val t = FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds, expiry = LineExpiry(5300.milliseconds))
        t.known(385.33.seconds, listOf(first), listOf(384.93.seconds))
        t.known(386.33.seconds, listOf(firstUp), listOf(384.93.seconds))
        t.add(387.33.seconds, listOf(firstUp))
        repeat(8) { t.add(387.53.seconds + (200 * it).milliseconds, listOf(firstUp, second)) }
        t.appearances() shouldBe listOf(KillfeedRole.KILL to 387.53.seconds)
    }

    test("une image clé plus ancienne que le passage relu d'avant ne recopie pas une ligne à son ancienne place") {
        val first = FeedRow(KillfeedRole.KILL, 35, 57, 223, 291)
        val firstUp = FeedRow(KillfeedRole.KILL, 9, 31, 223, 290)
        val second = FeedRow(KillfeedRole.KILL, 35, 57, 197, 266)
        val t = FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds, expiry = LineExpiry(5300.milliseconds))
        // Passage d'avant : le premier kill apparaît en 2e ligne puis monte.
        for (i in 0..2) t.add(384.93.seconds + (200 * i).milliseconds, listOf(first))
        for (i in 0..4) t.add(385.53.seconds + (200 * i).milliseconds, listOf(firstUp))
        // Passage suivant : ses images clés d'avant (dont celle où la ligne était encore en bas), puis le second kill.
        t.known(385.33.seconds, listOf(first))
        t.known(386.33.seconds, listOf(firstUp))
        repeat(8) { t.add(387.53.seconds + (200 * it).milliseconds, listOf(firstUp, second)) }
        t.appearances() shouldBe listOf(KillfeedRole.KILL to 384.93.seconds, KillfeedRole.KILL to 387.53.seconds)
    }

    test("une ligne effacée puis remplacée à la même place par un nouveau kill compte deux fois (durée de vie des lignes)") {
        // Mesuré sur l'ACE du 10/01 (2580x1080) : la ligne de Tejo apparaît à 15,8 s et s'efface vers 20,6 s ; le kill
        // de Jett s'affiche à 21,3 s exactement à sa place. Sans durée de vie, il passait pour Tejo revue après une fumée.
        val row = FeedRow(KillfeedRole.KILL, 10, 32, 100, 138)
        fun count(tracker: FeedTracker): Int {
            for (i in 0..24) tracker.add(15.8.seconds + (200 * i).milliseconds, listOf(row))
            for (i in 0..15) tracker.add(21.3.seconds + (200 * i).milliseconds, listOf(row))
            return tracker.appearances().size
        }
        count(FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds)) shouldBe 1
        count(FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds, expiry = LineExpiry(5300.milliseconds))) shouldBe 2
        // Une ligne masquée par une fumée puis revue pendant sa durée de vie reste un seul kill.
        val t = FeedTracker(tolerance = 6, minSightings = 3, maxGap = 3.seconds, deathSpacing = 10.seconds, expiry = LineExpiry(5300.milliseconds))
        for (i in 0..5) t.add((200 * i).milliseconds, listOf(row))
        for (i in 0..5) t.add(3.seconds + (200 * i).milliseconds, listOf(row))
        t.appearances().size shouldBe 1
    }

    test("passages relus : une ligne d'image clé plus vieille que la durée de vie n'explique plus celle qui la remplace") {
        val times = (0..24).map { it.seconds }
        val row = FeedRow(KillfeedRole.KILL, 10, 32, 100, 138)
        // Vue de 16 à 20 s, rien à 21 s, la même place à 22 s : sans durée de vie, l'image clé de 22 s n'est pas relue.
        val rows = times.indices.map { if (it in 16..20 || it >= 22) listOf(row) else emptyList() }
        planReview(times, rows, end = 25.seconds, tolerance = 6, lookback = 4.seconds, tail = 1.seconds).map { it.start } shouldBe listOf(15.seconds)
        val plan = planReview(times, rows, end = 25.seconds, tolerance = 6, lookback = 4.seconds, tail = 1.seconds, lineLife = 5300.milliseconds)
        plan.map { it.start } shouldBe listOf(15.seconds, 21.seconds)
        // Les lignes connues du second passage gardent leur instant d'apparition (16 s), pas celui de l'image clé.
        plan[1].origins.flatten().toSet() shouldBe setOf(16.seconds)
    }

    test("une image sans pixel du joueur ne donne rien") {
        reader.rows(ZoneFrame(300, 120, ByteArray(300 * 120))).shouldBeEmpty()
    }
})
