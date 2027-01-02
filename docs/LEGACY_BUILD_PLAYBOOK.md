# TeleVip Next — Legacy LSPosed build playbook

This document records the repeatable procedure used to port a new upstream TeleVip Next version to the **classic/Legacy Xposed API** for the `yurik11399/TeleVip-Next-LSPosed` fork.

Last updated: 2027-01-02  
Current port branch: `legacy-2.0.5`  
Upstream base for this port: `doandat943/TeleVip-Next-LSPosed` tag `v2.0.5`  
Package: `com.magiii.televipnext`

## Goal and constraints

- Build a **Legacy-only** LSPosed module for devices/frameworks that load the classic Xposed API (the module metadata advertises minimum API 93).
- Keep the original application ID and release signing identity so a correctly signed build can update the existing installation in place.
- Point the in-app GitHub release updater at this fork, not the upstream author's repository.
- Do not merge the port into `main` automatically. Work on a dedicated `legacy-X.Y.Z` branch and validate before tagging/publishing.
- Do not remove the Modern API compile dependency merely because it remains in Gradle. Runtime registration metadata is what determines whether the Modern entry point is advertised. Inspect the built APK before deciding whether extra classes/dependencies need removal.

## Porting a new upstream version

1. Fetch the exact upstream release tag and resolve it to its commit SHA. Create a new fork branch from that commit, e.g. `legacy-2.0.6`. Do not start from the old fork `main` unless there is a specific reason; it may be behind upstream.
2. Compare the new upstream release with the previous port and carry forward only the Legacy compatibility layer and fork-specific updater/workflow changes. Review every upstream change that touches hook startup, Xposed registration, method-hook abstractions, manifest, Gradle, or updater.
3. Preserve/add the classic entry point and registration:
   - `app/src/main/assets/xposed_init` pointing to the Legacy entry class (`com.magiii.televipnext.MainHook`).
   - `app/src/main/res/values/xposed_scope.xml` and the matching `@array/xposedscope` manifest resource.
   - Manifest metadata: `xposedmodule=true`, description, `xposedminversion=93`, and `xposedscope`.
   - Keep rules for the Legacy entry class so shrinking cannot remove it.
   - Legacy backend/callback adapter and compatibility methods in the hook abstraction must match the classic API signatures.
4. Ensure the classic Xposed API compile dependency is present (currently catalog alias `libs.api`, `de.robv.android.xposed:api:82`) and the Xposed Maven repository is configured. Keep `libs.libxposed.api` only if upstream code still needs it to compile; do not treat its presence alone as proof that the APK registers a Modern entry point.
5. Update all fork-owned updater URLs and allowlists from `doandat943/TeleVip-Next-LSPosed` to `yurik11399/TeleVip-Next-LSPosed`. Search source, tests, scripts, badges/workflows, and release links. Do not blindly replace unrelated upstream attribution or project credits.
6. Make the release and test workflows remove the Modern registration resources before building. For this codebase those resources are:
   - `app/src/main/resources/META-INF/xposed/module.prop`
   - `app/src/main/resources/META-INF/xposed/java_init.list`
   - `app/src/main/resources/META-INF/xposed/scope.list`
   Check the upstream tree for additional Modern registration resources on every new version; do not assume this list will remain complete forever.

## Build and validation sequence

1. Push the port branch.
2. Run **Actions → Legacy LSPosed Debug Build** on that exact branch.
3. The workflow runs:
   ```sh
   ./gradlew :app:testDebugUnitTest :embedded:patcher:test --no-daemon
   ./gradlew :app:assembleDebug --no-daemon
   ```
4. If it fails, inspect the first failing test/Gradle task and its full log. Fix the cause; do not delete or disable a test simply to get a green build.
5. After a successful build, download the artifact and inspect the APK:
   - Package is `com.magiii.televipnext`.
   - Version name/code match the intended upstream release.
   - Legacy manifest metadata and `assets/xposed_init` are present.
   - Modern registration files under `META-INF/xposed/` are absent.
   - APK is installable and loads through the target Legacy LSPosed environment.
6. Only after debug validation, create a release tag on the port branch and let `.github/workflows/release.yml` build/publish the release APK.
7. Confirm release APK signature using the same keystore identity as the currently installed module before installing over it. Never use an ephemeral debug key for an upgrade.

## GitHub Actions signing

The release workflow expects these repository Actions secrets (never put their values in Git or this document):

- `KEYSTORE_BASE64`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

The composite action `.github/actions/build-apk/action.yml` exposes `has_release_signing`. The release workflow must refuse to publish if this output is not `true` or if `app/build/outputs/apk/release/app-release.apk` is missing. Verify this wiring whenever workflows are changed.

## Incident log: v2.0.5 first failed test run

On 2027-01-02, the first Legacy debug workflow run on `legacy-2.0.5` failed in the unit-test phase, before APK assembly. The failing test was:

`UpdateManagerEmbeddedTest.standaloneModeIgnoresAllGithubReleaseApksAndRoutesToAssetsChannel`

The test fixture still contained upstream release URLs under `doandat943/TeleVip-Next-LSPosed`, while production updater URL validation had already been changed to allow only `yurik11399/TeleVip-Next-LSPosed`. The fixture therefore no longer represented the fork configuration.

Fix committed on `legacy-2.0.5`:

- Commit: `96d703cfb4b0df59cc4db202d2fcbfb235ec461c`
- File: `app/src/test/java/com/magiii/televipnext/updater/UpdateManagerEmbeddedTest.java`
- Change: update the fixture's GitHub release page/download URLs to the fork owner/repository.
- The production updater behavior was not weakened and the test was not disabled.

**Important:** this commit fixes the identified stale test fixture; it is not itself proof that the next workflow run passes. Re-run the workflow and inspect the result.

## Quick checklist for the next update

- [ ] Start from the exact new upstream release tag/commit.
- [ ] Create a separate `legacy-X.Y.Z` branch.
- [ ] Carry forward and review the Legacy entry point/backend/manifest/scope/keep rules.
- [ ] Remove all Modern runtime registration resources in both build workflows.
- [ ] Check fork URLs in production code **and test fixtures**.
- [ ] Keep signing secrets in GitHub Actions Secrets; verify release workflow output wiring.
- [ ] Run unit tests, then debug build.
- [ ] Inspect APK metadata and registration contents.
- [ ] Verify signature identity before in-place installation.
- [ ] Tag and publish only after validation; leave `main` untouched unless explicitly requested.
