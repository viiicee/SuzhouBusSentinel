package com.suzhou.bussentinel.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suzhou.bussentinel.R

// Sheets and dialogs have separate Android windows above the activity's preview.
// Skip drawing their content in Overview while retaining the dialog and its draft.
internal val LocalLiveOverview = compositionLocalOf { false }

internal val LocalDialogWindows = staticCompositionLocalOf<MutableList<WindowInfo>?> { null }

// Read LocalWindowInfo when the modifier is applied inside the dialog window,
// not when it is constructed by the parent screen.
internal fun Modifier.privateInOverview(): Modifier = composed {
    val window = LocalWindowInfo.current
    val dialogs = LocalDialogWindows.current
    DisposableEffect(window, dialogs) {
        dialogs?.add(window)
        onDispose { dialogs?.remove(window) }
    }
    if (LocalLiveOverview.current && !window.isWindowFocused) Modifier.drawWithContent { }
    else Modifier
}

@Composable
internal fun Header(title: String, back: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(start = 4.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
        }
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

@Composable
internal fun SurfaceCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false, onClick: (() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val click = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        color = if (selected) colors.primaryContainer else colors.surface,
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant)) {
        Column(Modifier.fillMaxWidth().then(click).padding(horizontal = 16.dp, vertical = 14.dp),
            content = body)
    }
}

@Composable
internal fun Heading(text: String, icon: ImageVector? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    }
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, modifier, color, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun PrimaryButton(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, icon: ImageVector? = null
) {
    Button(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(15.dp),
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(21.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@Composable
internal fun BusBadge(label: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, color = colors.primaryContainer, shape = RoundedCornerShape(10.dp)) {
        Row(Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_bus_status), null, Modifier.size(18.dp), colors.onPrimaryContainer)
            Spacer(Modifier.width(4.dp))
            Text(label, fontWeight = FontWeight.Bold, color = colors.onPrimaryContainer,
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
        }
    }
}

@Composable
internal fun SwitchLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit, note: String? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp)
        .toggleable(value = checked, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (note != null) Hint(note)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun Busy(message: String) {
    Row(Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Hint(message)
    }
}
