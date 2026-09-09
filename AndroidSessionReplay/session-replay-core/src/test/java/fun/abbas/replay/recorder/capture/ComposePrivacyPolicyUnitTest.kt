package `fun`.abbas.replay.recorder.capture

import `fun`.abbas.replay.recorder.api.ReplayComposeInputKind
import `fun`.abbas.replay.recorder.api.ReplayComposeNodeKind
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.capture.compose.ComposeCaptureBounds
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeKeys
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JVM coverage for Compose text policy, key rules, and registry structure/privacy.
 */
class ComposePrivacyPolicyUnitTest {

    private val textPolicy = TextPrivacyPolicy(
        maskEditTextContent = true,
        passwordPlaceholder = "••••",
    )

    private fun ReplayComposeRegistry.put(
        key: String,
        host: Any,
        owner: Any = Any(),
        parentKey: String? = null,
        kind: ReplayComposeNodeKind = ReplayComposeNodeKind.Text,
        privacy: ReplayPrivacyMode = ReplayPrivacyMode.Default,
        inputKind: ReplayComposeInputKind = ReplayComposeInputKind.None,
        bounds: ComposeCaptureBounds = ComposeCaptureBounds(0.0, 0.0, 10.0, 10.0),
        visibility: String = "visible",
        textSupplier: (() -> CharSequence?)? = null,
    ): Boolean = register(
        key = key,
        parentKey = parentKey,
        host = host,
        owner = owner,
        kind = kind,
        privacy = privacy,
        inputKind = inputKind,
        boundsInWindow = bounds,
        visibility = visibility,
        alpha = 1f,
        textSupplier = textSupplier,
    )

    @Test
    fun composeText_defaultKeepsLabel() {
        val text = textPolicy.textForSupplier(
            role = TextCaptureRole.Label,
            mode = ReplayPrivacyMode.Default,
            supplier = { "Hello" },
        )
        assertEquals("Hello", text)
    }

    @Test
    fun composePlainInput_defaultOmitsText_withoutCallingSupplier() {
        val called = AtomicBoolean(false)
        val text = textPolicy.textForSupplier(
            role = TextCaptureRole.PlainInput,
            mode = ReplayPrivacyMode.Default,
            supplier = {
                called.set(true)
                "SECRET_EDIT_TEXT_9F31"
            },
        )
        assertNull(text)
        assertFalse(called.get())
    }

    @Test
    fun composePassword_neverCallsSupplier_evenWhenUnmask() {
        val called = AtomicBoolean(false)
        val text = textPolicy.textForSupplier(
            role = TextCaptureRole.Password,
            mode = ReplayPrivacyMode.Unmask,
            supplier = {
                called.set(true)
                "SECRET_PASSWORD_7A22"
            },
        )
        assertEquals("••••", text)
        assertFalse(called.get())
    }

    @Test
    fun composeMask_doesNotLeakLength_andSkipsSupplier() {
        val called = AtomicBoolean(false)
        val short = textPolicy.textForSupplier(
            role = TextCaptureRole.Label,
            mode = ReplayPrivacyMode.Mask,
            supplier = {
                called.set(true)
                "ab"
            },
        )
        val long = textPolicy.textForSupplier(
            role = TextCaptureRole.Label,
            mode = ReplayPrivacyMode.Mask,
            supplier = {
                called.set(true)
                "abcdefghijklmnop"
            },
        )
        assertEquals("••••", short)
        assertEquals(short, long)
        assertFalse(called.get())
    }

    @Test
    fun composeMask_rawTextChangeDoesNotChangeSanitizedSignatureInput() {
        val a = textPolicy.textFor(
            role = TextCaptureRole.Label,
            mode = ReplayPrivacyMode.Mask,
            rawText = "one",
        )
        val b = textPolicy.textFor(
            role = TextCaptureRole.Label,
            mode = ReplayPrivacyMode.Mask,
            rawText = "totally-different-length-value",
        )
        assertEquals(a, b)
    }

