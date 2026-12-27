package io.github.yuroyami.kiteconfig

import java.io.File
import org.junit.jupiter.api.Assertions.assertTrue

/** The pages of the docs site. */
internal fun docsPages(): List<File> {
    val pages = File("docs").listFiles { file -> file.extension == "md" }.orEmpty().sortedBy { it.name }
    assertTrue(pages.any { it.name == "settings.md" }, "expected the docs pages, got ${File("docs").absolutePath}")
    return pages
}
