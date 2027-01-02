#!/usr/bin/env bash
# Runs Via Link and the test client on a running Android 12 emulator, against a made-up server with its own CA.
# Needs the debug APKs and their test APKs, see .github/workflows/test.yml. Installs a CA, so only use a throwaway emulator.
set -euo pipefail
cd "$(dirname "$0")/.."

work=$(mktemp -d)
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
via=app/build/outputs/apk/debug/app-debug.apk
via_test=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
client=testclient/build/outputs/apk/debug/testclient-debug.apk
client_test=testclient/build/outputs/apk/androidTest/debug/testclient-debug-androidTest.apk
# the emulator's fixed address for the computer it runs on
right=https://10.0.2.2:8443
wrong_name=https://10.0.2.2:8444
named=https://llm.invalid:8445

[[ $(adb shell getprop ro.kernel.qemu) == 1 || $(adb shell getprop ro.boot.qemu) == 1 ]] || { echo "This is not an emulator"; exit 1; }

server=
cleanup() { [ -z "$server" ] || kill "$server" 2> /dev/null || true; rm -rf "$work"; }
trap cleanup EXIT

run() { # app, class or class#method, arguments
  local app=$1 test=$2 output; shift 2
  echo "== $test $*"
  output=$(adb shell am instrument -w "$@" -e class "$app.$test" "$app.test/androidx.test.runner.AndroidJUnitRunner" < /dev/null)
  # am exits with 0 even if tests fail
  grep -qE '^OK \([1-9]' <<< "$output" || { echo "$output"; echo "FAILED: $test"; exit 1; }
}
wait_for() { # line in the events of the server
  for _ in $(seq 100); do grep -qxF "$1" "$work/events.log" && return; sleep 0.1; done
  echo "FAILED: the server never noticed: $1"; cat "$work/events.log"; exit 1
}

# certificates, made for this run only
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=Throwaway Test CA" -keyout "$work/ca.key" -out "$work/ca.pem" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign" 2> /dev/null
certificate() { # name, subjectAltName
  openssl req -newkey rsa:2048 -nodes -subj "/CN=$1" -keyout "$work/$1.key" -out "$work/$1.csr" 2> /dev/null
  openssl x509 -req -in "$work/$1.csr" -CA "$work/ca.pem" -CAkey "$work/ca.key" -CAcreateserial -days 1 -out "$work/$1.pem" \
    -extfile <(printf 'subjectAltName=%s\nextendedKeyUsage=serverAuth\n' "$2") 2> /dev/null
}
certificate right IP:10.0.2.2
certificate wrong DNS:other.example.com
# the top-level domain "invalid" never exists, so this name only works with a DNS override
certificate named DNS:llm.invalid

touch "$work/events.log"
python3 emulator-tests/fake_llama.py "$work" &
server=$!
wait_for ready

for app in com.via.link com.via.link.testclient; do
  adb uninstall "$app" > /dev/null 2>&1 || true
  adb uninstall "$app.test" > /dev/null 2>&1 || true
done
for apk in "$via" "$via_test" "$client" "$client_test"; do adb install -t "$apk" > /dev/null; done
adb logcat -c

run com.via.link ServerTest#connection -e address "$right" -e expected CERTIFICATE-CERTIFICATE-NOT_TRUSTED

adb root > /dev/null
adb wait-for-device
hash=$(openssl x509 -subject_hash_old -noout -in "$work/ca.pem")
store=/data/misc/user/0/cacerts-added
adb push "$work/ca.pem" "/data/local/tmp/$hash.0" > /dev/null
adb shell "mkdir -p $store && cp /data/local/tmp/$hash.0 $store/$hash.0 && chown -R system:system $store && chmod 755 $store && chmod 644 $store/$hash.0 && restorecon -R $store"

run com.via.link ServerTest#connection -e address "$right" -e expected passed
run com.via.link ServerTest#connection -e address "$right/v1/" -e expected passed
run com.via.link ServerTest#connection -e address "$wrong_name" -e expected CERTIFICATE-CERTIFICATE-WRONG_NAME
run com.via.link ServerTest#connection -e address "https://10.0.2.2:8449" -e expected ADDRESS-UNREACHABLE-null
run com.via.link ServerTest#connection -e address "https://missing.invalid" -e expected ADDRESS-DNS-null

run com.via.link ServerTest#connection -e address "$named" -e expected ADDRESS-DNS-null
run com.via.link ServerTest#connection -e address "$named" -e override llm.invalid=10.0.2.2 -e expected passed
run com.via.link ServerTest#connection -e address "$named" -e override "'*.invalid=10.0.2.2'" -e expected passed
# the certificate must still fit the name, not only the IP address
run com.via.link ServerTest#connection -e address "https://other.invalid:8445" -e override other.invalid=10.0.2.2 \
  -e expected CERTIFICATE-CERTIFICATE-WRONG_NAME

# from here on, the service itself uses an override
run com.via.link ServerTest#configure -e address "$named" -e override llm.invalid=10.0.2.2
run com.via.link.testclient SameKeyTest
wait_for "started hang cancel"
wait_for "closed hang cancel"

echo "== client dies during a call"
adb shell am instrument -w -e class com.via.link.testclient.DyingClientTest \
  com.via.link.testclient.test/androidx.test.runner.AndroidJUnitRunner < /dev/null > /dev/null 2>&1 &
wait_for "started hang death"
adb shell am force-stop com.via.link.testclient
wait_for "closed hang death"

# Via Link is stopped during a call
run com.via.link.testclient DyingViaLinkTest &
test=$!
wait_for "started hang via link stops"
adb shell am force-stop com.via.link
wait "$test"
wait_for "closed hang via link stops"

run com.via.link ServerTest#usage

echo "== both apps open"
adb logcat -b crash -c
adb shell am start -W -n com.via.link/.SettingsActivity | grep -q "Status: ok"
adb shell am start -W -n com.via.link/.DnsOverridesActivity | grep -q "Status: ok" # works because of adb root
adb shell am start -W -n com.via.link.testclient/.MainActivity | grep -q "Status: ok"
sleep 2
if adb logcat -b crash -d | grep -F com.via.link; then echo "FAILED: an app crashed"; exit 1; fi

echo "== nothing was logged"
if adb logcat -d | grep -F ZEBRA-TEXT; then echo "FAILED: a request or reply is in the log"; exit 1; fi

# the same test client, signed with another key
keytool -genkeypair -keystore "$work/other.jks" -storepass throwaway -keypass throwaway -alias other -dname CN=Other \
  -keyalg RSA -validity 2 2> /dev/null
adb uninstall com.via.link.testclient > /dev/null
adb uninstall com.via.link.testclient.test > /dev/null
for apk in "$client" "$client_test"; do
  "$tools/apksigner" sign --ks "$work/other.jks" --ks-pass pass:throwaway --out "$work/$(basename "$apk")" "$apk"
  adb install -t "$work/$(basename "$apk")" > /dev/null
done
run com.via.link.testclient DifferentKeyTest

if grep -E 'different key|unexpected' "$work/events.log"; then echo "FAILED: the server got a request it should not get"; exit 1; fi
echo "All emulator tests passed"
