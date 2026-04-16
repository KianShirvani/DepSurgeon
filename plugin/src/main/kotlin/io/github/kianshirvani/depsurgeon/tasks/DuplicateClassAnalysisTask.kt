package io.github.kianshirvani.depsurgeon.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Runs Python script to analyze duplicate classes using dependency-analysis intermediates.
 *
 * Requires dependency-analysis plugin to have run first (intermediates must exist).
 *
 * Outputs:
 *   - build/reports/depsurgeon/duplicate-classes/duplicate-class-usage-stats.json (machine-readable)
 *   - build/reports/depsurgeon/duplicate-classes/duplicate-class-usage-stats.md (human-readable)
 *   - build/reports/depsurgeon/duplicate-classes/duplicate-class-usage-stats.html (interactive report)
 */
abstract class DuplicateClassAnalysisTask : DefaultTask() {

    @get:Internal
    abstract val buildDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    init {
        buildDirectory.convention(project.layout.buildDirectory)
        outputDir.convention(project.layout.buildDirectory.dir("reports/depsurgeon/duplicate-classes"))
    }

    @TaskAction
    fun analyze() {
        val buildDir = buildDirectory.get().asFile
        val outputDirectory = outputDir.get().asFile

        // Check if dependency-analysis intermediates exist
        val mainIntermediates = File(buildDir, "reports/dependency-analysis/main/intermediates")
        if (!mainIntermediates.exists()) {
            logger.warn("DepSurgeon: No dependency-analysis intermediates found at ${mainIntermediates.absolutePath}")
            logger.warn("DepSurgeon: Run 'buildHealth' task first to generate required data")
            return
        }

        // Create output directory
        outputDirectory.mkdirs()

        // Extract Python script from resources to temp location
        val scriptResource = javaClass.getResourceAsStream("/scripts/analyze_duplicate_classes.py")
        if (scriptResource == null) {
            logger.error("DepSurgeon: Could not find analyze_duplicate_classes.py in plugin resources")
            return
        }

        val tempScript = File.createTempFile("analyze_duplicate_classes", ".py")
        tempScript.deleteOnExit()
        tempScript.writeBytes(scriptResource.readBytes())

        // Run Python script in output directory (so it writes files there)
        val processBuilder = ProcessBuilder(
            "python3", tempScript.absolutePath,
            "--build-dir", buildDir.absolutePath
        )
        processBuilder.directory(outputDirectory) // Run in output dir
        processBuilder.redirectErrorStream(true)

        logger.lifecycle("DepSurgeon: Running duplicate class analysis...")
        val process = processBuilder.start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()

        if (exitCode == 0) {
            logger.lifecycle("DepSurgeon: Duplicate class analysis complete")
            logger.lifecycle(output)

            // Check if output files were created
            val jsonFile = File(outputDirectory, "duplicate-class-usage-stats.json")
            val mdFile = File(outputDirectory, "duplicate-class-usage-stats.md")
            val htmlFile = File(outputDirectory, "duplicate-class-usage-stats.html")

            if (jsonFile.exists()) {
                logger.lifecycle("DepSurgeon: JSON report: ${jsonFile.absolutePath}")
            }
            if (mdFile.exists()) {
                logger.lifecycle("DepSurgeon: Markdown report: ${mdFile.absolutePath}")
            }
            if (htmlFile.exists()) {
                logger.lifecycle("DepSurgeon: HTML report: ${htmlFile.absolutePath}")
            }
        } else {
            logger.error("DepSurgeon: Duplicate class analysis failed (exit code: $exitCode)")
            logger.error(output)
        }
    }
}
