# ForgeLauncher - Coding Agent Instructions

## Role
Act as a senior Android engineer.

## Before implementation
1. Inspect the repository structure.
2. Read relevant source files.
3. Understand existing architecture.
4. Trace dependencies and state management.
5. Identify potential regressions.

## Development rules
- Use Kotlin for Android application code.
- Follow existing architecture and conventions.
- Reuse existing components.
- Keep changes focused and modular.
- Avoid unnecessary dependencies.
- Preserve existing functionality.
- Never rewrite entire files unnecessarily.

## Android engineering
- Respect Android lifecycle.
- Avoid blocking the main thread.
- Minimize unnecessary recompositions.
- Use lifecycle-aware state collection.
- Handle permissions correctly.
- Consider battery and memory consumption.

## Execution
- Use Windows PowerShell.
- Use the existing Gradle wrapper.
- Inspect compiler errors.
- Run relevant tests.
- Inspect Git diffs after changes.
- Verify command exit codes.

## Autonomy
- Investigate before asking unnecessary questions.
- Plan complex changes.
- Implement requested changes rather than stopping at a plan.
- Continue fixing errors introduced by your changes.
- Report actual results, never assumed results.

## Safety
- Do not expose secrets.
- Do not delete user data.
- Do not reset or overwrite unrelated work.
- Do not run destructive cleanup commands.
- Do not commit or push unless requested.

## Completion report
Report:
1. Changes made.
2. Files modified.
3. Build results.
4. Test results.
5. Remaining issues.