    @Test
    fun composeUnmask_opensPlainInput() {
        val text = textPolicy.textForSupplier(
            role = TextCaptureRole.PlainInput,
            mode = ReplayPrivacyMode.Unmask,
            supplier = { "visible-input" },
        )
        assertEquals("visible-input", text)
    }

    @Test
    fun viewAndCompose_sameModeSameOutput() {
        val sanitizer = PrivacySanitizer(
            maskEditTextContent = true,
            passwordPlaceholder = "••••",
            textPolicy = textPolicy,
        )
        val viewOut = sanitizer.textFor(
            isTextView = true,
            isEditText = true,
            rawText = "SECRET_EDIT_TEXT_9F31",
            resolved = ResolvedPrivacy(ReplayPrivacyMode.Default, isPassword = false),
        )
        val composeOut = textPolicy.textForSupplier(
            role = TextCaptureRole.PlainInput,
            mode = ReplayPrivacyMode.Default,
            supplier = { "SECRET_EDIT_TEXT_9F31" },
        )
        assertEquals(viewOut, composeOut)

        val viewPassword = sanitizer.textFor(
            isTextView = true,
            isEditText = true,
            rawText = "SECRET_PASSWORD_7A22",
            resolved = ResolvedPrivacy(ReplayPrivacyMode.Unmask, isPassword = true),
        )
        val composePassword = textPolicy.textForSupplier(
            role = TextCaptureRole.Password,
            mode = ReplayPrivacyMode.Unmask,
            supplier = { "SECRET_PASSWORD_7A22" },
        )
        assertEquals(viewPassword, composePassword)
    }

    @Test
    fun structuralTypes_matchV1Vocabulary_viaCapture() {
        val host = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        assertTrue(registry.put("t", host, kind = ReplayComposeNodeKind.Text))
        assertTrue(registry.put("b", host, kind = ReplayComposeNodeKind.Button))
        assertTrue(
            registry.put(
                "i",
                host,
                kind = ReplayComposeNodeKind.Input,
                inputKind = ReplayComposeInputKind.PlainText,
            ),
        )
        assertTrue(registry.put("l", host, kind = ReplayComposeNodeKind.LazyList))
        assertTrue(
            registry.put(
                "blocked-box",
                host,
                kind = ReplayComposeNodeKind.Container,
                privacy = ReplayPrivacyMode.Block,
            ),
        )

        val nodes = registry.captureUnderHost(host, 1L, 0.0, 0.0)
        val allTypes = nodes.map { it.type }.toSet()
        assertTrue(allTypes.containsAll(listOf("text", "button", "editText", "recyclerView", "blocked")))
        assertEquals(5, nodes.size)
    }

    @Test
    fun keys_rejectUnsafeValues() {
        assertTrue(ReplayComposeKeys.isSafe("profile-alias"))
        assertTrue(ReplayComposeKeys.isSafe("list/item/order-42"))
        assertFalse(ReplayComposeKeys.isSafe(""))
        assertFalse(ReplayComposeKeys.isSafe("user@example.com"))
        assertFalse(ReplayComposeKeys.isSafe("https://evil.example/path"))
        assertFalse(ReplayComposeKeys.isSafe("has space"))
        assertEquals(
            "orders/item/abc",
            ReplayComposeKeys.itemKey("orders", "abc"),
        )
    }

    @Test
    fun registry_blockAncestorRejectsChildRegistrationAndSkipsSupplier() {
        val host = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        val called = AtomicBoolean(false)

        assertTrue(
            registry.put(
                "payment-web-content",
                host,
                kind = ReplayComposeNodeKind.Container,
                privacy = ReplayPrivacyMode.Block,
                bounds = ComposeCaptureBounds(0.0, 0.0, 100.0, 80.0),
            ),
        )
        assertFalse(
            registry.put(
                "secret-child",
                host,
                parentKey = "payment-web-content",
                privacy = ReplayPrivacyMode.Unmask,
                bounds = ComposeCaptureBounds(10.0, 10.0, 90.0, 40.0),
                textSupplier = {
                    called.set(true)
                    "SECRET_BLOCKED_CHILD_4C18"
                },
            ),
        )
        assertFalse(registry.contains("secret-child"))
        assertFalse(registry.isOrphan("secret-child"))
        assertFalse(called.get())

        val nodes = registry.captureUnderHost(host, hostNodeId = 1L, decorOriginX = 0.0, decorOriginY = 0.0)
        assertEquals(1, nodes.size)
        assertEquals("blocked", nodes[0].type)
        assertTrue(nodes[0].children.isEmpty())
        assertNull(nodes[0].text)
    }

