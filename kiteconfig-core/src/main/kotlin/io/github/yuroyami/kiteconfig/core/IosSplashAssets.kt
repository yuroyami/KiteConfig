package io.github.yuroyami.kiteconfig.core

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/** Catalog entry that holds the splash plate color; also the `UIColorName` value. */
@InternalKiteCoreApi
public const val IOS_SPLASH_COLORSET: String = "KiteSplashBackground"

/** Catalog entry that holds the splash art; also the `UIImageName` value. */
@InternalKiteCoreApi
public const val IOS_SPLASH_IMAGESET: String = "KiteSplashImage"

@InternalKiteCoreApi
public const val IOS_SPLASH_IMAGE_FILE: String = "KiteSplashImage.png"
internal const val IOS_SPLASH_DARK_IMAGE_FILE = "KiteSplashImage-dark.png"

/** The Info.plist key the splash owns, plus the three entries it writes inside it. */
@InternalKiteCoreApi
public const val IOS_LAUNCH_SCREEN_KEY: String = "UILaunchScreen"
internal const val IOS_LAUNCH_SCREEN_COLOR_KEY = "UIColorName"
internal const val IOS_LAUNCH_SCREEN_IMAGE_KEY = "UIImageName"
internal const val IOS_LAUNCH_SCREEN_SAFE_AREA_KEY = "UIImageRespectsSafeAreaInsets"

private const val IOS_LAUNCH_STORYBOARD_KEY = "UILaunchStoryboardName"
private val SPLASH_HEX_RE = Regex("""#[0-9A-Fa-f]{6}|#[0-9A-Fa-f]{8}""")

// --- Asset catalog --------------------------------------------------------

/** Parse a splash plate color, naming [label] when the text is not a hex color. */
@InternalKiteCoreApi
public fun parseIosSplashColor(hex: String, label: String): Color {
    require(SPLASH_HEX_RE.matches(hex)) {
        "$label must be #RRGGBB or #AARRGGBB (Android convention, alpha first), got: " +
            diagnosticSafeText(hex, 32)
    }
    return parseLogoBackgroundColor(hex)
}

/** Every file the iOS splash installer owns under an `Assets.xcassets` directory. */
@InternalKiteCoreApi
public fun iosSplashOwnedPaths(assetsDir: File, withDarkImage: Boolean): List<File> =
    iosSplashOwnedRelativePaths(withDarkImage).map { assetsDir.resolve(it) }

/** The same owned files as catalog-relative `/` separated paths. */
internal fun iosSplashOwnedRelativePaths(withDarkImage: Boolean): List<String> = buildList {
    add("$IOS_SPLASH_COLORSET.colorset/Contents.json")
    add("$IOS_SPLASH_IMAGESET.imageset/Contents.json")
    add("$IOS_SPLASH_IMAGESET.imageset/$IOS_SPLASH_IMAGE_FILE")
    if (withDarkImage) add("$IOS_SPLASH_IMAGESET.imageset/$IOS_SPLASH_DARK_IMAGE_FILE")
}

/** `KiteSplashBackground.colorset/Contents.json`; the dark entry appears only when [darkColor] is set. */
internal fun iosSplashColorsetJson(color: Color, darkColor: Color?): String = catalogJson(
    "colors",
    listOfNotNull(
        colorEntryLines(color, dark = false),
        darkColor?.let { colorEntryLines(it, dark = true) },
    ),
)

/** `KiteSplashImage.imageset/Contents.json`; the dark entry appears only when [withDarkImage] is true. */
internal fun iosSplashImagesetJson(withDarkImage: Boolean): String = catalogJson(
    "images",
    listOfNotNull(
        imageEntryLines(IOS_SPLASH_IMAGE_FILE, dark = false),
        if (withDarkImage) imageEntryLines(IOS_SPLASH_DARK_IMAGE_FILE, dark = true) else null,
    ),
)

/** Render the whole splash catalog, keyed by catalog-relative path in write order. */
@InternalKiteCoreApi
public fun renderIosSplashAssets(
    color: Color,
    darkColor: Color?,
    image: BufferedImage,
    darkImage: BufferedImage?,
): LinkedHashMap<String, ByteArray> {
    val rendered = LinkedHashMap<String, ByteArray>()
    rendered["$IOS_SPLASH_COLORSET.colorset/Contents.json"] =
        iosSplashColorsetJson(color, darkColor).toByteArray(StandardCharsets.UTF_8)
    rendered["$IOS_SPLASH_IMAGESET.imageset/Contents.json"] =
        iosSplashImagesetJson(darkImage != null).toByteArray(StandardCharsets.UTF_8)
    rendered["$IOS_SPLASH_IMAGESET.imageset/$IOS_SPLASH_IMAGE_FILE"] =
        encodePng(image, "iOS splash image")
    darkImage?.let {
        rendered["$IOS_SPLASH_IMAGESET.imageset/$IOS_SPLASH_DARK_IMAGE_FILE"] =
            encodePng(it, "iOS dark splash image")
    }
    return rendered
}

