#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

if [[ $# != 2 ]]; then
    echo "Usage: $0 /path/to/sdk/build-tools/version /path/to/platform/android.jar" >&2
    exit 2
fi
build_tools=$1
platform=$2
output=$(mktemp -d)
key="$output/fixture.p12"
keytool -genkeypair -alias fixture -keystore "$key" -storetype PKCS12 \
    -storepass fixture -keypass fixture -keyalg RSA -keysize 2048 -validity 2 -dname CN=WandaFixture

for part in base config.en; do
    split=''
    manifest_content='<uses-permission android:name="android.permission.CAMERA"/>
        <application android:hasCode="false" android:debuggable="true" android:label="Wanda fixture">
            <activity android:name="android.app.Activity" android:exported="true"/>
        </application>'
    if [[ $part != base ]]; then
        split='split="config.en"'
        manifest_content='<application android:hasCode="false"/>'
    fi
    cat > "$output/AndroidManifest.xml" <<EOF
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.valhalla.wandafixture" android:versionCode="1" android:versionName="1" $split>
    <uses-sdk android:minSdkVersion="31" android:targetSdkVersion="37"/>
    $manifest_content
</manifest>
EOF
    "$build_tools/aapt2" link -I "$platform" --manifest "$output/AndroidManifest.xml" -o "$output/$part.apk"
    "$build_tools/apksigner" sign --ks "$key" --ks-pass pass:fixture "$output/$part.apk"
done
cat > "$output/AndroidManifest.xml" <<'EOF'
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.valhalla.wandafixture.testonly" android:versionCode="1" android:versionName="1">
    <uses-sdk android:minSdkVersion="31" android:targetSdkVersion="37"/>
    <application android:testOnly="true" android:hasCode="false" android:label="Test-only fixture"/>
</manifest>
EOF
"$build_tools/aapt2" link -I "$platform" --manifest "$output/AndroidManifest.xml" -o "$output/test.apk"
"$build_tools/apksigner" sign --ks "$key" --ks-pass pass:fixture "$output/test.apk"
keytool -genkeypair -alias other -keystore "$output/other.p12" -storetype PKCS12 \
    -storepass fixture -keypass fixture -keyalg RSA -keysize 2048 -validity 2 -dname CN=OtherFixture
"$build_tools/apksigner" sign --ks "$output/other.p12" --ks-pass pass:fixture \
    --out "$output/other-signer.apk" "$output/config.en.apk"
rm "$key" "$output/other.p12" "$output/AndroidManifest.xml"
echo "$output"