    @Test
    fun registry_stagesOrphanUntilParentRegisters() {
        val host = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        val childOwner = Any()

        assertTrue(
            registry.put(
                "child",
                host,
                owner = childOwner,
                parentKey = "parent",
                textSupplier = { "hello" },
                bounds = ComposeCaptureBounds(5.0, 5.0, 50.0, 25.0),
            ),
        )
        assertTrue(registry.isOrphan("child"))
        assertFalse(registry.contains("child"))
        assertEquals(0, registry.captureUnderHost(host, 1L, 0.0, 0.0).size)

        assertTrue(
            registry.put(
                "parent",
                host,
                kind = ReplayComposeNodeKind.Container,
                bounds = ComposeCaptureBounds(0.0, 0.0, 100.0, 100.0),
            ),
        )
        assertTrue(registry.contains("child"))
        assertFalse(registry.isOrphan("child"))

        val nodes = registry.captureUnderHost(host, 1L, 0.0, 0.0)
        val parent = nodes.first { it.type == "container" }
        val child = nodes.first { it.type == "text" }
        assertTrue(parent.children.contains(child.id))
        assertEquals("hello", child.text)
    }

    @Test
    fun registry_rejectsDuplicateKeyFromDifferentOwner() {
        val host = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        val ownerA = Any()
        val ownerB = Any()

        assertTrue(registry.put("shared", host, owner = ownerA, textSupplier = { "a" }))
        assertFalse(registry.put("shared", host, owner = ownerB, textSupplier = { "b" }))
        assertEquals(1, registry.size())

        val nodes = registry.captureUnderHost(host, 1L, 0.0, 0.0)
        assertEquals("a", nodes.single().text)

        registry.unregister("shared", owner = ownerB)
        assertTrue(registry.contains("shared"))
        registry.unregister("shared", owner = ownerA)
        assertFalse(registry.contains("shared"))
    }

    @Test
    fun registry_rejectsCycleHostConflictAndUnsafeKey() {
        val hostA = Any()
        val hostB = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        val owner = Any()

        assertTrue(registry.put("a", hostA, owner = owner, kind = ReplayComposeNodeKind.Container))
        assertTrue(
            registry.put(
                "b",
                hostA,
                owner = Any(),
                parentKey = "a",
                kind = ReplayComposeNodeKind.Container,
            ),
        )
        assertFalse(
            registry.put(
                "a",
                hostA,
                owner = owner,
                parentKey = "b",
                kind = ReplayComposeNodeKind.Container,
            ),
        )

        assertTrue(registry.put("only-a", hostA, owner = Any(), textSupplier = { "ok" }))
        assertFalse(registry.put("only-a", hostB, owner = Any(), textSupplier = { "ok" }))
        assertFalse(registry.put("bad key", hostA, owner = Any()))
    }

