package io.github.lamka02sk.deadlock.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.ui.theme.Dl

// A session's transaction as `Main` draws it, shared by table, query and console tabs.

/** The Tx chip: the mode and, while a transaction is open, the amber dot; [onClick] opens the mode sheet. */
@Composable
fun TxChip(tx: Tx, onClick: (() -> Unit)?) {
    val mode = stringResource(if (tx.manual) R.string.tx_manual else R.string.tx_auto)
    val open = stringResource(R.string.tx_open)
    Chip(
        mode, onClick, stringResource(R.string.tx_mode) + ", " + mode + if (tx.open) ". $open" else "",
        dim = stringResource(R.string.tx_label), chevron = onClick != null,
        trailing = { if (tx.open) ChangeDot(true, open) },
    )
}

/** Commit and Roll back; Roll back asks first, through [onRollback]. */
@Composable
fun TxButtons(enabled: Boolean, onCommit: () -> Unit, onRollback: () -> Unit) {
    DlIconButton(DlIcons.Check, stringResource(R.string.tx_commit), onCommit, enabled = enabled)
    DlIconButton(DlIcons.Rollback, stringResource(R.string.tx_rollback), onRollback, enabled = enabled)
}

/** "Roll back the transaction?" with what it undoes. */
@Composable
fun RollbackDialog(body: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    DlDialog(
        stringResource(R.string.tx_rollback_title), onDismiss,
        actions = {
            DlButton(stringResource(R.string.cancel), onDismiss, kind = ButtonKind.Text)
            DlButton(stringResource(R.string.tx_rollback_confirm), onConfirm, kind = ButtonKind.Destructive)
        },
    ) { Text(body, style = Dl.type.body, color = Dl.colors.tx2) }
}

/** Closing a tab whose session has a transaction open: closing would roll it back, so it asks. */
@Composable
fun CloseTxDialog(name: String, onCommit: () -> Unit, onRollback: () -> Unit, onCancel: () -> Unit) {
    DlDialog(
        stringResource(R.string.close_tx_title, name), onCancel,
        actions = {
            DlButton(stringResource(R.string.cancel), onCancel, kind = ButtonKind.Text, height = 44.dp)
            DlButton(stringResource(R.string.tx_rollback_confirm), onRollback, kind = ButtonKind.DestructiveOutlined, height = 44.dp)
            DlButton(stringResource(R.string.tx_commit_confirm), onCommit, height = 44.dp)
        },
    ) { Text(stringResource(R.string.close_tx_body), style = Dl.type.body, color = Dl.colors.tx2) }
}
