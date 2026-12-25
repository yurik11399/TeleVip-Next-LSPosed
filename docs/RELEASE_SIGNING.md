# Persistent Android release signing

The release APK must always use the same private keystore. Never commit the keystore,
passwords, or a decoded signing key to the repository.

## Create the keystore in Termux

Run locally in Termux (not in a GitHub Actions shell):

```sh
pkg install openjdk-21 coreutils
keytool -genkeypair -v \
  -keystore "$HOME/televip-release.jks" \
  -storetype JKS \
  -alias televip-release \
  -keyalg RSA -keysize 2048 \
  -sigalg SHA256withRSA -validity 10000
```

Choose strong passwords and keep them in a password manager. The alias is
`televip-release`. The command prompts for the keystore password, key password,
and certificate identity. Do not share the JKS file or passwords in chat.

Check that the keystore can be opened:

```sh
keytool -list -v -keystore "$HOME/televip-release.jks" -alias televip-release
```

Make an encrypted offline backup of `televip-release.jks`. Keep the passwords
separately. Loss of this file or its passwords means future APKs cannot be signed
as updates with this certificate.

## Add GitHub Actions secrets

In the repository, open **Settings → Secrets and variables → Actions → New repository secret**.
Create these four repository secrets:

- `KEYSTORE_BASE64`: one-line Base64 encoding of the JKS file
- `RELEASE_STORE_PASSWORD`: keystore password
- `RELEASE_KEY_ALIAS`: `televip-release`
- `RELEASE_KEY_PASSWORD`: password for the key entry

To put the Base64 value on the Termux clipboard (requires Termux:API and its
clipboard add-on):

```sh
base64 -w 0 "$HOME/televip-release.jks" | termux-clipboard-set
```

If the clipboard command is unavailable, run `base64 -w 0 "$HOME/televip-release.jks"`
and copy its output directly into the GitHub secret field. Do not put the Base64
text in a repository file or commit it.

## Verification

After all four secrets are saved, run the **Legacy LSPosed Signed Test Build**
workflow manually. It must fail closed if the secrets are missing. The resulting
artifact is the Release APK signed with the persistent key. Compare the signer
certificate SHA-256 across builds; it must remain identical.

## Existing installations

This new key establishes a stable signing identity for future builds only. It
cannot update an APK signed with a different certificate, including the current
public Legacy.1 build if its original private key is unavailable. Do not uninstall
the existing app until its settings/data are backed up and an installation
migration is explicitly planned.
