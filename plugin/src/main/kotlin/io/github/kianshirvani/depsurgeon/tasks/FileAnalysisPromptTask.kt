package io.github.kianshirvani.depsurgeon.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Task that generates a file-level usage analysis prompt for a specific source file.
 *
 * This extends Track B by providing per-file, source-code-level migration analysis.
 * Shows exactly how duplicate library classes are used in a specific file and what
 * source code changes (if any) are needed.
 */
abstract class FileAnalysisPromptTask : DefaultTask() {

    @get:Internal
    abstract val focusedReport: RegularFileProperty

    @get:Input
    abstract val conflictId: Property<Int>

    @get:Input
    abstract val sourceFile: Property<String>

    @get:InputFile
    @get:Optional
    abstract val trackBAnalysis: RegularFileProperty

    @get:Internal
    abstract val projectRoot: Property<File>

    @get:OutputFile
    abstract val promptOutput: RegularFileProperty

    init {
        description = "Generate file-level usage analysis prompt for a specific source file"
        group = "DepSurgeon"
    }

    @TaskAction
    fun generatePrompt() {
        val reportFile = focusedReport.asFile.get()
        val outputFile = promptOutput.asFile.get()
        val conflictIdValue = conflictId.get()
        val sourceFileValue = sourceFile.get()
        val projectRootValue = projectRoot.get()

        if (!reportFile.exists()) {
            throw GradleException(
                "Focused report not found at: ${reportFile.absolutePath}. " +
                        "Run depSurgeonAnalyze first."
            )
        }

        logger.lifecycle("Generating file-level analysis prompt...")
        logger.lifecycle("  Conflict ID: $conflictIdValue")
        logger.lifecycle("  Source file: $sourceFileValue")
        logger.lifecycle("  Project root: ${projectRootValue.absolutePath}")

        // Find the Python script
        val pythonScript = findPythonScript()

        // Build command
        val command = mutableListOf(
            "python3",
            pythonScript.absolutePath,
            "--report", reportFile.absolutePath,
            "--conflict-id", conflictIdValue.toString(),
            "--source-file", sourceFileValue,
            "--project-root", projectRootValue.absolutePath,
            "--output", outputFile.absolutePath
        )

        // Add track-b analysis if present
        if (trackBAnalysis.isPresent) {
            val trackBFile = trackBAnalysis.asFile.get()
            if (trackBFile.exists()) {
                command.add("--track-b-analysis")
                command.add(trackBFile.absolutePath)
            }
        }

        // Execute Python script
        val processBuilder = ProcessBuilder(command)
        processBuilder.directory(project.projectDir)
        processBuilder.redirectErrorStream(true)

        val process = processBuilder.start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()

        if (exitCode != 0) {
            logger.error("Python script output:\n$output")
            throw GradleException("Failed to generate file analysis prompt. Exit code: $exitCode")
        }

        logger.lifecycle(output)
        logger.lifecycle("✓ File-level analysis prompt written to: ${outputFile.absolutePath}")
        logger.lifecycle("")
        logger.lifecycle("Next steps:")
        logger.lifecycle("  1. Open the prompt: cat ${outputFile.absolutePath}")
        logger.lifecycle("  2. Copy and paste it into Claude, ChatGPT, or Gemini")
        logger.lifecycle("  3. Review the file-level migration analysis")
    }

    private fun findPythonScript(): File {
        // Try plugin resources first (development mode)
        val resourcesPath = File(project.rootProject.projectDir, "plugin/src/main/resources/scripts/build_file_analysis_prompt.py")
        if (resourcesPath.exists()) {
            return resourcesPath
        }

        // Try extracting from JAR
        val tempScript = File.createTempFile("build_file_analysis_prompt", ".py")
        tempScript.deleteOnExit()

        val scriptResource = javaClass.getResourceAsStream("/scripts/build_file_analysis_prompt.py")
            ?: throw GradleException("Cannot find build_file_analysis_prompt.py in plugin resources")

        scriptResource.use { input ->
            tempScript.outputStream().use { output ->
                input.copyTo(output)
            }
        }

        return tempScript
    }
}
