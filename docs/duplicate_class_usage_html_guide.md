# Duplicate Class Usage Report Guide

## Purpose
Identifies which duplicate classes your codebase **actually uses** and determines which library "owns" the dependency relationship.

## Quick Start
**Location:** `build/reports/depsurgeon/duplicate-classes/`
- `duplicate-class-usage-stats.html` - Interactive visual report
- `duplicate-class-usage-stats.json` - Machine-readable data

## Understanding the Report

### Dashboard Metrics
- **Conflicts Found** - Number of library pairs with duplicate classes
- **Duplicate Classes Used** - How many duplicates are actively referenced in your code
- **Files Affected** - Source files that use duplicate classes

### For Each Conflict

#### Conflict Header
Shows library pair (e.g., `hamcrest-core vs mockito-all`) with:
- Total duplicate classes between them
- How many duplicates are actually used
- Scopes where conflict exists (main, test)

#### Dominance Badge
Answers: **Which library should you keep?**

- **CLEAR** (green) - One library accounts for ≥70% of unique usage → Safe to remove the other
- **LEAN** (yellow) - One library slightly preferred but <70% → Proceed with caution
- **INCONCLUSIVE** (red) - No unique usage signal → Architectural decision required

#### Usage Statistics Table
Per-library metrics:
- **Total classes in JAR** - Library size
- **Used classes** - What your bytecode actually references
- **Usage %** - Utilization ratio
- **Duplicate classes** - Total overlap with conflict partner
- **Duplicate classes used** - Overlapping classes you actually use
- **Unique classes used** - Classes ONLY in this library (drives dominance)

#### Usage Locations
Two expandable sections:

1. **Unique Classes** - Classes from the dominant library showing WHY it's needed
   - Class name
   - Which project files use it
   - Methods called (bytecode-level detail)

2. **Duplicate Usage** - Where your code uses the overlapping classes
   - Shows exact source files and usage patterns
   - Helps understand migration impact

## How to Use

### Scenario 1: Clear Dominance
```
hamcrest-core vs mockito-all → CLEAR → mockito-all
```
**Action:** Safe to remove `hamcrest-core`. Your code needs 6 unique classes from `mockito-all`.

### Scenario 2: Lean Dominance
```
library-a vs library-b → LEAN → library-a
```
**Action:** Prefer `library-a` but verify the unique classes from `library-b` aren't critical.

### Scenario 3: Inconclusive
```
library-x vs library-y → INCONCLUSIVE
```
**Action:** Both libraries only provide duplicate functionality. Choose based on:
- CVE exposure (see focused report)
- Library size
- Maintenance status

## Data Sources
Built from Track A plugin intermediates:
- `duplicate-classes-compile.json` - Conflict detection
- `exploded-jars.json` - JAR class inventories
- `exploding-bytecode.json` - Bytecode usage analysis
- `exploded-source.json` - Source import tracking

## Integration
This report feeds into `depsurgeon-focused-report.json` for CVE correlation and prioritization.
