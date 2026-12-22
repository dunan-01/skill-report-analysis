#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC="$ROOT/src/main/java"
TARGET="$ROOT/target"
JAR="$TARGET/credit-analysis.jar"
LIB="$ROOT/lib"

CP=$(echo "$LIB"/*.jar | tr ' ' ':')

# Keep javac output isolated from IDE auto-compilation into target/classes.
mkdir -p "$TARGET"
# 清理上次被中断构建残留的临时编译目录（正常退出由 trap 删除，异常中断不会执行）。
find "$TARGET" -maxdepth 1 -type d -name '.javac-classes.*' -exec rm -rf {} +
CLASSES=$(mktemp -d "$TARGET/.javac-classes.XXXXXX")
BUILD_JAR="$CLASSES.jar"
trap 'rm -rf "$CLASSES"; rm -f "$BUILD_JAR"' EXIT

echo "=== 编译源文件 ==="
SOURCES=$(find "$SRC" -name "*.java" | sort | tr '\n' ' ')
javac --release 17 \
  -cp "$CP" \
  -d "$CLASSES" \
  -encoding UTF-8 \
  $SOURCES

echo "=== 复制资源文件 ==="
bash "$ROOT/copy-resources.sh" "$CLASSES"

echo "=== 打包 Jar ==="
jar cf "$BUILD_JAR" -C "$CLASSES" .
mv -f "$BUILD_JAR" "$JAR"

echo "=== 构建完成 ==="
echo "Jar: $JAR"
echo ""
echo "运行方式:"
echo "  ./run.sh                  # 启动服务器"
echo "  ./run.sh --cli ...        # CLI 模式"
echo "  ./run.sh --validate ...   # 校验模式"
