package dev.highlights.export

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class FriendVoicesTest : FunSpec({
    /** Vecteur proche de [base] : même voix, autre phrase. */
    fun near(base: FloatArray, seed: Int): FloatArray {
        val r = Random(seed)
        return FloatArray(base.size) { base[it] + (r.nextFloat() - 0.5f) * 0.3f }
    }
    val a = FloatArray(16) { if (it < 8) 1f else 0f }
    val b = FloatArray(16) { if (it >= 8) 1f else 0f }

    test("regroupement : deux voix bien distinctes, le plus bavard reçoit la première couleur") {
        val embeddings = listOf(near(a, 1), near(b, 2), near(a, 3), near(b, 4), near(b, 5))
        val seconds = listOf(2.0, 3.0, 2.0, 3.0, 3.0)
        val clusters = VoiceClusters.cluster(embeddings, seconds, threshold = 0.5, maxGroups = 4)
        clusters.centroids.size shouldBe 2
        clusters.labels.toList() shouldBe listOf(1, 0, 1, 0, 0)
        VoiceClusters.nearest(a, clusters.centroids) shouldBe 1
    }

    test("regroupement : jamais plus d'amis que maxGroups, un groupe trop court rejoint le plus proche") {
        val c = FloatArray(16) { if (it % 2 == 0) 1f else -1f }
        val clusters = VoiceClusters.cluster(listOf(near(a, 1), near(b, 2), near(c, 3)), listOf(5.0, 5.0, 5.0), threshold = 0.9, maxGroups = 2)
        clusters.centroids.size shouldBe 2
        val short = VoiceClusters.cluster(listOf(near(a, 1), near(a, 2), near(b, 3)), listOf(4.0, 4.0, 0.5), threshold = 0.9, maxGroups = 4)
        short.centroids.size shouldBe 1
    }

    test("bancs de filtres : 98 fenêtres pour 1 s, 80 bandes, moyenne de chaque bande retirée") {
        val tone = FloatArray(16000) { (0.3 * sin(2 * PI * 440 * it / 16000.0)).toFloat() }
        val feats = KaldiFbank().compute(tone)
        feats.size shouldBe 98 * KaldiFbank.BINS
        (0 until 98).sumOf { feats[it * KaldiFbank.BINS + 10].toDouble() } shouldBe (0.0 plusOrMinus 1e-3)
    }

    val model = Path.of("../config/models/wespeaker-voxceleb-resnet34-LM.onnx")
    test("empreinte d'une voix : 256 valeurs avec le modèle WeSpeaker téléchargé").config(enabledIf = { model.isRegularFile() }) {
        val tone = FloatArray(32000) { (0.2 * sin(2 * PI * 180 * it / 16000.0) + 0.05 * sin(2 * PI * 900 * it / 16000.0)).toFloat() }
        SpeakerEmbedder(model).use { e ->
            val v = e.embed(tone)
            v.size shouldBe 256
            v.sum() shouldNotBe 0f
        }
    }
})
