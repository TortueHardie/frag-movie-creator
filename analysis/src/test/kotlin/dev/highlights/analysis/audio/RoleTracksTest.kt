package dev.highlights.analysis.audio

import dev.highlights.core.analysis.AnalysisContext
import dev.highlights.core.analysis.DetectorParams
import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegResult
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import dev.highlights.core.model.AudioRole
import dev.highlights.core.model.AudioStream
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.RoleSpan
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.WindowGrid
import dev.highlights.core.progress.ProgressReporter
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RoleTracksTest : FunSpec({
    /** FFmpeg qui note les commandes reçues et ne lit rien. */
    class Recorder : FfmpegService {
        val commands = mutableListOf<List<String>>()
        override suspend fun probe(file: Path): MediaInfo = error("inutile")
        override suspend fun run(command: FfmpegCommand, stdout: StdoutHandler, onStderrLine: ((String) -> Unit)?): FfmpegResult {
            commands += command.args
            return FfmpegResult(0, Duration.ZERO, emptyList())
        }
        override suspend fun runProbe(command: FfmpegCommand, stdout: StdoutHandler): FfmpegResult = error("inutile")
    }

    fun context(recorder: Recorder, vararg streams: Pair<String, List<RoleSpan>>) = MediaInfo(
        path = Path.of("partie.mp4"), sizeBytes = 0, duration = 10.minutes,
        audio = streams.mapIndexed { i, (title, spans) -> AudioStream(i + 1, i, "aac", 2, 48000, title, spans = spans) },
    ).let { AnalysisContext(it, WindowGrid(1.seconds, 500.milliseconds, it.duration), recorder, Path.of("."), ProgressReporter.NONE) }

    fun span(from: Duration, to: Duration, role: AudioRole) = RoleSpan(TimeRange(from, to), role)

    test("rien que des voix : pas de tirs cherchés dans le micro") {
        val recorder = Recorder()
        GameSoundsDetectorFactory().create("tirs", DetectorParams.EMPTY).analyze(context(recorder, "Microphone" to emptyList(), "Chat" to emptyList())).isMissing shouldBe true
        recorder.commands shouldBe emptyList()
    }

    test("noms justes : le micro est lu directement, comme avant") {
        val recorder = Recorder()
        VoiceActivityDetectorFactory().create("voix", DetectorParams.EMPTY).analyze(context(recorder, "Gaming" to emptyList(), "Microphone" to emptyList()))
        recorder.commands.single() shouldContainInOrder listOf("-map", "0:a:1", "-af", "silencedetect=n=-50.0dB:d=0.800")
    }

    test("micro qui change de piste : les deux sont lues, chacune à son tour") {
        val recorder = Recorder()
        VoiceActivityDetectorFactory().create("voix", DetectorParams.EMPTY).analyze(
            context(
                recorder,
                "Chat" to listOf(span(Duration.ZERO, 2.minutes, AudioRole.CHAT), span(2.minutes, 10.minutes, AudioRole.MIC)),
                "SteelSeries Sonar - Microphone" to listOf(span(Duration.ZERO, 2.minutes, AudioRole.MIC), span(2.minutes, 10.minutes, AudioRole.CHAT)),
            ),
        )
        val graph = recorder.commands.single().let { it[it.indexOf("-filter_complex") + 1] }
        graph shouldContain "[0:a:1]volume=0:enable='not(gte(t,0.000)*lt(t,120.000))'"
        graph shouldContain "[0:a:0]volume=0:enable='not(gte(t,120.000)*lt(t,600.000))'"
        graph shouldContain "silencedetect"
    }
})
