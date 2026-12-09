package io.github.lamka02sk.deadlock.ui.screens

import io.github.lamka02sk.deadlock.ui.components.appear
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.app.PairError
import io.github.lamka02sk.deadlock.app.PairField
import io.github.lamka02sk.deadlock.app.PairForm
import io.github.lamka02sk.deadlock.ui.components.AppLogo
import io.github.lamka02sk.deadlock.ui.components.Band
import io.github.lamka02sk.deadlock.ui.components.BandKind
import io.github.lamka02sk.deadlock.ui.components.BottomBar
import io.github.lamka02sk.deadlock.ui.components.DlButton
import io.github.lamka02sk.deadlock.ui.components.DlTextField
import io.github.lamka02sk.deadlock.ui.components.ErrorLine
import io.github.lamka02sk.deadlock.ui.components.Page
import io.github.lamka02sk.deadlock.ui.components.statusBarSpace
import io.github.lamka02sk.deadlock.ui.theme.Dl

@Composable
fun PairScreen(form: PairForm, onChange: (PairForm) -> Unit, onPair: () -> Unit) {
    val c = Dl.colors
    val bad = form.invalid
    Page {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .statusBarSpace()
                .appear()
                .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AppLogo(Modifier.padding(bottom = 10.dp))
            Text(stringResource(R.string.pair_title), Modifier.semantics { heading() }, style = Dl.type.hero, color = c.tx)
            Text(stringResource(R.string.pair_lead), style = Dl.type.lead, color = c.tx2)
            Steps(listOf(R.string.pair_step1, R.string.pair_step2, R.string.pair_step3).map { stringResource(it) })

            when (val e = form.error) {
                PairError.Unreachable -> Band(
                    stringResource(R.string.pair_unreachable, "${form.address.trim()}:${form.port}"), kind = BandKind.Danger,
                )
                is PairError.Other -> Band(e.message, kind = BandKind.Danger)
                else -> {}
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DlTextField(
                    form.address, { onChange(form.copy(address = it)) }, stringResource(R.string.pair_address),
                    Modifier.weight(1f), placeholder = stringResource(R.string.pair_address_placeholder), mono = true,
                    keyboardType = KeyboardType.Uri,
                    error = if (PairField.Address in bad) stringResource(R.string.pair_bad_address) else null,
                )
                DlTextField(
                    form.port, { onChange(form.copy(port = it.filter(Char::isDigit).take(5))) }, stringResource(R.string.pair_port),
                    Modifier.width(104.dp), mono = true, keyboardType = KeyboardType.Number,
                    invalid = PairField.Port in bad,
                )
            }
            if (PairField.Port in bad) ErrorLine(stringResource(R.string.pair_bad_port))

            val codeError = when {
                form.error == PairError.Wrong -> stringResource(R.string.pair_wrong)
                form.error == PairError.Closed -> stringResource(R.string.pair_closed)
                PairField.Code in bad -> stringResource(R.string.pair_bad_code)
                else -> null
            }
            DlTextField(
                form.code, { onChange(form.copy(code = it.filter(Char::isDigit).take(6))) }, stringResource(R.string.pair_code),
                placeholder = stringResource(R.string.pair_code_placeholder), mono = true, keyboardType = KeyboardType.NumberPassword,
                error = codeError, invalid = form.error == PairError.Wrong || PairField.Code in bad,
                height = 56.dp, textAlign = TextAlign.Center,
                textStyle = Dl.type.monoInput.copy(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.em),
            )
            DlTextField(
                form.name, { onChange(form.copy(name = it)) }, stringResource(R.string.pair_name),
                hint = stringResource(R.string.pair_name_hint),
                error = if (PairField.Name in bad) stringResource(R.string.pair_bad_name) else null,
            )
        }
        BottomBar {
            DlButton(
                stringResource(if (form.busy) R.string.pair_busy else R.string.pair_button), onPair,
                Modifier.weight(1f), large = true, busy = form.busy,
            )
        }
    }
}

/** The numbered how-to box. */
@Composable
private fun Steps(steps: List<String>) {
    val c = Dl.colors
    val shape = RoundedCornerShape(6.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(c.panel).border(1.dp, c.line, shape)
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        steps.forEachIndexed { i, s ->
            Row {
                Text("${i + 1}.", Modifier.width(20.dp), style = Dl.type.band, color = c.tx2, textAlign = TextAlign.End)
                Spacer(Modifier.width(6.dp))
                Text(s, style = Dl.type.band, color = c.tx2)
            }
        }
    }
}
