# Checks

The global corrections policy lives in the shared AGENTS.md. The idea is Lauren Tan's (@poteto): a mistake becomes a failing check, not another paragraph. The `correct` and `no-comments` skills are the procedures. This file only records what this project enforces.

Run `./gradlew check --continue` before opening a pull request. CI runs that same command. `--continue` prints every failing task. Gradle otherwise stops at the first one.

| Mistake | Enforced by | The message points at |
| --- | --- | --- |
| Commented-out code | `scripts/check-comments.py --all-banners` on `./gradlew check --continue` | Delete it. Do not turn it back into live code |
| A banner or divider comment | `scripts/check-comments.py --all-banners` | Delete the divider |
| Compiler warnings (`unchecked`, `deprecation`, `try`, etc.) | `javac -Xlint:all -Xlint:-serial -Werror` in `build.gradle.kts` | Fix the warning at the source instead of suppressing it |
| Renaming or deleting a released `default-messages.yml` key | `MessagesCompatibilityTest` in `voicewarden-core` | Keep the existing key or add a migration so operators' `messages.yml` files keep working |
| Unrelocated shaded deps or missing bundled engine binary | `verifyShadowJar` in `voicewarden-plugin/build.gradle.kts` | Keep `stageEngineBinary` and `shadowJar` relocations for Hikari, Concentus, and Gson intact |
| Committing a `.gitignore`d file | `.github/workflows/check.yml` (`git ls-files --cached --ignored`) | Untrack the ignored file |
