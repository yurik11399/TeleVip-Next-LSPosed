# TeleVip Next — Release & Maintenance Checklist

This document records the verified maintenance and release procedure for the fork
`yurik11399/TeleVip-Next-LSPosed`. Follow it for future changes so that a build
can compile successfully yet still fail to load as a Legacy LSPosed module.

## Current known-good baseline

- Working branch at the time this procedure was written: `legacy-2.0.2`.
- Known-good release: `v2.0.2`, app version `2.0.2`, versionCode `25`.
- Legacy Xposed minimum API is deliberately numeric: manifest metadata
  `xposedminversion = "93"` (do not change it to `"93+"` without verifying
  compatibility with the target Legacy manager).
- Legacy entry point: `app/src/main/assets/xposed_init` containing exactly
  `com.magiii.televipnext.MainHook`.
- R8/minification and resource shrinking are enabled for release builds.
- The Legacy entry point and its lifecycle methods must remain protected by the
  explicit keep rule in `app/proguard-rules.pro`.
- The release APK must be signed with the same release key as the installed
  version; otherwise Android may reject an in-place update.

This is a record of the verified 2.0.2 baseline, not a rule to keep every future
release on version 2.0.2 or this branch. Check the current branch and version
before starting new work.

## 1. Before changing code

- [ ] Confirm the repository and active branch. Work in the intended fork, not
      the upstream repository.
- [ ] Fetch the latest branch state and inspect recent commits before editing.
- [ ] Keep the change focused. Do not silently alter package name,
      applicationId, module metadata, signing setup, versioning, or updater behavior.
- [ ] For changes to module loading, inspect all relevant entry points:
      `xposed_init`, `MainHook`, modern API entry point (if applicable),
      manifest metadata, and R8 rules.
- [ ] Preserve the module settings activity declaration and the
      `de.robv.android.xposed.category.MODULE_SETTINGS` intent filter unless
      the UI integration is intentionally being redesigned.

## 2. Legacy LSPosed compatibility — mandatory checks

- [ ] Keep `app/src/main/assets/xposed_init` and verify its class name matches
      the compiled Legacy entry-point class exactly.
- [ ] Keep the `MainHook` class and the methods named by the Legacy API:
      constructor, `initZygote(StartupParam)`, and
      `handleLoadPackage(LoadPackageParam)`.
- [ ] Retain the explicit `-keep` rule for
      `com.magiii.televipnext.MainHook` in `app/proguard-rules.pro`.
      A class referenced only by a string in `xposed_init` can otherwise be
      renamed or removed by R8.
- [ ] Keep `xposedminversion` numeric `93` for the verified Legacy API 93
      target. Do not casually replace it with `93+`.
- [ ] Do not assume a successful Gradle build proves the module will be
      discovered by LSPosed. Inspect the final APK after R8.

## 3. Versioning and release identity

For each new release:

- [ ] Increase `versionName` and `versionCode` appropriately in
      `app/build.gradle`. Never reuse an already published versionCode.
- [ ] Create the matching annotated/tagged release tag, conventionally
      `v<versionName>` (for example, `v2.0.3`).
- [ ] Ensure the release build is made from the exact commit intended for that
      tag. The Gradle configuration uses Git tag/dirty state to distinguish
      release builds from development builds.
- [ ] Ensure the working tree is clean before making the release build.
- [ ] Do not move or overwrite an existing published tag to disguise a
      different build. If a release asset must be corrected, document and
      verify the replacement explicitly.

## 4. Build through GitHub Actions

The repository workflow is
[`.github/workflows/ci.yml`](.github/workflows/ci.yml).

- [ ] Open the Actions tab and select **CI**.
- [ ] For a non-default working branch, use **Run workflow** and select the
      intended branch explicitly. The current workflow's automatic push and
      pull-request triggers are configured for `main`; manual
      `workflow_dispatch` is available for other branches.
- [ ] Wait for the complete run to finish. A green initial/check job alone is
      not enough: the **Build and test APKs** job must also succeed.
- [ ] Inspect the build logs and confirm the release variant was built and
      release signing was available. Do not publish an unsigned/debug APK as
      the update.
- [ ] Download the release APK artifact from that exact successful run. Do not
      accidentally use an older artifact or a debug APK.
