# Submitting Kwuo to F-Droid

This directory contains a starter metadata recipe (`dev.kwuo.app.yml`) for **F-Droid**.

## Before submitting (human-owned items)
1. **Confirm license** in `LICENSE` and update `License:` in `dev.kwuo.app.yml` (F-Droid requires an OSI-approved license).
2. **Confirm application ID** (`dev.kwuo.app`) and **version** (`versionName` / `versionCode`).
3. **Add signing secrets** in GitHub → Settings → Secrets and variables → Actions:
   - `KWUO_KEYSTORE_BASE64`
   - `KWUO_KEYSTORE_PASS`
   - `KWUO_KEY_ALIAS`
   - `KWUO_KEY_PASS`
4. **Push a release tag** (e.g. `git tag v0.1.0 && git push origin v0.1.0`).
   - `.github/workflows/release-apk.yml` runs tests, lint, builds the release APK, verifies `libtermux.so` 16 KB alignment, runs `apksigner verify --print-certs`, generates `SHA256SUMS.txt`, and publishes a GitHub Release with both files attached.

## Submit to F-Droid
1. Open an **RFP (Request for Packaging)** issue at https://gitlab.com/fdroid/rfp/-/issues (or fork `https://gitlab.com/fdroid/fdroiddata`, copy `dev.kwuo.app.yml` to `metadata/dev.kwuo.app.yml`, update the `# TODO` fields, and open a Merge Request).
2. Run `fdroid lint` and `fdroid build --verbose dev.kwuo.app` to verify the recipe builds cleanly from source.
3. Note that F-Droid builds APKs from source and signs them with F-Droid's keys (or verifies reproducible builds if configured later).
