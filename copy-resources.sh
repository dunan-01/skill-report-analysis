#!/usr/bin/env bash
set -euo pipefail

# 构建和测试共用同一资源打包规则，技能只维护根目录这一份。
ROOT="$(cd "$(dirname "$0")" && pwd)"
if [ "$#" -ne 1 ] || [ -z "$1" ]; then
  echo "用法：bash copy-resources.sh <构建输出目录>" >&2
  exit 1
fi
DEST="$1"
if [ -d "$ROOT/src/main/resources/skills" ]; then
  echo "错误：请只在根目录维护技能，不要恢复 src/main/resources/skills 副本。" >&2
  exit 1
fi
mkdir -p "$DEST"
for item in "$ROOT/src/main/resources"/*; do
  [ -e "$item" ] || continue
  if [ "$(basename "$item")" != "com" ]; then
    cp -R "$item" "$DEST/"
  fi
done

# 接口配置也只维护config中的一份；打包后从classpath读取，部署不依赖源码目录。
cp "$ROOT/config/data-provider.internal.json" "$DEST/data-provider.internal.json"

count=0
for skill_file in "$ROOT"/*/SKILL.md; do
  [ -f "$skill_file" ] || continue
  skill_dir="$(dirname "$skill_file")"
  skill_name="$(basename "$skill_dir")"
  target="$DEST/skills/$skill_name"
  mkdir -p "$target"
  cp "$skill_file" "$target/SKILL.md"
  for section in assets references; do
    [ -d "$skill_dir/$section" ] || continue
    while IFS= read -r -d '' file; do
      relative="${file#"$skill_dir/"}"
      mkdir -p "$target/$(dirname "$relative")"
      cp "$file" "$target/$relative"
    done < <(find "$skill_dir/$section" -type f -name '*.md' -print0)
  done
  count=$((count + 1))
done
if [ "$count" -eq 0 ]; then
  echo "错误：根目录未找到技能 SKILL.md，无法打包。" >&2
  exit 1
fi
