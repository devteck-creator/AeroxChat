package de.devteck.aeroxchat.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.ui.theme.AppError
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppAccentFill
import de.devteck.aeroxchat.ui.theme.AppOnAccent
import de.devteck.aeroxchat.ui.theme.AppAccentContainer
import de.devteck.aeroxchat.ui.theme.AppSurface
import de.devteck.aeroxchat.ui.theme.AppBorder
import de.devteck.aeroxchat.ui.theme.AppSurfaceHigh
import de.devteck.aeroxchat.ui.theme.AppTextMuted
import java.io.File

/** Round avatar: profile photo if available, otherwise the first letter of [name]. */
@Composable
fun AppAvatar(
    name: String,
    avatarPath: String?,
    size: Dp = 48.dp,
    modifier: Modifier = Modifier,
    /** Bestimmt die Farbe ohne Profilbild. Mit der Aerox-ID bleibt sie gleich, wenn sich der Name ändert. */
    colorKey: String = name
) {
    val bitmap = remember(avatarPath, avatarPath?.let { File(it).lastModified() }) {
        avatarPath?.let { path ->
            try { de.devteck.aeroxchat.crypto.SecureFileStore.decodeBitmap(path) } catch (_: Exception) { null }
        }
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(avatarColor(colorKey)),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Profilbild von $name",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                text = name.trim().take(1).uppercase().ifBlank { "?" },
                color = Color.White,
                fontWeight = FontWeight.Medium,
                fontSize = (size.value * 0.42f).sp
            )
        }
    }
}

fun avatarColor(key: String): Color =
    de.devteck.aeroxchat.ui.theme.AvatarColors[Math.floorMod(key.trim().lowercase().hashCode(), de.devteck.aeroxchat.ui.theme.AvatarColors.size)]

/** Eine Zeile in einem Menü, das von unten kommt. */
@Composable
fun SheetAction(icon: ImageVector, text: String, tint: Color = MaterialTheme.colorScheme.onSurface, detail: String? = null, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Column(modifier = Modifier.padding(start = 20.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = tint)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = AppTextMuted)
        }
    }
}

/** Soft card without outline; elevation comes from the lighter surface color. */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(AppSurface)
            .padding(16.dp)
    ) {
        content()
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = AppTextMuted,
        modifier = modifier.padding(horizontal = 4.dp, vertical = 8.dp)
    )
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    tag: String = "LEER",
    action: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(AppSurface)
                .border(1.dp, AppBorder, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = AppAccent, modifier = Modifier.size(38.dp))
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(tag, style = MaterialTheme.typography.labelMedium, color = AppAccent)
        Spacer(modifier = Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
        Spacer(modifier = Modifier.height(8.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = AppTextMuted, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(modifier = Modifier.height(20.dp))
            action()
        }
    }
}

/** Main call-to-action button with the brand gradient. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        interactionSource = interaction,
        colors = ButtonDefaults.buttonColors(
            containerColor = AppAccentFill,
            contentColor = AppOnAccent,
            disabledContainerColor = AppSurfaceHigh,
            disabledContentColor = AppTextMuted
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        modifier = modifier
            .height(52.dp)
            .pressScale(interaction)
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) AppOnAccent else AppTextMuted)
    }
}

/** One dialog style for all confirmations. */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    isDestructive: Boolean = false,
    dismissText: String = "Abbrechen"
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppSurfaceHigh,
        shape = RoundedCornerShape(18.dp),
        title = { Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium, color = AppTextMuted) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isDestructive) AppError else MaterialTheme.colorScheme.primary,
                    contentColor = if (isDestructive) de.devteck.aeroxchat.ui.theme.AppOnError else AppOnAccent
                )
            ) { Text(confirmText, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissText, color = AppTextMuted) }
        }
    )
}

/**
 * Das AeroxChat-Zeichen: Monogramm "AX" in einem Rahmen, dahinter ein Cursor-Block.
 * Es steht für Start, Sperre und leere Zustände.
 */
@Composable
fun AeroxMark(size: androidx.compose.ui.unit.Dp = 72.dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(size)
            .border(2.dp, AppAccent, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "AX",
                color = AppAccent,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                fontSize = (size.value * 0.34f).sp
            )
            Box(
                modifier = Modifier
                    .padding(start = 2.dp, bottom = (size.value * 0.04f).dp)
                    .size(width = (size.value * 0.1f).dp, height = (size.value * 0.06f).dp)
                    .background(AppAccent)
            )
        }
    }
}

/** Kurze Rückmeldung beim Drücken: das Element wird leicht kleiner (98 %), nach 120 ms wieder normal. */
fun Modifier.pressScale(interactionSource: androidx.compose.foundation.interaction.InteractionSource): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed) 0.98f else 1f,
        animationSpec = androidx.compose.animation.core.tween(120),
        label = "pressScale"
    )
    this.graphicsLayer { scaleX = scale; scaleY = scale }
}
