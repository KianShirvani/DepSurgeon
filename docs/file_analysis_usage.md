# File-Level Usage Analysis Guide

## Overview

The file-level analysis prompt extends Track B by providing **per-file, source-code-level migration analysis**. While Track B recommends *which library to keep/remove*, the file-level analysis shows *exactly how each source file uses the duplicate libraries and what source code changes (if any) are needed*.

This provides concrete evidence that the system goes beyond dependency exclusions — it analyzes the actual source code impact of library migrations.

## When to Use File-Level Analysis

Use this after you have:
1. ✅ Run `depSurgeonAnalyze` → produced `depsurgeon-focused-report.json`
2. ✅ Run `depSurgeonPrompt` → produced `track-b-prompt.md`
3. ✅ Fed the Track B prompt to an LLM → got `track-b-analysis.json`

Then, for any conflict where you want to demonstrate source-level understanding, generate a file-level analysis prompt for each affected source file.

## Quick Start

### Prerequisites

- Python 3.7+
- A DepSurgeon focused report
- (Optional) A Track B analysis JSON for decision context
- Access to the source file you want to analyze

### Command Syntax

```bash
python3 plugin/src/main/resources/scripts/build_file_analysis_prompt.py \
    --report <path-to-focused-report.json> \
    --conflict-id <1-based-conflict-id> \
    --source-file <relative-path-to-source-file> \
    --track-b-analysis <path-to-track-b-analysis.json> \
    --project-root <project-root-directory> \
    --output <output-prompt-file.md>
```

### Example: Analyze Logging.java

```bash
python3 plugin/src/main/resources/scripts/build_file_analysis_prompt.py \
    --report notes/depsurgeon/depsurgeon-focused-report.json \
    --conflict-id 2 \
    --source-file src/test/java/org/apache/commons/configuration2/Logging.java \
    --track-b-analysis sample_outputs/track_b/single_module_pom_converted_gradle/track-b-analysis.json \
    --project-root /path/to/your/project \
    --output sample_outputs/file_analysis/logging-analysis-prompt.md
```

This will generate a prompt that includes:
- Track B's recommendation (KEEP log4j-1.2-api, REMOVE reload4j)
- Every duplicate class used in Logging.java (Appender, ConsoleAppender, Level, PatternLayout, Priority)
- Every usage location with line numbers and usage type
- The full source code of Logging.java
- Structured instructions for the LLM to analyze API compatibility and required changes

## How to Find the Right Parameters

### Finding Conflict IDs

Conflict IDs are **1-based** and match the order in your Track B prompt or analysis.

From `track-b-analysis.json`:
```json
{
  "conflicts": [
    {
      "conflictId": 1,
      "libraries": ["commons-logging:commons-logging:1.3.5", "org.springframework:spring-jcl:5.3.39"],
      ...
    },
    {
      "conflictId": 2,
      "libraries": ["ch.qos.reload4j:reload4j:1.2.22", "org.apache.logging.log4j:log4j-1.2-api:2.25.3"],
      ...
    }
  ]
}
```

So use `--conflict-id 1` for the commons-logging conflict, `--conflict-id 2` for the reload4j conflict.

### Finding Affected Source Files

Look in the focused report's `perScopeAnalysis.usageLocations` or in your Track B analysis under `riskAssessment.affectedSourceFiles`.

For Conflict 2 (reload4j vs log4j-1.2-api), the focused report shows:
- `src/test/java/org/apache/commons/configuration2/Logging.java`
- `src/test/java/org/apache/commons/configuration2/interpol/TestExprLookup.java`

Quick command to list all affected files for a conflict:

```bash
python3 -c "
import json
report = json.load(open('notes/depsurgeon/depsurgeon-focused-report.json'))
conflict = (report['conflictsWithVulnerabilities'] + report['conflictsWithoutVulnerabilities'])[1]  # 0-based: [1] = conflict 2
files = set()
for scope, data in conflict['perScopeAnalysis'].items():
    for lib, classes in data['usageLocations'].items():
        for cls, locs in classes.items():
            for loc in locs:
                files.add(loc['sourceFile'])
print('\n'.join(sorted(files)))
"
```

## Using the Generated Prompt

### Step 1: Generate the Prompt

Run the Python script as shown above. This produces a markdown file.

### Step 2: Copy the Prompt

```bash
cat sample_outputs/file_analysis/logging-analysis-prompt.md | pbcopy
```

Or just open the file and copy manually.

### Step 3: Paste into Your LLM

Paste the entire prompt into:
- Claude (claude.ai or API)
- ChatGPT (chat.openai.com or API)
- Gemini (gemini.google.com or API)

### Step 4: Review the Analysis

The LLM will return a structured markdown analysis with:

