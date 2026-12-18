# Signing and key rotation

Every TermuxPP APK declares `android:sharedUserId="dev.pschmitt.termux"`, so whoever can sign an
APK with the app's key can also join its user id (and its data) or update it. Up to the rotation
the APKs were signed with upstream Termux's public test key (`app/testkey_untrusted.jks`), which
anyone can use. They are now signed with a private key through
[APK Signature Scheme v3 key rotation](https://source.android.com/docs/security/features/apksigning/v3-1),
so installed apps update in place and keep their data.

## What is signed how

- The old signer (the public test key) signs the v1, v2 and v3.0 blocks: Android 12 and older keep
  seeing the old certificate, and an old-key install updates to a rotated one.
- The new signer (alias `termuxpp`, RSA 4096) is the next signer of the lineage
  [`signing/termuxpp.lineage`](../../signing/termuxpp.lineage) and signs the v3.1 block, used from
  Android 13 (API 33). Its certificate SHA-256 digest is
  `318e83efde162e677d06bcc747e2d430b40091d60f03e6ec6711dc08118e983e`.
- The lineage grants capabilities to the old certificate (print them with
  `apksigner lineage --in signing/termuxpp.lineage --print-certs -v`): **installed data = true**
  (an old-key install updates to a rotated one) and nothing else: permission, shared UID,
  rollback and auth are false. An app signed only with the old, public key can neither update
  TermuxPP, nor join its shared user id, nor be granted its signature permissions.
- The rotation itself needed **permission = true** for one release: the app declares its own
  permissions, and a first rotated update without it fails with
  `INSTALL_FAILED_DUPLICATE_PERMISSION`. Every phone was moved with that lineage first
  (`adb install -r`; Android 13 additionally needs shared UID = true, so the phones are on
  Android 14 or newer). The following release with the current lineage resets the stored
  capability (tested on an API 34 emulator). A phone still on an old-key build must go through a
  permission = true release first: recreate that lineage with `apksigner rotate` (old signer
  `testkey_untrusted.jks`, `--set-installed-data true --set-permission true --set-shared-uid false
  --set-rollback false --set-auth false`, new signer the release keystore).
- The only APK that carries the shared user id is the integrated TermuxPP app
  (`dev.pschmitt.termux`; API, Tasker, Boot, Styling and Widget are inside it). Every published
  APK, debug and release, every ABI, is signed the same way.

## Where the key lives

The keystore (PKCS12) is in the maintainer's password manager and in the repository's Actions
secrets `TERMUXPP_RELEASE_KEYSTORE_B64` (base64 of the keystore), `TERMUXPP_RELEASE_KEYSTORE_PASSWORD`
(store and key password) and `TERMUXPP_RELEASE_KEY_ALIAS`. The workflows that publish APKs
(`latest_release.yml`, `attach_debug_apks_to_release.yml`) run `scripts/ci-sign-apks.sh` after
Gradle and fail when a secret is missing; there is no fallback to the test key. They never run for
pull requests from forks, which get no secrets.

## Signing by hand

```sh
scripts/sign-apks.sh --keystore release.p12 --pass-file pass.txt --alias termuxpp \
  --lineage signing/termuxpp.lineage --out signed/ app-release.apk
```

The script signs with the old key and the new one as next signer, writes the APKs under the same
names into `--out`, runs `apksigner verify` and fails unless the v3.1 signer is the newest
certificate of the lineage (or the digest given with `--expect-sha256`). `just apk` and
`just apk-release` call it. The password only ever goes in a file.

## What checks certificates in the app

`UpdateController` (Settings > Updates, `tpp app update`) accepts an archive signed with the
installed certificate or with a newer key whose lineage includes it ([`ApkFacts`](../../app/src/main/java/com/termux/app/update/ApkFacts.java));
it never accepts one signed only with an older key. Android enforces the same rules when
installing.
