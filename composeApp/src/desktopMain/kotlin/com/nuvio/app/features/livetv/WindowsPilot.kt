package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.xmltv.DesktopXmltvDecoder
import java.io.File
import java.time.Instant

internal object WindowsPilot {
    val started = System.nanoTime()
    var engine = "Rust"
        private set
    private val log by lazy {
        File(System.getenv("LOCALAPPDATA"), "NuvioRustTest/performance.log")
    }

    fun configure(args: Array<String>) {
        if ("--kotlin" in args) engine = "Kotlin"
        System.setProperty("nuvio.autosync.mp4edits.rust", if (engine == "Rust" && "--rust-mp4-edits" in args) "on" else "off")
        System.setProperty("nuvio.autosync.matroskaheaderindex.rust", if (engine == "Rust" && "--rust-matroska-header" in args) "on" else "off")
        System.setProperty("nuvio.autosync.matroskatrackrows.rust", if (engine == "Rust") "on" else "off")
        System.setProperty("nuvio.autosync.charsetscan.rust", if (engine == "Rust" && "--rust-charset-scan" in args) "on" else "off")
        System.setProperty("nuvio.autosync.groupedreply.rust", if (engine == "Rust" && "--rust-grouped-reply" in args) "on" else "off")
        System.setProperty("nuvio.autosync.delayfinalization.rust", if (engine == "Rust" && "--rust-delay-finalization" in args) "on" else "off")
        System.setProperty("nuvio.autosync.referenceprep.experimental", if (engine == "Rust" && "--rust-reference-preparation" in args) "on" else "off")
        for (key in listOf("m3u", "xmltv", "xmltv.guide", "srt", "vtt", "ass", "ttml", "autosync.coarse", "autosync.match", "autosync.timeline", "autosync.ranking", "autosync.fine", "autosync.centers", "autosync.localshift", "autosync.summary", "autosync.delayvalidation", "autosync.timing", "autosync.coverage", "autosync.sweep", "autosync.unitactivity", "autosync.sampledcandidates", "autosync.sampledvotes", "autosync.textboundaries", "autosync.arrowtiming", "autosync.asstiming", "autosync.referencegroups", "autosync.assoutput", "autosync.arrowoutput", "autosync.indexedassdialogue", "autosync.referenceaffinity", "autosync.asstypeset", "autosync.externalcueorder", "autosync.encodingwords", "autosync.cuetext", "autosync.arrowparser", "autosync.webvttparser", "autosync.matroskamarker", "autosync.matroskacuerows", "autosync.mp4samplewalk", "autosync.matroskatimeline", "autosync.assscan", "autosync.ttmlparser", "autosync.referenceprep")) {
            System.setProperty("nuvio.$key.rust", if (engine == "Rust") "on" else "off")
        }
    }

    fun load(name: String) {
        val exe = System.getProperty("jpackage.app-path")
        if (exe == null) System.loadLibrary(name)
        else System.load(File(File(exe).parentFile, "app/$name.dll").absolutePath)
    }

    @Synchronized
    fun record(event: String, backend: String, before: Long) {
        val micros = (System.nanoTime() - before) / 1000
        runCatching {
            val runtime = Runtime.getRuntime()
            val heap = (runtime.totalMemory() - runtime.freeMemory()) / 1048576
            val cpu = ProcessHandle.current().info().totalCpuDuration().orElse(null)?.toMillis()
            log.parentFile.mkdirs()
            if (log.length() > 2097152) log.outputStream().close()
            log.appendText("${Instant.now()} $event $backend elapsed_us=$micros cpu_total_ms=$cpu heap_MiB=$heap\n")
        }
    }

