#!/bin/bash
set -e
mkdir -p "$ANDROID_HOME/cmdline-tools"
cd /tmp
curl -fsSLo tools.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
unzip -q tools.zip
mv cmdline-tools "$ANDROID_HOME/cmdline-tools/latest"
SDK="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
yes | "$SDK" --licenses > /dev/null
"$SDK" "platform-tools" "platforms;android-35" "build-tools;34.0.0"
cd "$OLDPWD"
pip install -r requirements.txt
