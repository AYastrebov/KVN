package com.github.kvn.gradle

import org.gradle.api.Project
import org.gradle.api.tasks.PathSensitivity

/**
 * Makes `prepareAppResources`' output an input of the tasks that run
 * jpackage over it ([APP_IMAGE_JPACKAGE_TASKS]).
 *
 * Compose does not fingerprint the staged resources there (`appResourcesDir`
 * is `@Internal`, on 1.12.2 and 1.13.0 alike): none of the tracked input files
 * is under `compose/tmp/prepareAppResources`. So a new daemon -- a shoes
 * bump, with nothing else changed -- left the app image up to date and
 * packaged the previous `shoesd`. Found bumping 0.8.1 to 0.8.2: the
 * staging held 0.8.2, `KVN.app` kept 0.8.1, and the dmg built from it
 * would have shipped the DNS-revert defect 0.8.2 fixes.
 *
 * Declared from each task's own `configureEach`, the one mutation the
 * container allows there (see the note on `finalizedBy` in
 * [DesktopPackagingPlugin]); the staging task is looked up by name when the
 * input is resolved, since Compose registers it lazily.
 */
internal fun Project.wireAppResourcesInput() {
    val staged =
        provider {
            tasks
                .getByName(PREPARE_APP_RESOURCES)
                .outputs.files
        }
    tasks.matching { it.name in APP_IMAGE_JPACKAGE_TASKS.values }.configureEach {
        inputs
            .files(staged)
            .withPropertyName("kvnStagedAppResources")
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
}