    fun verify() {
        val playlist = "#EXTM3U\n#EXTINF:-1 tvg-id=\"one\",Demo\nhttps://example.org/test.m3u8\n"
        val xml = """<tv><channel id="one"><display-name>Demo</display-name></channel><programme channel="one" start="20260101000000 +0000" stop="20260101010000 +0000"><title>A &amp; B</title></programme></tv>"""
        val start = 1767225600000L
        val end = start + 7200000
        val channels = DesktopM3uParser.parse(playlist, null)
        check(channels.size == 1 && channels == parseM3uPlaylistKotlin(playlist, null))
        val guide = DesktopXmltvGuideParser.parse(xml, start, end)
        check(guide.programsByEpgKey.isNotEmpty() && guide == parseXmltvGuideKotlin(xml, start, end))
        check(DesktopXmltvDecoder.decode("A &amp; B") == "A & B")
        val srt = "1\n00:00:01,100 --> 00:00:03,000\n<i>Hello</i> &amp; welcome"
        val expected = com.nuvio.app.features.player.parseSrtKotlin(srt)
        val parsed = com.nuvio.app.features.player.PlayerSubtitleCueParser.parse(srt)
        check(expected.size == 1 && parsed == expected)
        val vtt = "WEBVTT\n\nNOTE Ignore this\n\ncue-id\n00:01.000 --> 00:03.250 line:90%\n<v Speaker>Hello &amp; welcome"
        val expectedVtt = com.nuvio.app.features.player.parseVttKotlin(vtt)
        val parsedVtt = com.nuvio.app.features.player.PlayerSubtitleCueParser.parse(vtt)
        val parsedDownload = com.nuvio.app.features.player.PlayerSubtitleCueParser.parseFromText(vtt, "sample.vtt")
        check(expectedVtt.size == 1 && parsedVtt == expectedVtt && parsedDownload == expectedVtt)
        val ass = "[Events]\nFormat: Start,End,Text\nDialogue: 0:00:02.50,0:00:04.00,{\\an8}Hello\\NWorld"
        val expectedAss = com.nuvio.app.features.player.parseAssKotlin(ass)
        val subtitleParser = com.nuvio.app.features.player.PlayerSubtitleCueParser
        check(expectedAss.size == 1 && subtitleParser.parse(ass, "sample.ass") == expectedAss)
        check(subtitleParser.parse(ass, "sample.ssa") == expectedAss)
        check(subtitleParser.parseFromText(ass, "sample.ass").isEmpty())
        val ttml = """<tt><body><p begin="00:00:01:15" end="3200ms">Hello<br/>world</p></body></tt>"""
        val expectedTtml = com.nuvio.app.features.player.parseTtmlKotlin(ttml)
        check(expectedTtml.size == 1 && subtitleParser.parse(ttml, "sample.ttml") == expectedTtml)
        check(subtitleParser.parse(ttml, "sample.dfxp") == expectedTtml)
        check(subtitleParser.parseFromText(ttml, "sample.ttml").isEmpty())
        com.nuvio.app.features.autosync.verifyCoarseActivityPilot()
        com.nuvio.app.features.autosync.verifyCoarseSweepPilot()
        com.nuvio.app.features.autosync.verifyCueMatcherPilot()
        com.nuvio.app.features.autosync.verifyActivityTimelinePilot()
        com.nuvio.app.features.autosync.verifyUnitActivityPilot()
        com.nuvio.app.features.autosync.verifySampledCandidatesPilot()
        com.nuvio.app.features.autosync.verifySampledVotesPilot()
        com.nuvio.app.features.autosync.verifyTextBoundariesPilot()
        com.nuvio.app.features.autosync.verifyArrowTimingPilot()
        com.nuvio.app.features.autosync.verifyAssTimingPilot()
        com.nuvio.app.features.autosync.verifyReferenceGroupsPilot()
        com.nuvio.app.features.autosync.verifyAssOutputPilot()
        com.nuvio.app.features.autosync.verifyArrowOutputPilot()
        com.nuvio.app.features.autosync.verifyIndexedAssDialoguePilot()
        com.nuvio.app.features.autosync.verifyReferenceAffinityPilot()
        com.nuvio.app.features.autosync.verifyAssTypesetPilot()
        com.nuvio.app.features.autosync.verifyExternalCueOrderPilot()
        com.nuvio.app.features.autosync.verifySubtitleEncodingWordsPilot()
        com.nuvio.app.features.autosync.verifyCueTextPilot()
        com.nuvio.app.features.autosync.verifyAutoSyncArrowParserPilot()
        com.nuvio.app.features.autosync.verifyMatroskaMarkerPilot()
        com.nuvio.app.features.autosync.verifyMatroskaCueRowsPilot()
        com.nuvio.app.features.autosync.verifyMp4SampleWalkPilot()
        com.nuvio.app.features.autosync.verifyMp4SubtitleEditsPilot()
        com.nuvio.app.features.autosync.verifyMatroskaHeaderIndexPilot()
        com.nuvio.app.features.autosync.verifyMatroskaTrackRowsPilot()
        com.nuvio.app.features.autosync.verifyMatroskaTimelinePilot()
        com.nuvio.app.features.autosync.verifyAutoSyncAssScanPilot()
        com.nuvio.app.features.autosync.verifyAutoSyncTtmlPilot()
        com.nuvio.app.features.autosync.verifySubtitleCharsetScanPilot()
        com.nuvio.app.features.autosync.verifyGroupedReplyPilot()
        com.nuvio.app.features.autosync.verifyDelayFinalizationPilot()
        com.nuvio.app.features.autosync.verifyReferencePreparationPilot()
        com.nuvio.app.features.autosync.verifyReferenceTimingPilot()
        com.nuvio.app.features.autosync.verifyCoarseRankingPilot()
        com.nuvio.app.features.autosync.verifyFineActivityPilot()
        com.nuvio.app.features.autosync.verifyCueMatchCentersPilot()
        com.nuvio.app.features.autosync.verifyLocalShiftPilot()
        com.nuvio.app.features.autosync.verifyCueMatchSummaryPilot()
        com.nuvio.app.features.autosync.verifyDelaySegmentValidationPilot()
        com.nuvio.app.features.autosync.verifyCueTimingApplicationPilot()
        com.nuvio.app.features.autosync.verifyStructuralCoveragePilot()
        record("self-check-passed", engine, started)
    }
}

