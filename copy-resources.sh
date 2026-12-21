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

# 接口配置与工作流清单也只维护config中的一份；打包后从classpath读取，部署不依赖源码目录。
cp "$ROOT/config/data-provider.internal.json" "$DEST/data-provider.internal.json"
cp "$ROOT/config/workflow.json" "$DEST/workflow.json"

# 规则与 Schema 同样只维护 config 下的一份；打包后放到 classpath 的 rules/ 与 schemas/。
mkdir -p "$DEST/rules" "$DEST/schemas"
cp "$ROOT"/config/rules/*.json "$DEST/rules/"
cp "$ROOT"/config/schemas/*.json "$DEST/schemas/"

count=0
for skill_file in "$ROOT"/skills/*/SKILL.md; do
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
  echo "错误：skills/ 下未找到技能 SKILL.md，无法打包。" >&2
  exit 1
fi
