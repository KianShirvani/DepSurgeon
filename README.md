# DepSurgeon

AI-assisted dependency consolidation for JVM applications.

DepSurgeon is a Gradle plugin that identifies redundant dependencies, generates SBOMs, scans for CVEs, and produces a unified analysis report — providing the evidence layer for intelligent dependency management.

## Quick Start

### Installation

```kotlin
// build.gradle.kts
plugins {
    id("io.github.kianshirvani.depsurgeon") version "0.1.0"
}
```

For local testing, publish to Maven Local:
```bash
./gradlew :plugin:publishToMavenLocal
```

Then in your test project's `settings.gradle.kts`:
```kotlin
pluginManagement {
    repositories {
        mavenLocal()
        gradlePluginPortal()
    }
}
```

### Usage

```bash
./gradlew depSurgeonAnalyze
```

## What It Does

DepSurgeon orchestrates three industry-standard tools and produces unified reports:

| Tool | Purpose | Output |
|------|---------|--------|
| [dependency-analysis](https://github.com/autonomousapps/dependency-analysis-gradle-plugin) | Usage analysis | What's actually used in your bytecode |
| [CycloneDX](https://github.com/CycloneDX/cyclonedx-gradle-plugin) | SBOM generation | Complete inventory of all components |
| [OWASP Dependency-Check](https://github.com/dependency-check/dependency-check-gradle) | CVE scanning | Security vulnerabilities per dependency |

**Note on CVE Scanning**: DepSurgeon uses the NVD (National Vulnerability Database) for CVE detection. Sonatype OSS Index is disabled by default to avoid authentication and rate-limiting issues.

### Division of Responsibility

**What `dependency-analysis` handles (via `fixDependencies`):**
- Unused dependencies — automatically removed
- Wrong scopes (e.g., `implementation` should be `api`) — automatically fixed
- Missing direct dependencies — automatically added

**What DepSurgeon handles (Track A — evidence layer for Track B):**
- **Duplicate class analysis** — identifies which libraries share classes
- **Usage-based dominance signals** — shows which library "owns" the codebase
- **Unified evidence report** — correlates usage + SBOM + CVE data for AI reasoning

**What Track B handles (AI-assisted conflict analysis):**
- Generates structured prompts from Track A evidence for any LLM
- LLM classifies conflicts, recommends which library to keep/remove
- Pinned dependency support to protect libraries from removal

**What File-Level Analysis handles (source-code verification):**
- Verifies Track B recommendations at the source file level
- Shows which duplicate classes each file uses and how (line numbers, method calls)
- LLM analyzes API compatibility and produces required code changes (if any)

### Generated Reports

**1. Unified Analysis Report** (`build/reports/depsurgeon/depsurgeon-report.json`)
- Combines all three tool outputs into a single JSON file
- Includes project metadata and timestamps
- Machine-readable format for downstream processing

**2. Duplicate Class Usage Report** (`build/reports/depsurgeon/duplicate-classes/`)
- `duplicate-class-usage-stats.json` — Machine-readable statistics
- `duplicate-class-usage-stats.html` — Interactive HTML report
- Shows which library "owns" duplicate classes based on actual usage
- Includes dominance signals to guide consolidation decisions

**3. Supporting Data** (`build/reports/depsurgeon/supporting-data/`)
- Organized copies of upstream tool outputs for reference
- Original outputs remain in `build/reports/` for tool compatibility

## Available Tasks

### DepSurgeon Tasks

```bash
./gradlew depSurgeonAnalyze
```

Orchestrates all Track A tools and generates:
- Unified report: `build/reports/depsurgeon/depsurgeon-report.json`
- Duplicate class analysis: `build/reports/depsurgeon/duplicate-classes/`
- Supporting data: `build/reports/depsurgeon/supporting-data/`

```bash
./gradlew depSurgeonPrompt
```

Generates an AI prompt from Track A results. Feed the output (`build/reports/depsurgeon/track-b-prompt.md`) to any LLM to get conflict resolution recommendations. See the [Track B usage guide](docs/track_b_usage.md) for details.

### Upstream Plugin Tasks (Still Available)

DepSurgeon auto-applies upstream plugins but does not replace their functionality. All upstream tasks remain available:

**From dependency-analysis:**
```bash
./gradlew buildHealth          # Analyze dependency usage
./gradlew fixDependencies     # Auto-apply recommendations (removes unused deps, fixes scopes)
```

**From CycloneDX:**
```bash
./gradlew cyclonedxBom        # Generate SBOM
```

**From OWASP Dependency-Check:**
```bash
./gradlew dependencyCheckAnalyze    # Scan for CVEs
./gradlew dependencyCheckUpdate     # Update NVD database
```

### Recommended Workflow

```bash
# 1. Run full Track A analysis
./gradlew depSurgeonAnalyze

# 2. Review duplicate class report
open build/reports/depsurgeon/duplicate-classes/duplicate-class-usage-stats.html

# 3. Apply automatic fixes for simple issues (unused deps, wrong scopes)
./gradlew fixDependencies

# 4. Re-analyze to see remaining problems (duplicate classes for Track B)
./gradlew depSurgeonAnalyze

# 5. Generate AI prompt for conflict resolution (Track B)
./gradlew depSurgeonPrompt
# Feed build/reports/depsurgeon/track-b-prompt.md to any LLM

# 6. (Optional) Verify specific files with file-level analysis
python3 plugin/src/main/resources/scripts/build_file_analysis_prompt.py \
    --report build/reports/depsurgeon/depsurgeon-focused-report.json \
    --conflict-id 1 \
    --source-file src/main/java/com/example/MyClass.java \
    --track-b-analysis track-b-analysis.json \
    --project-root . \
    --output file-analysis-prompt.md
# Feed the prompt to any LLM for source-code-level verification
```

**Tip**: Run `./gradlew clean` before re-running analyses to ensure fresh outputs and prevent stale data from cached builds.

### Duplicate Class Report

The report shows:
- Which libraries share duplicate classes
- Usage statistics per library (total classes, used classes, usage %)
- Unique classes used (classes only in one library)
- **Dominance signal**: Which library "owns" the codebase based on unique usage

This helps developers decide which dependency to keep during consolidation.

## Requirements

- Gradle 8.0+
- Java 11+
- Python 3.x (for duplicate class analysis)

### Memory Configuration for Large Projects

For large multi-module projects (5+ modules or large dependencies), add to `gradle.properties`:

```properties
org.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=512m
```

DepSurgeon automatically configures 2GB heap for CVE scanning. The above setting increases memory for dependency analysis tasks on large projects.

## Multi-Module Project Support

DepSurgeon supports multi-module projects with two modes:

### 1. Root Mode (Recommended)

Single unified report across all modules.

```kotlin
// Root build.gradle.kts
plugins {
    id("io.github.kianshirvani.depsurgeon") version "0.1.0"
}
```

```bash
./gradlew buildHealth          # Generate dependency analysis intermediates
./gradlew depSurgeonAnalyze    # Generate unified report
```

Output:
- `build/reports/depsurgeon/` — Unified report for entire project
- Cross-module duplicate class detection
- Module attribution showing which modules are affected

### 2. Per-Subproject Mode

Separate report for each module.

```kotlin
// Root build.gradle.kts
buildscript {
    repositories {
        mavenLocal()
        gradlePluginPortal()
    }
    dependencies {
        classpath("io.github.kianshirvani:plugin:0.1.0")
    }
}

plugins {
    id("com.autonomousapps.dependency-analysis") version "2.8.0"
}

subprojects {
    apply(plugin = "com.autonomousapps.dependency-analysis")
    apply(plugin = "io.github.kianshirvani.depsurgeon")
}
```

```bash
./gradlew buildHealth                      # Generate intermediates for all modules
./gradlew :module-name:depSurgeonAnalyze   # Generate module report
```

Output:
- `<module>/build/reports/depsurgeon/` — Per-module reports
- Module-specific analysis only (no cross-module detection)

## Architecture

DepSurgeon provides a three-layer analysis pipeline:

| Layer | Input | Output | Purpose |
|-------|-------|--------|---------|
| **Track A** | Project dependencies | Unified evidence report + duplicate class metrics | Static analysis: What conflicts exist? Which library dominates? |
| **Track B** | Track A report | Conflict recommendations per library | AI-assisted: Which library should we keep/remove? |
| **File Analysis** | Track A + Track B + source file | Per-file migration analysis | Source-level verification: Is the migration safe? Are code changes needed? |

**Key Insight**: Most duplicate classes are identical (bundled/shaded copies) — no source changes needed. File-level analysis catches version skew cases where APIs differ and identifies required code changes.

## Documentation

- [Track B Usage Guide](docs/track_b_usage.md) — AI-assisted conflict analysis workflow
- [Focused Report Guide](docs/focused_report_guide.md) — Understanding the unified report format
- [Duplicate Class HTML Guide](docs/duplicate_class_usage_html_guide.md) — Interactive HTML report
- [File-Level Analysis Guide](docs/file_analysis_usage.md) — Source-code-level migration analysis

## Contributors

- **Kian Shirvani** — Developer
- **Dr. Ramon Lawrence** — Supervisor

Developed at the [University of British Columbia Okanagan](https://cmps.ok.ubc.ca/), Department of Computer Science.

## License

Apache License 2.0 — see [LICENSE](LICENSE)
