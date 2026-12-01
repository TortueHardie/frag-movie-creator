package dev.highlights.editing.story

import dev.highlights.core.model.TimeRange
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Sous-titres mot à mot : de la transcription datée mot par mot (`whisper-cli` en JSON complet) à des phrases entières.
 *
 * Avant, whisper rendait des morceaux de 18 caractères (`-ml 18`) : une phrase coupée en quatre sous-titres
 * (« défense, enfin en » / « attaque, sauf qu'ils » …), et sur la piste du chat plusieurs amis dans un même morceau
 * (« - Bien joué. - Mort. - Bien joué les »). Ici une phrase s'arrête sur sa ponctuation finale, sur le tiret par
 * lequel whisper marque qu'un autre parle, ou sur une pause : jamais au milieu, et jamais deux personnes ensemble.
 */
object CaptionWords {
    /** Silence entre deux mots au-delà duquel la phrase est finie (whisper ne met pas toujours de point). */
    val PAUSE = 700.milliseconds

    /** Une phrase de plus de mots que ça est coupée à sa virgule la plus centrale, sinon à sa plus longue pause. */
    const val MAX_WORDS = 14

    /** La phrase reste à l'écran un peu après son dernier mot. */
    val HOLD = 600.milliseconds

    /** Durée d'affichage minimale d'une phrase : un mot seul (« NICE ») doit pouvoir se lire. */
    val MIN_SHOWN = 1200.milliseconds

    /** Tolérance autour d'une prise de parole détectée pour qu'un mot compte comme dit. */
    private val SLACK = 250.milliseconds

    /** Durée minimale prise pour un mot de durée nulle, quand on mesure s'il recouvre de la parole. */
    private val MIN_WORD = 100.milliseconds

    /** Mots d'un segment : ceux datés par whisper, sinon le texte réparti sur le segment au prorata des lettres. */
    fun words(segment: Caption): List<CaptionWord> = segment.words.ifEmpty { spread(segment) }

    /**
     * Mots du texte de [c] répartis sur sa durée, chacun au prorata de sa longueur (filtre de FFmpeg : pas d'instant par
     * mot), à [SPREAD_PER_WORD] par mot au plus depuis son début : le filtre rend des segments bien plus longs que la
     * phrase (« Merci. » d'un ami sur 8 s, resté 8 s à l'écran : vidéo des réactions du 29/11).
     */
    fun spread(c: Caption): List<CaptionWord> {
        val texts = c.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (texts.isEmpty()) return emptyList()
        val length = minOf(c.range.length, SPREAD_PER_WORD * texts.size)
        val total = texts.sumOf { it.length + 1 }.toDouble()
        var acc = 0
        return texts.map { t ->
            val from = c.range.start + length * (acc / total)
            acc += t.length + 1
            CaptionWord(TimeRange(from, c.range.start + length * (acc / total)), t)
        }
    }

    /** Durée maximale d'un mot réparti par [spread] (débit lent : deux à trois mots par seconde). */
    val SPREAD_PER_WORD = 400.milliseconds

    /**
     * Phrases des segments de whisper, dans l'ordre : une phrase finit sur « . ! ? … », avant le tiret qui annonce une
     * autre voix (« - Bien joué. - Mort. »), ou sur une pause de plus de [PAUSE]. Une phrase reste entière, sauf au-delà
     * de [MAX_WORDS] mots (whisper enchaîne parfois une minute sans ponctuation).
     */
    fun sentences(segments: List<Caption>): List<Caption> {
        val out = mutableListOf<Caption>()
        var current = mutableListOf<CaptionWord>()
        var loud = false
        fun flush() {
            if (current.isNotEmpty()) out += split(current).map { line(it, loud) }
            current = mutableListOf()
            loud = false
        }
        for (segment in segments.sortedBy { it.range.start }) {
            for (w in words(segment)) {
                val marker = w.text.startsWith("-") && w.text.none { it.isLetterOrDigit() }
                val dashed = !marker && w.text.length > 1 && w.text.startsWith("-") && w.text[1].isLetter()
                val previous = current.lastOrNull()
                val ended = previous != null &&
                    (previous.text.trimEnd('"', '»', ')').lastOrNull() in Captions.SENTENCE_END || w.range.start - previous.range.end > PAUSE)
                if (marker || dashed || ended) flush()
                if (marker) continue
                current += if (dashed) w.copy(text = w.text.drop(1)) else w
                loud = loud || segment.loud
            }
        }
        flush()
        return out
    }

    private fun line(words: List<CaptionWord>, loud: Boolean) =
        Caption(TimeRange(words.first().range.start, maxOf(words.first().range.start, words.last().range.end)), words.joinToString(" ") { it.text }, loud = loud, words = words)

    /** Coupe une phrase trop longue : à la virgule la plus proche du milieu, sinon à la plus longue pause. */
    private fun split(words: List<CaptionWord>): List<List<CaptionWord>> {
        if (words.size <= MAX_WORDS) return listOf(words)
        val middle = words.size / 2.0
        val commas = (1 until words.size).filter { words[it - 1].text.endsWith(",") }
        val cut = commas.minByOrNull { kotlin.math.abs(it - middle) }
            ?: (1 until words.size).maxBy { words[it].range.start - words[it - 1].range.end }
        return split(words.take(cut)) + split(words.drop(cut))
    }

    /**
     * Garde ce qui a vraiment été dit, comme [Captions.clean] mais phrase par phrase : sans description de son
     * (« *Bruit de feu* », « [Musique] »), sans hallucination connue, sans réplique du jeu ([ignore], la phrase entière),
     * sans texte sans lettre, sans répétition rapprochée ; et, si la parole a été détectée ([speech] non vide), seulement
     * les phrases dont au moins la moitié des mots tombent dans une prise de parole. Sans détection de la voix par
     * whisper (ses instants par mot seraient faux avec elle), c'est ce qui écarte ce qu'il invente sur le silence.
     */
    fun clean(lines: List<Caption>, speech: List<TimeRange>, ignore: List<String> = emptyList()): List<Caption> {
        val around = speech.map { TimeRange((it.start - SLACK).coerceAtLeast(Duration.ZERO), it.end + SLACK) }
        val kept = lines.mapNotNull { line ->
            val words = withoutSoundTags(line.words).filter { w -> w.text.any { it.isLetterOrDigit() } }
            if (words.none { w -> w.text.any { it.isLetter() } }) return@mapNotNull null
            val text = words.joinToString(" ") { it.text }
            val lower = text.lowercase(Locale.ROOT)
            if (Captions.HALLUCINATIONS.any { it in lower }) return@mapNotNull null
            if (ignore.isNotEmpty() && Captions.emphasized(words.map { it.text }, ignore).any { it }) return@mapNotNull null
            if (around.isNotEmpty()) {
                val spoken = words.count { w ->
                    val probe = TimeRange(w.range.start, maxOf(w.range.end, w.range.start + MIN_WORD))
                    around.any { it.isWithin(probe) && minOf(it.end, probe.end) > maxOf(it.start, probe.start) }
                }
                if (spoken * 2 < words.size) return@mapNotNull null
            }
            line(words, line.loud).copy(speaker = line.speaker, voice = line.voice)
        }
        return Captions.withoutRepeats(kept)
    }

    /** Retire les mots d'une description de son : entre astérisques, crochets ou parenthèses, et les notes de musique. */
    private fun withoutSoundTags(words: List<CaptionWord>): List<CaptionWord> {
        val out = mutableListOf<CaptionWord>()
        var closing: Char? = null
        for (w in words) {
            val t = w.text
            if (closing != null) {
                if (t.trimEnd('.', ',', '!', '?').endsWith(closing)) closing = null
                continue
            }
            val open = when (t.firstOrNull()) { '*' -> '*'; '[' -> ']'; '(' -> ')'; else -> null }
            if (open != null) {
                if (!(t.length > 1 && t.trimEnd('.', ',', '!', '?').endsWith(open))) closing = open
                continue
            }
            if ('♪' in t) continue
            out += w
        }
        return out
    }

    /**
     * Corrige l'orthographe des mots ([Captions.respell], mêmes règles) en gardant leurs instants : une forme de plusieurs
     * mots (« sun sex ») devient un seul mot, dit du début du premier à la fin du dernier.
     */
    fun respell(lines: List<Caption>, spelling: Map<String, List<String>>): List<Caption> {
        if (spelling.isEmpty()) return lines
        val rules = spelling.flatMap { (right, heard) -> heard.map { h -> Captions.WORD.findAll(h).map { Captions.normalize(it.value) }.toList() to right } }
            .filter { it.first.isNotEmpty() }
            .sortedByDescending { it.first.size }
        return lines.map { line ->
            val keys = line.words.map { Captions.normalize(it.text) }
            val out = mutableListOf<CaptionWord>()
            var i = 0
            while (i < line.words.size) {
                val rule = rules.firstOrNull { (seq, _) -> i + seq.size <= keys.size && seq.indices.all { keys[i + it] == seq[it] } }
                if (rule == null) { out += line.words[i]; i++; continue }
                val first = line.words[i]
                val last = line.words[i + rule.first.size - 1]
                val lead = first.text.takeWhile { !it.isLetterOrDigit() }
                val tail = last.text.takeLastWhile { !it.isLetterOrDigit() }
                out += CaptionWord(TimeRange(first.range.start, maxOf(first.range.start, last.range.end)), lead + rule.second + tail)
                i += rule.first.size
            }
            line.copy(text = out.joinToString(" ") { it.text }, words = out)
        }
    }

    /** Un mot dure au moins ça quand ses instants sont repris ([retimed]). */
    private val MIN_SPOKEN = 120.milliseconds

    /** Distance maximale à laquelle le début d'une phrase est recalé sur le début de la voix détectée. */
    val SNAP = 1000.milliseconds

    /**
     * Répare les instants des mots que whisper rend mal : sans sa détection de la voix, le début d'un segment tombe sur
     * une seconde ronde et ses premiers mots ont souvent tous le même instant, de durée nulle (partie du 22/11 :
     * « Quel est le main ? » quatre mots à 25,000 s, « Elle est en dessous, à gauche… » huit mots à 9,000 s). Une
     * phrase qui commence hors de la parole détectée ([speech]) est recalée sur le début de la prise de parole suivante
     * (à moins de [SNAP]) ; puis les mots d'une même salve d'instants sont étalés jusqu'au mot daté suivant, au prorata
     * de leur longueur : ils apparaissent l'un après l'autre au lieu d'un bloc.
     */
    fun retimed(lines: List<Caption>, speech: List<TimeRange>): List<Caption> = lines.map { line ->
        if (line.words.isEmpty()) return@map line
        val words = line.words.toMutableList()
        val first = words.first().range.start
        if (speech.isNotEmpty() && speech.none { first >= it.start && first <= it.end }) {
            val next = speech.map { it.start }.filter { it > first && it - first <= SNAP }.minOrNull()
            val limit = words.drop(1).firstOrNull { it.range.start > first }?.range?.start ?: words.last().range.end
            if (next != null && next < limit) words[0] = words[0].copy(range = TimeRange(next, maxOf(next, words[0].range.end)))
        }
        var i = 0
        while (i < words.size) {
            var j = i + 1
            while (j < words.size && words[j].range.start <= words[i].range.start) j++
            if (j - i > 1 || words[i].range.length < MIN_SPOKEN) {
                val from = words[i].range.start
                val to = if (j < words.size) words[j].range.start else maxOf(words[j - 1].range.end, from + MIN_SPOKEN * (j - i))
                val total = (i until j).sumOf { words[it].text.length + 1 }.toDouble()
                var acc = 0
                for (k in i until j) {
                    val s = from + (to - from) * (acc / total)
                    acc += words[k].text.length + 1
                    words[k] = words[k].copy(range = TimeRange(s, maxOf(s, from + (to - from) * (acc / total))))
                }
            }
            i = j
        }
        line(words, line.loud).copy(speaker = line.speaker, voice = line.voice)
    }

    /**
     * Temps d'affichage : la phrase apparaît avec son premier mot et reste [HOLD] après le dernier (au moins
     * [MIN_SHOWN]), sans déborder sur la phrase suivante de la même voix.
     */
    fun timed(lines: List<Caption>): List<Caption> {
        val sorted = lines.sortedBy { it.range.start }
        return sorted.mapIndexed { i, c ->
            val start = c.words.firstOrNull()?.range?.start ?: c.range.start
            val last = c.words.lastOrNull()?.range?.end ?: c.range.end
            var end = maxOf(last + HOLD, start + MIN_SHOWN)
            sorted.getOrNull(i + 1)?.let { next -> end = minOf(end, maxOf(last, next.range.start)) }
            c.copy(range = TimeRange(start, maxOf(start, end)))
        }
    }
}
