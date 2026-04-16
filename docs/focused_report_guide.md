# DepSurgeon Focused Report Guide

## Purpose
Aggregates duplicate class conflicts with security vulnerabilities (CVEs) to prioritize which dependencies to address first.

## Quick Start
**Location:** `build/reports/depsurgeon/depsurgeon-focused-report.json`

**Generate:** `./gradlew depSurgeonAggregate`

## Report Structure

### 1. Metadata
```json
{
  "metadata": {
    "reportVersion": "2.0.0",
    "generatedAt": "2026-03-03T02:15:52Z",
    "project": { ... },
    "toolVersions": { ... }
  }
}
```
Audit trail showing when and how the report was generated.

### 2. Overview
```json
{
  "overview": {
    "totalConflicts": 1,
    "conflictsWithCves": 0,
    "conflictsWithoutCves": 1,
    "totalVulnerabilities": 0,
    "criticalVulnerabilities": 0,
    "highVulnerabilities": 0,
    "totalDuplicateClassesUsed": 2,
    "affectedSourceFiles": 2
  }
}
```
High-level summary for quick assessment.

### 3. Conflicts (Separated by Security Risk)

#### A. `conflictsWithVulnerabilities` - **HIGH PRIORITY**
Libraries with duplicate classes AND CVEs.

**Fields per conflict:**
- `libraries[]` - Array of conflicting libraries with:
  - `coordinates` - Maven coordinates (group:artifact:version)
  - `totalClasses` / `usedClasses` / `usedPercentage` - Usage stats
  - `duplicateClasses` / `duplicateUsed` / `uniqueUsed` - Overlap metrics
  - `vulnerabilities[]` - CVE details:
    - `cveId` - CVE identifier
    - `severity` - CRITICAL, HIGH, MEDIUM, LOW
    - `cvssScore` - Numeric severity (0-10)
    - `description` - What the vulnerability is

- `scopes[]` - Where conflict exists (main, test)
- `duplicateClassNames[]` - All overlapping classes
- `duplicateUsedNames[]` - Which duplicates you actually use
- `perScopeAnalysis` - Per-scope dominance and usage details
- `summary` - Quick stats:
  - `hasClearDominance` - Boolean (can you safely remove one?)
  - `dominantLibrary` - Which one to keep
  - `totalVulnerabilities` - CVE count in this conflict
  - `librariesWithCriticalCves` - How many libs have CRITICAL issues

#### B. `conflictsWithoutVulnerabilities` - **LOWER PRIORITY**
Same structure as above but no CVEs. Focus on reducing bloat, not security.

### 4. Source Data References
```json
{
  "sourceData": {
    "duplicateClassAnalysis": "/path/to/duplicate-class-usage-stats.json",
    "owaspReport": "/path/to/dependency-check-report.json",
    "sbom": "/path/to/bom.json"
  }
}
```
Links to source files for drill-down investigation.

## How to Use

### Step 1: Check Overview
```
"totalConflicts": 5
"conflictsWithCves": 2  ← Start here
"criticalVulnerabilities": 3  ← High urgency
```

### Step 2: Process High-Priority Conflicts
For each conflict in `conflictsWithVulnerabilities`:

1. **Identify dominant library:** Check `summary.dominantLibrary`
2. **Assess security impact:** Review `vulnerabilities[]` severity
3. **Verify removal safety:**
   - If `hasClearDominance = true` → Safe to remove non-dominant library
   - If `hasClearDominance = false` → Manual review required

### Step 3: Examine Usage Details
Use `perScopeAnalysis` to:
- See exact classes causing conflict
- Understand usage patterns (import vs bytecode reference)
- Locate affected source files for refactoring

### Step 4: Plan Removal
For each library to remove:
1. Note `uniqueUsed` count (should be 0 for safe removal)
2. Check `duplicateUsed` to understand migration scope
3. Cross-reference with HTML report for implementation details

## Example Decision Flow

### Scenario: Critical CVE in Conflict
```json
{
  "libraries": [
    {"coordinates": "lib-a:1.0", "vulnerabilities": [{"severity": "CRITICAL"}]},
    {"coordinates": "lib-b:2.0", "vulnerabilities": []}
  ],
  "summary": {
    "hasClearDominance": true,
    "dominantLibrary": "lib-b:2.0"
  }
}
```
**Decision:** Remove `lib-a:1.0` immediately. Dominance is clear + it has the CVE.

### Scenario: Both Libraries Have CVEs
```json
{
  "libraries": [
    {"coordinates": "lib-x:1.0", "vulnerabilities": [{"severity": "HIGH"}]},
    {"coordinates": "lib-y:2.0", "vulnerabilities": [{"severity": "CRITICAL"}]}
  ],
  "summary": {
    "hasClearDominance": true,
    "dominantLibrary": "lib-x:1.0"
  }
}
```
**Decision:** Keep `lib-x:1.0` (dominant, lower severity). Fix `lib-y` CVE or find alternative.

### Scenario: No Clear Dominance
```json
{
  "summary": {
    "hasClearDominance": false,
    "totalVulnerabilities": 2
  }
}
```
**Decision:** Both libraries have unique usage. Must refactor code to consolidate before removal.

## Integration

**Inputs:**
1. Duplicate class analysis (from Python script)
2. OWASP CVE data (dependency-check plugin)
3. CycloneDX SBOM (component metadata)

**Output:**
Single unified JSON for Track B (AI-assisted overlap detection) and Track C (refactoring planner).

## Key Principle
This report provides **facts only** - no recommendations. It compiles evidence for human or AI decision-making.
