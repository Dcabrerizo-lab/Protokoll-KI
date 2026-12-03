package de.protokollki.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class TokenAlignTest {
    private val tokens = arrayOf(" G", "uten", " Mor", "gen", ".", " Ja", ",", " gern", "e", ".")
    private val ts = floatArrayOf(0.1f, 0.2f, 0.4f, 0.5f, 0.6f, 3.0f, 3.1f, 3.3f, 3.4f, 3.5f)

    @Test
    fun tokensBecomeWordsWithOffset() {
        val w = TokenAlign.words(tokens, ts, null, 10f)
        assertEquals(listOf("Guten", "Morgen.", "Ja,", "gerne."), w.map { it.text })
        assertEquals(10.1f, w[0].start, 0.001f)
        assertEquals(13.0f, w[2].start, 0.001f)
    }

    @Test
    fun wordsAreGroupedBySpeakerAndRenumbered() {
        val w = TokenAlign.words(tokens, ts, null, 0f)
        val turns = listOf(Transcriber.Turn(0f, 1f, 5), Transcriber.Turn(2.8f, 4f, 2))
        val s = TokenAlign.segments(w, turns)
        assertEquals(2, s.size)
        assertEquals("Guten Morgen.", s[0].text)
        assertEquals(0, s[0].speakerId)
        assertEquals("Ja, gerne.", s[1].text)
        assertEquals(1, s[1].speakerId)
    }

    @Test
    fun wordsBetweenTurnsGoToNearestSpeaker() {
        val turns = listOf(Transcriber.Turn(0f, 1f, 0), Transcriber.Turn(5f, 6f, 1))
        assertEquals(0, TokenAlign.speakerAt(1.5f, turns))
        assertEquals(1, TokenAlign.speakerAt(4.2f, turns))
        assertEquals(0, TokenAlign.speakerAt(3f, emptyList()))
    }

    @Test
    fun singleStrayWordIsMergedIntoSurroundingSpeaker() {
        val w = listOf(
            TokenAlign.Word("Wir", 0f, 0.3f), TokenAlign.Word("teilen", 0.3f, 0.6f),
            TokenAlign.Word("die", 0.6f, 0.8f), TokenAlign.Word("Tour.", 0.8f, 1.2f),
        )
        // "die" fällt in einen winzigen Abschnitt eines anderen Sprechers
        val turns = listOf(Transcriber.Turn(0f, 0.6f, 0), Transcriber.Turn(0.6f, 0.8f, 1), Transcriber.Turn(0.8f, 2f, 0))
        val s = TokenAlign.segments(w, turns)
        assertEquals(1, s.size)
        assertEquals("Wir teilen die Tour.", s[0].text)
    }

    @Test
    fun windowsCutAtQuietPoints() {
        val win = TokenAlign.windows(60f) { from, _ -> from + 2f }
        assertEquals(listOf(0f to 17f, 17f to 34f, 34f to 51f, 51f to 60f), win)
        assertEquals(listOf(0f to 10f), TokenAlign.windows(10f) { a, _ -> a })
    }

    @Test
    fun separateSpaceTokenBeforeDigitsStartsNewWord() {
        val t = arrayOf(" am", " ", "1", "8", ".", " Dez", "ember", " um", " ", "1", "6", " Uhr")
        val ts = FloatArray(t.size) { it * 0.1f }
        assertEquals(listOf("am", "18.", "Dezember", "um", "16", "Uhr"), TokenAlign.words(t, ts, null, 0f).map { it.text })
    }

    @Test
    fun sortedLookupMatchesLinearSearch_onLongRecordings() {
        val rnd = kotlin.random.Random(3)
        // 3000 Abschnitte mit Lücken und direkt anschließenden Grenzen (wie nach planChunks)
        val turns = mutableListOf<Transcriber.Turn>()
        var t = 0.5f
        repeat(3000) {
            val len = 0.6f + rnd.nextFloat() * 20f
            turns += Transcriber.Turn(t, t + len, rnd.nextInt(6))
            t += len + if (rnd.nextBoolean()) 0f else rnd.nextFloat() * 3f
        }
        val lookup = TokenAlign.SortedTurns.of(turns)!!
        val probes = List(20_000) { rnd.nextFloat() * (t + 5f) } + turns.flatMap { listOf(it.start, it.end) } + listOf(0f, -1f)
        for (p in probes) assertEquals("t=$p", TokenAlign.speakerAt(p, turns), lookup.speakerAt(p))
        // überlappende/unsortierte Abschnitte: kein Schnellweg (Ergebnis wie bisher)
        assertEquals(null, TokenAlign.SortedTurns.of(listOf(Transcriber.Turn(0f, 5f, 0), Transcriber.Turn(3f, 6f, 1))))
    }

    @Test
    fun refinementMovesSentenceToSpeakerWithMatchingVoice() {
        // Drei Sätze; die Sprechererkennung schlägt den zweiten (Stimme A) fälschlich Sprecher 1 zu
        val w = listOf(
            TokenAlign.Word("Ich", 0f, 0.5f), TokenAlign.Word("beginne.", 0.5f, 1.5f),
            TokenAlign.Word("Und", 2f, 2.5f), TokenAlign.Word("weiter.", 2.5f, 3.5f),
            TokenAlign.Word("Gut", 4f, 4.5f), TokenAlign.Word("so.", 4.5f, 5.5f),
            TokenAlign.Word("Danke", 6f, 6.5f), TokenAlign.Word("auch.", 6.5f, 7.5f),
        )
        val turns = listOf(Transcriber.Turn(0f, 1.8f, 0), Transcriber.Turn(1.9f, 7.6f, 1))
        val voiceA = floatArrayOf(1f, 0f); val voiceB = floatArrayOf(0f, 1f)
        val spk = TokenAlign.refineSpeakers(w, turns, embed = { a, _ ->
            if (a < 3f) voiceA else voiceB
        })
        assertEquals(listOf(0, 0, 0, 0, 1, 1, 1, 1), spk.toList())
        val s = TokenAlign.segments(w, turns, renumber = false, speakers = spk)
        assertEquals(listOf("Ich beginne. Und weiter.", "Gut so. Danke auch."), s.map { it.text })
    }

    @Test
    fun refinementKeepsSingleSpeakerUntouched() {
        val w = listOf(TokenAlign.Word("Hallo.", 0f, 1.5f))
        val spk = TokenAlign.refineSpeakers(w, listOf(Transcriber.Turn(0f, 2f, 3)), embed = { _, _ -> floatArrayOf(1f) })
        assertEquals(listOf(3), spk.toList())
    }

    @Test
    fun refinementMergesSpeakersWithSameVoice() {
        // Sprechererkennung teilt eine Person in zwei Sprecher (0 und 2); Stimme gleich → zusammenlegen
        val w = listOf(
            TokenAlign.Word("Eins", 0f, 0.5f), TokenAlign.Word("zwei.", 0.5f, 1.5f),
            TokenAlign.Word("Drei", 2f, 2.5f), TokenAlign.Word("vier.", 2.5f, 3.5f),
            TokenAlign.Word("Fünf", 4f, 4.5f), TokenAlign.Word("sechs.", 4.5f, 5.5f),
        )
        val turns = listOf(Transcriber.Turn(0f, 1.8f, 0), Transcriber.Turn(1.9f, 3.8f, 1), Transcriber.Turn(3.9f, 5.8f, 2))
        val voiceA = floatArrayOf(1f, 0.05f); val voiceA2 = floatArrayOf(1f, 0.1f); val voiceB = floatArrayOf(0f, 1f)
        val embed = { a: Float, _: Float -> if (a in 1.9f..3.8f) voiceB else if (a < 1.9f) voiceA else voiceA2 }
        val spk = TokenAlign.refineSpeakers(w, turns, embed = embed)
        assertEquals(2, spk.distinct().size)
        assertEquals(spk[0], spk[4])
        // Vorgegebene Teilnehmerzahl 3: nichts zusammenlegen
        val keep = TokenAlign.refineSpeakers(w, turns, embed = embed, minSpeakers = 3)
        assertEquals(3, keep.distinct().size)
    }

    @Test
    fun boundaryErrorDoesNotMergeShortVoice() {
        // Folgesitzung: die Diarisierung gibt Sprecher 2 einen Satz der Moderation (Stimme A) mit. Sein Mittelwert
        // ähnelt dadurch A – ohne vorheriges Zuordnen würde die kurze Stimme C mit A zusammengelegt.
        val w = listOf(
            TokenAlign.Word("Willkommen", 0f, 0.7f), TokenAlign.Word("heute.", 0.8f, 1.5f),
            TokenAlign.Word("Wir", 2f, 2.7f), TokenAlign.Word("schauen.", 2.8f, 3.5f),
            TokenAlign.Word("Wie", 4f, 4.7f), TokenAlign.Word("aus?", 4.8f, 5.5f),
            TokenAlign.Word("Ich", 6f, 6.7f), TokenAlign.Word("warte.", 6.8f, 7.5f),
            TokenAlign.Word("Gut", 8f, 8.7f), TokenAlign.Word("so.", 8.8f, 9.5f),
        )
        val turns = listOf(Transcriber.Turn(0f, 1.8f, 0), Transcriber.Turn(1.9f, 3.8f, 1),
            Transcriber.Turn(3.9f, 7.8f, 2), Transcriber.Turn(7.9f, 9.8f, 0))
        val a = floatArrayOf(1f, 0f); val b = floatArrayOf(0f, -1f); val c = floatArrayOf(0.3f, 0.954f)
        val embed = { from: Float, _: Float -> when { from < 1.9f || from > 7.9f || from in 3.9f..5.6f -> a; from < 3.9f -> b; else -> c } }
        val spk = TokenAlign.refineSpeakers(w, turns, embed = embed)
        assertEquals(3, spk.distinct().size)
        assertEquals(spk[0], spk[4])        // "Wie … aus?" gehört zur Moderation
        assertEquals(2, spk[6])             // "Ich warte." bleibt eigene Stimme
    }

    @Test
    fun silentGapsAreFoundAndFilledWithoutDuplicates() {
        fun w(t: String, a: Float) = TokenAlign.Word(t, a, a + 0.3f)
        val words = listOf(w("Meine", 0.2f), w("Einschätzung.", 0.6f), w("Bis", 3.0f), w("zum", 3.4f))
        // Lücke zwischen 0,9 s und 3,0 s und am Ende (3,7 bis 5 s), kurze Pausen zählen nicht
        val gaps = TokenAlign.silentGaps(words, 0f, 5f)
        assertEquals(2, gaps.size)
        assertEquals(0.9f, gaps[0].first, 1e-4f); assertEquals(3.0f, gaps[0].second, 1e-4f)
        assertEquals(3.7f, gaps[1].first, 1e-4f); assertEquals(5.0f, gaps[1].second, 1e-4f)
        assertEquals(emptyList<Pair<Float, Float>>(), TokenAlign.silentGaps(words.take(2), 0f, 1.5f))
        // nachträglich erkannt: Randwörter doppelt („Einschätzung.“ davor, „bis zum“ danach) und außerhalb
        val heard = listOf(w("Einschätzung", 0.62f), w("Frau", 1.2f), w("Schmidt", 1.6f), w("beantragt", 2.1f),
            w("bis", 2.6f), w("zum", 2.75f), w("Pflegekasse", 3.3f))
        val filled = TokenAlign.fillGap(words, 0.9f to 3.0f, heard)
        assertEquals(listOf("Meine", "Einschätzung.", "Frau", "Schmidt", "beantragt", "Bis", "zum"), filled.map { it.text })
        assertEquals(words, TokenAlign.fillGap(words, 0.9f to 3.0f, emptyList()))
    }

    @Test
    fun unknownNameAfterAddressIsHeardAgain() {
        // wie im Testszenario mit Lärm: „Sehr gut. Herr Wart, ne? Kümmern Sie sich … Ordnung.“
        val t = listOf("Sehr", "gut.", "Herr", "Wart,", "ne?", "Kümmern", "Sie", "sich", "um", "Ordnung.", "Danke.")
        val words = t.mapIndexed { i, x -> TokenAlign.Word(x, 30f + i * 0.5f, 30.4f + i * 0.5f) }
        val known = { w: String -> Vocabulary.nameFor(w, listOf("Becker", "Wagner")) != null }
        assertEquals(listOf(3), TokenAlign.unknownAddressed(words, known))
        // bekannte oder klanglich passende Namen, Kleingeschriebenes und „Herr.“ am Satzende lösen nichts aus
        val other = listOf("Frau", "Böcker,", "Herr", "Wagner", "Frau", "kommt", "Herr.", "Neu")
            .mapIndexed { i, x -> TokenAlign.Word(x, i.toFloat(), i + 0.4f) }
        assertEquals(emptyList<Int>(), TokenAlign.unknownAddressed(other, known))

        val pieces = TokenAlign.contextPieces(words, 3)
        assertEquals(3, pieces.size)
        assertEquals(30.7f, pieces[0].first, 1e-3f)     // ab „Herr“ bis Ende Folgesatz
        assertEquals(35.2f, pieces[0].second, 1e-3f)
        assertEquals(29.7f, pieces[1].first, 1e-3f)     // ab „Sehr“
        assertEquals(32.7f, pieces[2].second, 1e-3f)    // bis „ne?“

        fun heard(vararg x: Pair<String, Float>) = x.map { TokenAlign.Word(it.first, it.second, it.second + 0.45f) }
        val resolve = { w: String -> Vocabulary.nameFor(w, listOf("Becker", "Wagner")) }
        // zweites Hinhören „Herr Wagner,“ an derselben Stelle: ersetzt „Wart,“ und das überdeckte „ne?“
        val fixed = TokenAlign.nameFromSecondHearing(words, 3, heard("Herr" to 31.1f, "Wagner," to 31.7f, "kümmern" to 32.4f), resolve)!!
        assertEquals("Sehr gut. Herr Wagner, Kümmern Sie sich um Ordnung. Danke.", fixed.joinToString(" ") { it.text })
        // klanglich nahe („Wartner“) wird zum Namen aus dem Wörterbuch
        val near = TokenAlign.nameFromSecondHearing(words, 3, heard("Herr" to 31.0f, "Wartner," to 31.4f), resolve)!!
        assertEquals("Wagner,", near[3].text)
        // anderer Name, andere Stelle oder kein „Herr“: nichts
        assertEquals(null, TokenAlign.nameFromSecondHearing(words, 3, heard("Er" to 31.0f, "warten," to 31.5f), resolve))
        assertEquals(null, TokenAlign.nameFromSecondHearing(words, 3, heard("Herr" to 33.0f, "Wagner" to 33.5f), resolve))
        assertEquals(null, TokenAlign.nameFromSecondHearing(words, 3, heard("Herr" to 31.0f, "Matz" to 31.5f), resolve))
    }

    @Test
    fun titleBeforeSpeakerChangeMovesToNextSegment() {
        // Grenzfehler: „Herr“ noch beim Vorredner, „Wagner, …“ beim nächsten Sprecher
        val t = listOf("Ersatzwagen.", "Herr", "Wagner,", "klären", "Sie?")
        val words = t.mapIndexed { i, x -> TokenAlign.Word(x, i.toFloat(), i + 0.5f) }
        val turns = listOf(Transcriber.Turn(0f, 1.9f, 0), Transcriber.Turn(1.9f, 5f, 1))
        val s = TokenAlign.segments(words, turns)
        assertEquals(listOf("Ersatzwagen.", "Herr Wagner, klären Sie?"), s.map { it.text })
        assertEquals(1f, s[1].start, 1e-4f)
        // allein stehendes „Frau“ und Titel mitten im Beitrag bleiben, wo sie sind
        val w2 = listOf("Frau", "Becker", "kommt.").mapIndexed { i, x -> TokenAlign.Word(x, i.toFloat(), i + 0.5f) }
        assertEquals(listOf("Frau", "Becker kommt."),
            TokenAlign.segments(w2, listOf(Transcriber.Turn(0f, 0.9f, 0), Transcriber.Turn(0.9f, 5f, 1))).map { it.text })
    }

    @Test
    fun turnWindowsFollowSpeakersWithoutOverlap() {
        val w = TokenAlign.turnWindows(listOf(0f to 3f, 3.5f to 10f, 10.1f to 70f), totalSec = 71f)
        assertEquals(0f, w[0].first, 1e-4f)
        assertEquals(3.2f, w[0].second, 1e-4f)
        assertEquals(3.3f, w[1].first, 1e-4f)                 // Pause 3,0–3,5: Mitte nicht überschritten
        assertEquals(10.05f, w[1].second, 1e-4f)
        assertEquals(10.05f, w[2].first, 1e-4f)
        assertEquals(25f, w[2].second - w[2].first, 1e-3f)     // lange Abschnitte in Stücke ≤ 25 s
        assertEquals(70.2f, w.last().second, 1e-4f)
        w.zipWithNext().forEach { (a, b) -> org.junit.Assert.assertTrue(a.second <= b.first + 1e-4f) }
    }

    @Test
    fun turnWindows_longMonologueCutAtQuietPoint() {
        // Leisester Punkt 3 s nach Beginn des Suchbereichs (15–25 s nach Fensterbeginn)
        val w = TokenAlign.turnWindows(listOf(0f to 60f), totalSec = 61f, quietest = { a, _ -> a + 3f })
        assertEquals(3, w.size)
        assertEquals(listOf(0f to 18f, 18f to 36f), w.take(2))
        assertEquals(36f, w[2].first, 1e-4f)
        assertEquals(60.2f, w[2].second, 1e-4f)
        w.forEach { org.junit.Assert.assertTrue(it.second - it.first <= TokenAlign.WINDOW_MAX + 1e-3f) }
        // leisester Punkt außerhalb des Suchbereichs wird begrenzt
        val v = TokenAlign.turnWindows(listOf(0f to 40f), totalSec = 41f, quietest = { _, _ -> 2f })
        assertEquals(15f, v[0].second, 1e-4f)
    }

    @Test
    fun joinOverlapping_keepsOverlappingSpeechInOneWindow() {
        val turns = listOf(
            Transcriber.Turn(0f, 3f, 0), Transcriber.Turn(3f, 5f, 1),      // Überlappung (auf null Abstand geschnitten)
            Transcriber.Turn(5.6f, 9f, 0), Transcriber.Turn(9.05f, 12f, 2), // fast ohne Pause
            Transcriber.Turn(12.5f, 14f, 1),
        )
        assertEquals(listOf(0f to 5f, 5.6f to 12f, 12.5f to 14f), TokenAlign.joinOverlapping(turns))
        assertEquals(5, TokenAlign.joinOverlapping(turns, minGap = 0f).size)
    }
}