/**
 * Owner id for the splash entries in one specific asset catalog.
 *
 * Two catalogs can share a directory name, so the id hashes the path relative to
 * the project root. Each catalog then owns its own files and cannot claim
 * another's.
 */
@InternalKiteCoreApi
public fun iosSplashCatalogIdentity(projectRoot: File, assetsDir: File): String {
    val root = projectRoot.toPath().toAbsolutePath().normalize()
    val output = assetsDir.toPath().toAbsolutePath().normalize()
    require(output.startsWith(root)) { "iOS splash asset catalog is outside project root: $output" }
    val relative = root.relativize(output).joinToString("/") { it.toString() }
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(relative.toByteArray(StandardCharsets.UTF_8))
        .take(10)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return "ios-splash-$hash"
}

/** Where this catalog's splash ownership receipt lives, beside the catalog rather than inside it. */
@InternalKiteCoreApi
public fun iosSplashManifestFile(assetsDir: File, identity: String): File =
    (assetsDir.parentFile ?: assetsDir).resolve(".kiteconfig/$identity/owned-files-v1")

/**
 * Install [rendered] under [assetsDir] through the ownership machinery.
 *
 * The installer used to write each file directly, so an existing hand-made
 * `KiteSplashImage.png` was replaced with no recovery copy even with backups on,
 * and a dark image left behind by an earlier run was never cleaned up. Both are
 * the ownership receipt's job: it refuses unknown or hand-edited content, and it
 * removes the files this installer owns that the new set no longer contains.
 *
 * Returns the catalog-relative paths this installer now owns.
 */
@InternalKiteCoreApi
public fun writeIosSplashAssets(
    assetsDir: File,
    rendered: Map<String, ByteArray>,
    projectRoot: File,
    backupRoot: File,
    backup: Boolean,
    logger: KiteLog,
): List<String> {
    OwnedOutputSafety.requireSafePath(assetsDir, "iOS splash asset catalog")
    val identity = iosSplashCatalogIdentity(projectRoot, assetsDir)
    val manifest = iosSplashManifestFile(assetsDir, identity)
    if (backup) {
        OwnedOutputSafety.replaceInstalledFilesWithBackup(
            installationRoot = assetsDir,
            manifestFile = manifest,
            backupRoot = backupRoot.resolve(identity),
            projectRoot = projectRoot,
            owner = identity,
            files = rendered,
        )
    } else {
        OwnedOutputSafety.replaceInstalledFiles(
            installationRoot = assetsDir,
            manifestFile = manifest,
            projectRoot = projectRoot,
            owner = identity,
            files = rendered,
        )
    }
    logger.info("[kiteConfig] iOS splash assets owned by $identity: ${rendered.keys.joinToString()}")
    return rendered.keys.toList()
}

private fun srgbComponent(channel: Int): String = String.format(Locale.ROOT, "%.3f", channel / 255.0)

private fun darkAppearanceLines(indent: String): List<String> = listOf(
    "$indent\"appearances\" : [",
    "$indent  {",
    "$indent    \"appearance\" : \"luminosity\",",
    "$indent    \"value\" : \"dark\"",
    "$indent  }",
    "$indent],",
)

private fun colorEntryLines(color: Color, dark: Boolean): List<String> = buildList {
    add("    {")
    if (dark) addAll(darkAppearanceLines("      "))
    add("      \"color\" : {")
    add("        \"color-space\" : \"srgb\",")
    add("        \"components\" : {")
    add("          \"alpha\" : \"${srgbComponent(color.alpha)}\",")
    add("          \"blue\" : \"${srgbComponent(color.blue)}\",")
    add("          \"green\" : \"${srgbComponent(color.green)}\",")
    add("          \"red\" : \"${srgbComponent(color.red)}\"")
    add("        }")
    add("      },")
    add("      \"idiom\" : \"universal\"")
    add("    }")
}

private fun imageEntryLines(fileName: String, dark: Boolean): List<String> = buildList {
    add("    {")
    if (dark) addAll(darkAppearanceLines("      "))
    add("      \"filename\" : \"$fileName\",")
    add("      \"idiom\" : \"universal\"")
    add("    }")
}