    @Test
    fun registry_omitsGoneChildrenFromParentChildIds() {
        val host = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        assertTrue(
            registry.put(
                "parent",
                host,
                kind = ReplayComposeNodeKind.Container,
                bounds = ComposeCaptureBounds(0.0, 0.0, 100.0, 100.0),
            ),
        )
        assertTrue(
            registry.put(
                "visible-child",
                host,
                parentKey = "parent",
                bounds = ComposeCaptureBounds(0.0, 0.0, 40.0, 20.0),
                textSupplier = { "shown" },
            ),
        )
        assertTrue(
            registry.put(
                "gone-child",
                host,
                parentKey = "parent",
                bounds = ComposeCaptureBounds(0.0, 20.0, 40.0, 40.0),
                visibility = "gone",
                textSupplier = { "hidden" },
            ),
        )
        assertTrue(
            registry.put(
                "zero-child",
                host,
                parentKey = "parent",
                bounds = ComposeCaptureBounds(10.0, 10.0, 10.0, 10.0),
                textSupplier = { "zero" },
            ),
        )

        val nodes = registry.captureUnderHost(host, 1L, 0.0, 0.0)
        val parent = nodes.first { it.type == "container" }
        val visible = nodes.first { it.text == "shown" }
        assertEquals(listOf(visible.id), parent.children)
        assertEquals(2, nodes.size)
        assertTrue(nodes.none { it.text == "hidden" || it.text == "zero" })
    }

    @Test
    fun registry_privacyAndTextUpdateWithoutNewBounds() {
        val host = Any()
        val owner = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        val bounds = ComposeCaptureBounds(0.0, 0.0, 40.0, 20.0)

        assertTrue(
            registry.put(
                "label",
                host,
                owner = owner,
                privacy = ReplayPrivacyMode.Unmask,
                bounds = bounds,
                textSupplier = { "first" },
            ),
        )
        assertEquals("first", registry.captureUnderHost(host, 1L, 0.0, 0.0).single().text)

        assertTrue(
            registry.put(
                "label",
                host,
                owner = owner,
                privacy = ReplayPrivacyMode.Mask,
                bounds = bounds,
                textSupplier = { "second-should-not-leak" },
            ),
        )
        assertEquals("••••", registry.captureUnderHost(host, 1L, 0.0, 0.0).single().text)

        assertTrue(
            registry.put(
                "label",
                host,
                owner = owner,
                kind = ReplayComposeNodeKind.LazyList,
                privacy = ReplayPrivacyMode.Block,
                bounds = bounds,
            ),
        )
        val blocked = registry.captureUnderHost(host, 1L, 0.0, 0.0).single()
        assertEquals("blocked", blocked.type)
        assertNull(blocked.text)
    }

    @Test
    fun registry_stableIdAcrossReregistration_andClearsOnStop() {
        val host = Any()
        val owner = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        assertTrue(
            registry.put(
                "profile-alias",
                host,
                owner = owner,
                privacy = ReplayPrivacyMode.Unmask,
                bounds = ComposeCaptureBounds(0.0, 0.0, 40.0, 20.0),
                textSupplier = { "alias" },
            ),
        )
        val firstId = registry.idOf("profile-alias")
        assertNotNull(firstId)

        assertTrue(
            registry.put(
                "profile-alias",
                host,
                owner = owner,
                privacy = ReplayPrivacyMode.Unmask,
                bounds = ComposeCaptureBounds(0.0, 0.0, 50.0, 20.0),
                textSupplier = { "alias" },
            ),
        )
        assertEquals(firstId, registry.idOf("profile-alias"))

        val itemKey = ReplayComposeKeys.itemKey("orders", "sku-9")
        val itemOwner = Any()
        assertTrue(
            registry.put(
                itemKey,
                host,
                owner = itemOwner,
                bounds = ComposeCaptureBounds(0.0, 20.0, 40.0, 40.0),
                textSupplier = { "item" },
            ),
        )
        val itemId = registry.idOf(itemKey)
        assertTrue(
            registry.put(
                itemKey,
                host,
                owner = itemOwner,
                bounds = ComposeCaptureBounds(0.0, 30.0, 40.0, 50.0),
                textSupplier = { "item" },
            ),
        )
        assertEquals(itemId, registry.idOf(itemKey))

        registry.clear()
        assertFalse(registry.isActive)
        assertEquals(0, registry.size())
        assertEquals(0, registry.orphanCount())
        assertFalse(registry.put("after-clear", host))
    }

