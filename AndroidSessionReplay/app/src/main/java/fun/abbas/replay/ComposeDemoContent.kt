package `fun`.abbas.replay

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import `fun`.abbas.replay.compose.VisualComposeCapture
import `fun`.abbas.replay.compose.visualCapture
import `fun`.abbas.replay.compose.visualText
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode

object ComposeDemoSecrets {
    const val MASKED_NAME = "ComposeMaskedName"
    const val PUBLIC_ALIAS = "ComposePublicAlias"
    const val BLOCKED_CHILD = "ComposeBlockedSecret"
    const val EDIT_SECRET = "SECRET_EDIT_TEXT_9F31"
    const val PASSWORD_SECRET = "SECRET_PASSWORD_7A22"
    const val DYNAMIC_PREFIX = "ComposeDynamic:"
}

@Composable
private fun CapturedText(capture: VisualComposeCapture, key: String, text: String,
    modifier: Modifier = Modifier, parent: String? = null,
    privacy: ReplayPrivacyMode = ReplayPrivacyMode.Default, order: Int = 0) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(text, color = Color.Black, onTextLayout = { layout = it }, modifier = modifier
        .visualCapture(capture, key, parentKey = parent, privacy = privacy, order = order) {
            layout?.takeIf { it.layoutInput.text.text == text }?.let { visualText(it, Color.Black.toArgb()) }.orEmpty()
        }.testTag(key))
}

@Composable
fun ComposeControlsDemo(
    capture: VisualComposeCapture,
    plain: String, onPlainChange: (String) -> Unit,
    password: String, onPasswordChange: (String) -> Unit,
    dynamicLabel: String,
    listState: LazyListState = rememberLazyListState(),
    listItems: List<Pair<String, String>> = (1..20).map { "item-$it" to "ComposeItem $it" },
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CapturedText(capture, "compose-dynamic", dynamicLabel, Modifier.fillMaxWidth(),
            privacy = ReplayPrivacyMode.Unmask)
        Column(Modifier.fillMaxWidth().visualCapture(capture, "compose-mask-card", privacy = ReplayPrivacyMode.Mask, order = 1)) {
            CapturedText(capture, "compose-masked-name", ComposeDemoSecrets.MASKED_NAME, parent = "compose-mask-card")
            CapturedText(capture, "compose-public-alias", ComposeDemoSecrets.PUBLIC_ALIAS, parent = "compose-mask-card",
                privacy = ReplayPrivacyMode.Unmask, order = 1)
        }
        Box(Modifier.fillMaxWidth().height(72.dp).visualCapture(capture, "compose-block-card", privacy = ReplayPrivacyMode.Block, order = 2)) {
            Text(ComposeDemoSecrets.BLOCKED_CHILD)
        }
        OutlinedTextField(plain, onPlainChange, label = { Text("Plain input") },
            modifier = Modifier.fillMaxWidth().visualCapture(capture, "compose-plain-input", input = true, order = 3)
                .testTag("compose-plain-input"))
        OutlinedTextField(password, onPasswordChange, label = { Text("Password") },
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()
                .visualCapture(capture, "compose-password-input", password = true, privacy = ReplayPrivacyMode.Unmask, order = 4)
                .testTag("compose-password-input"))
        Button(onClick = {}) {
            CapturedText(capture, "compose-demo-button", "ComposeButton", privacy = ReplayPrivacyMode.Unmask, order = 5)
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().height(180.dp)
            .visualCapture(capture, "compose-lazy-list", order = 6).testTag("compose-lazy-list")) {
            items(listItems, key = { it.first }) { (stableId, label) ->
                CapturedText(capture, "compose-lazy-list/$stableId", label,
                    Modifier.fillMaxWidth().padding(vertical = 6.dp), parent = "compose-lazy-list",
                    privacy = ReplayPrivacyMode.Unmask, order = listItems.indexOfFirst { it.first == stableId })
            }
        }
    }
}

@Composable
fun MixedComposeSection(capture: VisualComposeCapture, label: String = "ComposeUnderView") {
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        CapturedText(capture, "mixed-compose-label", label, Modifier.fillMaxWidth(), privacy = ReplayPrivacyMode.Unmask)
        Box(Modifier.fillMaxWidth().height(64.dp)
            .visualCapture(capture, "mixed-compose-block", privacy = ReplayPrivacyMode.Block, order = 1)) {
            Text("MixedBlockedSecret")
        }
    }
}
