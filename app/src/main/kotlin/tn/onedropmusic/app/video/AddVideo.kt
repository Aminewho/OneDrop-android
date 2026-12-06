package tn.onedropmusic.app.video

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import tn.onedropmusic.app.R
import tn.onedropmusic.app.music.ui.LocalNav
import tn.onedropmusic.app.music.ui.Navigator

/** What a link does, from the Search tab's buttons or shared from another app. */
object VideoActions {
    /**
     * Already in the library: opened. Else downloaded, Library › Videos shown (its progress there),
     * and opened when it's ready.
     */
    fun add(context: Context, link: VideoLink, nav: Navigator) {
        val existing = Videos.find(context, link.id)
        if (existing != null) {
            VideoPlayer.open(context, existing)
            nav.showVideoPlayer()
            return
        }
        VideoDownloads.add(context, link)
        nav.showVideos()
    }

    /** The text on the phone's clipboard, if any (read only when the user taps a button). */
    fun clipboardText(context: Context): String? = runCatching {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return null
        if (clip.itemCount == 0) null else clip.getItemAt(0).coerceToText(context)?.toString()
    }.getOrNull()
}

/**
 * The Search tab's two buttons, Instagram and YouTube: a tap takes the link copied on the phone,
 * else opens a box to paste one. The link decides, not the button: either takes either site's.
 */
@Composable
fun VideoLinkButtons(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val nav = LocalNav.current
    var pasting by remember { mutableStateOf<VideoLink.Site?>(null) }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (site in VideoLink.Site.entries) {
            SiteButton(site, Modifier.weight(1f)) {
                val link = VideoLink.find(VideoActions.clipboardText(context))
                if (link != null) VideoActions.add(context, link, nav) else pasting = site
            }
        }
    }
    pasting?.let { site ->
        PasteLinkDialog(
            site,
            onLink = { link ->
                pasting = null
                VideoActions.add(context, link, nav)
            },
            onDismiss = { pasting = null },
        )
    }
}

@Composable
private fun SiteButton(site: VideoLink.Site, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainer, modifier = modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            SiteLogo(site, Modifier.size(30.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text(stringResource(siteName(site)), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(stringResource(R.string.video_paste_link), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun PasteLinkDialog(site: VideoLink.Site, onLink: (VideoLink) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun submit() {
        val link = VideoLink.find(text)
        when {
            link != null -> onLink(link)
            VideoLink.hasLink(text) -> error = R.string.video_only_instagram_youtube
            else -> error = R.string.video_not_a_link
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { SiteLogo(site, Modifier.size(36.dp)) },
        title = { Text(stringResource(R.string.video_paste_title, stringResource(siteName(site)))) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; error = null },
                placeholder = { Text(stringResource(if (site == VideoLink.Site.INSTAGRAM) R.string.video_paste_hint_instagram else R.string.video_paste_hint_youtube)) },
                isError = error != null,
                supportingText = error?.let { { Text(stringResource(it)) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = text.isNotBlank()) { Text(stringResource(R.string.video_add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

fun siteName(site: VideoLink.Site) = if (site == VideoLink.Site.INSTAGRAM) R.string.instagram else R.string.youtube

@Composable
fun SiteLogo(site: VideoLink.Site, modifier: Modifier = Modifier) =
    if (site == VideoLink.Site.INSTAGRAM) InstagramLogo(modifier) else YouTubeLogo(modifier)

/** Instagram's glyph: a rounded square, a circle and a dot, in its gradient. */
@Composable
fun InstagramLogo(modifier: Modifier = Modifier) = Canvas(modifier) {
    val s = size.minDimension
    val left = (size.width - s) / 2
    val top = (size.height - s) / 2
    val brush = Brush.linearGradient(
        listOf(Color(0xFFFEDA75), Color(0xFFFA7E1E), Color(0xFFD62976), Color(0xFF962FBF), Color(0xFF4F5BD5)),
        start = Offset(left, top + s), end = Offset(left + s, top),
    )
    val line = s * 0.085f
    val inset = s * 0.06f + line / 2
    drawRoundRect(
        brush, topLeft = Offset(left + inset, top + inset), size = Size(s - 2 * inset, s - 2 * inset),
        cornerRadius = CornerRadius(s * 0.27f), style = Stroke(line),
    )
    drawCircle(brush, radius = s * 0.2f, center = Offset(left + s / 2, top + s / 2), style = Stroke(line))
    drawCircle(brush, radius = s * 0.055f, center = Offset(left + s * 0.745f, top + s * 0.255f))
}

/** YouTube's logo: the red rounded rectangle with the white triangle. */
@Composable
fun YouTubeLogo(modifier: Modifier = Modifier) = Canvas(modifier) {
    val w = size.minDimension
    val h = w * 0.7f
    val left = (size.width - w) / 2
    val top = (size.height - h) / 2
    drawRoundRect(Color(0xFFFF0000), topLeft = Offset(left, top), size = Size(w, h), cornerRadius = CornerRadius(h * 0.3f))
    val play = Path().apply {
        moveTo(left + w * 0.40f, top + h * 0.28f)
        lineTo(left + w * 0.40f, top + h * 0.72f)
        lineTo(left + w * 0.68f, top + h * 0.50f)
        close()
    }
    drawPath(play, Color.White)
}
