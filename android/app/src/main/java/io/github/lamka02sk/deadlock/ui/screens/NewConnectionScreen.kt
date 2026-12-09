package io.github.lamka02sk.deadlock.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.ConnectionForm
import io.github.lamka02sk.deadlock.app.NewConnectionState
import io.github.lamka02sk.deadlock.app.TestOutcome
import io.github.lamka02sk.deadlock.app.address
import io.github.lamka02sk.deadlock.app.engineLabel
import io.github.lamka02sk.deadlock.ui.components.AppBar
import io.github.lamka02sk.deadlock.ui.components.Band
import io.github.lamka02sk.deadlock.ui.components.BandKind
import io.github.lamka02sk.deadlock.ui.components.BottomBar
import io.github.lamka02sk.deadlock.ui.components.ButtonKind
import io.github.lamka02sk.deadlock.ui.components.CodeBox
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlDialog
import io.github.lamka02sk.deadlock.ui.components.DlIcons
import io.github.lamka02sk.deadlock.ui.components.DlTextField
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.FieldLabel
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.Segmented
import io.github.lamka02sk.deadlock.ui.components.Hint
import io.github.lamka02sk.deadlock.ui.components.Select
import io.github.lamka02sk.deadlock.ui.components.SwitchRow
import io.github.lamka02sk.deadlock.ui.theme.Dl

/** Callbacks of the New connection form. */
class NewConnectionActions(
    val onEdit: (ConnectionForm) -> Unit = {},
    val onEngine: (String) -> Unit = {},
    val onCancel: () -> Unit = {},
    val onDiscard: () -> Unit = {},
    val onKeepEditing: () -> Unit = {},
    val onTest: () -> Unit = {},
    val onSave: () -> Unit = {},
)

private val engines = listOf("mysql", "mariadb", "postgres", "oracle", "redis")
private val environments = listOf("development", "staging", "production")
private val encryptions = listOf("off", "prefer", "require", "verify-certificate")
private val auths = listOf("key", "agent", "password")

