package com.github.kvn.gradle

import org.gradle.api.Project
import org.gradle.api.tasks.PathSensitivity

/**
 * Makes `prepareAppResources`' output an input of every task that runs
 * jpackage over it ([appResourcesReaders]).
 *
 * Compose does not fingerprint the staged resources on those tasks: of
 * `createDistributable`'s 356 tracked input files on Compose 1.12.2, none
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
internal fun Project.wireAppResourcesInput(osName: String) {
    val readers = appResourcesReaders(osName)
    val staged =
        provider {
            tasks
                .getByName(PREPARE_APP_RESOURCES)
                .outputs.files
        }
    tasks.matching { it.name in readers }.configureEach {
        inputs
            .files(staged)
            .withPropertyName("kvnStagedAppResources")
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

/**
 * Every task that runs jpackage over `prepareAppResources`' output: the app
 * images, Linux's packages and Windows' MSIs. Not `packageDmg`, which reads
 * `createDistributable`'s finished image rather than the staging -- it is
 * invalidated through that image.
 */
internal fun appResourcesReaders(osName: String): Set<String> =
    desktopPackagingTargets(osName).map { it.packagingTaskName }.toSet() + stagedDaemonCheckedBy(osName)
