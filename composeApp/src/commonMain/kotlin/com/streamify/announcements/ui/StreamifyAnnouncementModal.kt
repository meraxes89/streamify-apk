package com.streamify.announcements.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.maxrave.simpmusic.ui.theme.typo
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.streamify.announcements.Announcement
import com.streamify.announcements.AnnouncementAction
import com.streamify.announcements.DeepLinkAllowlist
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.ic_instagram
import simpmusic.composeapp.generated.resources.ic_x
import simpmusic.composeapp.generated.resources.later

/**
 * Modal renderer for Streamify in-app announcements with rich Markdown rendering
 * and responsive scrollable viewport management.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun StreamifyAnnouncementModal(
    announcement: Announcement,
    language: String = "en",
    onDismiss: (snooze: Boolean) -> Unit,
    onAction: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    val normalizedLang = language.trim().lowercase()
    val baseLang = normalizedLang.substringBefore('-')
    val content = announcement.content[normalizedLang]
        ?: announcement.content[baseLang]
        ?: announcement.content["en"]
        ?: announcement.content.values.firstOrNull()
        ?: return

    AlertDialog(
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        ),
        onDismissRequest = { onDismiss(true) },
        confirmButton = {
            if (announcement.action !is AnnouncementAction.None) {
                TextButton(onClick = {
                    onAction()
                    when (val act = announcement.action) {
                        is AnnouncementAction.DeepLink -> {
                            if (DeepLinkAllowlist.isAllowed(act.url)) {
                                uriHandler.openUri(act.url)
                            }
                        }
                        else -> {}
                    }
                }) {
                    Text(
                        text = content.actionLabel ?: "Learn More",
                        style = typo().bodySmall
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { onDismiss(true) }) {
                Text(
                    text = stringResource(Res.string.later),
                    style = typo().bodySmall
                )
            }
        },
        title = {
            Text(
                text = content.title,
                style = typo().titleMedium
            )
        },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                content.bannerUrl?.let { banner ->
                    AsyncImage(
                        model = banner,
                        contentDescription = content.contentDescription,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(12.dp))
                    )
                    Spacer(Modifier.height(12.dp))
                }
                Markdown(
                    content = content.body,
                    typography = markdownTypography(
                        h1 = typo().labelLarge,
                        h2 = typo().labelMedium,
                        h3 = typo().labelSmall,
                        text = typo().bodySmall.copy(textAlign = TextAlign.Center),
                        paragraph = typo().bodySmall.copy(textAlign = TextAlign.Center),
                        bullet = typo().bodySmall
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = {
                            val url = "https://instagram.com/sireen_yadav"
                            if (DeepLinkAllowlist.isAllowed(url)) {
                                uriHandler.openUri(url)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_instagram),
                            contentDescription = "Instagram",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = "Instagram", style = typo().bodySmall)
                    }
                    OutlinedButton(
                        onClick = {
                            val url = "https://x.com/sireenyadav"
                            if (DeepLinkAllowlist.isAllowed(url)) {
                                uriHandler.openUri(url)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_x),
                            contentDescription = "X",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = "X", style = typo().bodySmall)
                    }
                }
            }
        }
    )
}
