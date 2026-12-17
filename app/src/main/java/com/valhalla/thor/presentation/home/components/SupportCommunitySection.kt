// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.home.components

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.valhalla.thor.R
import com.valhalla.thor.presentation.utils.startExternalActivity

data class CommunityLink(
    val titleRes: Int,
    val url: String,
    val iconRes: Int
)

@Composable
fun SupportCommunitySection(
    modifier: Modifier = Modifier,
    onSupportClick: () -> Unit
) {
    val links = remember {
        listOf(
            CommunityLink(
                titleRes = R.string.community_play_store,
                url = "https://play.google.com/store/apps/details?id=com.valhalla.thor",
                iconRes = R.drawable.open_in_new
            ),
            CommunityLink(
                titleRes = R.string.community_github,
                url = "https://github.com/trinadhthatakula/Thor",
                iconRes = R.drawable.brand_github
            ),
            CommunityLink(
                titleRes = R.string.community_telegram,
                url = "https://t.me/thorAppDev",
                iconRes = R.drawable.brand_telegram
            )
        )
    }

    // Horizontal margin is caller-controlled (via `modifier`) so this card lines up with the
    // distribution chart card in every layout — phone passes 24.dp, the wide two-pane passes none.
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(48.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(24.dp)
    ) {
        Text(
            text = stringResource(R.string.support_community_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.support_community_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))

        Button(
            onClick = onSupportClick,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.shield_with_heart),
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.support_developer),
                style = MaterialTheme.typography.labelLarge
            )
        }

        Spacer(Modifier.height(12.dp))

        // Three-across when the pane is wide enough; stacks vertically in a narrow pane
        // (landscape phone, foldable-open, medium tablet) so the brand labels never crop.
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth < 320.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    links.forEach { link ->
                        CommunityLinkButton(link, Modifier.fillMaxWidth())
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    links.forEach { link ->
                        CommunityLinkButton(link, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun CommunityLinkButton(
    link: CommunityLink,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    OutlinedButton(
        onClick = {
            context.startExternalActivity(Intent(Intent.ACTION_VIEW, link.url.toUri()), R.string.cannot_launch_app)
        },
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
    ) {
        Icon(
            painter = painterResource(link.iconRes),
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(link.titleRes),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
