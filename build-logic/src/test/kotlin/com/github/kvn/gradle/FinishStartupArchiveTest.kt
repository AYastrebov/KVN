package com.github.kvn.gradle

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FinishStartupArchiveTest {
    private fun cleaned(
        archive: String,
        paths: Set<String>,
        osName: String = "Mac OS X",
    ) = withoutBuildPath(archive.toByteArray(), paths, osName, Charsets.UTF_8).decodeToString()

    @Test
    fun theBuildPathIsOverwrittenEverywhereAtTheSameLength() {
        assertEquals(
            "\u0000/xxxxx/xxx/xxx/build/a.jar\u0000/xxxxx/xxx/xxx/build/b.jar\u0000",
            cleaned(
                "\u0000/Users/ann/KVN/build/a.jar\u0000/Users/ann/KVN/build/b.jar\u0000",
                setOf("/Users/ann/KVN"),
            ),
        )
    }

    @Test
    fun aPathOutsideAsciiIsCountedInBytes() {
        val before = "/home/zoë/KVN/a.jar"
        val after = cleaned(before, setOf("/home/zoë/KVN"))
        assertEquals("/xxxx/xxxx/xxx/a.jar", after)
        assertEquals(before.toByteArray().size, after.toByteArray().size)
    }

    /** `/tmp` is `/private/tmp` on macOS, and the JVM may have been given either. */
    @Test
    fun eitherSpellingOfTheBuildPathIsEnough() {
        assertEquals("/xxx/xxx/a.jar", cleaned("/tmp/KVN/a.jar", setOf("/tmp/KVN", "/private/tmp/KVN")))
    }

    @Test
    fun aSecondPassChangesNothing() {
        val once = withoutBuildPath("/Users/ann/KVN/a.jar".toByteArray(), setOf("/Users/ann/KVN"), "Linux")
        assertContentEquals(once, withoutBuildPath(once, setOf("/Users/ann/KVN"), "Linux"))
    }

    @Test
    fun windowsPathsMatchInEitherCaseAndSeparatorAndKeepTheirDrive() {
        assertEquals(
            "C:\\xxxxx\\xxx\\a.jar c:/xxxxx/xxx/b.jar",
            cleaned("C:\\Users\\Ann\\a.jar c:/users/ann/b.jar", setOf("C:\\Users\\Ann"), "Windows 11"),
        )
    }

    @Test
    fun anArchiveThatNamesItsJarsSomeOtherWayIsRefused() {
        val failure =
            assertFailsWith<IllegalStateException> { cleaned("/elsewhere/a.jar", setOf("/Users/ann/KVN")) }
        assertTrue("/Users/ann/KVN" in failure.message.orEmpty(), failure.message)
    }

    /** Lines as JBR 21 prints them: from the app's archive, the runtime's own archive, and a jar. */
    @Test
    fun onlyTheAppsOwnArchiveCounts() {
        fun line(source: String) = "[0.057s][info   ][class,load] com.example.MainKt source: $source"
        assertTrue(loadedFromArchive(line("shared objects file (top)"), "com.example.MainKt"))
        assertFalse(loadedFromArchive(line("shared objects file"), "com.example.MainKt"))
        assertFalse(loadedFromArchive(line("file:/opt/kvn/lib/app/desktopApp.jar"), "com.example.MainKt"))
        assertFalse(loadedFromArchive(line("shared objects file (top)"), "com.example.OtherKt"))
    }

    @Test
    fun theLauncherConfigGivesTheMainClassAndTheJarsInOrder() {
        val jars = File("/opt/kvn/lib/app")
        val config =
            LauncherConfig.parse(
                listOf(
                    "[Application]",
                    "app.mainclass=com.example.MainKt",
                    "app.classpath=\$APPDIR/b.jar",
                    "app.classpath=\$APPDIR/a.jar",
                    "[JavaOptions]",
                    "java-options=-XX:SharedArchiveFile=\$APPDIR/app.jsa",
                ),
                jars,
            )
        assertEquals("com.example.MainKt", config.mainClass)
        assertEquals(listOf("${jars.path}/b.jar", "${jars.path}/a.jar"), config.classPath)
    }

    @Test
    fun argumentFileTokensKeepBackslashesAndSpaces() {
        assertEquals("\"C:\\\\Program Files\\\\KVN\"", quotedArgument("C:\\Program Files\\KVN"))
    }
}
