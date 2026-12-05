#!/usr/bin/env bash
# 薄包装：真正的环境（classpath / JVM / MC 版本）由 build.gradle.kts 决定。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
exec ./gradlew --offline apiprobe "$@"
