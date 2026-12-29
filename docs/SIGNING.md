# Cadence alpha signing

The installed phone and watch apps must have the same package ID and signing certificate. Android also requires the installed certificate for in-place upgrades. CI produces two distinct artifacts:

| Workflow | Artifact | Use |
| --- | --- | --- |
| [Android](../.github/workflows/android.yml) | `Cadence-pair` | Temporary debug identity; disposable tests only. |
| [Sign alpha pair](../.github/workflows/sign-alpha.yml) | `Cadence-alpha` | Both APKs re-signed with the repository's persistent alpha identity. |

## Signing an update

1. Review the source commit. Wait for the **Android** build on `main` to succeed, including tests and lint. Copy the numeric **run ID** at the end of its Actions URL (not the job ID or run number).
2. In **Actions → Sign alpha pair → Run workflow**, choose `main` and enter the run ID. This is a deliberate manual step, not a pull request hook. Only successful push or manual Android builds from this repository's `main` are eligible.
3. Verify the source SHA and certificate in the signing run summary. The isolated job checks the GitHub artifact digest and both input checksums before signing. It does not check out the repository or run Gradle. Both output certificates must match the pinned SHA-256 fingerprint. Download `Cadence-alpha` within 14 days.
4. Check `SOURCE_COMMIT`, compare the public certificate fingerprints with the trusted prior installation, and verify `SHA256SUMS`. Install both with `adb -s DEVICE install -r APK`. Never downgrade a version code or uninstall to resolve a mismatch without a verified backup.

> [!CAUTION]
> This identity is only for alpha testing. The APKs are debuggable. Never use a production or Play signing key here. Protect branch and workflow write access; a person who can alter workflows may be able to access repository secrets. Do not print signing material in logs, put it in issues or commit it to Git.

## One-time setup for maintainers of a new fork

Do **not** repeat setup to sign an update. Forks do not inherit the upstream secret. Use a dedicated RSA PKCS#12 key (alias `cadence-alpha`, same password for key and store) and configure these two repository settings under **Settings → Secrets and variables → Actions**:

- Secret `CADENCE_ALPHA_SIGNING`: a single line containing the password (no colon), a colon, and the standard base64-encoded PKCS#12 bytes. Avoid shell history and logs.
- Variable `CADENCE_ALPHA_SHA256`: the lowercase SHA-256 hex digest of the **DER certificate**, without separators, not the digest of the keystore or APK.

Alternatively, the manual [Prepare alpha signing key](../.github/workflows/prepare-alpha.yml) workflow generates a new test identity on a disposable runner. Its inputs are **public only**: the repository's [Actions secret encryption public key](https://docs.github.com/en/rest/actions/secrets#get-a-repository-public-key) and a base64-encoded PEM RSA recovery certificate whose private key you control. Never paste a private key into a workflow input.

The one-day `sealed-alpha` artifact contains a public `signer.der`, a GitHub-encrypted `github.sealed` (already base64-encoded), and an S/MIME encrypted `recovery.p7m`. Verify recovery offline and inspect the public certificate first. Use the GitHub Actions REST **create or update a repository secret** endpoint with `github.sealed` as `encrypted_value` and the matching public key's `key_id` to set the secret. The sealed value is **not** suitable for pasting into the plain secret text field. Set the fingerprint variable separately. The preparation workflow itself does not modify repository settings.

Keep a protected offline backup of the recovery private key, certificate and encrypted bundle. Losing the signing key can prevent future upgrades. If the certificate changes, Google Drive OAuth registration must also be updated.