- [ ] If a build fails, stop and diagnose the first failing step; do not publish
      a previous or partially built APK as if it contained the new change.

The workflow requires the configured repository secrets for release signing:
`KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`,
and `RELEASE_KEY_PASSWORD`. Never print, commit, or paste secret values.

## 5. Inspect the final APK before publication

Use the artifact from the successful run and verify the actual APK, not only
the source tree:

- [ ] Confirm package/application ID is still `com.magiii.televipnext`.
- [ ] Confirm the expected versionName and versionCode.
- [ ] Confirm `assets/xposed_init` exists and contains exactly
      `com.magiii.televipnext.MainHook`.
- [ ] Inspect DEX contents (for example with `apkanalyzer`, `jadx`, or
      `unzip` plus DEX tooling) and confirm
      `com.magiii.televipnext.MainHook` survived R8 under that exact name.
- [ ] Confirm the Legacy lifecycle methods remain present and callable.
- [ ] Confirm the manifest contains `xposedmodule=true`,
      `xposedminversion=93`, the expected scope metadata, and the module
      settings activity/category.
- [ ] Verify APK signature with `apksigner verify --verbose --print-certs`.
      Compare the signer certificate SHA-256 with the currently installed /
      previously published release. The signing identity must match for an
      in-place Android update.
- [ ] Record the artifact filename, byte size, and SHA-256 checksum.

A successful CI run is necessary but not sufficient: the previous regression
showed that R8 can break a string-declared Legacy entry point while the build
itself still succeeds.

## 6. Publish or replace the GitHub Release asset

- [ ] Open the existing GitHub Release for the intended tag, or create the
      release for the new tag.
- [ ] Use the agreed asset filename, e.g.
      `TeleVip-Next-v<version>.apk`.
- [ ] If correcting an already published asset, remove the stale APK asset and
      upload the verified replacement with the exact intended filename.
      Do not leave two APKs with ambiguous names/versions attached to the same
      release.
- [ ] Save/update the release, then reopen it and verify the asset is present.
- [ ] Verify the release download URL, asset name, size, and checksum against
      the artifact from the CI run. A successful upload click alone is not
      verification.
- [ ] Keep the tag and version identity consistent with the APK.

## 7. Install/update smoke test

Before calling the release complete:

- [ ] Update an existing installation using the normal user-facing update path
      (Telegram/update flow when applicable), not only a clean install.
- [ ] Confirm Android accepts the update without an uninstall. If Android
      reports a signature conflict, stop: do not tell users to uninstall until
      the signing identity has been investigated.
- [ ] Open LSPosed and confirm TeleVip Next is detected as a module and can be
      enabled for the intended Telegram clients.
- [ ] Confirm the TeleVip Next settings entry appears in Telegram's settings
      menu in the expected position and opens successfully.
- [ ] Check the core changed feature(s) and updater behavior.
- [ ] If module discovery or settings registration fails, do not publish as
      complete. Recheck Legacy entry point, manifest metadata, R8 output,
      package identity, and APK actually downloaded by the updater.

## 8. Completion record

For each release, keep a short record in the release notes or maintenance log:

- branch and commit SHA;
- tag, versionName, and versionCode;
- successful Actions run URL;
- APK filename, size, and SHA-256;
- signer certificate SHA-256 (fingerprint only, never private key material);
- confirmation of LSPosed discovery, Telegram settings entry, and in-place update.

## Known 2.0.2 regression and fix

The 2.0.2 module-settings entry disappeared after the Legacy API migration because
the Legacy class is declared by name in `assets/xposed_init`. R8 does not
necessarily infer that string as a class reference and can rename/remove the
entry point. The verified repair was:

1. Add an explicit R8 keep rule for
   `com.magiii.televipnext.MainHook` and its Legacy lifecycle methods.
2. Set manifest `xposedminversion` to numeric `93`.
3. Run the GitHub Actions build on `legacy-2.0.2`, inspect the final APK and
   confirm the class is present in DEX and `xposed_init` is correct.
4. Replace the old release APK asset with the verified signed artifact.
5. Verify the release asset and complete an in-place update; the user confirmed
   that the module and settings entry worked.

**Default rule for future work:** never treat “CI is green” as the final
acceptance criterion. The final acceptance criterion is a verified, correctly
signed APK that LSPosed discovers and that successfully updates an existing
installation.
