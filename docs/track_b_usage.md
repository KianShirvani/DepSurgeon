# Track B — AI-Assisted Conflict Analysis

## Quick Start

```bash
# 1. Run Track A static analysis (prerequisite)
./gradlew depSurgeonAnalyze

# 2. Generate the AI prompt
./gradlew depSurgeonPrompt

# 3. Feed the prompt to any LLM
#    Output is at: build/reports/depsurgeon/track-b-prompt.md
#    Copy/paste into Claude, ChatGPT, Gemini, or any LLM of your choice

# 4. Save the LLM's JSON response
#    Save as: track-b-analysis.json
```

For multi-module projects, run on specific subprojects:
```bash
./gradlew :app:depSurgeonPrompt        # specific subproject
./gradlew depSurgeonPrompt             # root project (if applicable)
```

Modules without JVM dependencies or duplicate class conflicts will skip gracefully.

---

## Pinned Dependencies

To protect libraries from being recommended for removal, create a `pinned-dependencies.json` at the project root:

```json
{
  "patterns": [
    "org.springframework:*",
    "com.google.guava:guava",
    "commons-logging:commons-logging:1.3.5"
  ]
}
```

**Supported pattern formats:**
| Pattern | Matches |
|---|---|
| `org.springframework:*` | All artifacts in the org.springframework group |
| `com.google.guava:guava` | Any version of guava |
| `commons-logging:commons-logging:1.3.5` | Exact GAV match |

When a library matches a pinned pattern, the prompt will:
- Mark it with `[PINNED]` in the comparison table
- Render a warning block below the table
- List all pinned patterns in the Constraints section
- Instruct the LLM to never recommend its removal

---

## What the LLM Receives

The generated `track-b-prompt.md` contains:

1. **Project metadata** — name, group, version, analysis date
2. **Overview statistics** — total conflicts, CVE counts, affected files
3. **Pinned dependency constraints** (if configured)
4. **Per-conflict evidence** (CVE conflicts sorted first):
   - Library comparison table (classes, usage %, duplicates, CVEs)
   - CVE details with severity, CVSS score, vector, description
   - Duplicate class list (used classes highlighted)
   - Per-scope dominance analysis (CLEAR/LEAN/INCONCLUSIVE)
   - Usage locations with source file paths
   - Method-level calls detected via bytecode analysis
5. **Analysis instructions** — functional categories, recommendation types, critical rules
6. **JSON schema** — exact output format the LLM must follow

---

## What the LLM Returns

A JSON object conforming to `track_b_schema.json` (v1.0.0). Per conflict:

| Field | Description |
|---|---|
| `functionalCategory` | Library classification (logging-facade, test-utility, json-processing, etc.) |
| `recommendation` | KEEP_ONE, KEEP_BOTH, or ARCHITECTURAL_DECISION_NEEDED |
| `keepLibrary` / `removeLibrary` | GAV coordinates of which to keep/remove |
| `confidence` | HIGH, MEDIUM, or LOW |
| `reasoning` | Evidence-based explanation citing Track A data |
| `riskAssessment` | removalRisk, cveRisk, scopeImpact, affectedSourceFiles |
| `migrationSteps` | Ordered steps to resolve the conflict |
| `facadeSuggestion` | Optional: facade class name, package, method mappings (for Track C) |

---

## Customization

**Max usage locations per class** (default: 5):
```kotlin
// In build.gradle.kts
tasks.named<io.depsurgeon.tasks.TrackBPromptTask>("depSurgeonPrompt") {
    maxUsageLocations.set(10)
}
```

**Running the prompt builder standalone** (without Gradle):
```bash
python3 plugin/src/main/resources/scripts/build_track_b_prompt.py \
  --report build/reports/depsurgeon/depsurgeon-focused-report.json \
  --output track-b-prompt.md \
  --pinned pinned-dependencies.json \
  --max-locations 10
```

---

## File Locations

| File | Location |
|---|---|
| Track A focused report (input) | `build/reports/depsurgeon/depsurgeon-focused-report.json` |
| Track B prompt (output) | `build/reports/depsurgeon/track-b-prompt.md` |
| Pinned dependencies (optional) | `<project-root>/pinned-dependencies.json` |
| LLM analysis (user saves) | `track-b-analysis.json` (anywhere) |
| Prompt builder script | `plugin/src/main/resources/scripts/build_track_b_prompt.py` |
| Output schema | `plugin/src/main/resources/scripts/track_b_schema.json` |

---

## Requirements

- Python 3.9+ (standard library only — no pip dependencies)
- Track A must be run first (`./gradlew depSurgeonAnalyze`)
- Any LLM that can accept a text prompt and return JSON (Claude, ChatGPT, Gemini, etc.)
