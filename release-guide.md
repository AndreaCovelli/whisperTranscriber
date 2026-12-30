# Release guide

## Publish a release

Once [signing is configured](#set-up-signing), choose a commit with a successful
push-triggered CI run on `main`. From that commit, push a tag using `v` followed
by a SemVer version, such as `v1.0.0` or `v1.1.0-rc.1`.

```sh
git tag v1.0.0
git push origin v1.0.0
```

The [release workflow](.github/workflows/release.yml) uses the tag without `v`
as `versionName` and the number of commits reachable from the tag as `versionCode`.
If the release times out waiting for CI, rerun it after CI passes.

## Set up signing

**For an existing release, reuse the original signing key.** Compare the SHA-256
certificate fingerprint from `keytool -list -v` with the signer certificate digest
from `apksigner verify --print-certs` on a published APK. They must match.

### Create a keystore for the first release

In PowerShell, set `JAVA_HOME` to JDK 21 and replace the example identity in `-dname`.

```powershell
$keytool = Join-Path $env:JAVA_HOME "bin\keytool.exe"
& $keytool -genkeypair `
  -keystore "$env:USERPROFILE\.android\whispertranscriber-release.jks" `
  -storetype PKCS12 -alias whispertranscriber `
  -keyalg RSA -keysize 2048 -validity 10000 `
  -dname "CN=Your Name, O=Your Org, C=IT"
```

Save the password in a password manager and back up the keystore securely
outside the repository. Losing the key prevents updates under the same signature.

### Configure GitHub secrets

In **Settings → Environments**, create or open `release`. Under **Deployment
branches and tags**, choose **Selected branches and tags** and allow only tags
matching `v*`.

Copy the Base64-encoded keystore to the clipboard. Adjust the path if you are
using an existing keystore.

```powershell
[Convert]::ToBase64String(
  [IO.File]::ReadAllBytes("$env:USERPROFILE\.android\whispertranscriber-release.jks")
) | Set-Clipboard
```

Add these four **environment secrets** to `release`, then remove any copies
from the repository secrets.

| Secret | Value |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | Base64 text from the clipboard |
| `KEYSTORE_PASSWORD` | Keystore password |
| `KEY_ALIAS` | Signing key alias (`whispertranscriber` above) |
| `KEY_PASSWORD` | Key password (same as the store password for the PKCS12 keystore above) |
