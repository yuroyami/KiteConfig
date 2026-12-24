package io.github.yuroyami.kiteconfig

import org.gradle.api.provider.Provider

/**
 * What one platform receives. A null value is either unset or switched off for that platform.
 *
 * The locale tags are kept as they were written, so a check can tell that a tag is not canonical.
 */
internal data class KiteDeliveredValues(
    val appName: String? = null,
    val appId: String? = null,
    val version: String? = null,
    val buildNumber: String? = null,
    val locales: List<String> = emptyList(),
    val logo: Boolean = false,
    val splash: Boolean = false,
)

/*
 * The providers below are the one place that joins a value to its switch. The tasks that write a
 * file and the checks that read it back both use them, so the two cannot expect different values.
 * A closed switch gives an absent provider, and the value behind it is not read.
 */

internal fun KiteConfigExtension.deliveredAppName(p: KitePlatform): Provider<String> =
    whenOpen(appNameFlowsTo(p), effectiveAppNameFor(p))

internal fun KiteConfigExtension.deliveredAppId(p: KitePlatform): Provider<String> =
    whenOpen(appIdFlowsTo(p), effectiveAppIdFor(p))

internal fun KiteConfigExtension.deliveredVersion(p: KitePlatform): Provider<String> =
    whenOpen(versionFlowsTo(p), effectiveVersionFor(p))

internal fun KiteConfigExtension.deliveredBuildNumber(p: KitePlatform): Provider<String> =
    whenOpen(versionFlowsTo(p), effectiveBuildNumberFor(p))

/** The canonical tags [p] receives, or an empty list when its locales are switched off. */
internal fun KiteConfigExtension.deliveredLocales(p: KitePlatform): Provider<List<String>> =
    whenOpen(localesFlowsTo(p), canonicalLocalesFor(p)).orElse(emptyList())

private fun <T : Any> whenOpen(gate: Provider<Boolean>, value: Provider<T>): Provider<T> =
    gate.map { open -> open.takeIf { it } }.flatMap { value }
