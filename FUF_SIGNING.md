# FUF signing key — keep this private

Android accepts an in-place update only when it is signed by the same signing key as the installed app.

The FUF personal build artifact contains:
- FUF-signing.jks — the private Android signing keystore
- FUF-signing.txt — alias and password

Keep both files in private storage. Never commit them to Git or share them publicly.

## Make future GitHub Actions builds use the same key

After downloading and safely extracting the encrypted personal delivery artifact:

1. Open a terminal in the folder containing FUF-signing.jks.
2. Base64-encode the keystore:
   - macOS/Linux: base64 -w0 FUF-signing.jks
   - Windows PowerShell: [Convert]::ToBase64String([IO.File]::ReadAllBytes("FUF-signing.jks"))
3. In the GitHub repository, open Settings → Secrets and variables → Actions.
4. Create repository secret FUF_SIGN_KEYSTORE with the complete Base64 value.
5. Create repository secret FUF_SIGN_PASSWORD with the password from FUF-signing.txt.
6. Do not add the alias as a separate secret; the workflow uses alias fuf.

Once these two secrets exist, the workflow imports the same key for every new build. If the secrets are absent, the workflow creates a new temporary FUF key; that build will not update an installation signed with a previous key.

## Lost key

If the keystore or password is lost, Android will not accept a normally signed update over the existing FUF installation. Preserve more than one private backup.
