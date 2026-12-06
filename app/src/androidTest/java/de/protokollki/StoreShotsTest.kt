package de.protokollki

import android.graphics.Bitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.protokollki.data.AppSettings
import de.protokollki.data.Branche
import de.protokollki.data.Folder
import de.protokollki.data.FolderStore
import de.protokollki.data.MeetingRepository
import de.protokollki.data.meetingFromJson
import de.protokollki.engine.ModelManager
import de.protokollki.team.TeamMembership
import de.protokollki.team.TeamRepository
import de.protokollki.team.TeamSession
import de.protokollki.team.TeamState
import de.protokollki.team.TeamTransport
import de.protokollki.testutil.TestEnv
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/**
 * Bildschirmfotos für den Play Store (scripts/e2e/storeshots.sh): erfundene Beispieldaten aus
 * scripts/store/demo_data.py, echte Oberfläche der App. Kein Teil der normalen Testläufe.
 */
@RunWith(AndroidJUnit4::class)
class StoreShotsTest {
    private val dir = File(TestEnv.context.filesDir, "store").apply { deleteRecursively(); mkdirs() }

    private val seed = object : ExternalResource() {
        override fun before() {
            TestEnv.awaitNoBusyMeeting()
            TestEnv.resetAppState()
            ModelManager.selectSet(TestEnv.notInstalledSet().id)
            TestEnv.forceModelsInstalledFlag(true)
            AppSettings.update { it.withBranche(Branche.of("SOZIAL")).copy(organization = "Wohngruppe Sonnenhof") }
            val data = JSONObject(TestEnv.testContext.assets.open("store-demo.json").bufferedReader().readText())
            // Ordner der Sprachnotizen (Frau Meier, MAV …) wie in der App angelegt
            val fs = data.getJSONArray("folders")
            for (i in 0 until fs.length()) fs.getJSONObject(i).let {
                FolderStore.ensure(Folder(id = it.getString("id"), name = it.getString("name"), type = it.getString("type"),
                    createdAt = it.optLong("createdAt")))
            }
            val ms = data.getJSONArray("meetings")
            for (i in 0 until ms.length()) MeetingRepository.save(meetingFromJson(ms.getJSONObject(i)))
            seedTeam(data.getJSONObject("team"))
        }

        override fun after() {
            TestEnv.resetAppState()
            runCatching { FolderStore.clear() }
            TeamRepository.teams.forEach { TeamRepository.leave(it.teamId) }
            TeamRepository.setInboxEnabled(TestEnv.context, false)
        }
    }

    private fun seedTeam(t: JSONObject) {
        val me = t.getString("me")
        val members = t.getJSONArray("members")
        val idle = object : TeamTransport {
            override fun sync(since: Int) = 200 to JSONObject().put("records", JSONArray()).put("seq", 100).put("role", "edit").put("inbox", true)
                .put("members", JSONArray().apply { for (i in 0 until members.length()) members.getJSONArray(i).let { put(JSONObject().put("id", it.getString(0)).put("role", it.getString(1))) } })
            override fun put(rid: String, blob: String, base: Int) = 200 to JSONObject().put("seq", base + 1)
        }
        val st = TeamState()
        st.inbox = true
        st.role = "edit"
        st.seq = 100
        fun rec(id: String, o: JSONObject) { st.records[id] = o; st.server[id] = o; st.seqs[id] = 1 }
        rec("team", JSONObject().put("kind", "team").put("name", t.getString("name")))
        for (i in 0 until members.length()) members.getJSONArray(i).let { rec("m-${it.getString(0)}", JSONObject().put("kind", "member").put("name", it.getString(2))) }
        st.members = (0 until members.length()).map { members.getJSONArray(it).let { a -> de.protokollki.team.TeamMember(a.getString(0), a.getString(1), false) } }
        val now = System.currentTimeMillis()
        t.getJSONArray("tasks").let { a ->
            for (i in 0 until a.length()) a.getJSONArray(i).let {
                rec("t-demo$i", JSONObject().put("kind", "task").put("text", it.getString(0)).put("owner", it.getString(1)).put("due", it.getString(2))
                    .put("done", it.getBoolean(3)).put("doneBy", if (it.getBoolean(3)) it.getString(1) else "").put("meetingTitle", it.getString(4))
                    .put("createdAt", now - (10 - i) * 60_000L))
            }
        }
        rec("p-demo", JSONObject().put("kind", "protocol").put("title", "Teamsitzung Wohngruppe Sonnenhof").put("date", now - 3_600_000)
            .put("sharedBy", "Anna Berger").put("overview", "Dienstplan, Weihnachtsfeier und Neuaufnahme besprochen."))
        t.getJSONArray("messages").let { a ->
            for (i in 0 until a.length()) a.getJSONArray(i).let {
                rec("n-demo$i", JSONObject().put("kind", "msg").put("from", it.getString(0)).put("text", it.getString(1)).put("to", JSONArray())
                    .put("sentAt", it.getLong(2)))
            }
        }
        val m = TeamMembership(listOf("https://haus.local:8765"), "00", "0123456789abcdef", de.protokollki.team.TeamCrypto.newTeamKey(), me, "demo", "edit", t.getString("name"))
        TeamRepository.addLocal(TeamSession(m, st, idle))
        TeamRepository.setInboxEnabled(TestEnv.context, true)
        // alles bis auf die letzte Nachricht gelesen: Zahl am Symbol
        TeamRepository.entry(m.teamId)?.seenAt = 0
    }

    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:org.junit.Rule
    val rules: RuleChain = RuleChain.outerRule(seed).around(composeRule)

