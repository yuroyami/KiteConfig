package io.github.yuroyami.kiteconfig

import io.github.yuroyami.kiteconfig.core.validateLogoBackgroundColorHex
import io.github.yuroyami.kiteconfig.core.validateLogoSafeZoneRatio
import org.gradle.api.GradleException

/**
 * Fails when the icon reaches [platform] with half of its art missing.
 *
 * It reads the values that [platform] receives, so art in a platform block counts, and
 * the message names the platform that has to change.
 */
internal fun requireLogoArt(ext: KiteConfigExtension, platform: KitePlatform) {
    val block = platform.name.lowercase()
    val hasForeground = ext.effectiveLogoForegroundFor(platform).isPresent
    val hasBackground = ext.effectiveLogoBackgroundFor(platform).isPresent
    val problem = when {
        hasForeground && hasBackground -> null
        hasForeground -> "has a foreground but no background on $block"
        hasBackground -> "has a background but no foreground on $block"
        else -> "requires a foreground and a background on $block"
    }
    if (problem != null) {
        throw GradleException(
            "kiteConfig { logo { } } $problem. Set foreground = file(\"...\") and " +
                "background = color(\"#RRGGBB\") or background = image(file(\"...\")), in logo { } for every " +
                "platform or in $block { logo { } }. To leave $block out, set $block { logo { enabled = false } }.",
        )
    }
    ext.effectiveLogoBackgroundColorFor(platform).orNull?.let(::validateLogoBackgroundColorHex)
    ext.effectiveLogoScaleFor(platform).orNull?.let(::validateLogoSafeZoneRatio)
}
