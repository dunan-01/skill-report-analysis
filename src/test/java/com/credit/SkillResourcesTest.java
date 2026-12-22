package com.credit;
import com.credit.support.Support;
import com.credit.agent.Skills;

import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;

/** 确保构建产物与唯一维护来源一致，不将旧脚本或溯源资料打包为运行技能。 */
public final class SkillResourcesTest {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        check(!Files.exists(Path.of("src/main/resources/skills")), "no duplicate skill source directory");
        check(!Files.exists(Path.of("src/main/resources/web")), "no duplicate web resource copy");
        Set<String> expected = new TreeSet<>();
        for (var node : NODES) {
            Path root = Path.of("skills").resolve(node.skill());
            check(Files.isRegularFile(root.resolve("SKILL.md")), "canonical skill exists: " + node.skill());
            var files = new ArrayList<Path>();
            files.add(root.resolve("SKILL.md"));
            for (String section : List.of("assets", "references")) {
                Path dir = root.resolve(section);
                if (Files.isDirectory(dir)) try (var paths = Files.walk(dir)) {
                    files.addAll(paths.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".md")).toList());
                }
            }
            for (Path source : files) {
                String name = source.toString().replace('\\', '/');
                expected.add(name);
                check(resource(name).equals(Files.readString(source)), "packaged content matches canonical source: " + source);
            }
            check(!Skills.checklist(node).isEmpty(), "skill steps parse from classpath: " + node.key());
        }
        check(new TreeSet<>(resourceFiles("skills")).equals(expected), "only canonical skill instructions, templates and references packaged");
        check(NODES.stream().mapToInt(n -> Skills.checklist(n).size()).sum() == 70, "business step count unchanged");
        System.out.println("PASS " + checks + " single-source skill packaging assertions");
    }
}
