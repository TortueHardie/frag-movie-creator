package dev.highlights.montage

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import kotlin.io.path.Path
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class MusicAnalyzerTest : FunSpec({
    /**
     * Boucle synthétique : grosse caisse sur chaque temps (plus forte sur le 1er de la mesure), charleston entre les temps,
     * et une « drop » deux fois plus forte à partir de la mesure 9.
     */
    fun beatLoop(bpm: Double, seconds: Int, firstBeat: Double = 0.25): FloatArray {
        val sr = MusicAnalyzer.SAMPLE_RATE
        val out = FloatArray(sr * seconds)
        val period = 60.0 / bpm
        val random = Random(3)
        var beat = 0
        var t0 = firstBeat
        while (t0 < seconds) {
            val downbeat = beat % 4 == 0
            val loud = if (beat >= 32) 2.0 else 1.0
            val start = (t0 * sr).toInt()
            for (i in 0 until (0.15 * sr).toInt()) {
                if (start + i >= out.size) break
                val t = i.toDouble() / sr
                val kick = sin(2 * PI * (60 + 90 * exp(-t * 30)) * t) * exp(-t * 18) * (if (downbeat) 0.9 else 0.55)
                out[start + i] += (kick * 0.5 * loud).toFloat()
            }
            val hat = ((t0 + period / 2) * sr).toInt()
            for (i in 0 until (0.03 * sr).toInt()) {
                if (hat + i >= out.size) break
                out[hat + i] += ((random.nextDouble() * 2 - 1) * 0.08 * exp(-i / (0.01 * sr)) * loud).toFloat()
            }
            beat++
            t0 += period
        }
        return out
    }

    test("tempo, temps et partie intense d'une boucle à 128 BPM") {
        val analysis = MusicAnalyzer.analyzeSamples(beatLoop(128.0, 40))
        analysis.bpm shouldBe (128.0 plusOrMinus 1.0)
        analysis.beats.size shouldBeGreaterThan 70
        // Les temps détectés tombent sur les coups de grosse caisse (à une trame d'analyse près).
        val period = 60.0 / 128
        analysis.beats.drop(2).dropLast(2).forEach { b ->
            val s = b.inWholeMicroseconds / 1e6
            val phase = ((s - 0.25) / period) - Math.round((s - 0.25) / period)
            (phase * period) shouldBe (0.0 plusOrMinus 0.035)
        }
        val firstLoudBeat = analysis.beats.indexOfFirst { it.inWholeMicroseconds / 1e6 >= 0.25 + 32 * period - 0.05 }
        analysis.dropBeat shouldBeInRange (firstLoudBeat - 4)..(firstLoudBeat + 4)
        // Structure : une section calme puis la partie intense, frontière sur un premier temps de mesure.
        val drop = analysis.sectionAt(analysis.dropBeat)
        drop.startBeat shouldBe analysis.dropBeat
        analysis.isDownbeat(drop.startBeat) shouldBe true
        drop.level shouldBe Intensity.HIGH
        analysis.sections.first().level shouldBe Intensity.LOW
        analysis.sections.sumOf { it.beats } shouldBe analysis.beats.size
        // Les accents sont plus forts sur les temps de la partie intense.
        val calm = (0 until analysis.dropBeat).map { analysis.beatAccent[it] }.average()
        val loud = (analysis.dropBeat until analysis.beats.size).map { analysis.beatAccent[it] }.average()
        (loud > calm) shouldBe true
    }

    test("morceau uniforme : une seule section, drop au début") {
        val samples = beatLoop(120.0, 30)
        // Sans partie plus forte : même volume partout.
        val analysis = MusicAnalyzer.analyzeSamples(FloatArray(samples.size) { i -> if (i >= 32 * 0.5 * MusicAnalyzer.SAMPLE_RATE) samples[i] / 2 else samples[i] })
        analysis.sections shouldHaveSize 1
        analysis.dropBeat shouldBe 0
    }

    test("drop : plus gros saut d'intensité vers une section intense, première à égalité") {
        val sections = listOf(
            MusicSection(0, 32, -20.0, 0.1),
            MusicSection(32, 64, -14.0, 0.5),
            MusicSection(64, 128, -8.0, 1.0),
            MusicSection(128, 160, -16.0, 0.3),
            MusicSection(160, 224, -8.0, 1.0),
        )
        MusicAnalyzer.findDrop(sections) shouldBe 160
        MusicAnalyzer.findDrop(sections.take(3)) shouldBe 64
        MusicAnalyzer.findDrop(listOf(MusicSection(0, 64, -10.0, 1.0))) shouldBe 0
    }

    test("musique depuis le début : la drop est la première assez tôt pour être dans le montage") {
        // Spitfire : intro calme, drop à 0:23, longue suite, montée puis seconde drop à 4:15, mieux notée.
        val bpm = 157.0
        val n = 824
        val sections = MusicAnalyzer.classify(
            listOf(
                MusicSection(0, 58, -11.2, 0.09),
                MusicSection(58, 94, -6.2, 0.64),
                MusicSection(94, 650, -5.8, 0.70),
                MusicSection(650, 666, -9.9, 0.11),
                MusicSection(666, 806, -5.7, 0.70),
                MusicSection(806, n, -44.9, 0.0),
            ),
            666,
        )
        val analysis = MusicAnalysis(
            Path("spitfire.mp3"), 315.seconds, bpm, List(n) { (it * 60.0 / bpm).seconds }, downbeatPhase = 0,
            beatEnergy = DoubleArray(n) { 1.0 }, beatAccent = DoubleArray(n) { 1.0 }, sections = sections, dropBeat = 666,
        )
        val early = MusicAnalyzer.fromStart(analysis, 60.seconds)
        early.dropBeat shouldBe 58
        early.sections[1].kind shouldBe SectionKind.DROP
        early.sections[0].kind shouldBe SectionKind.INTRO
        // Drop déjà dans le montage, ou aucun saut assez franc au début : rien ne change.
        MusicAnalyzer.fromStart(analysis, 10.minutes).dropBeat shouldBe 666
        MusicAnalyzer.fromStart(analysis, 10.seconds).dropBeat shouldBe 666
    }

    test("mesures du contenu après la drop : attaques par seconde par bande, part percussive") {
        // 120 BPM : une grosse caisse par temps (2/s) et un charleston entre deux (2/s), soit 4 attaques par seconde. Le
        // charleston de la boucle est un bruit blanc : il atteint aussi les basses (4/s mesurées, contre 2 de grosse caisse).
        val f = MusicAnalyzer.analyzeSamples(beatLoop(120.0, 40)).features!!
        f.bpm shouldBe (120.0 plusOrMinus 1.5)
        f.onsets shouldBe (4.5 plusOrMinus 1.0)
        f.lowOnsets shouldBe (3.5 plusOrMinus 1.5)
        // Rien que des percussions.
        (f.percussive > 0.7) shouldBe true
    }

    test("tempos variés") {
        listOf(90.0, 100.0, 120.0, 140.0, 150.0, 170.0).forEach { bpm ->
            withClue("$bpm BPM") { MusicAnalyzer.analyzeSamples(beatLoop(bpm, 40)).bpm shouldBe (bpm plusOrMinus 1.5) }
        }
    }

    test("tempo doublé : ramené à la noire seulement si rien ne bat entre deux temps lus et que la noire est aussi nette") {
        val fps = MusicAnalyzer.SAMPLE_RATE / 256.0
        // Autocorrélation de l'enveloppe au temps lu (décalage 30 trames, 172 BPM) et à la noire (60).
        fun r(beat: Double, half: Double) = DoubleArray(130) { lag -> when (lag) { 30 -> beat; 60 -> half; else -> 0.0 } }
        // « Lose Yourself » : 171 lus, rien entre deux temps lus dans aucune bande (−0,28), noire 0,97.
        MusicAnalyzer.halvesTempo(r(0.82, 0.80), 30, fps, between = -0.28) shouldBe true
        // « GO2 - Spitfire » : noire nette mais des attaques entre les temps (0,45) : vraiment rapide.
        MusicAnalyzer.halvesTempo(r(0.40, 0.35), 30, fps, between = 0.45) shouldBe false
        // « R2D2 » : presque rien entre les temps (0,02) ; même sans rien, sa noire est bien moins nette (0,73).
        MusicAnalyzer.halvesTempo(r(0.54, 0.39), 30, fps, between = 0.02) shouldBe false
        MusicAnalyzer.halvesTempo(r(0.54, 0.39), 30, fps, between = -0.3) shouldBe false
        // Sous 140 BPM, un tempo lu n'est jamais divisé (40 trames : 129 BPM).
        val slow = DoubleArray(130) { lag -> when (lag) { 40 -> 0.8; 80 -> 0.8; else -> -0.2 } }
        MusicAnalyzer.halvesTempo(slow, 40, fps, between = -0.5) shouldBe false
    }

    test("tempo lu quatre temps pour trois : ramené quand la grille à 3/4 prend bien plus de frappes") {
        val fps = MusicAnalyzer.SAMPLE_RATE / 256.0
        // Frappes toutes les [every] doubles croches d'un tempo, sur une minute.
        fun hits(bpm: Double, vararg every: Int) = DoubleArray((60 * fps).toInt()).also { out ->
            var at = 0
            var i = 0
            while (true) {
                val frame = (at * 15.0 / bpm * fps).toInt()
                if (frame >= out.size) break
                out[frame] = 1.0
                at += every[i++ % every.size]
            }
        }
        // « DRIP » : 120 BPM, frappes à 3-3-2 sur chaque noire doublée : lu 159.
        MusicAnalyzer.threeForFour(hits(120.0, 3, 1, 2, 2), fps, 158.84) shouldBe (120.0 plusOrMinus 0.7)
        // Vraiment 160, une frappe par temps ou par croche : gardé tel quel.
        MusicAnalyzer.threeForFour(hits(160.0, 4), fps, 159.87) shouldBe 159.87
        MusicAnalyzer.threeForFour(hits(160.0, 2), fps, 159.87) shouldBe 159.87
        // Plus court qu'une fenêtre : rien à mesurer.
        MusicAnalyzer.threeForFour(DoubleArray(500) { 1.0 }, fps, 159.0) shouldBe 159.0
    }

    test("rôles des sections : intro, montée vers la drop, creux, outro") {
        val sections = listOf(
            MusicSection(0, 32, -20.0, 0.10, rise = 1.0),
            // Mène à la drop : c'est une montée, même si son volume baisse (un riser perd ses basses).
            MusicSection(32, 64, -14.0, 0.50, rise = -3.0),
            MusicSection(64, 128, -6.0, 0.90),
            // Nettement en dessous de ses deux voisines : une respiration.
            MusicSection(128, 160, -16.0, 0.30),
            MusicSection(160, 192, -7.0, 0.85),
            MusicSection(192, 224, -22.0, 0.05),
        )
        MusicAnalyzer.classify(sections, dropBeat = 64).map { it.kind } shouldBe listOf(
            SectionKind.INTRO, SectionKind.BUILD_UP, SectionKind.DROP,
            SectionKind.BREAKDOWN, SectionKind.BODY, SectionKind.OUTRO,
        )
    }

    test("montée loin de la drop : il faut l'entendre monter") {
        fun kinds(rise: Double) = MusicAnalyzer.classify(
            listOf(
                MusicSection(0, 32, -8.0, 0.60),
                MusicSection(32, 64, -6.0, 0.90),
                MusicSection(64, 96, -14.0, 0.30, rise = rise),
                MusicSection(96, 128, -7.0, 0.85),
            ),
            dropBeat = 32,
        ).map { it.kind }

        // Une section calme qui grimpe de 4 dB vers plus intense est une montée ; sans pente, c'est un creux.
        kinds(4.0)[2] shouldBe SectionKind.BUILD_UP
        kinds(0.0)[2] shouldBe SectionKind.BREAKDOWN
    }

    test("premier temps de mesure repéré par l'accent") {
        val analysis = MusicAnalyzer.analyzeSamples(beatLoop(120.0, 30))
        analysis.bpm shouldBe (120.0 plusOrMinus 1.0)
        val period = 0.5
        val downbeats = analysis.beats.indices.filter { it % 4 == analysis.downbeatPhase }.map { analysis.beats[it].inWholeMicroseconds / 1e6 }
        downbeats.drop(1).take(6).forEach { t ->
            val beatIndex = Math.round((t - 0.25) / period).toInt()
            (beatIndex % 4) shouldBe 0
        }
    }

    test("saillance : la note de piano qui ressort, pas les notes régulières qui l'entourent") {
        // Intro au piano à 120 BPM : une petite note toutes les demi-temps, et une grosse note aux temps 6, 14, 22, 30.
        val sr = MusicAnalyzer.SAMPLE_RATE
        val out = FloatArray(sr * 20)
        fun note(at: Double, amp: Double, hz: Double) {
            val start = (at * sr).toInt()
            for (i in 0 until (0.4 * sr).toInt()) {
                if (start + i >= out.size) break
                out[start + i] += (sin(2 * PI * hz * i / sr) * amp * exp(-i / (0.15 * sr))).toFloat()
            }
        }
        val beats = List(36) { (0.25 + it * 0.5).seconds }
        for (k in 0 until 72) note(0.25 + k * 0.25, 0.04, 494.0)
        val loud = listOf(6, 14, 22, 30)
        loud.forEach { note(0.25 + it * 0.5, 0.6, 349.0) }
        val salience = MusicAnalyzer.salience(out, beats)
        loud.forEach { b -> withClue("temps $b") { (salience[b] >= MusicAnalyzer.SALIENT) shouldBe true } }
        beats.indices.filter { it !in loud && it > 0 }.forEach { b -> withClue("temps $b") { (salience[b] < MusicAnalyzer.SALIENT) shouldBe true } }
    }

    test("changement de son : un instrument qui entre et reste ressort, un bruit d'un seul temps non") {
        val random = Random(7)
        // 40 bandes en log ; temps 0 à 19 : un son grave ; à partir du temps 20, un son aigu s'ajoute et reste.
        // Temps 10 : un bruit isolé, aussi différent, qui ne dure pas.
        val mel = Array(40) { i ->
            DoubleArray(40) { k ->
                val base = 3.0 - k * 0.05 + random.nextDouble() * 0.05
                when {
                    i >= 20 && k > 25 -> base + 2.0
                    i == 10 && k in 10..15 -> base + 2.0
                    else -> base
                }
            }
        }
        val changes = MusicAnalyzer.timbreChanges(mel)
        (changes[20] >= MusicAnalyzer.SALIENT) shouldBe true
        changes[10] shouldBe 0.0
        changes.indices.filter { it != 20 }.forEach { i -> withClue("temps $i") { (changes[i] < MusicAnalyzer.SALIENT) shouldBe true } }
    }

    test("contretemps : une caisse claire entre les temps devient une frappe, pas le charleston") {
        val sr = MusicAnalyzer.SAMPLE_RATE
        val plain = beatLoop(120.0, 30)
        val snare = plain.copyOf()
        val random = Random(5)
        var t = 0.25 + 0.25
        while (t < 30) {
            val start = (t * sr).toInt()
            for (i in 0 until (0.06 * sr).toInt()) {
                if (start + i >= snare.size) break
                snare[start + i] += ((random.nextDouble() * 2 - 1) * 0.3 * exp(-i / (0.02 * sr))).toFloat()
            }
            // Un contretemps sur deux : le tempo reste celui de la grosse caisse.
            t += 1.0
        }
        val withSnare = MusicAnalyzer.analyzeSamples(snare)
        val withHats = MusicAnalyzer.analyzeSamples(plain)
        withSnare.bpm shouldBe (120.0 plusOrMinus 1.0)
        fun strongHalves(a: MusicAnalysis) = a.beats.indices.count(a::isHalfHit)
        // Le charleston est une attaque nette, mais bien moins marquée que les temps : pas une frappe.
        (strongHalves(withHats) <= 2) shouldBe true
        // Un temps sur deux porte une caisse claire en son milieu.
        (strongHalves(withSnare) >= withSnare.beats.size / 3) shouldBe true
        val hits = withSnare.hits(8, 24)
        hits.count { !it.onBeat } shouldBeGreaterThan 4
        hits.zipWithNext().forEach { (a, b) -> (a.at < b.at) shouldBe true }
    }
})
