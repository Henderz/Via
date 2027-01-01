#!/usr/bin/env bash
# verify-apk.sh <apk> <application ID> <SHA-256 of the expected certificate> [allowed permission...]
set -euo pipefail
apk=$1 id=$2 expected=$3; shift 3
# certificate of a key that was public in the early history of Vox, never use it
burned=bdb193f1c78871de7f43c03a3b8268f28189291d000e7390405a1d3081c264cd
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
fail() { echo "::error::$(basename "$apk"): $1"; exit 1; }

badging=$("$tools/aapt2" dump badging "$apk")
grep -q "^package: name='$id' " <<< "$badging" || fail "wrong application ID"

manifest=$("$tools/aapt2" dump xmltree --file AndroidManifest.xml "$apk")
grep -q "E: application" <<< "$manifest" || fail "could not read the manifest"
if grep -q "^application-debuggable" <<< "$badging" || grep -E "android:(debuggable|testOnly)\(.*=true" <<< "$manifest"; then
  fail "is debuggable or only for tests"
fi

permissions=$("$tools/aapt2" dump permissions "$apk" | grep -i "permission: name=" | sed -E "s/.*name='([^']*)'.*/\1/" | sort -u || true)
allowed=$(printf '%s\n' "$@" | sort -u)
[ "$permissions" = "$allowed" ] || fail "has other permissions than expected: '$permissions'"

actual=$("$tools/apksigner" verify --print-certs "$apk" | sed -n 's/.*certificate SHA-256 digest: //p' | sort -u)
[ "$actual" != "$burned" ] || fail "is signed with the burned key"
[ "$actual" = "$expected" ] || fail "is not signed with the key in the secrets"
echo "$(basename "$apk"): $id, not debuggable, permissions: ${permissions:-none}, certificate: $actual"
