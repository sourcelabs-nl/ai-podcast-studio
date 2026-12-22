## ADDED Requirements

### Requirement: Dependencies are listed and scanned

The backend build SHALL produce a CycloneDX SBOM. CI SHALL scan the SBOM and the frontend lockfile on every pull request, on every push to `main` and weekly, and SHALL fail on a high or critical vulnerability that has a fix. Development-only frontend packages are outside the scan. Every action in the workflow SHALL be pinned by commit.

#### Scenario: Dependency with a known critical vulnerability
- **WHEN** a dependency has a critical vulnerability and a fixed version exists
- **THEN** the scan fails
