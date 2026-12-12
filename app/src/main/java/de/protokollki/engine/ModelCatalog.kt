package de.protokollki.engine

import android.app.ActivityManager
import android.content.Context

/** Eine herunterladbare Datei. Bei Archiven werden nur [extract] übernommen. */
data class ModelFile(
    val url: String,
    val target: String,                 // Dateiname/Ordner unter models/
    val bytes: Long,                    // Download-Größe
    val extract: Map<String, String> = emptyMap(),  // Pfad im Archiv -> Zieldatei
    /**
     * Dieselben Zieldateien einzeln und entpackt (Release models-v1 dieses Projekts). Wird zuerst
     * versucht: kein minutenlanges Entpacken auf dem Handy, und jede Datei lässt sich fortsetzen.
     * Schlägt das fehl, wird das Archiv geladen und entpackt.
     */
    val direct: List<String> = emptyList(),
    /** Optional: wird mitgeladen, fehlt sie (ältere Installation), gilt das Paket trotzdem als vollständig. */
    val optional: Boolean = false,
)

/** Ein Paket aus Spracherkennung + Sprachmodell, passend zur Geräteleistung. */
data class ModelSet(
    val id: String,
    val label: String,
    val fitsFor: String,                // passende Handys, wird in Klammern angezeigt
    val description: String,
    val minRamGb: Double,
    val whisperPrefix: String,          // z. B. "turbo" -> turbo-encoder.int8.onnx
    val whisper: ModelFile,
    val llm: ModelFile,
    val llmContext: Int,
    val noThink: Boolean = false,       // Qwen3-Hybridmodelle: Denkmodus abschalten
) {
    val displayName get() = "$label ($fitsFor)"

    val downloadBytes get() = whisper.bytes + llm.bytes + ModelCatalog.common.sumOf { it.bytes }
}

object ModelCatalog {
    private const val GH = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
    private const val HF = "https://huggingface.co"
    const val MIRROR = "https://github.com/Dcabrerizo-lab/Protokoll-KI/releases/download/models-v1"

    /**
     * SHA-256 der Modelldateien (gleich im Spiegel und in den sherpa-Archiven; Quelle: GitHub-Release models-v1).
     * Gleiche Tabelle wie pkpc/catalog.py SHA256 (P2026-12-38).
     */
    val SHA256: Map<String, String> = mapOf(
        "base-decoder.int8.onnx" to "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
        "base-encoder.int8.onnx" to "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
        "base-tokens.txt" to "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
        "parakeet-decoder.int8.onnx" to "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5",
        "parakeet-encoder.int8.onnx" to "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479",
        "parakeet-joiner.int8.onnx" to "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98",
        "parakeet-tokens.txt" to "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
        "pyannote-segmentation-3-0.int8.onnx" to "d582f4b4c6b48205de7e0643c57df0df5615a3c176189be3fc461e9d18827b5d",
        "pyannote-segmentation-3-0.onnx" to "220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079",
        "small-decoder.int8.onnx" to "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee",
        "small-encoder.int8.onnx" to "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9",
        "small-tokens.txt" to "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
        "turbo-decoder.int8.onnx" to "20accd02388482eb3a46bd615631adfdc85e1eb2c7db9ea3f02a40ffe6b81547",
        "turbo-encoder.int8.onnx" to "b02dcdf54f348741e93fe732b67d933c8dcb6735655f710640143081db38878b",
        "turbo-tokens.txt" to "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
    )

