package io.github.yuroyami.kiteconfig

import java.io.File

/** Puts the built plugin jar into a Maven repository below [projectDir], as version `test-fixture`. */
internal fun publishPluginFixture(projectDir: File) {
    fun write(path: String, content: String) =
        File(projectDir, path).run { parentFile.mkdirs(); writeText(content) }

    val sourceJar = File(
        requireNotNull(System.getProperty("kiteconfig.test.pluginJar")) {
            "The test task did not provide the plugin JAR path"
        },
    )
    check(sourceJar.isFile) { "Plugin JAR does not exist: $sourceJar" }

    val mainBase = "plugin-repository/io/github/yuroyami/kiteconfig/test-fixture"
    val markerBase =
        "plugin-repository/io/github/yuroyami/kiteconfig/io.github.yuroyami.kiteconfig.gradle.plugin/test-fixture"
    val publishedJar = File(projectDir, "$mainBase/kiteconfig-test-fixture.jar")
    publishedJar.parentFile.mkdirs()
    sourceJar.copyTo(publishedJar, overwrite = true)
    write(
        "$mainBase/kiteconfig-test-fixture.pom",
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <project xmlns="http://maven.apache.org/POM/4.0.0">
          <modelVersion>4.0.0</modelVersion>
          <groupId>io.github.yuroyami</groupId>
          <artifactId>kiteconfig</artifactId>
          <version>test-fixture</version>
          <packaging>jar</packaging>
        </project>
        """.trimIndent(),
    )
    write(
        "$markerBase/io.github.yuroyami.kiteconfig.gradle.plugin-test-fixture.pom",
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <project xmlns="http://maven.apache.org/POM/4.0.0">
          <modelVersion>4.0.0</modelVersion>
          <groupId>io.github.yuroyami.kiteconfig</groupId>
          <artifactId>io.github.yuroyami.kiteconfig.gradle.plugin</artifactId>
          <version>test-fixture</version>
          <packaging>pom</packaging>
          <dependencies>
            <dependency>
              <groupId>io.github.yuroyami</groupId>
              <artifactId>kiteconfig</artifactId>
              <version>test-fixture</version>
            </dependency>
          </dependencies>
        </project>
        """.trimIndent(),
    )
}

/** Finds an SDK the same way a consumer build would, without guessing. */
internal fun androidSdkDirectory(): File? {
    sequenceOf("ANDROID_HOME", "ANDROID_SDK_ROOT")
        .mapNotNull { System.getenv(it)?.takeIf(String::isNotBlank) }
        .map(::File)
        .firstOrNull { it.resolve("platforms").isDirectory }
        ?.let { return it }
    val local = File(System.getProperty("user.dir")).resolve("local.properties")
    if (!local.isFile) return null
    return local.readLines()
        .firstOrNull { it.trimStart().startsWith("sdk.dir=") }
        ?.substringAfter("sdk.dir=")
        ?.replace("\\\\", "\\")
        ?.trim()
        ?.let(::File)
        ?.takeIf { it.resolve("platforms").isDirectory }
}
