package io.github.lamka02sk.deadlock.ui.screens

import io.github.lamka02sk.deadlock.ui.components.appear
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.statusBarSpace
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** The computer cannot be reached ([unpaired] false), or it revoked this phone. [seconds] counts to the next try. */
@Composable
fun OfflineScreen(
    unpaired: Boolean,
    address: String,
    seconds: Int,
    onTryNow: () -> Unit,
    onPair: () -> Unit,
) {
    val c = Dl.colors
    Page {
        Column(
            Modifier.statusBarSpace().appear().padding(start = 24.dp, end = 24.dp, top = 44.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.padding(bottom = 10.dp).size(48.dp).clip(RoundedCornerShape(12.dp)).background(c.hover),
                contentAlignment = Alignment.Center,
            ) { Icon(if (unpaired) DlIcons.Unlink else DlIcons.ComputerOff, null, Modifier.size(24.dp), tint = c.tx2) }
            Text(
                stringResource(if (unpaired) R.string.unpaired_title else R.string.offline_title),
                Modifier.semantics { heading() }, style = Dl.type.hero, color = c.tx,
            )
            if (unpaired) {
                Text(stringResource(R.string.unpaired_lead), style = Dl.type.lead, color = c.tx2)
                DlButton(stringResource(R.string.unpaired_pair_again), onPair, Modifier.padding(top = 6.dp), large = true)
            } else {
                Text(
                    stringResource(R.string.offline_retrying, address, seconds),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Dl.type.lead, color = c.tx2,
                )
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DlButton(stringResource(R.string.offline_try_now), onTryNow, large = true)
                    DlButton(
                        stringResource(R.string.offline_pair_other), onPair, Modifier.offset(x = (-14).dp),
                        kind = ButtonKind.Text, height = 48.dp,
                    )
                }
            }
        }
    }
}
