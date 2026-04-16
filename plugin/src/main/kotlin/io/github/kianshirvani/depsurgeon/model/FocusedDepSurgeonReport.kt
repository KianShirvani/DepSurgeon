package io.github.kianshirvani.depsurgeon.model

// Shared data classes used by both the report model and parsers
data class ComponentInfo(
    val name: String?,
    val version: String?,
    val description: String?,
    val licenses: List<String>,
    val purl: String
)

data class Vulnerability(
    val cve: String,
    val severity: String,
    val cvssScore: Double?,
    val cvssVector: String?,
    val description: String?,
    val cwe: String?,
    val references: List<String>
)

/**
 * Focused DepSurgeon Report - Track A Output
 *
 * This report compiles FACTS ONLY about duplicate class conflicts and CVEs.
 * It makes NO recommendations, provides NO opinions, and offers NO advice.
 * Track B (LLM-based) will consume this evidence and generate recommendations.
 */
data class FocusedDepSurgeonReport(
    val metadata: ReportMetadata,
    val overview: ReportOverview,
    val conflictsWithVulnerabilities: List<DuplicateClassConflict>,
    val conflictsWithoutVulnerabilities: List<DuplicateClassConflict>,
    val sourceData: SourceDataReferences
)

data class ReportMetadata(
    val reportVersion: String = "2.0.0",
    val generatedAt: String,
    val project: ProjectInfo,
    val toolVersions: ToolVersions
)

data class ProjectInfo(
    val name: String,
    val group: String,
    val version: String,
    val gradleVersion: String
)

data class ToolVersions(
    val depSurgeon: String,
    val dependencyAnalysis: String?,
    val owasp: String?,
    val cyclonedx: String?
)

data class ReportOverview(
    val totalConflicts: Int,
    val conflictsWithCves: Int,
    val conflictsWithoutCves: Int,
    val totalVulnerabilities: Int,
    val criticalVulnerabilities: Int,
    val highVulnerabilities: Int,
    val totalDuplicateClassesUsed: Int,
    val affectedSourceFiles: Int
)

data class DuplicateClassConflict(
    val libraries: List<LibraryInConflict>,
    val scopes: List<String>,
    val duplicateClassNames: List<String>,
    val duplicateUsedNames: List<String>,
    val perScopeAnalysis: Map<String, ScopeAnalysis>,
    val summary: ConflictSummary
)

data class ConflictSummary(
    val totalDuplicateClasses: Int,
    val duplicateClassesUsed: Int,
    val librariesWithHighSeverityCves: Int,
    val librariesWithCriticalCves: Int,
    val totalVulnerabilities: Int,
    val highestCvssScore: Double?,
    val hasClearDominance: Boolean,
    val dominantLibrary: String?
)

data class LibraryInConflict(
    val coordinates: String,  // "group:artifact:version"
    val purl: String?,        // Package URL for correlation
    val totalClasses: Int,
    val usedClasses: Int,
    val usedPercentage: Double,
    val duplicateClasses: Int,
    val duplicateUsed: Int,
    val uniqueUsed: Int,
    val vulnerabilities: List<Vulnerability>,
    val componentInfo: ComponentInfo?  // from SBOM
)

data class ScopeAnalysis(
    val dominance: DominanceSignal,
    val usageLocations: Map<String, Map<String, List<UsageLocation>>>
)

data class DominanceSignal(
    val status: String,  // "clear", "lean", "inconclusive"
    val dominantLibrary: String?,
    val dominantShare: Double?,
    val reason: String
)

data class UsageLocation(
    val projectClass: String,
    val sourceFile: String?,
    val usageType: String,  // "import" or "bytecode_reference"
    val methods: List<MethodAccess>?
)

data class MethodAccess(
    val name: String,
    val descriptor: String?
)

data class SourceDataReferences(
    val duplicateClassAnalysis: String,
    val owaspReport: String?,
    val sbom: String?
)
