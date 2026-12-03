plugins {
    kotlin("jvm") version "2.3.0"
    application
}
repositories { mavenCentral() }
dependencies {
    implementation("org.json:json:20240303")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")   // eigene Vorlagen (TemplateStore)
}
val app = "../../../app/src/main/java"
sourceSets {
    main {
        kotlin {
            srcDir("src")
            srcDir(app)
            include("de/protokollki/eval/**", "de/protokollki/hoststub/**",
                "de/protokollki/engine/ProtocolGenerator.kt", "de/protokollki/engine/TranscriptRules.kt",
                "de/protokollki/engine/DateResolver.kt", "de/protokollki/engine/Language.kt",
                "de/protokollki/i18n/Texts.kt", "de/protokollki/i18n/EnTexts.kt", "de/protokollki/i18n/EnEditTexts.kt",
                "de/protokollki/engine/EnglishRules.kt", "de/protokollki/engine/EnglishProtocol.kt",
                "de/protokollki/engine/Vocabulary.kt", "de/protokollki/engine/Fachkorrektur.kt", "de/protokollki/engine/Branchenwortschatz.kt", "de/protokollki/data/Model.kt",
                "de/protokollki/data/CustomTemplates.kt", "de/protokollki/data/Branche.kt",
                "de/protokollki/data/Approval.kt", "de/protokollki/data/DecisionRegister.kt",
                "de/protokollki/engine/MeetingContext.kt", "de/protokollki/i18n/EnDatenschutzTexts.kt",
                "de/protokollki/i18n/EnFachTexts.kt", "de/protokollki/i18n/EnFreigabeTexts.kt",
                "de/protokollki/i18n/EnTextsFassungen.kt", "de/protokollki/i18n/EnTextsKomfort.kt")
        }
    }
}
application { mainClass.set("de.protokollki.eval.MainKt") }
tasks.named<JavaExec>("run") { workingDir = rootDir.resolve("../../..") }