@Composable
fun NewConnectionScreen(s: NewConnectionState, actions: NewConnectionActions, scroll: ScrollState = rememberScrollState()) {
    BackHandler(onBack = actions.onCancel)
    val f = s.form
    val edit = actions.onEdit
    // The desktop's validation message sits at the top of the form: bring it into view.
    LaunchedEffect(s.error) { if (s.error != null) scroll.animateScrollTo(0) }
    Box(Modifier.fillMaxSize()) {
        Page {
            AppBar(stringResource(R.string.connections_new), onBack = actions.onCancel, backLabel = stringResource(R.string.cancel), backIcon = DlIcons.Close)
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                s.error?.let { Band(it, kind = BandKind.Danger) }
                // A menu: five names do not fit one row of a phone.
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Select(stringResource(R.string.nc_type), engines.map(::engineLabel), engines.indexOf(f.engine), { actions.onEngine(engines[it]) })
                    Hint(stringResource(R.string.nc_nothing_saved))
                }
                Heading(stringResource(R.string.nc_server))
                DlTextField(f.name, { edit(f.copy(name = it)) }, stringResource(R.string.field_name))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DlTextField(f.host, { edit(f.copy(host = it)) }, stringResource(R.string.nc_host), Modifier.weight(1f), mono = true)
                    DlTextField(f.port, { edit(f.copy(port = it)) }, stringResource(R.string.nc_port), Modifier.width(104.dp), mono = true, keyboardType = KeyboardType.Number)
                }
                when (f.engine) {
                    "oracle" -> {
                        Segmented(
                            stringResource(R.string.nc_connect_by), listOf(stringResource(R.string.nc_service), stringResource(R.string.nc_sid)),
                            if (f.sid) 1 else 0, { edit(f.copy(sid = it == 1)) },
                        )
                        DlTextField(f.database, { edit(f.copy(database = it)) }, stringResource(if (f.sid) R.string.nc_sid else R.string.nc_service), mono = true)
                        SwitchRow(stringResource(R.string.nc_thick), f.thick, { edit(f.copy(thick = it)) }, hint = stringResource(R.string.nc_thick_hint))
                    }
                    "redis" -> DlTextField(
                        f.database, { edit(f.copy(database = it)) }, stringResource(R.string.nc_database), placeholder = "0", mono = true, keyboardType = KeyboardType.Number,
                    )
                    else -> DlTextField(
                        f.database, { edit(f.copy(database = it)) }, stringResource(R.string.nc_database), mono = true,
                        hint = if (f.engine == "postgres") stringResource(R.string.nc_database_postgres_hint) else null,
                    )
                }
                Heading(stringResource(R.string.nc_sign_in))
                DlTextField(
                    f.user, { edit(f.copy(user = it)) }, stringResource(R.string.nc_user), mono = true,
                    hint = if (f.engine == "redis") stringResource(R.string.nc_user_redis_hint) else null,
                )
                DlTextField(
                    f.password, { edit(f.copy(password = it)) }, stringResource(R.string.password_label),
                    placeholder = stringResource(R.string.password_placeholder), password = true,
                )
                SwitchRow(stringResource(R.string.nc_keychain), f.keychain, { edit(f.copy(keychain = it)) }, hint = stringResource(R.string.nc_keychain_hint))

                Heading(stringResource(R.string.nc_safety))
                Segmented(
                    stringResource(R.string.nc_environment),
                    listOf(stringResource(R.string.nc_development), stringResource(R.string.nc_staging), stringResource(R.string.env_production)),
                    environments.indexOf(f.environment), { edit(f.copy(environment = environments[it])) },
                )
                Select(
                    stringResource(R.string.nc_encryption),
                    listOf(R.string.nc_enc_off, R.string.nc_enc_prefer, R.string.nc_enc_require, R.string.nc_enc_verify).map { stringResource(it) },
                    encryptions.indexOf(f.encryption), { edit(f.copy(encryption = encryptions[it])) },
                )
                SwitchRow(stringResource(R.string.nc_read_only), f.readOnly, { edit(f.copy(readOnly = it)) }, hint = stringResource(R.string.nc_read_only_hint))
                SwitchRow(stringResource(R.string.nc_ssh), f.ssh, { edit(f.copy(ssh = it)) })
                if (f.ssh) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DlTextField(f.sshHost, { edit(f.copy(sshHost = it)) }, stringResource(R.string.nc_ssh_host), Modifier.weight(1f), mono = true)
                        DlTextField(f.sshPort, { edit(f.copy(sshPort = it)) }, stringResource(R.string.nc_port), Modifier.width(104.dp), mono = true, keyboardType = KeyboardType.Number)
                    }
                    DlTextField(f.sshUser, { edit(f.copy(sshUser = it)) }, stringResource(R.string.nc_ssh_user), mono = true)
                    Segmented(
                        stringResource(R.string.nc_sign_in_with),
                        listOf(stringResource(R.string.nc_key_file), stringResource(R.string.nc_agent), stringResource(R.string.password_label)),
                        auths.indexOf(f.sshAuth), { edit(f.copy(sshAuth = auths[it])) },
                    )
                    when (f.sshAuth) {
                        "key" -> {
                            DlTextField(f.keyFile, { edit(f.copy(keyFile = it)) }, stringResource(R.string.nc_key_file), mono = true, hint = stringResource(R.string.nc_key_file_hint))
                            DlTextField(
                                f.sshSecret, { edit(f.copy(sshSecret = it)) }, stringResource(R.string.nc_passphrase),
                                placeholder = stringResource(R.string.nc_passphrase_placeholder), password = true,
                            )
                        }
                        "password" -> DlTextField(
                            f.sshSecret, { edit(f.copy(sshSecret = it)) }, stringResource(R.string.nc_ssh_password),
                            placeholder = stringResource(R.string.password_placeholder), password = true,
                        )
                    }
                }
                s.sshError?.let { ErrorLine(it) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val label = stringResource(R.string.nc_address)
                    FieldLabel(label)
                    CodeBox(AnnotatedString(f.address()), label)
                }
                when (val t = s.test) {
                    is TestOutcome.Ok -> Outcome(DlIcons.Check, stringResource(R.string.nc_test_ok, t.ms, t.version), Dl.colors.ok)
                    is TestOutcome.Failed -> Outcome(DlIcons.Alert, t.message, Dl.colors.danger)
                    null -> {}
                }
            }
            BottomBar {
                DlButton(stringResource(R.string.nc_test), actions.onTest, kind = ButtonKind.Outlined, enabled = !s.saving, busy = s.testing)
                Spacer(Modifier.weight(1f))
                DlButton(stringResource(R.string.nc_save), actions.onSave, enabled = !s.testing, busy = s.saving)
            }
        }
        if (s.askDiscard) DlDialog(
            stringResource(R.string.nc_discard_title), actions.onKeepEditing,
            actions = {
                DlButton(stringResource(R.string.nc_keep_editing), actions.onKeepEditing, kind = ButtonKind.Text, height = 44.dp)
                DlButton(stringResource(R.string.file_discard), actions.onDiscard, kind = ButtonKind.Destructive, height = 44.dp)
            },
        ) { Text(stringResource(R.string.nc_discard_body), style = Dl.type.body, color = Dl.colors.tx2) }
    }
}

/** `.fh`: a heading inside the form. */
@Composable
private fun Heading(text: String) {
    Text(text, Modifier.padding(top = 6.dp).semantics { heading() }, style = Dl.type.section, color = Dl.colors.tx)
}

/** The test's one line: a tick in ok, or the alert in danger. */
@Composable
private fun Outcome(icon: ImageVector, text: String, color: Color) {
    Row(
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = color)
        Text(text, style = Dl.type.body.copy(fontWeight = FontWeight.Medium), color = color)
    }
}
