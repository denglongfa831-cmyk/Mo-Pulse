#!/usr/bin/env bash
# Sign only the minified release build with the fixed MoPulse certificate.
set -euo pipefail
umask 077
store=${1:?Pass the path to MoPulse-Release.p12}
password=${2:?Pass the path to the password file}
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/37.0.0"
expected=62b7df24237b3e451aaafb3665c474a4abbf969ff9124e6bded14bcb2cb8bc94
source_apk=app/build/outputs/apk/release/app-release-unsigned.apk
test -s app/build/outputs/mapping/release/mapping.txt
cert=$(keytool -exportcert -keystore "$store" -alias mopulse -storepass:file "$password" | sha256sum)
[[ ${cert%% *} == "$expected" ]] || { echo "Unexpected signing certificate" >&2; exit 1; }
info=$("$tools/aapt" dump badging "$source_apk")
grep -q "^package: name='com.moqiu.monex.pulse' " <<<"$info"
grep -qx "native-code: 'arm64-v8a'" <<<"$info"
version=$(sed -n "s/^package: .*versionName='\\([0-9A-Za-z.]*\\)'.*/\\1/p" <<<"$info")
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(Beta[1-9][0-9]*([.][0-9]+)?)?$ ]]
if [[ $version == 2.1.9Beta3 ]]; then
  grep -q "versionCode='222'" <<<"$info"
elif [[ $version == 2.1.9Beta2.1 ]]; then
  grep -q "versionCode='221'" <<<"$info"
elif [[ $version == 2.1.9Beta2 ]]; then
  grep -q "versionCode='220'" <<<"$info"
fi
mkdir -p app/build/signed
tmp=$(mktemp -d app/build/signed/tmp.XXXXXXXX)
trap 'rm -rf "$tmp"' EXIT
"$tools/apksigner" sign --ks "$store" --ks-key-alias mopulse --ks-pass "file:$password" \
  --v4-signing-enabled false --out "$tmp/signed.apk" "$source_apk"
signers=$("$tools/apksigner" verify --verbose --print-certs "$tmp/signed.apk")
grep -Fq "certificate SHA-256 digest: $expected" <<<"$signers"
"$tools/zipalign" -c -P 16 4 "$tmp/signed.apk"
mv "$tmp/signed.apk" "app/build/signed/MoPulse-$version.apk"
echo "MoPulse $version arm64-v8a ($expected)"