/** Same shape as the AppIcon catalog writer: two-space indent, spaced colons, kiteconfig author. */
private fun catalogJson(arrayName: String, entries: List<List<String>>): String {
    val body = mutableListOf<String>()
    entries.forEachIndexed { index, entry ->
        entry.forEachIndexed { position, line ->
            body += if (position == entry.lastIndex && index != entries.lastIndex) "$line," else line
        }
    }
    val lines = listOf("{", "  \"$arrayName\" : [") + body + listOf(
        "  ],",
        "  \"info\" : {",
        "    \"author\" : \"kiteconfig\",",
        "    \"version\" : 1",
        "  }",
        "}",
    )
    return lines.joinToString("\n") + "\n"
}

// --- Info.plist UILaunchScreen --------------------------------------------

private val SPLASH_ENTRIES = listOf(
    IOS_LAUNCH_SCREEN_COLOR_KEY to PlistValue.Text(IOS_SPLASH_COLORSET),
    IOS_LAUNCH_SCREEN_IMAGE_KEY to PlistValue.Text(IOS_SPLASH_IMAGESET),
    IOS_LAUNCH_SCREEN_SAFE_AREA_KEY to PlistValue.Flag(true),
)

/**
 * Plan the `UILaunchScreen` dictionary that points at the splash catalog entries.
 *
 * Missing entries are added and an entry with another value is replaced, like every other
 * managed plist key. Other entries of the dictionary stay.
 */
@InternalKiteCoreApi
public fun mergeIosSplashLaunchScreen(xml: String): PlistSanitizeResult {
    val opened = PlistDocument.open(xml)
    val document = opened.document ?: return PlistSanitizeResult(null, emptyList(), emptyList(), emptyList(), opened.errors)
    val inserted = mutableListOf<String>()
    val overwritten = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    if (document.root.entries.containsKey(IOS_LAUNCH_STORYBOARD_KEY)) {
        warnings += "Info.plist declares $IOS_LAUNCH_STORYBOARD_KEY, which iOS prefers over $IOS_LAUNCH_SCREEN_KEY; " +
            "remove it for the kiteConfig splash to show"
    }

    val existing = document.root.entries[IOS_LAUNCH_SCREEN_KEY]
    if (existing?.value?.tag == "dict") {
        val launchScreen = PlistDocument.readDictionary(existing.value, "$IOS_LAUNCH_SCREEN_KEY dictionary")
        if (launchScreen.errors.isNotEmpty()) {
            return PlistSanitizeResult(null, emptyList(), emptyList(), warnings, launchScreen.errors)
        }
        document.setEntries(launchScreen, SPLASH_ENTRIES, inserted, overwritten, "$IOS_LAUNCH_SCREEN_KEY.")
    } else {
        val value = listOf(IOS_LAUNCH_SCREEN_KEY to PlistValue.Dictionary(SPLASH_ENTRIES))
        document.setEntries(document.root, value, inserted, overwritten)
    }
    return plistResult(xml, document, inserted, overwritten, warnings)
}

/**
 * Plan the removal of what [mergeIosSplashLaunchScreen] wrote.
 *
 * An entry goes only while it still names a KiteConfig asset. The dictionary itself stays, even
 * when it is empty: without it iOS runs the app in a small compatibility size.
 */
@InternalKiteCoreApi
public fun removeIosSplashLaunchScreen(xml: String): PlistSanitizeResult {
    if (IOS_SPLASH_COLORSET !in xml && IOS_SPLASH_IMAGESET !in xml) return NO_PLIST_CHANGE
    val opened = PlistDocument.open(xml)
    val document = opened.document ?: return NO_PLIST_CHANGE.copy(errors = opened.errors)
    val existing = document.root.entries[IOS_LAUNCH_SCREEN_KEY]?.value?.takeIf { it.tag == "dict" } ?: return NO_PLIST_CHANGE
    val launchScreen = PlistDocument.readDictionary(existing, "$IOS_LAUNCH_SCREEN_KEY dictionary")
    if (launchScreen.errors.isNotEmpty()) return NO_PLIST_CHANGE.copy(errors = launchScreen.errors)

    fun written(name: String) = SPLASH_ENTRIES.single { it.first == name }.let { (_, value) ->
        launchScreen.entries[name]?.takeIf { it.value.holds(value) }
    }
    val image = written(IOS_LAUNCH_SCREEN_IMAGE_KEY)
    // The safe area entry says something about the image, so it goes with it.
    listOfNotNull(
        written(IOS_LAUNCH_SCREEN_COLOR_KEY),
        image,
        image?.let { written(IOS_LAUNCH_SCREEN_SAFE_AREA_KEY) },
    ).forEach(document::remove)
    return plistResult(xml, document, emptyList(), emptyList(), emptyList())
}

private val NO_PLIST_CHANGE = PlistSanitizeResult(null, emptyList(), emptyList(), emptyList())
