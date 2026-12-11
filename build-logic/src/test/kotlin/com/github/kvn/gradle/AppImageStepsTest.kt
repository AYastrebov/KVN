package com.github.kvn.gradle

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.testfixtures.ProjectBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Where this plugin's steps land among Compose's tasks, on a project that has
 * the tasks and edges Compose 1.13 registers for the app images.
 *
 * The edges and not the names: Compose 1.13 moved jpackage out of
 * `createDistributable` and kept the name for an empty task, and a test that
 * listed names went on passing while the checks ran after the image was built.
 */
class AppImageStepsTest {
    private val project: Project =
        ProjectBuilder.builder().build().also { project ->
            fun task(
                name: String,
                vararg dependencies: String,
            ) = project.tasks.register(name) { dependsOn(*dependencies) }

            project.tasks.register(PREPARE_APP_RESOURCES) { outputs.dir(project.file("staged")) }
            task("createDistributableImpl", PREPARE_APP_RESOURCES)
            task("createDistributable", "createDistributableImpl")
            task("createReleaseDistributableImpl", PREPARE_APP_RESOURCES)
            task("createReleaseAotArchive", "createReleaseDistributableImpl")
            task("createReleaseDistributable", "createReleaseDistributableImpl", "createReleaseAotArchive")

            val ext = project.extensions.create("desktopPackaging", DesktopPackagingExtension::class.java)
            ext.expectedDaemonVersion.set("1.0.0")
            ext.localDaemon.set(false)
            ext.daemonBinaryName.set("shoesd")
            DesktopPackagingPlugin().wire(project, ext, "Linux")
        }

    private fun task(name: String): Task = project.tasks.getByName(name)

    private fun before(name: String): Set<String> =
        generateSequence(setOf(task(name))) { tasks ->
            tasks.flatMap { it.taskDependencies.getDependencies(it) }.toSet().ifEmpty { null }
        }.drop(1).flatten().map { it.name }.toSet()

    @Test
    fun theStagedDaemonIsCheckedBeforeEachImageIsBuilt() {
        for (jpackage in listOf("createDistributableImpl", "createReleaseDistributableImpl")) {
            assertTrue("verifyStagedDaemon" in before(jpackage), jpackage)
        }
    }

    @Test
    fun aNewDaemonAloneRebuildsEachImage() {
        val staged =
            project
                .file("staged")
                .apply { mkdirs() }
                .resolve("shoesd")
                .apply { writeText("") }
        for (jpackage in listOf("createDistributableImpl", "createReleaseDistributableImpl")) {
            assertTrue(
                staged in
                    task(jpackage)
                        .inputs.files.asFileTree.files,
                jpackage,
            )
        }
    }

    /** An image waits for its repair before anything else may read it, and the repair waits for jpackage. */
    @Test
    fun eachImageIsRepairedBeforeItIsHandedOn() {
        assertTrue("fixCreateDistributableExecuteBit" in before("createDistributable"))
        assertTrue("createDistributableImpl" in before("fixCreateDistributableExecuteBit"))
        assertTrue("fixCreateReleaseDistributableExecuteBit" in before("createReleaseDistributable"))
        assertTrue("createReleaseDistributableImpl" in before("fixCreateReleaseDistributableExecuteBit"))
    }

    @Test
    fun theStartupArchiveIsFinishedBeforeTheReleaseImageIsHandedOn() {
        assertTrue("finishReleaseStartupArchive" in before("createReleaseDistributable"))
        assertTrue("createReleaseAotArchive" in before("finishReleaseStartupArchive"))
    }

    /** Building the everyday image starts no app and needs no display. */
    @Test
    fun theDefaultImageHasNoTrainingRun() {
        val steps = before("createDistributable")
        assertFalse(steps.any { "Aot" in it || "StartupArchive" in it }, steps.toString())
        assertEquals(steps, steps.filterNot { "Release" in it }.toSet())
    }
}
