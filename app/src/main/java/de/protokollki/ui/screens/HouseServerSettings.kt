package de.protokollki.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.i18n.tr
import de.protokollki.transfer.HouseServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Einstellungen → Hausserver: optional einen eigenen Server im Haus koppeln. Ohne Kopplung (Standard)
 * wertet das Handy wie immer selbst aus.
 */
@Composable
fun HouseServerGroup() {
    val cfg by HouseServer.config.collectAsStateWithLifecycle()
    val pending by HouseServer.pendingLink.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var reachable by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(pending) { pending?.let { link = it; HouseServer.pendingLink.value = null } }
    LaunchedEffect(cfg?.url, cfg?.enabled) {
        reachable = if (cfg?.enabled == true) withContext(Dispatchers.IO) { HouseServer.isReady() } else null
    }

    SettingsGroup(tr("Hausserver (optional)")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val c = cfg
            if (c == null) {
                Text(
                    tr("Hat Ihre Einrichtung einen eigenen Protokoll-KI-Server, kann das Handy Aufnahmen im Hausnetz dorthin schicken: schneller und genauer, die Daten bleiben im Haus. Ohne Server wertet das Handy wie gewohnt selbst aus."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    tr("QR-Code auf der Verwaltungsseite des Servers mit der Kamera scannen oder den Link hier einfügen:"),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = link, onValueChange = { link = it.trim() }, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, placeholder = { Text("protokollki://pair?…") },
                    leadingIcon = { Icon(Icons.Filled.Dns, contentDescription = null) },
                    shape = RoundedCornerShape(16.dp),
                )
                val parsed = remember(link) { runCatching { HouseServer.parseLink(link) }.getOrNull() }
                if (parsed != null && parsed.code.isBlank()) {
                    OutlinedTextField(
                        value = code, onValueChange = { v -> code = v.filter { it.isDigit() }.take(6) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Kopplungscode")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        shape = RoundedCornerShape(16.dp),
                    )
                }
                Button(
                    enabled = !busy && link.isNotBlank(),
                    onClick = {
                        busy = true; message = null
                        scope.launch {
                            message = withContext(Dispatchers.IO) {
                                runCatching {
                                    val l = HouseServer.parseLink(link)
                                    HouseServer.pair(l, if (l.code.isBlank()) code else l.code)
                                    null
                                }.getOrElse { e -> e.message?.let { tr(it) } ?: tr("Kopplung fehlgeschlagen") }
                            }
                            busy = false
                            if (message == null) link = ""
                        }
                    },
                ) { Text(if (busy) tr("Kopple …") else tr("Koppeln")) }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(c.name.ifBlank { tr("Hausserver") }, style = MaterialTheme.typography.titleMedium)
                        Text(
                            when {
                                !c.enabled -> tr("Nur Handy: Der Server wird nicht genutzt.")
                                reachable == true -> tr("Automatisch: Server erreichbar, neue Aufnahmen werden dort ausgewertet.")
                                reachable == false -> tr("Automatisch: Server gerade nicht erreichbar, das Handy wertet selbst aus.")
                                else -> tr("Automatisch: prüfe Verbindung …")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = c.enabled, onCheckedChange = { HouseServer.setEnabled(it) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Auch unterwegs über 4G/5G"), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            tr("Braucht eine VPN-Verbindung ins Hausnetz (z. B. WireGuard der FritzBox). Eine Stunde Aufnahme sind rund 15 MB Datenvolumen (komprimiert gesendet)."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = c.allowMobile, enabled = c.enabled, onCheckedChange = { HouseServer.setAllowMobile(it) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Geschützter Modus") + if (c.group.isNotBlank()) " (${c.group})" else "",
                            style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (c.groupProtected) tr("Dieses Handy gehört zu einem Gremium: immer geschützt.")
                            else tr("Für vertrauliche Gremien wie MAV oder Betriebsrat: Das Ergebnis kommt mit einem Schlüssel verschlüsselt zurück, den nur dieses Handy kennt. Der Server speichert nichts."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = c.isProtected, enabled = c.enabled && !c.groupProtected,
                        onCheckedChange = { HouseServer.setProtectedMode(it) })
                }
                Text(
                    tr("Bei jeder Auswertung prüft die App selbst, ob der Server erreichbar ist. Ist die Verbindung zu langsam oder lange weg, rechnet das Handy automatisch selbst. Schalter aus = immer nur am Handy."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Entkoppeln nur nach Rückfrage: erneutes Koppeln braucht einen neuen Code der Verwaltung
                var confirmUnpair by remember { mutableStateOf(false) }
                OutlinedButton(onClick = { confirmUnpair = true }) { Text(tr("Entkoppeln")) }
                if (confirmUnpair) androidx.compose.material3.AlertDialog(
                    onDismissRequest = { confirmUnpair = false },
                    title = { Text(tr("Hausserver entkoppeln?")) },
                    text = { Text(tr("Das Handy wertet danach wieder selbst aus. Zum erneuten Koppeln brauchen Sie einen neuen QR-Code von der Verwaltungsseite des Servers.")) },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmUnpair = false; HouseServer.unpair() }) { Text(tr("Entkoppeln")) } },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmUnpair = false }) { Text(tr("Abbrechen")) } },
                )
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