1. **Summary**: High-level findings
2. **Usage Inventory**: Every line where the duplicate library is used
3. **API Compatibility**: Whether the KEEP library provides the same API
4. **Required Changes**: Exact code changes needed (or "No changes required")
5. **Risk Assessment**: Compilation and runtime risk level

### Example Output

```markdown
# File-Level Migration Analysis: Logging.java

## Summary
Logging.java uses 5 classes from org.apache.log4j.* across 11 usage locations.
log4j-1.2-api provides 100% API compatibility. No source code changes required.

## Usage Inventory
- Line 20: Import org.apache.log4j.Appender (type reference)
- Line 21: Import org.apache.log4j.ConsoleAppender (instantiation on line 179)
- Line 22: Import org.apache.log4j.Level (field access on lines 169, 172, 178, 226, etc.)
- Line 23: Import org.apache.log4j.PatternLayout (instantiation on line 179)
- Line 24: Import org.apache.log4j.Priority (type reference on line 39, 169)
- Line 169: Level.class.getDeclaredField("TRACE").get(null) - reflective access
- Line 177-180: Logger.getRootLogger(), setLevel(), addAppender() - static initialization

## API Compatibility
log4j-1.2-api:2.25.3 is designed as a Log4j 1.x API bridge for Log4j 2.x. It provides:
- ✅ Identical package: org.apache.log4j
- ✅ Identical classes: Appender, ConsoleAppender, Level, PatternLayout, Priority, Logger
- ✅ Identical method signatures for all methods used in this file
- ✅ Binary compatibility with reload4j (both implement Log4j 1.2.x API)

## Required Changes
**No source code changes required.**

The file will compile and run identically with log4j-1.2-api after removing reload4j.

## Risk Assessment
- Compilation: PASS
- Runtime: No behavioral changes expected - log4j-1.2-api routes to Log4j 2.x backend
- Test coverage: This is a test utility class itself
- Overall: LOW
```

## Advanced Usage

### Without Track B Analysis

If you haven't run Track B yet, you can still generate file analysis prompts:

```bash
python3 plugin/src/main/resources/scripts/build_file_analysis_prompt.py \
    --report notes/depsurgeon/depsurgeon-focused-report.json \
    --conflict-id 2 \
    --source-file src/test/java/org/apache/commons/configuration2/Logging.java \
    --project-root /path/to/your/project \
    --output logging-prompt.md
```

The prompt will still have all the usage data - it just won't include the Track B recommendation context.

### Without Project Root

If the source file is not available (e.g., analyzing a library you don't have locally):

```bash
python3 plugin/src/main/resources/scripts/build_file_analysis_prompt.py \
    --report notes/depsurgeon/depsurgeon-focused-report.json \
    --conflict-id 2 \
    --source-file src/test/java/org/apache/commons/configuration2/Logging.java \
    --output logging-prompt.md
```

The prompt will include usage data but will note "Source file not found - please provide manually." You can then paste the source code into the prompt before sending to the LLM.

### Batch Analysis

To analyze all affected files for a conflict:

```bash
# Get list of files (manual or scripted)
FILES=(
  "src/test/java/org/apache/commons/configuration2/Logging.java"
  "src/test/java/org/apache/commons/configuration2/interpol/TestExprLookup.java"
)

# Generate prompts for each
for FILE in "${FILES[@]}"; do
  BASENAME=$(basename "$FILE" .java)
  python3 plugin/src/main/resources/scripts/build_file_analysis_prompt.py \
    --report notes/depsurgeon/depsurgeon-focused-report.json \
    --conflict-id 2 \
    --source-file "$FILE" \
    --track-b-analysis sample_outputs/track_b/single_module_pom_converted_gradle/track-b-analysis.json \
    --project-root /path/to/your/project \
    --output "sample_outputs/file_analysis/${BASENAME}-prompt.md"
done
```

## Troubleshooting

### "No usage found for file X in conflict Y"

The file path might not match. The script normalizes paths (case-insensitive, `/` separator), but check:
- Is the file path relative to the project root?
- Does it match the `sourceFile` field in the focused report exactly?

Print available files:
```bash
python3 plugin/src/main/resources/scripts/build_file_analysis_prompt.py \
    --report notes/depsurgeon/depsurgeon-focused-report.json \
    --conflict-id 2 \
    --source-file "NONEXISTENT.java" \
    --output /dev/null
```

The error message will list all available files for that conflict.

### "Source file not found"

Either:
- Provide `--project-root` so the script can resolve the relative path
- Manually paste the source code into the generated prompt before sending to the LLM

### Conflict ID out of range

Check your `track-b-analysis.json` or focused report. Conflict IDs are 1-based and sequential.

## Related Documentation

- [Track B Usage Guide](track_b_usage.md) - Conflict-level analysis
- [Focused Report Guide](focused_report_guide.md) - Understanding Track A output
- [Duplicate Class HTML Guide](duplicate_class_usage_html_guide.md) - Interactive HTML reports