    /** true, wenn keine Prüfsumme bekannt ist oder sie stimmt */
    fun sha256Ok(name: String, file: java.io.File): Boolean {
        val want = SHA256[name] ?: return true
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) } == want
    }

    /**
     * Sprechererkennung: volle Genauigkeit (fp32) statt int8. Die int8-Fassung fand bei Nachhall und
     * Fernmikrofon oft gar keine Sprache (alles bei einem Sprecher); auf 18 Testszenarien sank der
     * Zuordnungsfehler mit fp32 + CAM++ von 23 % auf 6 %, Sprecherzahl 17/18 statt 7/18 exakt.
     */
    const val SEGMENTATION = "pyannote-segmentation-3-0.onnx"
    const val EMBEDDING = "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
    /** Clustering-Schwelle für [EMBEDDING] (stabil zwischen 0,45 und 0,75). */
    const val CLUSTER_THRESHOLD = 0.6f

    /** Versatz der 10-s-Segmentierungsfenster (sherpa-Standard 0,1). 0,2 halbiert Fenster und Embeddings
     *  und war an den Testszenarien gleich gut oder genauer (scripts/bench, --seg model.onnx@0.2). */
    const val SEGMENTATION_SHIFT = 0.2f
    /** Stimmprofile bleiben beim bisherigen Modell, damit gespeicherte Profile weiter passen. */
    const val VOICE_EMBEDDING = "wespeaker_en_voxceleb_resnet34_LM.onnx"

    /**
     * Sprachverbesserung bei Lärm ([SpeechEnhancer]): DPDFNet-Grundmodell (Apache-2.0, Ceva), 8,8 MB.
     * Optional, damit bestehende Installationen nicht neu laden müssen (ohne Datei wird nicht entrauscht).
     */
    const val ENHANCER = "dpdfnet_baseline.onnx"

    /** Sprechererkennung, für alle Pakete gleich. */
    val common = listOf(
        ModelFile(
            url = "$GH/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2",
            target = "segmentation",
            bytes = 6_958_444,
            extract = mapOf("sherpa-onnx-pyannote-segmentation-3-0/model.onnx" to SEGMENTATION),
            direct = listOf(SEGMENTATION),
        ),
        ModelFile(
            url = "$GH/speaker-recongition-models/$EMBEDDING",
            target = EMBEDDING,
            bytes = 29_596_979,
        ),
        ModelFile(
            url = "$GH/speaker-recongition-models/$VOICE_EMBEDDING",
            target = VOICE_EMBEDDING,
            bytes = 26_530_550,
        ),
        ModelFile(
            url = "$GH/speech-enhancement-models/$ENHANCER",
            target = ENHANCER,
            bytes = 8_791_035,
            optional = true,
        ),
    )

    private fun whisper(name: String, bytes: Long) = ModelFile(
        url = "$GH/asr-models/sherpa-onnx-whisper-$name.tar.bz2",
        target = "whisper-$name",
        bytes = bytes,
        extract = listOf("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt").associate {
            "sherpa-onnx-whisper-$name/$name-$it" to "$name-$it"
        },
        direct = listOf("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt").map { "$name-$it" },
    )

    /**
     * NVIDIA Parakeet TDT 0.6B v3 (25 europäische Sprachen, auch Deutsch, mit Satzzeichen und
     * Zeitstempeln je Wort). Auf deutschen Testbesprechungen gleich genau wie Whisper large-v3-turbo,
     * aber etwa 7-mal schneller, weil lange Fenster am Stück verarbeitet werden.
     */
    private val parakeet = ModelFile(
        url = "$GH/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
        target = "parakeet-v3",
        bytes = 487_211_443,
        extract = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt").associate {
            "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/$it" to "parakeet-$it"
        },
        direct = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt").map { "parakeet-$it" },
    )

    /**
     * Optionales Zusatzpaket „Fachbegriffe genauer“: Whisper small (int8, 80 Mel-Bänder) für die akustische
     * Nachprüfung unsicherer Fachbegriffe ([FachNachpruefung]). Nur Encoder, Decoder und Tokenizer
     * (Spiegel models-v1, sonst Archiv von sherpa-onnx). Messung: Fachbegriffe klar 88 → 97 %, Lärm 82 → 94 %.
     */
    const val FACH_PREFIX = "small"
    val fach = whisper(FACH_PREFIX, 112_442_483L + 262_226_114L + 816_730L)

    /** Zusatzpaket nur auf Geräten ab 8 GB RAM (melden ca. 6,9–7,3 GB): Whisper braucht zusätzlich ~0,5 GB. */
    const val FACH_MIN_RAM_GB = 6.5

    val sets = listOf(
        ModelSet(
            id = "ultra",
            label = "Ultra",
            fitsFor = "z. B. Galaxy S24 Ultra, S25 Ultra, Pixel 9 Pro · ab 12 GB RAM",
            description = "Höchste Qualität. Parakeet-Spracherkennung und Qwen3 8B.",
            minRamGb = 10.5,
            whisperPrefix = "parakeet",
            whisper = parakeet,
            llm = ModelFile(
                url = "$HF/Qwen/Qwen3-8B-GGUF/resolve/main/Qwen3-8B-Q4_K_M.gguf",
                target = "Qwen3-8B-Q4_K_M.gguf",
                bytes = 5_027_783_488,
            ),
            llmContext = 16384,
            noThink = true,
        ),
        ModelSet(
            id = "premium",
            label = "Premium",
            fitsFor = "z. B. Galaxy S23, S23+, S24, Pixel 8 · 8 GB RAM",
            description = "Sehr gute Qualität, schnell. Parakeet-Spracherkennung und Qwen3 4B.",
            minRamGb = 6.5,   // Galaxy S23/S23+ melden 6,9 GB
            whisperPrefix = "parakeet",
            whisper = parakeet,
            // Q4_0 statt Q4_K_M (28.11.): gleiche Qualität (je 2 Bewertungsläufe), rund 10 % kürzere Antworten,
            // 116 MB kleiner; S23+ lange Besprechung 558 statt 740 s
            llm = ModelFile(
                url = "$HF/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_0.gguf",
                target = "Qwen3-4B-Instruct-2507-Q4_0.gguf",
                bytes = 2_375_000_000,
            ),
            llmContext = 16384,
        ),
        ModelSet(
            id = "standard",
            label = "Standard",
            fitsFor = "z. B. Galaxy A54, A55, Pixel 6a · 6 GB RAM",
            description = "Gute Qualität. Parakeet-Spracherkennung und Qwen3 4B (kürzerer Kontext).",
            minRamGb = 5.0,
            whisperPrefix = "parakeet",
            whisper = parakeet,
            // Gleiche Datei wie Premium (Q4_0, 29.11.): A54 lange Besprechung 834 statt 1087 s mit Q3_K_M,
            // freier RAM min. 1,9 GB; Qualität von Q4_0 mindestens wie Q3_K_M. Nur kleinerer Kontext.
            llm = ModelFile(
                url = "$HF/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_0.gguf",
                target = "Qwen3-4B-Instruct-2507-Q4_0.gguf",
                bytes = 2_375_000_000,
            ),
            llmContext = 8192,
        ),
        ModelSet(
            id = "kompakt",
            label = "Kompakt",
            fitsFor = "ältere Handys · 4 GB RAM",
            description = "Schnell und sparsam. Parakeet-Spracherkennung und Qwen2.5 1.5B.",
            minRamGb = 0.0,
            whisperPrefix = "parakeet",
            whisper = parakeet,
            llm = ModelFile(
                url = "$HF/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
                target = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                bytes = 1_117_320_736,
            ),
            llmContext = 8192,
        ),
    )

    fun byId(id: String?) = sets.firstOrNull { it.id == id }

    fun totalRamGb(context: Context): Double {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return info.totalMem / 1024.0 / 1024.0 / 1024.0
    }

    /** Empfohlenes Paket nach Arbeitsspeicher (8-GB-Handys melden ca. 7,3 GB, 12-GB-Handys ca. 11 GB). */
    fun recommended(context: Context): ModelSet {
        val ram = totalRamGb(context)
        return sets.first { ram >= it.minRamGb }
    }
}