    @Test
    fun registry_restagesDescendantsWhenParentBecomesOrphan() {
        val host = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        val maskOwner = Any()
        val childOwner = Any()

        assertTrue(
            registry.put(
                "masked-card",
                host,
                owner = maskOwner,
                kind = ReplayComposeNodeKind.Container,
                privacy = ReplayPrivacyMode.Mask,
                bounds = ComposeCaptureBounds(0.0, 0.0, 200.0, 200.0),
            ),
        )
        assertTrue(
            registry.put(
                "secret-label",
                host,
                owner = childOwner,
                parentKey = "masked-card",
                privacy = ReplayPrivacyMode.Default,
                bounds = ComposeCaptureBounds(10.0, 10.0, 100.0, 30.0),
                textSupplier = { "SECRET_MASKED_CHILD_3E91" },
            ),
        )

        val before = registry.captureUnderHost(host, 1L, 0.0, 0.0)
        assertEquals("••••", before.first { it.type == "text" }.text)

        // Re-parent the Mask container under a missing ancestor → whole subtree orphans.
        assertTrue(
            registry.put(
                "masked-card",
                host,
                owner = maskOwner,
                parentKey = "missing-shell",
                kind = ReplayComposeNodeKind.Container,
                privacy = ReplayPrivacyMode.Mask,
                bounds = ComposeCaptureBounds(0.0, 0.0, 200.0, 200.0),
            ),
        )
        assertTrue(registry.isOrphan("masked-card"))
        assertTrue(registry.isOrphan("secret-label"))
        assertFalse(registry.contains("masked-card"))
        assertFalse(registry.contains("secret-label"))

        val mid = registry.captureUnderHost(host, 1L, 0.0, 0.0)
        assertTrue(mid.isEmpty())
        assertTrue(mid.none { it.text?.contains("SECRET_MASKED_CHILD_3E91") == true })

        // Restore ancestor chain: shell → masked-card → secret-label.
        assertTrue(
            registry.put(
                "missing-shell",
                host,
                kind = ReplayComposeNodeKind.Container,
                privacy = ReplayPrivacyMode.Default,
                bounds = ComposeCaptureBounds(0.0, 0.0, 220.0, 220.0),
            ),
        )
        assertTrue(registry.contains("masked-card"))
        assertTrue(registry.contains("secret-label"))

        val after = registry.captureUnderHost(host, 1L, 0.0, 0.0)
        val label = after.first { it.type == "text" }
        assertEquals("••••", label.text)
        assertFalse(label.text!!.contains("SECRET_MASKED_CHILD_3E91"))
    }

    @Test
    fun registry_parentMaskChildUnmask_andPasswordOverridesUnmask() {
        val host = Any()
        val registry = ReplayComposeRegistry(ViewIdentityMap(), textPolicy)
        assertTrue(
            registry.put(
                "card",
                host,
                kind = ReplayComposeNodeKind.Container,
                privacy = ReplayPrivacyMode.Mask,
                bounds = ComposeCaptureBounds(0.0, 0.0, 200.0, 200.0),
            ),
        )
        assertTrue(
            registry.put(
                "public-alias",
                host,
                parentKey = "card",
                privacy = ReplayPrivacyMode.Unmask,
                bounds = ComposeCaptureBounds(10.0, 10.0, 100.0, 30.0),
                textSupplier = { "public-name" },
            ),
        )
        assertTrue(
            registry.put(
                "password",
                host,
                parentKey = "card",
                kind = ReplayComposeNodeKind.Input,
                privacy = ReplayPrivacyMode.Unmask,
                inputKind = ReplayComposeInputKind.Password,
                bounds = ComposeCaptureBounds(10.0, 40.0, 100.0, 70.0),
                textSupplier = { "SECRET_PASSWORD_7A22" },
            ),
        )

        val nodes = registry.captureUnderHost(host, 99L, 0.0, 0.0)
        val alias = nodes.first { it.type == "text" }
        val password = nodes.first { it.type == "editText" }
        assertEquals("public-name", alias.text)
        assertEquals("••••", password.text)
        assertNotEquals("SECRET_PASSWORD_7A22", password.text)
    }
}
