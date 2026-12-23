package io.github.kanhaiyamisra.jarvis.settings

import io.github.kanhaiyamisra.jarvis.common.model.ImageMaxResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLogicTest {

    @Test
    fun `parseUnlimitedContextInput accepts arbitrarily large positive integers without clamping`() {
        val v64k = SettingsLogic.parseUnlimitedContextInput("65536")
        assertTrue(v64k.isValid)
        assertFalse(v64k.isAutoSafe)
        assertEquals(65536, v64k.tokens)

        val v128k = SettingsLogic.parseUnlimitedContextInput("131072")
        assertTrue(v128k.isValid)
        assertEquals(131072, v128k.tokens)

        val v512k = SettingsLogic.parseUnlimitedContextInput("524288")
        assertTrue(v512k.isValid)
        assertEquals(524288, v512k.tokens)

        val withCommas = SettingsLogic.parseUnlimitedContextInput("262,144")
        assertTrue(withCommas.isValid)
        assertEquals(262144, withCommas.tokens)

        val autoSafe = SettingsLogic.parseUnlimitedContextInput("   ")
        assertTrue(autoSafe.isValid)
        assertTrue(autoSafe.isAutoSafe)
        assertNull(autoSafe.tokens)
    }

    @Test
    fun `parseUnlimitedContextInput rejects zero negative non-numeric and overflow cleanly`() {
        assertFalse(SettingsLogic.parseUnlimitedContextInput("0").isValid)
        assertFalse(SettingsLogic.parseUnlimitedContextInput("000").isValid)
        assertFalse(SettingsLogic.parseUnlimitedContextInput("-4096").isValid)
        assertFalse(SettingsLogic.parseUnlimitedContextInput("16k").isValid)
        assertFalse(SettingsLogic.parseUnlimitedContextInput("4096.5").isValid)
        assertFalse(SettingsLogic.parseUnlimitedContextInput("999999999999").isValid)
    }

    @Test
    fun `assessContextRisk triggers NONE AMBER_TIGHT and RED_OOM_RISK without modifying requested tokens`() {
        val safe = SettingsLogic.assessContextRisk(
            requestedTokens = 16384,
            safeRecommended = 16384,
            hardCrashCeiling = 24576,
            estimatedKvBytes = 120L * 1024L * 1024L
        )
        assertEquals(ContextWarningLevel.NONE, safe.warningLevel)
        assertNull(safe.warningMessage)
        assertEquals(16384, safe.effectiveTokens)

        val amber = SettingsLogic.assessContextRisk(
            requestedTokens = 24576,
            safeRecommended = 16384,
            hardCrashCeiling = 24576,
            estimatedKvBytes = 180L * 1024L * 1024L
        )
        assertEquals(ContextWarningLevel.AMBER_TIGHT, amber.warningLevel)
        assertNotNull(amber.warningMessage)
        assertEquals(24576, amber.effectiveTokens)

        val red = SettingsLogic.assessContextRisk(
            requestedTokens = 131072,
            safeRecommended = 16384,
            hardCrashCeiling = 24576,
            estimatedKvBytes = 960L * 1024L * 1024L
        )
        assertEquals(ContextWarningLevel.RED_OOM_RISK, red.warningLevel)
        assertNotNull(red.warningMessage)
        assertEquals(131072, red.effectiveTokens)

        val zeroSafe = SettingsLogic.assessContextRisk(
            requestedTokens = 4096,
            safeRecommended = 0,
            hardCrashCeiling = 0,
            estimatedKvBytes = 64L * 1024L * 1024L
        )
        assertEquals(ContextWarningLevel.RED_OOM_RISK, zeroSafe.warningLevel)
    }

    @Test
    fun `ImagePreprocessor estimateVisionTokens scales monotonically with max resolution`() {
        val t512 = ImagePreprocessor.estimateVisionTokens(4000, 3000, ImageMaxResolution.PX_512)
        val t768 = ImagePreprocessor.estimateVisionTokens(4000, 3000, ImageMaxResolution.PX_768)
        val t1024 = ImagePreprocessor.estimateVisionTokens(4000, 3000, ImageMaxResolution.PX_1024)
        val tOrig = ImagePreprocessor.estimateVisionTokens(4000, 3000, ImageMaxResolution.ORIGINAL)

        assertTrue(t512 < t768)
        assertTrue(t768 < t1024)
        assertTrue(t1024 < tOrig)

        // Exact check for 512x512: ceil(512/28)^2 = 19^2 = 361 tokens
        assertEquals(361, ImagePreprocessor.estimateVisionTokens(512, 512, ImageMaxResolution.PX_512))
        // Never upscales small images
        assertEquals(
            ImagePreprocessor.estimateVisionTokens(400, 300, ImageMaxResolution.ORIGINAL),
            ImagePreprocessor.estimateVisionTokens(400, 300, ImageMaxResolution.PX_1024)
        )
        // Int overload matches enum overload
        assertEquals(t768, ImagePreprocessor.estimateVisionTokens(4000, 3000, 768))
    }

    @Test
    fun `ImagePreprocessor computeScaledDimensions preserves aspect ratio`() {
        val (w, h) = ImagePreprocessor.computeScaledDimensions(4000, 3000, ImageMaxResolution.PX_1024)
        assertEquals(1024, w)
        assertEquals(768, h)

        val (pw, ph) = ImagePreprocessor.computeScaledDimensions(1080, 2400, ImageMaxResolution.PX_768)
        assertEquals(768, ph)
        assertEquals(346, pw)
    }

    @Test
    fun `maskApiKey hides secret middle characters cleanly`() {
        assertEquals("", SettingsLogic.maskApiKey(""))
        assertEquals("••••••••", SettingsLogic.maskApiKey("short"))
        assertEquals("sk-••••••••abcd", SettingsLogic.maskApiKey("sk-proj-1234567890abcd"))
    }
}
