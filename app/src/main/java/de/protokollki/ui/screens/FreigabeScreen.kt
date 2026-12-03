package de.protokollki.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.protokollki.data.ApprovalStatus
import de.protokollki.data.Freigabe
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingRepository
import de.protokollki.data.SignatureEntry
import de.protokollki.data.Signer
import de.protokollki.i18n.tr
import de.protokollki.i18n.trf
import de.protokollki.ui.components.formatDateShort
import de.protokollki.ui.components.formatTime
import java.io.ByteArrayOutputStream

/*
 * Freigabe und Unterschrift (Logik: data/Freigabe.kt): Status, Unterschriften je Rolle der Vorlage
 * (Finger oder Stift auf dem Bildschirm), Freigeben und ausdrücklich Zurücknehmen.
 */

/** Status in Worten für die Oberfläche. */
fun approvalStatusLabel(status: String): String = when (status) {
    ApprovalStatus.ZUR_FREIGABE -> tr("Zur Freigabe")
    ApprovalStatus.FREIGEGEBEN -> tr("Freigegeben")
    else -> tr("Entwurf")
}

internal fun formatStamp(ms: Long): String = "${formatDateShort(ms)}, ${formatTime(ms)}"

/** Hinweis oben im Protokoll, sobald es zur Freigabe liegt oder freigegeben ist. */
@Composable
fun FreigabeBanner(m: Meeting, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val a = m.approval
    if (a.status == ApprovalStatus.ENTWURF) return
    val locked = a.status == ApprovalStatus.FREIGEGEBEN
    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth().testTag("approvalBanner"),
        colors = CardDefaults.cardColors(
            containerColor = if (locked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer,
        ),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (locked) Icons.Filled.Lock else Icons.Filled.Draw, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(approvalStatusLabel(a.status), style = MaterialTheme.typography.titleSmall)
                Text(
                    if (locked) trf("Freigegeben am {0} – Bearbeiten gesperrt", formatStamp(a.at))
                    else trf("{0} von {1} Unterschriften", a.signatures.size, Freigabe.roles(m.templateChoice.signatures).size),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** Ganze Ansicht „Freigabe & Unterschrift“. */
@Composable
fun FreigabeDialog(m: Meeting, onDismiss: () -> Unit, onOpenHistory: () -> Unit) {
    val roles = Freigabe.roles(m.templateChoice.signatures)
    val a = m.approval
    val ownName by Signer.ownName.collectAsStateWithLifecycle()
    var signRole by remember { mutableStateOf<String?>(null) }
    var confirmRevoke by remember { mutableStateOf(false) }
    val locked = m.isLocked
    val canChange = !locked && !m.isBusy && Freigabe.hasContent(m)
    fun now() = System.currentTimeMillis()

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = tr("Schließen")) }
                    Text(tr("Freigabe & Unterschrift"), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onOpenHistory) {
                        Icon(Icons.Filled.History, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Verlauf"))
                    }
                }
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StatusSteps(a.status)
                    Text(
                        when (a.status) {
                            ApprovalStatus.FREIGEGEBEN -> tr("Das Protokoll ist freigegeben und gesperrt. Änderungen sind erst nach „Freigabe zurücknehmen“ möglich; das wird im Verlauf festgehalten.")
                            ApprovalStatus.ZUR_FREIGABE -> tr("Alle Rollen unterschreiben, dann freigeben. Ändert sich der Inhalt vorher, verfallen die Unterschriften.")
                            else -> tr("Unterschreiben Sie mit dem Finger oder einem Stift. Mit der ersten Unterschrift liegt das Protokoll zur Freigabe vor.")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!Freigabe.hasContent(m)) {
                        Text(tr("Noch kein Protokoll vorhanden."), color = MaterialTheme.colorScheme.error)
                    }

                    roles.forEach { role ->
                        RoleCard(
                            role = role,
                            sig = a.signatureFor(role),
                            enabled = canChange,
                            onSign = { signRole = role },
                            onRemove = { MeetingRepository.update(m.id) { Freigabe.removeSignature(it, role) } },
                        )
                    }

                    when (a.status) {
                        ApprovalStatus.ENTWURF -> FilledTonalButton(
                            onClick = { MeetingRepository.update(m.id) { Freigabe.submit(it, Signer.name(), now()) } },
                            enabled = Freigabe.canSubmit(m),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(tr("Zur Freigabe vorlegen")) }
                        ApprovalStatus.ZUR_FREIGABE -> {
                            val missing = Freigabe.missing(m, roles)
                            if (missing.isNotEmpty()) {
                                Text(trf("Es fehlt noch: {0}", missing.joinToString(", ") { tr(it) }),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Button(
                                onClick = { MeetingRepository.update(m.id) { Freigabe.approve(it, roles, Signer.name(), now()) } },
                                enabled = Freigabe.canApprove(m, roles),
                                modifier = Modifier.fillMaxWidth().testTag("approveButton"),
                            ) {
                                Icon(Icons.Filled.Verified, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(tr("Freigeben"))
                            }
                            TextButton(
                                onClick = { MeetingRepository.update(m.id) { Freigabe.backToDraft(it, Signer.name(), now()) } },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(tr("Zurück in den Entwurf")) }
                        }
                        ApprovalStatus.FREIGEGEBEN -> {
                            ApprovedInfo(m)
                            OutlinedButton(
                                onClick = { confirmRevoke = true },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) {
                                Icon(Icons.Filled.LockOpen, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(tr("Freigabe zurücknehmen"))
                            }
                        }
                    }

                    HorizontalDivider()
                    OutlinedTextField(
                        value = ownName,
                        onValueChange = { Signer.setName(it) },
                        label = { Text(tr("Ihr Name (für Verlauf und Freigabe)")) },
                        placeholder = { Text(Signer.device()) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("authorName"),
                    )
                    Text(tr("Ohne Namen steht der Gerätename im Verlauf."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    signRole?.let { role ->
        SignatureDialog(
            role = role,
            initialName = when (role) {
                "Protokollführung" -> m.minuteTaker
                de.protokollki.export.chairRole(m.templateChoice) -> m.chair
                else -> ""
            }.ifBlank { if (roles.size == 1) ownName else "" },
            onDismiss = { signRole = null },
            onSave = { sig ->
                signRole = null
                Signer.setPlace(sig.place)
                MeetingRepository.update(m.id) { Freigabe.sign(it, sig, Signer.name(), now()) }
            },
        )
    }

    if (confirmRevoke) {
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { confirmRevoke = false },
            title = { Text(tr("Freigabe zurücknehmen?")) },
            text = {
                Column {
                    Text(tr("Das Protokoll wird wieder zum Entwurf und kann bearbeitet werden. Die Unterschriften verfallen. Die Rücknahme steht mit Zeit und Name im Verlauf."))
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = reason, onValueChange = { reason = it.take(300) },
                        label = { Text(tr("Grund (optional)")) },
                        modifier = Modifier.fillMaxWidth().testTag("revokeReason"),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRevoke = false
                    MeetingRepository.update(m.id) { Freigabe.revoke(it, Signer.name(), now(), reason) }
                }) { Text(tr("Zurücknehmen"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRevoke = false }) { Text(tr("Abbrechen")) } },
        )
    }
}

@Composable
private fun StatusSteps(status: String) {
    val steps = listOf(ApprovalStatus.ENTWURF, ApprovalStatus.ZUR_FREIGABE, ApprovalStatus.FREIGEGEBEN)
    val cur = steps.indexOf(status).coerceAtLeast(0)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEachIndexed { i, s ->
            val active = i == cur
            Surface(
                shape = RoundedCornerShape(50),
                color = when {
                    active -> MaterialTheme.colorScheme.primary
                    i < cur -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                },
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    approvalStatusLabel(s),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp).fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun RoleCard(role: String, sig: SignatureEntry?, enabled: Boolean, onSign: () -> Unit, onRemove: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(14.dp)) {
            Text(tr(role), style = MaterialTheme.typography.titleSmall)
            if (sig == null) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = onSign, enabled = enabled, modifier = Modifier.testTag("sign_$role")) {
                    Icon(Icons.Filled.Draw, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Unterschreiben"))
                }
            } else {
                val bmp = remember(sig.image) { decodeSignatureImage(sig.image) }
                if (bmp != null) {
                    Image(
                        bmp.asImageBitmap(), contentDescription = trf("Unterschrift {0}", tr(role)),
                        modifier = Modifier.padding(vertical = 6.dp).height(64.dp)
                            .background(Color.White, RoundedCornerShape(6.dp)).padding(4.dp),
                    )
                }
                Text(
                    listOf(sig.name, sig.place, formatStamp(sig.at)).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (enabled) {
                    Row {
                        TextButton(onClick = onSign) { Text(tr("Neu unterschreiben")) }
                        TextButton(onClick = onRemove) { Text(tr("Entfernen")) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ApprovedInfo(m: Meeting) {
    val a = m.approval
    val ok = Freigabe.verify(m) == true
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(
                if (a.by.isNotBlank()) trf("Freigegeben am {0} durch {1}", formatStamp(a.at), a.by)
                else trf("Freigegeben am {0}", formatStamp(a.at)),
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(6.dp))
            Text(tr("Prüfsumme (SHA-256)"), style = MaterialTheme.typography.labelMedium)
            Text(a.contentHash, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(6.dp))
            Text(
                if (ok) tr("Inhalt unverändert seit der Freigabe.") else tr("Achtung: Der Inhalt passt nicht mehr zur Prüfsumme der Freigabe."),
                style = MaterialTheme.typography.bodySmall,
                color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("hashCheck"),
            )
        }
    }
}

internal fun decodeSignatureImage(b64: String): Bitmap? = if (b64.isEmpty()) null else runCatching {
    val bytes = java.util.Base64.getDecoder().decode(b64)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()

// ================================================================ Unterschreiben

/** Unterschriftsfeld: Name, Ort, Datum (heute) und Unterschrift mit Finger oder Stift. */
@Composable
fun SignatureDialog(role: String, initialName: String, onDismiss: () -> Unit, onSave: (SignatureEntry) -> Unit) {
    val lastPlace by Signer.lastPlace.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf(initialName) }
    var place by remember { mutableStateOf(lastPlace) }
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val ink = Color(0xFF111827)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(trf("Unterschrift: {0}", tr(role)), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = tr("Abbrechen")) }
                }
                OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text(tr("Name")) },
                    singleLine = true, modifier = Modifier.fillMaxWidth().testTag("signName"))
                OutlinedTextField(value = place, onValueChange = { place = it.take(80) }, label = { Text(tr("Ort")) },
                    singleLine = true, modifier = Modifier.fillMaxWidth().testTag("signPlace"))
                Text(trf("Datum: {0}", formatDateShort(System.currentTimeMillis())), style = MaterialTheme.typography.bodyMedium)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                        .background(Color.White, RoundedCornerShape(12.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                        .onSizeChanged { size = it }
                        .testTag("signaturePad")
                        .pointerInput(Unit) {
                            detectTapGestures { p -> strokes.add(listOf(p)) }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { p -> current = listOf(p) },
                                onDrag = { change, _ -> current = current + change.position },
                                onDragEnd = { if (current.isNotEmpty()) strokes.add(current); current = emptyList() },
                                onDragCancel = { if (current.isNotEmpty()) strokes.add(current); current = emptyList() },
                            )
                        },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        (strokes + listOf(current)).forEach { s ->
                            if (s.size == 1) drawCircle(ink, radius = 2.dp.toPx(), center = s[0])
                            else if (s.size > 1) {
                                val path = Path().apply { moveTo(s[0].x, s[0].y); s.drop(1).forEach { lineTo(it.x, it.y) } }
                                drawPath(path, ink, style = style)
                            }
                        }
                        // Unterschriftslinie
                        val y = this.size.height * 0.78f
                        drawLine(Color(0xFF9CA3AF), Offset(16.dp.toPx(), y), Offset(this.size.width - 16.dp.toPx(), y), 1.dp.toPx())
                    }
                    if (strokes.isEmpty() && current.isEmpty()) {
                        Text(tr("Hier unterschreiben"), color = Color(0xFF9CA3AF), modifier = Modifier.align(Alignment.Center))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { strokes.clear(); current = emptyList() }) { Text(tr("Löschen")) }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = {
                            val png = renderSignaturePng(strokes.toList(), size.width, size.height) ?: return@Button
                            onSave(SignatureEntry(role, name.trim(), System.currentTimeMillis(), png, place.trim()))
                        },
                        enabled = strokes.isNotEmpty() && name.isNotBlank(),
                        modifier = Modifier.testTag("signSave"),
                    ) { Text(tr("Unterschrift übernehmen")) }
                }
                Text(tr("Die Unterschrift bleibt auf dem Gerät und erscheint im PDF und Word-Dokument."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Striche als PNG (Base64), höchstens 600 px breit, transparenter Hintergrund, auf den gezeichneten
 * Bereich zugeschnitten. Etwa 3–15 KB je Unterschrift.
 */
internal fun renderSignaturePng(strokes: List<List<Offset>>, width: Int, height: Int): String? {
    val pts = strokes.flatten()
    if (pts.isEmpty() || width <= 0 || height <= 0) return null
    val pad = 12f
    val minX = (pts.minOf { it.x } - pad).coerceAtLeast(0f)
    val minY = (pts.minOf { it.y } - pad).coerceAtLeast(0f)
    val maxX = (pts.maxOf { it.x } + pad).coerceAtMost(width.toFloat())
    val maxY = (pts.maxOf { it.y } + pad).coerceAtMost(height.toFloat())
    val w = (maxX - minX).coerceAtLeast(8f)
    val h = (maxY - minY).coerceAtLeast(8f)
    val scale = minOf(1f, 600f / w)
    val bw = (w * scale).toInt().coerceAtLeast(1)
    val bh = (h * scale).toInt().coerceAtLeast(1)
    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(0x11, 0x18, 0x27)
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = (6f * scale).coerceAtLeast(2.5f)
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }
    fun tx(o: Offset) = (o.x - minX) * scale
    fun ty(o: Offset) = (o.y - minY) * scale
    strokes.forEach { s ->
        if (s.size == 1) c.drawPoint(tx(s[0]), ty(s[0]), paint)
        else if (s.size > 1) {
            val p = android.graphics.Path()
            p.moveTo(tx(s[0]), ty(s[0]))
            s.drop(1).forEach { p.lineTo(tx(it), ty(it)) }
            c.drawPath(p, paint)
        }
    }
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
    bmp.recycle()
    return java.util.Base64.getEncoder().encodeToString(out.toByteArray())
}
