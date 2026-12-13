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
    if [[ $part != base ]]; then
        split='split="config.en"'
    fi
    cat > "$output/AndroidManifest.xml" <<EOF
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.valhalla.wandafixture" android:versionCode="1" android:versionName="1" $split>
    <uses-sdk android:minSdkVersion="31" android:targetSdkVersion="37"/>
    <application android:hasCode="false" android:label="Wanda fixture"/>
</manifest>
EOF
    "$build_tools/aapt2" link -I "$platform" --manifest "$output/AndroidManifest.xml" -o "$output/$part.apk"
    "$build_tools/apksigner" sign --ks "$key" --ks-pass pass:fixture "$output/$part.apk"
done
rm "$key" "$output/AndroidManifest.xml"
echo "$output"
