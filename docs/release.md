# Releasing

One version (`VERSION_NAME` in `gradle.properties`) for every published module,
released together as one train and aligned by `stapel-bom`. Pre-1.0:
`0.MINOR.PATCH`, a minor is breaking. Maven Central is immutable: a published
version can never be replaced or deleted, so a failed release is a patch bump,
never a moved tag.

## State today

- The release workflow (`.github/workflows/release.yml`) exists and is
  **disabled**: it runs only when the repository variable
  `STAPEL_RELEASE_ENABLED` is `true` and the `maven-central` environment holds
  the secrets below. Nothing has been published.
- The workflow runs on a GitHub-hosted `macos-26` runner, which this project
  cannot count on. **Unresolved:** where the upload runs when such a runner is not
  available (a self-hosted Mac runner; a Linux runner, since the build has no
  cinterop and Apple klibs cross-compile, which has not been tried for a signed
  upload; or an upload from a maintainer's Mac). Settle it before the first
  publish.
- Not built yet: `stapelVersion` as a version bumper (today it prints the
  version), `checkChangeNote`, `checkAbiLevel`, `verify-central.yml`, Dokka site
  deployment, dependency verification metadata.

## Train (once the bootstrap is done)

1. Every change to a published module carries a note in `.changes/`.
2. Version commit (alone): bump `VERSION_NAME`, prepend the CHANGELOG section,
   delete the consumed notes, `./gradlew exportKmpRegistry` (the registry
   carries the train; the brick `nav-manifest.json` files carry no version and
   do not change). Run `scripts/docs-changed.sh --base <last release tag>` (the
   Dokka gate; before the first tag, `--base` the last commit with a green `ci`)
   and `scripts/ios-gate.sh` on that commit, add the line
   `scripts/ios-gate.sh --trailer` prints to its message, push it to `main`; wait
   for a green `ci-ok` and `apple-gate`. `ci-ok`
   does not cover the Apple targets and the release workflow does not run their
   tests. Neither the tag hook nor the workflow checks a receipt: the Apple gate
   judges the pushed range of a push to `main` only, so running it on the version
   commit is the releaser's step. The pre-push hook works only after
   `scripts/setup-hooks.sh` (once per clone), and a receipt is a record, not
   proof against forgery.
3. Annotated tag on that commit, pushed by name:
   `git tag -a vX.Y.Z -m vX.Y.Z && git push origin vX.Y.Z`. The pre-push hook
   refuses a tag whose tree, `VERSION_NAME` or `.changes/` does not match, or
   that is not on `origin/main`.
4. Run the `release` workflow with the tag. It re-checks the guards, runs
   `stapelGenerateCheck checkKotlinAbi checkReleaseCoordinates` (no pre-release
   coordinate may reach a POM) and uploads with `publishToMavenCentral`.
5. In the Central Portal, open Deployments, read the validation, press
   **Publish**.
6. Verify on the index, not by the upload: every module's POM answers 200 at
   `https://repo1.maven.org/maven2/<group path>/<artifact>/<version>/`. Only then
   is the version released and may the scaffold pin it.

## Owner bootstrap (maintainers only, once)

1. Decide the Maven group (provisional `io.github.usestapel`; changing it before
   the first publish touches only `stapel.group` in `gradle.properties` — Kotlin
   packages are independent of it).
2. Central Portal: sign in, add and verify the namespace (DNS TXT for an own
   domain, or the documented verification route for `io.github.*`).
3. Generate a Portal user token (username + password pair; shown once).
4. Create a PGP key (`gpg --gen-key`), publish the public key to a key server,
   keep an offline backup and a revocation certificate; Central verifies against
   the primary key.
5. GitHub: environment `maven-central` with a required reviewer and deployments
   restricted to `v*` tags; secrets `MAVEN_CENTRAL_USERNAME`,
   `MAVEN_CENTRAL_PASSWORD`, `SIGNING_IN_MEMORY_KEY` (armored secret key),
   `SIGNING_KEY_ID`, `SIGNING_KEY_PASSWORD`; repository variable
   `STAPEL_RELEASE_ENABLED=true`.
6. Before the first publish: move Compose Multiplatform to the stable 1.13.x line
   (ruling R1) and add `gradle/verification-metadata.xml`.