    private fun exists(m: SemanticsMatcher) = runCatching { composeRule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    private fun waitFor(m: SemanticsMatcher, ms: Long = 15_000) = composeRule.waitUntil(ms) { exists(m) }
    private fun tab(label: String) = hasText(label, substring = true) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun shot(name: String) {
        composeRule.waitForIdle()
        Thread.sleep(900)
        val bmp: Bitmap = TestEnv.instrumentation.uiAutomation.takeScreenshot()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        TestEnv.log("Bildschirmfoto $name: ${bmp.width}x${bmp.height}")
    }

    // Klick über die Semantik: Karten können unter der Schaltfläche „Neue Aufnahme“ liegen (ein Tipp würde aufnehmen)
    private fun click(m: SemanticsMatcher) { waitFor(m); composeRule.onNode(m).performSemanticsAction(SemanticsActions.OnClick) }

    private fun back() { composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; composeRule.waitForIdle() }

    @Test
    fun storeScreenshots() {
        try { allShots() } catch (e: Throwable) { runCatching { shot("fehler") }; throw e }
    }

    private fun scrollTo(m: SemanticsMatcher) {
        composeRule.waitForIdle()
        runCatching { composeRule.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(m) }
        waitFor(m)
    }

    private fun allShots() {
        // 1 Startseite
        waitFor(hasText("Teamsitzung Wohngruppe Sonnenhof"))
        shot("01-start")
        // 2 Protokoll
        click(hasText("Teamsitzung Wohngruppe Sonnenhof") and hasClickAction())
        waitFor(hasContentDescription("Mehr"), 30_000)
        Thread.sleep(600)
        shot("02-protokoll")
        // 3 Aufgaben der Besprechung (unterhalb des Kopfes: hinscrollen)
        click(tab("Aufgaben"))
        scrollTo(hasText("Dienstplan Januar erstellen"))
        shot("03-aufgaben")
        // 4 Transkript mit Sprechern
        click(tab("Transkript"))
        scrollTo(hasText("Wir haben heute drei Punkte", substring = true))
        shot("04-transkript")
        back()
        // 5 Sprachnotiz (Vermerk mit Aufgabe)
        scrollTo(hasText("Hausbesuch Frau Meier"))
        click(hasText("Hausbesuch Frau Meier") and hasClickAction())
        waitFor(hasContentDescription("Mehr"), 30_000)
        Thread.sleep(600)
        shot("05-notiz")
        back()
        // 6 Ordner je Klient/in: Verlauf von Frau Meier
        scrollTo(hasTestTag("homeFolders"))
        click(hasTestTag("homeFolders"))
        click(hasTestTag("folder_Frau Meier"))
        waitFor(hasText("Rückruf Pflegekasse", substring = true))
        Thread.sleep(600)
        shot("06-ordner")
        back(); back()
        // Aufgaben aller Besprechungen
        click(hasText("Aufgaben ·", substring = true) and hasClickAction())
        Thread.sleep(600)
        shot("09-alle-aufgaben")
        click(hasText("Besprechungen", substring = true) and hasClickAction())
        // 6 Teambereich: gemeinsame Aufgaben
        click(hasContentDescription("Team", substring = true))
        click(hasText("Wohngruppe Sonnenhof") and hasClickAction())
        waitFor(hasText("Getränke für die Weihnachtsfeier bestellen"))
        shot("07-team")
        // 7 Team-Postfach
        click(tab("Postfach"))
        waitFor(hasText("Dienstplan ist in Arbeit", substring = true))
        shot("10-postfach")
        back(); back()
        // 8 Datenschutz (Einstellungen → Datenschutz)
        click(hasContentDescription("Einstellungen") or (hasText("Einstellungen") and hasClickAction()))
        click(hasTestTag("settingsSection_datenschutz"))
        scrollTo(hasText("So schützt Protokoll KI Ihre Daten"))
        Thread.sleep(400)
        shot("08-datenschutz")
    }
}
