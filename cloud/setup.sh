#!/bin/bash
# Setup script for the Claude Code cloud environment: JDK 25 + Gradle 9.9.3.
# Runs as root on Ubuntu 24.04 before Claude starts. Environment variables are NOT set yet here.
set -uo pipefail
export DEBIAN_FRONTEND=noninteractive
GRADLE_VERSION=9.9.3
JDK_DIR=/usr/lib/jvm/java-25-openjdk-amd64

if [ ! -x "$JDK_DIR/bin/javac" ]; then
  apt-get update -qq || true
  apt-get install -y -qq --no-install-recommends openjdk-25-jdk-headless unzip \
    || { echo "ERROR: openjdk-25-jdk-headless install failed"; exit 1; }
fi

if [ ! -x "/opt/gradle-$GRADLE_VERSION/bin/gradle" ]; then
  curl -fsSL --retry 3 -o /tmp/gradle.zip "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" \
    || { echo "ERROR: Gradle $GRADLE_VERSION download failed"; exit 1; }
  unzip -q -o /tmp/gradle.zip -d /opt && rm -f /tmp/gradle.zip
fi
ln -sf "/opt/gradle-$GRADLE_VERSION/bin/gradle" /usr/local/bin/gradle
# Keep /opt/gradle pointing at the installed version, but never touch a real directory.
if [ -L /opt/gradle ] || [ ! -e /opt/gradle ]; then ln -sfn "/opt/gradle-$GRADLE_VERSION" /opt/gradle; fi

update-alternatives --set java "$JDK_DIR/bin/java" >/dev/null 2>&1 || true
update-alternatives --set javac "$JDK_DIR/bin/javac" >/dev/null 2>&1 || true

mkdir -p /root/.gradle
cat > /root/.gradle/gradle.properties <<PROPS
org.gradle.java.installations.auto-download=false
org.gradle.java.installations.paths=$JDK_DIR
org.gradle.jvmargs=-Xmx1g -Dfile.encoding=UTF-8
PROPS

"$JDK_DIR/bin/java" -version
JAVA_HOME="$JDK_DIR" gradle --version || true
exit 0
