package `fun`.abbas.replay

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayComposeInputKind
import `fun`.abbas.replay.recorder.api.ReplayComposeNodeKind
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.replayCapture
import `fun`.abbas.replay.recorder.api.replayLazyListCapture
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeKeys

private object LegacyComposeDemoSecrets {
    const val MASKED_NAME = "ComposeMaskedName"
    const val PUBLIC_ALIAS = "ComposePublicAlias"
    const val BLOCKED_CHILD = "ComposeBlockedSecret"
    const val EDIT_SECRET = "SECRET_EDIT_TEXT_9F31"
    const val PASSWORD_SECRET = "SECRET_PASSWORD_7A22"
    const val DYNAMIC_PREFIX = "ComposeDynamic:"
}

@Composable
fun LegacyComposeControlsDemo(
    scope: ReplayComposeCaptureScope?,
    plain: String,
    onPlainChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    dynamicLabel: String,
    listState: LazyListState = rememberLazyListState(),
    listItems: List<Pair<String, String>> = (1..20).map { "item-$it" to "ComposeItem $it" },
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = dynamicLabel,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    scope.capture(
                        key = "compose-dynamic",
                        kind = ReplayComposeNodeKind.Text,
                        privacy = ReplayPrivacyMode.Unmask,
                        text = { dynamicLabel },
                    ),
                )
                .testTag("compose-dynamic"),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    scope.capture(
                        key = "compose-mask-card",
                        kind = ReplayComposeNodeKind.Container,
                        privacy = ReplayPrivacyMode.Mask,
                    ),
                )
                .testTag("compose-mask-card"),
        ) {
            Text(
                text = LegacyComposeDemoSecrets.MASKED_NAME,
                modifier = Modifier.then(
                    scope.capture(
                        key = "compose-masked-name",
                        parentKey = "compose-mask-card",
                        kind = ReplayComposeNodeKind.Text,
                        text = { LegacyComposeDemoSecrets.MASKED_NAME },
                    ),
                ),
            )
            Text(
                text = LegacyComposeDemoSecrets.PUBLIC_ALIAS,
                modifier = Modifier
                    .then(
                        scope.capture(
                            key = "compose-public-alias",
                            parentKey = "compose-mask-card",
                            kind = ReplayComposeNodeKind.Text,
                            privacy = ReplayPrivacyMode.Unmask,
                            text = { LegacyComposeDemoSecrets.PUBLIC_ALIAS },
                        ),
                    )
                    .testTag("compose-public-alias"),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp)
                .then(
                    scope.capture(
                        key = "compose-block-card",
                        kind = ReplayComposeNodeKind.Container,
                        privacy = ReplayPrivacyMode.Block,
                    ),
                )
                .testTag("compose-block-card"),
        ) {
            // Intentionally unmarked secret child under Block.
            Text(text = LegacyComposeDemoSecrets.BLOCKED_CHILD)
        }

        OutlinedTextField(
            value = plain,
            onValueChange = onPlainChange,
            label = { Text("Plain input") },
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    scope.capture(
                        key = "compose-plain-input",
                        kind = ReplayComposeNodeKind.Input,
                        inputKind = ReplayComposeInputKind.PlainText,
                        text = { plain },
                    ),
                )
                .testTag("compose-plain-input"),
        )

        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = { Text("Password") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    scope.capture(
                        key = "compose-password-input",
                        kind = ReplayComposeNodeKind.Input,
                        inputKind = ReplayComposeInputKind.Password,
                        privacy = ReplayPrivacyMode.Unmask,
                        text = { password },
                    ),
                )
                .testTag("compose-password-input"),
        )

        Button(
            onClick = {},
            modifier = Modifier.then(
                scope.capture(
                    key = "compose-demo-button",
                    kind = ReplayComposeNodeKind.Button,
                    privacy = ReplayPrivacyMode.Unmask,
                    text = { "ComposeButton" },
                ),
            ),
        ) {
            Text("ComposeButton")
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .then(
                    if (scope != null) {
                        Modifier.replayLazyListCapture(
                            scope = scope,
                            key = "compose-lazy-list",
                            state = listState,
                        )
                    } else {
                        Modifier
                    },
                )
                .testTag("compose-lazy-list"),
        ) {
            items(listItems, key = { it.first }) { (stableId, label) ->
                Text(
                    text = label,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .then(
                            scope.capture(
                                key = ReplayComposeKeys.itemKey("compose-lazy-list", stableId),
                                parentKey = "compose-lazy-list",
                                kind = ReplayComposeNodeKind.Text,
                                privacy = ReplayPrivacyMode.Unmask,
                                text = { label },
                            ),
                        ),
                )
            }
        }
    }
}

@Composable
fun LegacyMixedComposeSection(
    scope: ReplayComposeCaptureScope?,
    label: String = "ComposeUnderView",
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(8.dp),
    ) {
        Text(
            text = label,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    scope.capture(
                        key = "mixed-compose-label",
                        kind = ReplayComposeNodeKind.Text,
                        privacy = ReplayPrivacyMode.Unmask,
                        text = { label },
                    ),
                )
                .testTag("mixed-compose-label"),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .then(
                    scope.capture(
                        key = "mixed-compose-block",
                        kind = ReplayComposeNodeKind.Container,
                        privacy = ReplayPrivacyMode.Block,
                    ),
                ),
        ) {
            Text(text = "MixedBlockedSecret")
        }
    }
}

private fun ReplayComposeCaptureScope?.capture(
    key: String,
    parentKey: String? = null,
    kind: ReplayComposeNodeKind,
    privacy: ReplayPrivacyMode = ReplayPrivacyMode.Default,
    text: (() -> CharSequence?)? = null,
    inputKind: ReplayComposeInputKind = ReplayComposeInputKind.None,
): Modifier {
    val scope = this ?: return Modifier
    return Modifier.replayCapture(
        scope = scope,
        key = key,
        parentKey = parentKey,
        kind = kind,
        privacy = privacy,
        text = text,
        inputKind = inputKind,
    )
}
