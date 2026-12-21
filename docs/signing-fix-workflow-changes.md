# Signing fix: workflow changes to apply manually

The Muse GitHub App does not have the `workflows` permission, so it cannot edit
`.github/workflows/*.yml` directly (GitHub returns 403). Apply the two patches below
manually (GitHub web editor or local git), then delete this file before merging.
**Do not merge this PR before applying them** — CI/release still decode the deleted
`debug.keystore.base64` until the workflows are updated.

## .github/workflows/release-apk.yml
```diff
--- a/.github/workflows/release-apk.yml
+++ b/.github/workflows/release-apk.yml
@@ -25,7 +25,7 @@
         type: boolean
         default: false
       use_debug_signing:
-        description: "QA only: sign this release build with the repository debug keystore so it installs over debug builds in place"
+        description: "QA only: sign this release build with a CI-generated debug keystore (never published as a release)"
         type: boolean
         default: false
 
@@ -73,8 +73,14 @@
       - name: Prepare Gradle wrapper & debug keystore
         run: |
           chmod +x gradlew
-          if [ ! -f debug.keystore ] && [ -f debug.keystore.base64 ]; then
-            base64 -d debug.keystore.base64 > debug.keystore
+          # Debug signing uses a throwaway keystore generated here in CI.
+          # Signing material must never be committed to the repository.
+          if [ ! -f debug.keystore ]; then
+            keytool -genkeypair -v \
+              -keystore debug.keystore \
+              -storepass android -keypass android \
+              -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
+              -dname "CN=Android Debug,O=Android,C=US"
           fi
 
       - name: Run unit tests (optional)
@@ -91,13 +97,16 @@
         run: |
           KEYSTORE_FILE="${{ runner.temp }}/release-keystore.jks"
           rm -f "$KEYSTORE_FILE"
-          if [ "$USE_DEBUG_SIGNING" = "true" ] && [ -f "$GITHUB_WORKSPACE/debug.keystore" ]; then
+          if [ "$USE_DEBUG_SIGNING" = "true" ]; then
+            # Explicit manual QA opt-in only (workflow_dispatch input).
+            # Uses the CI-generated debug keystore from the prepare step;
+            # such builds must never be published as a release.
+            echo "::warning::QA debug signing requested: this build is signed with a throwaway CI debug keystore and must not be distributed as a release."
             echo "KEYSTORE_PATH=$GITHUB_WORKSPACE/debug.keystore" >> "$GITHUB_ENV"
             echo "STORE_PASSWORD=android" >> "$GITHUB_ENV"
             echo "KEY_PASSWORD=android" >> "$GITHUB_ENV"
             echo "KEY_ALIAS=androiddebugkey" >> "$GITHUB_ENV"
-            echo "mode=project-debug" >> "$GITHUB_OUTPUT"
-            echo "Using repository debug keystore for QA release build (installs over debug builds in place)."
+            echo "mode=qa-debug" >> "$GITHUB_OUTPUT"
           elif [ -n "$KEYSTORE_BASE64" ] && [ -n "$SECRET_STORE_PASSWORD" ] && [ -n "$SECRET_KEY_PASSWORD" ]; then
             printf '%s' "$KEYSTORE_BASE64" | tr -d '\n\r ' | base64 -d > "$KEYSTORE_FILE"
             chmod 600 "$KEYSTORE_FILE"
@@ -111,36 +120,8 @@
             echo "mode=production" >> "$GITHUB_OUTPUT"
             echo "Using repository release signing keystore (alias: upload)."
           else
-            if [ -f "$GITHUB_WORKSPACE/debug.keystore" ]; then
-              echo "KEYSTORE_PATH=$GITHUB_WORKSPACE/debug.keystore" >> "$GITHUB_ENV"
-              echo "STORE_PASSWORD=android" >> "$GITHUB_ENV"
-              echo "KEY_PASSWORD=android" >> "$GITHUB_ENV"
-              echo "KEY_ALIAS=androiddebugkey" >> "$GITHUB_ENV"
-              echo "mode=project-debug" >> "$GITHUB_OUTPUT"
-              echo "::notice::No release signing secrets configured; signing with the repository's debug.keystore (alias androiddebugkey) so CI builds update existing debug installs in place."
-            else
-              if [ -n "$KEYSTORE_BASE64" ] || [ -n "$SECRET_STORE_PASSWORD" ] || [ -n "$SECRET_KEY_PASSWORD" ]; then
-                echo "::warning::Only part of (KEYSTORE_BASE64, STORE_PASSWORD, KEY_PASSWORD) is configured. Falling back to an ephemeral CI keystore until all three secrets are set."
-              fi
-              EPHEMERAL_PASS="$(openssl rand -hex 24)"
-              echo "::add-mask::$EPHEMERAL_PASS"
-              keytool -genkeypair -v \
-                -keystore "$KEYSTORE_FILE" \
-                -storetype PKCS12 \
-                -keyalg RSA \
-                -keysize 2048 \
-                -validity 3650 \
-                -alias upload \
-                -storepass "$EPHEMERAL_PASS" \
-                -keypass "$EPHEMERAL_PASS" \
-                -dname "CN=Infinity Code, OU=Mobile, O=Infinity codes free, L=Local, ST=Local, C=US"
-              chmod 600 "$KEYSTORE_FILE"
-              echo "KEYSTORE_PATH=$KEYSTORE_FILE" >> "$GITHUB_ENV"
-              echo "STORE_PASSWORD=$EPHEMERAL_PASS" >> "$GITHUB_ENV"
-              echo "KEY_PASSWORD=$EPHEMERAL_PASS" >> "$GITHUB_ENV"
-              echo "mode=ci-signed" >> "$GITHUB_OUTPUT"
-              echo "::notice::Signed with an ephemeral CI release keystore. Configure KEYSTORE_BASE64, STORE_PASSWORD, and KEY_PASSWORD repository secrets for persistent key continuity."
-            fi
+            echo "::error::Release signing secrets are missing or incomplete. Configure ALL of KEYSTORE_BASE64, STORE_PASSWORD and KEY_PASSWORD in Repository Settings -> Secrets and variables -> Actions. Refusing to sign a release build with a debug or ephemeral keystore."
+            exit 1
           fi
 
       - name: Assemble Signed ABI APKs
@@ -348,10 +329,9 @@
         run: |
           if [ "$SIGNING_MODE" = "production" ]; then
             SIGN_NOTE='Signed with repository release keystore (`KEYSTORE_BASE64`, alias `upload`).'
-          elif [ "$SIGNING_MODE" = "project-debug" ]; then
-            SIGN_NOTE='Signed with the repository debug keystore (`debug.keystore`, alias `androiddebugkey`) so it updates existing debug installs in place.'
+          elif [ "$SIGNING_MODE" = "qa-debug" ]; then
+            SIGN_NOTE='QA build signed with a throwaway CI debug keystore. Not for distribution.'
           else
-            SIGN_NOTE='Signed with ephemeral CI release keystore (configure `KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` repository secrets for persistent key updates).'
           fi
 
           NOTES_FILE="${{ runner.temp }}/release-notes.md"
```

## .github/workflows/ci.yml
```diff
--- a/.github/workflows/ci.yml
+++ b/.github/workflows/ci.yml
@@ -55,16 +55,14 @@
         run: |
           chmod +x gradlew
           # The debug build signs with ${rootDir}/debug.keystore, which is not committed.
+          # Signing material must never be committed; generate a throwaway
+          # debug keystore here in CI.
           if [ ! -f debug.keystore ]; then
-            if [ -f debug.keystore.base64 ]; then
-              base64 -d debug.keystore.base64 > debug.keystore
-            else
-              keytool -genkeypair -v \
-                -keystore debug.keystore \
-                -storepass android -keypass android \
-                -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
-                -dname "CN=Android Debug,O=Android,C=US"
-            fi
+            keytool -genkeypair -v \
+              -keystore debug.keystore \
+              -storepass android -keypass android \
+              -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
+              -dname "CN=Android Debug,O=Android,C=US"
           fi
 
       - name: Assemble debug APK
```
