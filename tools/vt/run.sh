#!/usr/bin/env bash
# 终端回归测试台：编译 terminal 包 + 测试，跑规范断言和真实会话样本。
# 不依赖 gradle（本机 ~/.gradle 只读）。
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
OUT="$HERE/build"
JAVA=${JAVA:-/usr/lib/jvm/java-25-openjdk/bin/java}

jar() { find ~/.gradle/caches/modules-2 -name "$1" 2>/dev/null | head -1; }

KC=$(jar "kotlin-compiler-embeddable-*.jar")
STDLIB=$(jar "kotlin-stdlib-2.*.jar")
REFLECT=$(jar "kotlin-reflect-*.jar")
COROUT=$(jar "kotlinx-coroutines-core-jvm-*.jar")
ANN=$(jar "annotations-*.jar")

if [ -z "$KC" ] || [ -z "$STDLIB" ]; then
  echo "找不到 kotlin 编译器/标准库（~/.gradle/caches）" >&2
  exit 1
fi

mkdir -p "$OUT/classes"
echo "== 编译 =="
"$JAVA" -cp "$KC:$STDLIB:$REFLECT:$COROUT:$ANN" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -classpath "$STDLIB" -d "$OUT/classes" \
  "$ROOT"/src/main/kotlin/cn/mykodb/graft/computer/terminal/*.kt \
  "$HERE"/src/*.kt 2>&1 | grep -E "error" && exit 1 || true

echo "== 规范测试 =="
"$JAVA" -cp "$OUT/classes:$STDLIB" vt.ConformanceTestKt

echo
echo "== 会话样本 =="
"$JAVA" -cp "$OUT/classes:$STDLIB" vt.CorpusTestKt "$@" "$HERE/corpus"
