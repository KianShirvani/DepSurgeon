package io.github.kianshirvani.depsurgeon.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Analyzes duplicate classes across ALL submodules in a multi-module project.
 * Collects intermediates from all submodule build directories and generates unified report.
 */
abstract class MultiModuleDuplicateClassAnalysisTask : DefaultTask() {

    @get:InputDirectory
    abstract val buildDir: DirectoryProperty

    @get:InputFiles
    abstract val subprojectBuildDirs: ListProperty<File>

    @get:OutputDirectory
    val outputDir: File
        get() = buildDir.get().asFile.resolve("reports/depsurgeon/duplicate-classes")

    init {
        group = "depsurgeon"
        description = "Analyze duplicate classes across all submodules (multi-module aggregation)"
    }

    @TaskAction
    fun analyze() {
        val reportDir = outputDir
        reportDir.mkdirs()

        // Collect all submodule intermediate directories
        val allIntermediateDirs = subprojectBuildDirs.get()
            .map { it.resolve("reports/dependency-analysis/main/intermediates") }
            .filter { it.exists() }

        if (allIntermediateDirs.isEmpty()) {
            logger.warn("DepSurgeon: No dependency-analysis intermediates found in any submodule")
            logger.warn("DepSurgeon: Ensure 'buildHealth' task has completed before running this task")
            return
        }

        logger.lifecycle("DepSurgeon: Found intermediates in ${allIntermediateDirs.size} submodules")
        allIntermediateDirs.forEachIndexed { index, dir ->
            val moduleName = dir.parentFile.parentFile.parentFile.name
            logger.lifecycle("DepSurgeon:   [$index] Module: $moduleName")
        }

        // Extract Python script from resources
        val pythonScript = extractPythonScript()

        // Build command with multiple build directories
        val buildDirPaths = subprojectBuildDirs.get()
            .map { it.absolutePath }
            .joinToString(",")

        val pythonCommand = listOf(
            "python3",
            pythonScript.absolutePath,
            "--build-dirs", buildDirPaths,
            "--output-dir", reportDir.absolutePath,
            "--multi-module"
        )

        logger.lifecycle("DepSurgeon: Running multi-module duplicate class analysis...")
        logger.lifecycle("DepSurgeon: Analyzing ${subprojectBuildDirs.get().size} submodules")

        // Run Python script
        val processBuilder = ProcessBuilder(pythonCommand)
        processBuilder.directory(reportDir)  // Run in output dir
        processBuilder.redirectErrorStream(true)

        val process = processBuilder.start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()

        if (exitCode == 0) {
            logger.lifecycle("DepSurgeon: ✓ Multi-module analysis complete")
            logger.lifecycle(output)

            val jsonFile = File(reportDir, "duplicate-class-usage-stats.json")
            if (jsonFile.exists()) {
                logger.lifecycle("DepSurgeon:   → Report: ${jsonFile.absolutePath}")
            }
        } else {
            logger.error("DepSurgeon: ✗ Multi-module analysis failed (exit code: $exitCode)")
            logger.error(output)
            throw RuntimeException("Python script failed with exit code $exitCode")
        }
    }

    private fun extractPythonScript(): File {
        val scriptContent = javaClass.getResourceAsStream("/scripts/analyze_duplicate_classes.py")
            ?: throw IllegalStateException("Could not find Python script in resources")

        val scriptFile = File(project.layout.buildDirectory.get().asFile, "tmp/depsurgeon/analyze_duplicate_classes.py")
        scriptFile.parentFile.mkdirs()

        scriptContent.use { input ->
            scriptFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }

        scriptFile.setExecutable(true)
        return scriptFile
    }
}
