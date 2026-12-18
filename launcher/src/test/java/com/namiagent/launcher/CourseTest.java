package com.namiagent.launcher;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CourseTest {
    @Test
    void catalogMatchesIndependentCourseModulesAndReadingGuides() throws Exception {
        var root = Path.of("..");
        String parent = Files.readString(root.resolve("pom.xml"));
        String readme = Files.readString(root.resolve("README.md"));
        assertThat(Course.ALL).hasSize(11);
        assertThat(Course.ALL).extracting(Course::module).doesNotHaveDuplicates();
        assertThat(Course.ALL).extracting(Course::name).doesNotHaveDuplicates();
        for (int number = 1; number <= 11; number++) {
            Course course = Course.of(number);
            assertThat(course.number()).isEqualTo(number);
            String path = "lessons—java/" + course.module();
            assertThat(parent).containsOnlyOnce("<module>" + path + "</module>");
            assertThat(readme).contains("%02d · %s](%s/README.md)".formatted(number, course.name(), path));
            var dir = root.resolve(path);
            assertThat(Files.readString(dir.resolve("pom.xml")))
                    .contains("<exec.mainClass>" + course.mainClass() + "</exec.mainClass>",
                            "<artifactId>" + course.module() + "</artifactId>", "<artifactId>common</artifactId>")
                    .containsOnlyOnce("<dependency>");
            assertThat(dir.resolve("src/main/java/" + course.mainClass().replace('.', '/') + ".java")).exists();
        }
        assertThatIllegalArgumentException().isThrownBy(() -> Course.of(0));
        assertThatIllegalArgumentException().isThrownBy(() -> Course.of(12));
    }
}
