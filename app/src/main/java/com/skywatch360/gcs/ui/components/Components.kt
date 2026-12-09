package com.skywatch360.gcs.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skywatch360.gcs.mavlink.CommandOutcome
import com.skywatch360.gcs.safety.GateResult
import com.skywatch360.gcs.ui.theme.Sw

@Composable
fun Panel(title: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Sw.Panel)
            .border(1.dp, Sw.Border, RoundedCornerShape(6.dp))
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(title.uppercase(), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            trailing?.invoke()
        }
        Spacer(Modifier.height(6.dp))
        content()
    }
}

@Composable
fun StatusDot(color: Color, size: Int = 8) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(color))
}

@Composable
fun StatusChip(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Sw.PanelRaised)
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color)
        Spacer(Modifier.width(6.dp))
        Column {
            Text(label, style = MaterialTheme.typography.labelSmall, fontSize = 9.sp)
            Text(value, color = Sw.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, maxLines = 1)
        }
    }
}

@Composable
fun KV(key: String, value: String, valueColor: Color = Sw.Text) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(key, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.45f), maxLines = 1)
        Text(value, color = valueColor, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.55f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun GateList(gates: List<GateResult>, compact: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (g in gates) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (g.passed) Sw.Ok else if (g.critical) Sw.Critical else Sw.Warn)
                Spacer(Modifier.width(6.dp))
                Text(g.label, fontSize = 12.sp, color = Sw.Text, modifier = Modifier.weight(if (compact) 1f else 0.45f), maxLines = 1)
                if (!compact) Text(g.detail, fontSize = 11.sp, color = Sw.TextDim, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun ActionButton(label: String, color: Color, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(5.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color.copy(alpha = 0.22f), contentColor = color, disabledContainerColor = Sw.PanelRaised, disabledContentColor = Sw.TextDim),
        modifier = modifier.border(1.dp, if (enabled) color.copy(alpha = 0.7f) else Sw.Border, RoundedCornerShape(5.dp)),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Confirmation for consequential actions. The dialog never implies the command succeeded. */
@Composable
fun ConfirmDialog(title: String, body: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit, dismissLabel: String = "CANCEL") {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Sw.PanelRaised,
        title = { Text(title, color = Sw.Text) },
        text = { Text(body, color = Sw.TextDim) },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("dlg_confirm")) { Text(confirmLabel, color = Sw.Warn, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissLabel, color = Sw.TextDim) } },
    )
}

/** Asks for an altitude (m, relative to home) within [min]..[max] before a flight command. */
@Composable
fun AltitudeDialog(
    title: String,
    body: String,
    initialM: Double,
    minM: Double,
    maxM: Double,
    confirmLabel: String,
    onConfirm: (Double) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(trimNumber(Math.round(initialM.coerceIn(minM, maxM)).toDouble())) }
    val value = text.replace(',', '.').toDoubleOrNull()
    val valid = value != null && value in minM..maxM
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Sw.PanelRaised,
        title = { Text(title, color = Sw.Text) },
        text = {
            Column {
                Text(body, color = Sw.TextDim)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Altitude above home (m)") },
                    singleLine = true,
                    isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("dlg_altitude"),
                )
                Text(
                    "Allowed %.0f – %.0f m (SYSTEM → safety limits)".format(minM, maxM),
                    color = if (valid) Sw.TextDim else Sw.Critical, fontSize = 11.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { value?.let(onConfirm) }, enabled = valid, modifier = Modifier.testTag("dlg_confirm")) {
                Text(confirmLabel, color = if (valid) Sw.Warn else Sw.TextDim, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCEL", color = Sw.TextDim) } },
    )
}

fun outcomeColor(o: CommandOutcome): Color = when (o) {
    CommandOutcome.ACCEPTED -> Sw.Ok
    CommandOutcome.REQUESTED, CommandOutcome.IN_PROGRESS, CommandOutcome.SENT_NO_ACK -> Sw.Accent
    CommandOutcome.TEMPORARILY_REJECTED, CommandOutcome.TIMEOUT -> Sw.Warn
    else -> Sw.Critical
}

@Composable
fun NumberField(label: String, value: Double, modifier: Modifier = Modifier, onCommit: (Double) -> Unit) {
    var text by remember(value) { mutableStateOf(trimNumber(value)) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; it.toDoubleOrNull()?.let(onCommit) },
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        modifier = modifier,
    )
}

@Composable
fun TextSetting(label: String, value: String, modifier: Modifier = Modifier, onCommit: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; onCommit(it) },
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        modifier = modifier,
    )
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, fontSize = 12.sp, color = Sw.Text, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

fun trimNumber(v: Double): String = if (v == Math.floor(v) && kotlin.math.abs(v) < 1e9) v.toLong().toString() else v.toString()

fun fmt(v: Double?, digits: Int = 1, unit: String = ""): String = v?.let { "%.${digits}f".format(it) + unit } ?: "—"
