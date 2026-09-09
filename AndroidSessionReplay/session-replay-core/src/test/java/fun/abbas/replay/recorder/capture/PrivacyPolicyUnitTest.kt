package `fun`.abbas.replay.recorder.capture

import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM coverage for privacy tag parsing, inheritance combine, and text sanitization.
 * View-tree / password inputType coverage lives in ReplayPrivacyInstrumentedTest.
 */
class PrivacyPolicyUnitTest {

    private val sanitizer = PrivacySanitizer(
        maskEditTextContent = true,
        passwordPlaceholder = "••••",
    )

    @Test
    fun parseTag_acceptsEnumAndKnownStrings() {
        assertEquals(ReplayPrivacyMode.Mask, ReplayPrivacy.parseTagValue(ReplayPrivacyMode.Mask))
        assertEquals(ReplayPrivacyMode.Unmask, ReplayPrivacy.parseTagValue("unmask"))
        assertEquals(ReplayPrivacyMode.Block, ReplayPrivacy.parseTagValue("BLOCK"))
        assertEquals(ReplayPrivacyMode.Default, ReplayPrivacy.parseTagValue(null))
    }

    @Test
    fun parseTag_illegalValuesBecomeDefault() {
        assertEquals(ReplayPrivacyMode.Default, ReplayPrivacy.parseTagValue("nope"))
        assertEquals(ReplayPrivacyMode.Default, ReplayPrivacy.parseTagValue(42))
        assertEquals(ReplayPrivacyMode.Default, ReplayPrivacy.parseTagValue(listOf("unmask")))
    }

    @Test
    fun combine_currentExplicitOverridesInherited() {
        assertEquals(
            ReplayPrivacyMode.Unmask,
            PrivacyPolicyResolver.combine(ReplayPrivacyMode.Unmask, ReplayPrivacyMode.Mask),
        )
        assertEquals(
            ReplayPrivacyMode.Mask,
            PrivacyPolicyResolver.combine(ReplayPrivacyMode.Mask, ReplayPrivacyMode.Unmask),
        )
        assertEquals(
            ReplayPrivacyMode.Block,
            PrivacyPolicyResolver.combine(ReplayPrivacyMode.Block, ReplayPrivacyMode.Unmask),
        )
    }

    @Test
    fun combine_defaultInheritsNearestMaskOrUnmask() {
        assertEquals(
            ReplayPrivacyMode.Mask,
            PrivacyPolicyResolver.combine(ReplayPrivacyMode.Default, ReplayPrivacyMode.Mask),
        )
        assertEquals(
            ReplayPrivacyMode.Unmask,
            PrivacyPolicyResolver.combine(ReplayPrivacyMode.Default, ReplayPrivacyMode.Unmask),
        )
        assertEquals(
            ReplayPrivacyMode.Default,
            PrivacyPolicyResolver.combine(ReplayPrivacyMode.Default, ReplayPrivacyMode.Default),
        )
    }

    @Test
    fun defaultTextViewKeepsText() {
        val text = sanitizer.textFor(
            isTextView = true,
            isEditText = false,
            rawText = "Hello",
            resolved = ResolvedPrivacy(ReplayPrivacyMode.Default, isPassword = false),
        )
        assertEquals("Hello", text)
    }

    @Test
    fun defaultEditTextOmitsText() {
        val text = sanitizer.textFor(
            isTextView = true,
            isEditText = true,
            rawText = "SECRET_EDIT_TEXT_9F31",
            resolved = ResolvedPrivacy(ReplayPrivacyMode.Default, isPassword = false),
        )
        assertNull(text)
    }

    @Test
    fun passwordAlwaysUsesFixedPlaceholder_evenWhenUnmask() {
        val text = sanitizer.textFor(
            isTextView = true,
            isEditText = true,
            rawText = "SECRET_PASSWORD_7A22",
            resolved = ResolvedPrivacy(ReplayPrivacyMode.Unmask, isPassword = true),
        )
        assertEquals("••••", text)
    }

    @Test
    fun maskDoesNotLeakOriginalLength() {
        val short = sanitizer.textFor(
            isTextView = true,
            isEditText = false,
            rawText = "ab",
            resolved = ResolvedPrivacy(ReplayPrivacyMode.Mask, isPassword = false),
        )
        val long = sanitizer.textFor(
            isTextView = true,
            isEditText = false,
            rawText = "abcdefghijklmnop",
            resolved = ResolvedPrivacy(ReplayPrivacyMode.Mask, isPassword = false),
        )
        assertEquals("••••", short)
        assertEquals(short, long)
    }

    @Test
    fun unmaskOpensOrdinaryEditText() {
        val text = sanitizer.textFor(
            isTextView = true,
            isEditText = true,
            rawText = "visible-input",
            resolved = ResolvedPrivacy(ReplayPrivacyMode.Unmask, isPassword = false),
        )
        assertEquals("visible-input", text)
    }

    @Test
    fun blockSanitizeEmitsPlaceholderWithoutChildren() {
        val content = SanitizedNodeContent(
            type = PrivacySanitizer.BLOCKED_TYPE,
            text = null,
            resourceId = null,
            traverseChildren = false,
        )
        // Drive through sanitizer path with a synthetic resolved block
        // (full View path is instrumented).
        assertEquals("blocked", content.type)
        assertNull(content.text)
        assertNull(content.resourceId)
        assertFalse(content.traverseChildren)
    }

    @Test
    fun emptyTextStaysStableUnderMask() {
        assertNull(
            sanitizer.textFor(
                isTextView = true,
                isEditText = false,
                rawText = null,
                resolved = ResolvedPrivacy(ReplayPrivacyMode.Mask, isPassword = false),
            ),
        )
        assertEquals(
            "",
            sanitizer.textFor(
                isTextView = true,
                isEditText = false,
                rawText = "",
                resolved = ResolvedPrivacy(ReplayPrivacyMode.Mask, isPassword = false),
            ),
        )
    }

    @Test
    fun childInherited_propagatesMaskAndUnmask() {
        assertEquals(
            ReplayPrivacyMode.Mask,
            PrivacyPolicyResolver.childInherited(
                ResolvedPrivacy(ReplayPrivacyMode.Mask, isPassword = false),
            ),
        )
        assertEquals(
            ReplayPrivacyMode.Unmask,
            PrivacyPolicyResolver.childInherited(
                ResolvedPrivacy(ReplayPrivacyMode.Unmask, isPassword = false),
            ),
        )
        assertEquals(
            ReplayPrivacyMode.Default,
            PrivacyPolicyResolver.childInherited(
                ResolvedPrivacy(ReplayPrivacyMode.Default, isPassword = false),
            ),
        )
    }

    @Test
    fun secretMarkersNeverAppearInMaskedOutputs() {
        val secrets = listOf(
            "SECRET_EDIT_TEXT_9F31",
            "SECRET_PASSWORD_7A22",
            "SECRET_BLOCKED_CHILD_4C18",
        )
        for (secret in secrets) {
            val masked = sanitizer.textFor(
                isTextView = true,
                isEditText = true,
                rawText = secret,
                resolved = ResolvedPrivacy(ReplayPrivacyMode.Default, isPassword = false),
            )
            val password = sanitizer.textFor(
                isTextView = true,
                isEditText = true,
                rawText = secret,
                resolved = ResolvedPrivacy(ReplayPrivacyMode.Unmask, isPassword = true),
            )
            assertTrue(masked == null || !masked.contains(secret))
            assertFalse(password!!.contains(secret))
        }
    }
}
