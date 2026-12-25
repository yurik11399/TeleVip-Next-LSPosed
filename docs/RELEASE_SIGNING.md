# Persistent Android release signing

The release APK must always use the same private keystore. Never commit the keystore,
passwords, or a decoded signing key to the repository.

## Reuse the existing Termux keystore

This project reuses the existing Android signing keystore already created for
MIUI Security Trim. Do not generate another keystore or rename the existing file.

Local Termux keystore:

- File: `$HOME/miui_trim_build/miui_security_trim.jks`
- Type: PKCS12
- Alias: `miui_security_trim`
- Key: RSA 2048
- Certificate SHA-256:
  `C9:C0:BB:23:40:6B:5C:47:67:82:38:51:CC:60:2D:2F:4B:68:06:59:4B:08:81:EC:FC:33:54:1A:FA:8A:F6:04`

Check the keystore locally before configuring GitHub:

```sh
keytool -list -v \
  -keystore "$HOME/miui_trim_build/miui_security_trim.jks" \
  -alias miui_security_trim
```

Enter the password locally when prompted. Never paste the password or upload the
JKS file into the repository, an issue, or a chat. Keep an encrypted offline
backup of the keystore and store its passwords separately.

## Add GitHub Actions secrets

In the repository, open **Settings → Secrets and variables → Actions**. Create
or update these four repository secrets:

- `KEYSTORE_BASE64`: one-line Base64 encoding of the existing PKCS12 file
- `RELEASE_STORE_PASSWORD`: the keystore password
- `RELEASE_KEY_ALIAS`: `miui_security_trim`
- `RELEASE_KEY_PASSWORD`: the password for the `miui_security_trim` key entry

To copy the Base64 value from Termux (requires Termux:API and its clipboard
add-on):

```sh
base64 -w 0 "$HOME/miui_trim_build/miui_security_trim.jks" | termux-clipboard-set
```

If the clipboard command is unavailable, run
`base64 -w 0 "$HOME/miui_trim_build/miui_security_trim.jks"` and copy its output
directly into the GitHub secret field. Do not put the Base64 text in a repository
file or commit it.

The store password and key password may be the same or different; enter the
actual values for this keystore. Do not assume they are identical.

## Verification

After all four secrets are saved, run the **Legacy LSPosed Signed Test Build**
workflow manually. It must fail closed if the secrets are missing. The resulting
Release APK must report the certificate SHA-256 shown above when inspected with
`apksigner verify --print-certs`. Compare the signer certificate SHA-256 across
separate builds; it must remain identical.

## Existing installations

This keystore has a different certificate from the previously published
TeleVIP Legacy.1 APK. It establishes a stable signing identity for future builds,
but it cannot update an installation signed with the previous certificate.
Do not uninstall the existing app or attempt an in-place update until an
installation migration is explicitly planned.
