package io.github.lamka02sk.deadlock.ui.screens

import io.github.lamka02sk.deadlock.ui.components.appear
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.ui.components.AppLogo
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.statusBarSpace
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** Over everything while locked, in the `Offline` screen's layout: the app icon, the title, Unlock. */
@Composable
fun LockScreen(error: String?, onUnlock: () -> Unit) {
    Page {
        Column(
            Modifier.statusBarSpace().appear().padding(start = 24.dp, end = 24.dp, top = 44.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AppLogo(Modifier.padding(bottom = 10.dp))
            Text(stringResource(R.string.lock_title), Modifier.semantics { heading() }, style = Dl.type.hero, color = Dl.colors.tx)
            error?.let { ErrorLine(it) }
            DlButton(stringResource(R.string.lock_unlock), onUnlock, Modifier.padding(top = 6.dp), large = true)
        }
    }
}
