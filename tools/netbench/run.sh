#!/usr/bin/env bash
# FE 分发基准：编译纯逻辑 + 基准，跑一遍。
set -euo pipefail
cd "$(dirname "$0")/../.."

J=${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk}/bin
KC=$(ls ~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-compiler-embeddable/2.4.0/*/kotlin-compiler-embeddable-2.4.0.jar | head -1)
KOTLIN=$(ls ~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.4.0/*/kotlin-stdlib-2.4.0.jar | head -1)
REFLECT=$(ls ~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-reflect/*/*/kotlin-reflect-*.jar 2>/dev/null | head -1)
COROUT=$(find ~/.gradle/caches -name "kotlinx-coroutines-core-jvm-*.jar" 2>/dev/null | head -1)
ANN=$(ls ~/.gradle/caches/modules-2/files-2.1/org.jetbrains/annotations/*/*/annotations-*.jar 2>/dev/null | head -1)

OUT=tools/netbench/build
rm -rf "$OUT" && mkdir -p "$OUT"

$J/java -cp "$KC:$KOTLIN:$REFLECT:$COROUT:$ANN" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -classpath "$KOTLIN" -d "$OUT" \
  src/main/kotlin/cn/mykodb/graft/computer/cable/EnergyDistributor.kt \
  tools/netbench/src/Bench.kt

$J/java -Xmx2g -cp "$OUT:$KOTLIN" BenchKt
