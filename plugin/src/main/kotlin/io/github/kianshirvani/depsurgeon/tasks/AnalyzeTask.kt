package io.github.kianshirvani.depsurgeon.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.tasks.TaskAction

/**
 * Orchestration task that runs the complete DepSurgeon Track A analysis.
 *
 * This task depends on depSurgeonReport, which in turn depends on:
 *   - depSurgeonDuplicates → buildHealth (generates duplicate class analysis)
 *   - dependencyCheckAnalyze (generates CVE data)
 *   - cyclonedxBom (generates SBOM)
 *
 * The task dependency chain is configured in DepSurgeonPlugin.afterEvaluate
 * to ensure all upstream tools run before report aggregation.
 */
abstract class AnalyzeTask : DefaultTask() {

    @TaskAction
    fun analyze() {
        logger.lifecycle("DepSurgeon: All Track A analysis tools completed successfully.")
    }
}
