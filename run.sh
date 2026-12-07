#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
JAR="$ROOT/target/credit-analysis.jar"
LIB="$ROOT/lib"
ENV="${ENV_FILE:-"$ROOT/.env"}"

if [ ! -f "$JAR" ]; then
  echo "错误：未找到 $JAR，请先运行 build.sh" >&2
  exit 1
fi

CP="$JAR:$(echo "$LIB"/*.jar | tr ' ' ':')"

exec java \
  --add-opens java.base/java.lang=ALL-UNNAMED \
  --add-opens java.base/java.util=ALL-UNNAMED \
  -Dfile.encoding=UTF-8 \
  -cp "$CP" \
  com.credit.Main \
  --env-file "$ENV" \
  "$@"
