package io.github.kianshirvani.depsurgeon

import io.github.kianshirvani.depsurgeon.tasks.AggregateReportTask
import io.github.kianshirvani.depsurgeon.tasks.AnalyzeTask
import io.github.kianshirvani.depsurgeon.tasks.DuplicateClassAnalysisTask
import io.github.kianshirvani.depsurgeon.tasks.FileAnalysisPromptTask
import io.github.kianshirvani.depsurgeon.tasks.MultiModuleDuplicateClassAnalysisTask
import io.github.kianshirvani.depsurgeon.tasks.OrganizeOutputsTask
import io.github.kianshirvani.depsurgeon.tasks.TrackBPromptTask
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.UnknownPluginException
import org.gradle.api.tasks.TaskProvider

/**
 * Execution modes for DepSurgeon plugin based on project structure and plugin application.
 */
enum class ExecutionMode {
    /** Single-module project (no subprojects) */
    SINGLE_MODULE,

    /** Root of multi-module project (aggregated cross-module analysis) */
    MULTI_MODULE_ROOT,

    /** Individual subproject in multi-module structure */
    MULTI_MODULE_SUBPROJECT
}

data class DepSurgeonTasks(
    val duplicateTask: TaskProvider<out DefaultTask>,
    val organizeTask: TaskProvider<OrganizeOutputsTask>,
    val reportTask: TaskProvider<AggregateReportTask>,
    val analyzeTask: TaskProvider<AnalyzeTask>,
    val trackBPromptTask: TaskProvider<TrackBPromptTask>
)

class DepSurgeonPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        // Detect execution mode based on project structure
        val mode = detectExecutionMode(project)

        project.logger.lifecycle("DepSurgeon: Detected execution mode: $mode")
        project.logger.lifecycle("DepSurgeon: Project path: ${project.path}")

        // Apply configuration based on detected mode
        when (mode) {
            ExecutionMode.SINGLE_MODULE -> {
                project.logger.info("DepSurgeon: Configuring for single-module project")
                applySingleModuleConfiguration(project)
            }
            ExecutionMode.MULTI_MODULE_ROOT -> {
                project.logger.info("DepSurgeon: Configuring for multi-module root (aggregated report)")
                applyMultiModuleRootConfiguration(project)
            }
            ExecutionMode.MULTI_MODULE_SUBPROJECT -> {
                project.logger.info("DepSurgeon: Configuring for subproject: ${project.name}")
                applySubprojectConfiguration(project)
            }
        }
    }

    /**
     * Detects the appropriate execution mode based on project structure.
     */
    private fun detectExecutionMode(project: Project): ExecutionMode {
        val isRoot = project == project.rootProject
        val hasSubprojects = project.rootProject.subprojects.isNotEmpty()

        return when {
            !hasSubprojects -> ExecutionMode.SINGLE_MODULE
            isRoot -> ExecutionMode.MULTI_MODULE_ROOT
            else -> ExecutionMode.MULTI_MODULE_SUBPROJECT
        }
    }

    /**
     * Configuration for single-module projects (backward compatible with v0.1.0).
     */
    private fun applySingleModuleConfiguration(project: Project) {
        val extension = project.extensions.create("depsurgeon", DepSurgeonExtension::class.java)
        extension.outputDir.convention(project.layout.buildDirectory.dir("reports/depsurgeon"))

        applyUpstreamPlugins(project)
        project.pluginManager.withPlugin("org.owasp.dependencycheck") {
            configureOwaspDefaults(project)
        }

        val tasks = registerTasks(project, extension, ExecutionMode.SINGLE_MODULE)

        project.afterEvaluate {
            try {
                project.logger.lifecycle("DepSurgeon: Configuring task dependencies and ordering...")
                configureTaskOrderingAfterEvaluate(project)
                configureSingleModuleDependencies(project, tasks)
            } catch (e: Exception) {
                project.logger.error("DepSurgeon: ERROR during configuration: ${e.message}")
                e.printStackTrace()
            }
        }

        logConfigurationSummary(project, ExecutionMode.SINGLE_MODULE)
    }

    /**
     * Configuration for multi-module root (aggregated cross-module analysis).
     * NOTE: Full aggregation support requires MultiModuleDuplicateClassAnalysisTask (v0.2.0+)
     */
    private fun applyMultiModuleRootConfiguration(project: Project) {
        val extension = project.extensions.create("depsurgeon", DepSurgeonExtension::class.java)
        extension.outputDir.convention(project.layout.buildDirectory.dir("reports/depsurgeon"))

        applyUpstreamPlugins(project)

        // CRITICAL: Apply dependency-analysis to all subprojects to generate per-module intermediates
        // This is required because the root buildHealth task needs analysis from each module
        project.subprojects.forEach { subproject ->
            tryApplyPlugin(subproject, "com.autonomousapps.dependency-analysis")
            project.logger.lifecycle("DepSurgeon: Applied dependency-analysis to subproject: ${subproject.name}")
        }

        // Apply OWASP to all subprojects for per-module CVE scanning
        // Root project typically has no dependencies, so scanning subprojects is more useful
        project.subprojects.forEach { subproject ->
            tryApplyPlugin(subproject, "org.owasp.dependencycheck")
            subproject.pluginManager.withPlugin("org.owasp.dependencycheck") {
                configureOwaspDefaults(subproject)
            }
        }
        project.logger.lifecycle("DepSurgeon: Applied OWASP Dependency-Check to ${project.subprojects.size} subprojects")

        project.pluginManager.withPlugin("org.owasp.dependencycheck") {
            configureOwaspDefaults(project)
        }

        val tasks = registerTasks(project, extension, ExecutionMode.MULTI_MODULE_ROOT)

        project.afterEvaluate {
            try {
                project.logger.lifecycle("DepSurgeon: Configuring task dependencies and ordering...")
                configureTaskOrderingAfterEvaluate(project)
                configureMultiModuleRootDependencies(project, tasks)
            } catch (e: Exception) {
                project.logger.error("DepSurgeon: ERROR during configuration: ${e.message}")
                e.printStackTrace()
            }
        }

        logConfigurationSummary(project, ExecutionMode.MULTI_MODULE_ROOT)
    }

    /**
     * Configuration for individual subprojects in multi-module structure.
     * KEY FIX: Looks for buildHealth in ROOT project, not current subproject.
     */
    private fun applySubprojectConfiguration(project: Project) {
        val extension = project.extensions.create("depsurgeon", DepSurgeonExtension::class.java)
        extension.outputDir.convention(project.layout.buildDirectory.dir("reports/depsurgeon"))

        applyUpstreamPlugins(project)
        project.pluginManager.withPlugin("org.owasp.dependencycheck") {
            configureOwaspDefaults(project)
        }

        val tasks = registerTasks(project, extension, ExecutionMode.MULTI_MODULE_SUBPROJECT)

        project.afterEvaluate {
            try {
                project.logger.lifecycle("DepSurgeon: Configuring task dependencies and ordering...")
                configureTaskOrderingAfterEvaluate(project)
                configureSubprojectDependencies(project, tasks)
            } catch (e: Exception) {
                project.logger.error("DepSurgeon: ERROR during configuration: ${e.message}")
                e.printStackTrace()
            }
        }

        logConfigurationSummary(project, ExecutionMode.MULTI_MODULE_SUBPROJECT)
    }

    /**
     * Logs configuration summary based on execution mode.
     */
    private fun logConfigurationSummary(project: Project, mode: ExecutionMode) {
        when (mode) {
            ExecutionMode.SINGLE_MODULE -> {
                project.logger.lifecycle("DepSurgeon: ✓ Single-module analysis enabled")
                project.logger.lifecycle("DepSurgeon:   → Report location: build/reports/depsurgeon/")
            }
            ExecutionMode.MULTI_MODULE_ROOT -> {
                val moduleCount = project.subprojects.size
                project.logger.lifecycle("DepSurgeon: ✓ Multi-module aggregated analysis enabled")
                project.logger.lifecycle("DepSurgeon:   → Analyzing $moduleCount submodules")
                project.logger.lifecycle("DepSurgeon:   → Cross-module duplicate detection: ENABLED")
                project.logger.lifecycle("DepSurgeon:   → Report location: build/reports/depsurgeon/")
            }
            ExecutionMode.MULTI_MODULE_SUBPROJECT -> {
                project.logger.lifecycle("DepSurgeon: ✓ Subproject analysis enabled: ${project.name}")
                project.logger.lifecycle("DepSurgeon:   → Report location: ${project.name}/build/reports/depsurgeon/")
                project.logger.lifecycle("DepSurgeon:   → Cross-module detection: DISABLED (subproject scope)")
            }
        }
    }

    private fun applyUpstreamPlugins(project: Project) {
        // Apply upstream plugins if available
        // In test scenarios (ProjectBuilder), these plugins may not be on the classpath
        tryApplyPlugin(project, "com.autonomousapps.dependency-analysis")
        tryApplyPlugin(project, "org.cyclonedx.bom")
        tryApplyPlugin(project, "org.owasp.dependencycheck")
    }

    private fun configureOwaspDefaults(project: Project) {
        project.extensions.findByName("dependencyCheck")?.let { ext ->
            try {
                // Configure ALL output formats (HTML, JSON, XML, etc.)
                // This generates both human-readable HTML and machine-readable JSON
                val setFormatMethod = ext.javaClass.getMethod("setFormat", String::class.java)
                setFormatMethod.invoke(ext, "ALL")
                project.logger.lifecycle("DepSurgeon: OWASP output format set to ALL (HTML, JSON, XML, etc.)")

                // Configure NVD database caching for faster subsequent runs
                // Only check for updates every 4 hours instead of every run
                try {
                    val setCacheHoursMethod = ext.javaClass.getMethod("setCacheHours", Integer::class.javaPrimitiveType)
                    setCacheHoursMethod.invoke(ext, 4)
                    project.logger.debug("DepSurgeon: OWASP NVD cache set to 4 hours (faster subsequent runs)")
                } catch (e: Exception) {
                    project.logger.debug("DepSurgeon: Could not configure OWASP cache hours - ${e.message}")
                }

                // Access the analyzers configuration using property access
                val analyzersProperty = ext.javaClass.getMethod("getAnalyzers")
                val analyzers = analyzersProperty.invoke(ext)

                // Try different method signatures to disable OSS Index
                val analyzersMethods = analyzers.javaClass.methods
                val ossIndexMethod = analyzersMethods.find {
                    it.name == "setOssIndexEnabled" && it.parameterCount == 1
                }

                if (ossIndexMethod != null) {
                    ossIndexMethod.invoke(analyzers, false)
                    project.logger.lifecycle("DepSurgeon: OSS Index analyzer disabled (using NVD database only)")
                } else {
                    project.logger.debug("DepSurgeon: Could not find setOssIndexEnabled method")
                }

                // Multi-module configuration: ensure OWASP scans all subprojects
                val isRootWithSubprojects = project.rootProject == project && project.subprojects.isNotEmpty()
                if (isRootWithSubprojects) {
                    // Configure scan configurations to include all common classpath types
                    try {
                        val setScanConfigurationsMethod = ext.javaClass.getMethod("setScanConfigurations", java.util.List::class.java)
                        setScanConfigurationsMethod.invoke(ext, listOf("runtimeClasspath", "compileClasspath"))
                        project.logger.lifecycle("DepSurgeon: Configured OWASP to scan root + ${project.subprojects.size} subprojects")
                    } catch (e: Exception) {
                        project.logger.debug("DepSurgeon: Could not configure scanConfigurations - ${e.message}")
                    }
                }
            } catch (e: Exception) {
                project.logger.warn("DepSurgeon: Could not configure OWASP settings - ${e.message}")
                project.logger.debug("DepSurgeon: ${e.stackTraceToString()}")
            }
        }
    }

    private fun tryApplyPlugin(project: Project, pluginId: String) {
        try {
            project.pluginManager.apply(pluginId)
        } catch (e: UnknownPluginException) {
            project.logger.warn("DepSurgeon: Could not apply plugin '{}' - it may not be on the classpath", pluginId)
        }
    }

    private fun configureTaskOrderingAfterEvaluate(project: Project) {
        // Fix implicit dependency issues between upstream tool tasks
        val dependencyCheck = project.tasks.findByName("dependencyCheckAnalyze")
        val cyclonedxBom = project.tasks.findByName("cyclonedxBom")

        // Dependency-analysis task prefixes
        val depAnalysisPrefixes = listOf(
            "explodeJar", "graphView", "analyzeClassUsage", "computeAdvice",
            "createVariantFiles", "artifactsReport", "synthesizeProjectView"
        )

        val depAnalysisTasks = project.tasks.filter { task ->
            depAnalysisPrefixes.any { prefix -> task.name.startsWith(prefix) }
        }

        // Make dependency-analysis tasks run after OWASP
        if (dependencyCheck != null && depAnalysisTasks.isNotEmpty()) {
            depAnalysisTasks.forEach { task ->
                task.mustRunAfter(dependencyCheck)
            }
            project.logger.lifecycle("DepSurgeon: Configured ${depAnalysisTasks.size} dependency-analysis tasks to run after OWASP")
        }

        // Make dependency-analysis tasks run after CycloneDX to avoid output conflicts
        if (cyclonedxBom != null && depAnalysisTasks.isNotEmpty()) {
            depAnalysisTasks.forEach { task ->
                task.mustRunAfter(cyclonedxBom)
            }
            project.logger.lifecycle("DepSurgeon: Configured ${depAnalysisTasks.size} dependency-analysis tasks to run after CycloneDX")
        }
    }

    /**
     * Configure task dependencies for single-module projects.
     * Uses existing v0.1.0 logic (backward compatible).
     */
    private fun configureSingleModuleDependencies(project: Project, tasks: DepSurgeonTasks) {
        project.logger.lifecycle("DepSurgeon: [configureSingleModuleDependencies] Starting...")

        val buildHealthTask = project.tasks.findByName("buildHealth")
        project.logger.lifecycle("DepSurgeon: buildHealth lookup = ${buildHealthTask != null}")

        if (buildHealthTask != null) {
            tasks.duplicateTask.get().dependsOn(buildHealthTask)
            project.logger.lifecycle("DepSurgeon: ✓ depSurgeonDuplicates → buildHealth")
        } else {
            project.logger.warn("DepSurgeon: ✗ buildHealth not found - depSurgeonDuplicates may run too early!")
        }

        // Configure remaining dependencies
        wireUpstreamToolDependencies(project, tasks, buildHealthTask)
    }

    /**
     * Configure task dependencies for multi-module root.
     * Root buildHealth generates intermediates for ALL submodules.
     */
    private fun configureMultiModuleRootDependencies(project: Project, tasks: DepSurgeonTasks) {
        project.logger.lifecycle("DepSurgeon: [configureMultiModuleRootDependencies] Starting...")

        val buildHealthTask = project.tasks.findByName("buildHealth")
        project.logger.lifecycle("DepSurgeon: buildHealth lookup = ${buildHealthTask != null}")

        if (buildHealthTask != null) {
            tasks.duplicateTask.get().dependsOn(buildHealthTask)
            project.logger.lifecycle("DepSurgeon: ✓ depSurgeonDuplicates → buildHealth (aggregates ${project.subprojects.size} modules)")
        } else {
            project.logger.warn("DepSurgeon: ✗ buildHealth not found at root")
            project.logger.warn("DepSurgeon:   Ensure 'com.autonomousapps.dependency-analysis' is applied at root level")
        }

        // CRITICAL: Make depSurgeonOrganize wait for all subproject CVE scans
        // This ensures all CVE data is available before aggregation
        var subprojectCveTaskCount = 0
        project.subprojects.forEach { subproject ->
            subproject.tasks.findByName("dependencyCheckAnalyze")?.let { subCveTask ->
                tasks.organizeTask.get().dependsOn(subCveTask)
                subprojectCveTaskCount++
            }
        }
        if (subprojectCveTaskCount > 0) {
            project.logger.lifecycle("DepSurgeon: ✓ depSurgeonOrganize → ${subprojectCveTaskCount} subproject CVE scans")
        }

        // Configure remaining dependencies
        wireUpstreamToolDependencies(project, tasks, buildHealthTask)
    }

    /**
     * Configure task dependencies for subprojects.
     * KEY FIX: Searches for buildHealth in ROOT project, not current subproject!
     */
    private fun configureSubprojectDependencies(project: Project, tasks: DepSurgeonTasks) {
        project.logger.lifecycle("DepSurgeon: [configureSubprojectDependencies] Starting for ${project.name}...")

        // KEY FIX: Look in ROOT project for buildHealth, not current subproject
        val rootBuildHealthTask = project.rootProject.tasks.findByName("buildHealth")
        project.logger.lifecycle("DepSurgeon: Root buildHealth lookup = ${rootBuildHealthTask != null}")

        if (rootBuildHealthTask == null) {
            // FAIL FAST: This is a configuration error that must be fixed
            val errorMessage = """
                |DepSurgeon: ✗ CONFIGURATION ERROR - Root buildHealth task not found
                |
                |Multi-module subproject mode requires 'dependency-analysis' plugin at root level.
                |
                |To fix, add to your root build.gradle.kts:
                |
                |  plugins {
                |      id("com.autonomousapps.dependency-analysis") version "3.6.1"
                |  }
                |
                |Current project: ${project.path}
                |Root project: ${project.rootProject.path}
                |
                |See: https://github.com/autonomousapps/dependency-analysis-gradle-plugin
            """.trimMargin()

            project.logger.error(errorMessage)
            throw GradleException("DepSurgeon subproject mode requires buildHealth task in root project")
        }

        // Subproject task MUST wait for root buildHealth to complete
        tasks.duplicateTask.get().dependsOn(rootBuildHealthTask)
        project.logger.lifecycle("DepSurgeon: ✓ ${project.name}:depSurgeonDuplicates → :buildHealth (root)")

        // Configure remaining dependencies (subproject-local tasks)
        wireUpstreamToolDependencies(project, tasks, rootBuildHealthTask)
    }

    /**
     * Wire up dependencies to upstream tool tasks (OWASP, CycloneDX, etc).
     * Shared logic across all execution modes.
     */
    private fun wireUpstreamToolDependencies(
        project: Project,
        tasks: DepSurgeonTasks,
        buildHealthTask: org.gradle.api.Task?
    ) {
        // CRITICAL FIX: Make depSurgeonDuplicates depend on dependencyCheckAnalyze
        // This ensures CVE data is generated BEFORE DepSurgeon tries to read it
        project.tasks.findByName("dependencyCheckAnalyze")?.let { owasp ->
            tasks.duplicateTask.get().dependsOn(owasp)
            project.logger.lifecycle("DepSurgeon: ✓ depSurgeonDuplicates → dependencyCheckAnalyze (CVE scanning)")
        }

        // depSurgeonOrganize depends on all upstream plugins + buildHealth + depSurgeonDuplicates
        // CRITICAL: Must depend on depSurgeonDuplicates to avoid race condition where
        // OrganizeOutputsTask moves intermediates before DuplicateClassAnalysisTask reads them
        if (buildHealthTask != null) {
            tasks.organizeTask.get().dependsOn(buildHealthTask)
        }

        tasks.organizeTask.get().dependsOn(tasks.duplicateTask)
        project.logger.lifecycle("DepSurgeon: ✓ depSurgeonOrganize → depSurgeonDuplicates (race condition fix)")

        project.tasks.findByName("dependencyCheckAnalyze")?.let { owasp ->
            tasks.organizeTask.get().dependsOn(owasp)
            project.logger.lifecycle("DepSurgeon: ✓ depSurgeonOrganize → dependencyCheckAnalyze")
        }

        project.tasks.findByName("cyclonedxBom")?.let { cyclonedx ->
            tasks.organizeTask.get().dependsOn(cyclonedx)
            project.logger.lifecycle("DepSurgeon: ✓ depSurgeonOrganize → cyclonedxBom")
        }

        // depSurgeonReport depends on depSurgeonDuplicates + depSurgeonOrganize
        tasks.reportTask.get().dependsOn(tasks.duplicateTask)
        tasks.reportTask.get().dependsOn(tasks.organizeTask)
        project.logger.lifecycle("DepSurgeon: ✓ depSurgeonReport → depSurgeonDuplicates + depSurgeonOrganize")

        // depSurgeonAnalyze depends on depSurgeonReport
        tasks.analyzeTask.get().dependsOn(tasks.reportTask)
    }

    private fun registerTasks(project: Project, extension: DepSurgeonExtension, mode: ExecutionMode): DepSurgeonTasks {
        // Internal tasks (no group - hidden from `./gradlew tasks`)
        // Choose appropriate duplicate analysis task based on execution mode
        val duplicateTask: TaskProvider<out DefaultTask> = when (mode) {
            ExecutionMode.MULTI_MODULE_ROOT -> {
                // Multi-module root: aggregate across all submodules
                project.tasks.register("depSurgeonDuplicates", MultiModuleDuplicateClassAnalysisTask::class.java, object : org.gradle.api.Action<MultiModuleDuplicateClassAnalysisTask> {
                    override fun execute(task: MultiModuleDuplicateClassAnalysisTask) {
                        task.description = "Internal: Analyzes duplicate classes across all submodules"
                        task.buildDir.set(project.layout.buildDirectory)
                        task.subprojectBuildDirs.set(project.provider {
                            project.subprojects.map { sub ->
                                sub.layout.buildDirectory.get().asFile
                            }
                        })
                    }
                })
            }
            else -> {
                // Single-module or per-subproject: use standard task
                project.tasks.register("depSurgeonDuplicates", DuplicateClassAnalysisTask::class.java, object : org.gradle.api.Action<DuplicateClassAnalysisTask> {
                    override fun execute(task: DuplicateClassAnalysisTask) {
                        task.description = "Internal: Analyzes duplicate classes (requires buildHealth)"
                    }
                })
            }
        }

        val organizeTask = project.tasks.register("depSurgeonOrganize", OrganizeOutputsTask::class.java, object : org.gradle.api.Action<OrganizeOutputsTask> {
            override fun execute(task: OrganizeOutputsTask) {
                task.description = "Internal: Organizes upstream outputs (deletes originals)"
            }
        })

        val reportTask = project.tasks.register("depSurgeonReport", AggregateReportTask::class.java, object : org.gradle.api.Action<AggregateReportTask> {
            override fun execute(task: AggregateReportTask) {
                task.description = "Internal: Aggregates outputs into unified report"
                task.outputDir.set(extension.outputDir)
            }
        })

        // Public task (visible in `./gradlew tasks`)
        val analyzeTask = project.tasks.register("depSurgeonAnalyze", AnalyzeTask::class.java, object : org.gradle.api.Action<AnalyzeTask> {
            override fun execute(task: AnalyzeTask) {
                task.description = "Runs all Track A analysis tools and generates unified report (${mode.name.lowercase().replace('_', ' ')} mode)"
                task.group = "depsurgeon"
            }
        })

        // AI analysis prompt task (visible in `./gradlew tasks`)
        val trackBPromptTask = project.tasks.register("depSurgeonPrompt", TrackBPromptTask::class.java, object : org.gradle.api.Action<TrackBPromptTask> {
            override fun execute(task: TrackBPromptTask) {
                task.description = "Generate AI analysis prompt for dependency conflict resolution"
                task.group = "depsurgeon"

                // Wire up inputs/outputs using providers (deferred evaluation)
                // This allows the task to handle cases where the report doesn't exist (non-JVM modules)
                task.focusedReport.set(extension.outputDir.file("depsurgeon-focused-report.json"))
                task.promptOutput.set(extension.outputDir.file("track-b-prompt.md"))

                // Optional pinned dependencies (if user provides it)
                val pinnedFile = project.rootProject.file("pinned-dependencies.json")
                if (pinnedFile.exists()) {
                    task.pinnedDependencies.set(pinnedFile)
                }

                // Note: No dependency on reportTask - task will fail fast if report doesn't exist
                // This allows users to run depSurgeonPrompt independently after depSurgeonAnalyze
            }
        })

        // File-level analysis prompt task (visible in `./gradlew tasks`)
        project.tasks.register("depSurgeonFilePrompt", FileAnalysisPromptTask::class.java, object : org.gradle.api.Action<FileAnalysisPromptTask> {
            override fun execute(task: FileAnalysisPromptTask) {
                task.description = "Generate file-level usage analysis prompt for a specific source file"
                task.group = "depsurgeon"

                // Wire up inputs using providers
                task.focusedReport.set(extension.outputDir.file("depsurgeon-focused-report.json"))
                task.projectRoot.set(project.projectDir)

                // Read from project properties
                val conflictIdProp = project.findProperty("conflict") as String?
                val sourceFileProp = project.findProperty("file") as String?

                if (conflictIdProp != null) {
                    task.conflictId.set(conflictIdProp.toInt())
                }
                if (sourceFileProp != null) {
                    task.sourceFile.set(sourceFileProp)
                }

                // Optional track-b analysis
                val trackBFile = extension.outputDir.file("track-b-analysis.json").get().asFile
                if (trackBFile.exists()) {
                    task.trackBAnalysis.set(trackBFile)
                }

                // Generate output filename from source file
                if (sourceFileProp != null) {
                    val baseName = sourceFileProp.substringAfterLast('/').replace(".java", "")
                    task.promptOutput.set(extension.outputDir.file("file-analysis/${baseName}-prompt.md"))
                } else {
                    task.promptOutput.set(extension.outputDir.file("file-analysis/file-analysis-prompt.md"))
                }
            }
        })

        return DepSurgeonTasks(duplicateTask, organizeTask, reportTask, analyzeTask, trackBPromptTask)
    }
}
