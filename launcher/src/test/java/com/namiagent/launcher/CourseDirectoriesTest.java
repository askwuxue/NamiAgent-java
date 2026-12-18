package com.namiagent.launcher;

import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CourseDirectoriesTest {
    @TempDir Path temp;

    @Test
    void separateWorkAndStateWithoutChangingStandaloneFiles() throws Exception {
        Path old = Files.createDirectories(temp.resolve("sessions")).resolve("default.json");
        Files.writeString(old, "old");
        Path root = Path.of("").toAbsolutePath().relativize(temp);
        try (var dirs = new CourseDirectories(root, root)) {
            for (int i : new int[]{4, 5}) {
                var paths = dirs.prepare(Course.of(i));
                assertThat(paths.work()).isEqualTo(temp.toRealPath().resolve("launcher/work/lesson-0" + i));
                assertThat(paths.state()).isEqualTo(temp.toRealPath().resolve("launcher/state/lesson-0" + i));
                Files.writeString(paths.work().resolve("same"), "work" + i);
                Files.writeString(Files.createDirectories(paths.state().resolve("sessions")).resolve("default.json"), "chat" + i);
            }
            var paths = dirs.prepare(Course.of(4));
            assertThat(paths.work().resolve("same")).hasContent("work4");
            assertThat(paths.state().resolve("sessions/default.json")).hasContent("chat4");
            assertThat(old).hasContent("old");
        }
    }

    @Test
    void lockAppliesToBothRootsAndIsReleasedAfterFailure() throws Exception {
        Path a = temp.resolve("work"), b = temp.resolve("state");
        Path alias = Files.createSymbolicLink(temp.resolve("alias"), a);
        try (var dirs = new CourseDirectories(a, b)) {
            assertThatThrownBy(() -> new CourseDirectories(alias, temp)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> new CourseDirectories(temp, b)).isInstanceOf(IOException.class);
            assertThat(dirs.prepare(Course.of(1)).work()).startsWith(a.toRealPath());
        }
        try (var retry = new CourseDirectories(temp, b)) {
            assertThat(retry.prepare(Course.of(1)).state()).startsWith(b.toRealPath());
        }
    }

    @Test
    void rejectLinksInsideAutomaticInputsBeforeOpeningTheCourse() throws Exception {
        try (var dirs = new CourseDirectories(temp, temp)) {
            var course = Course.of(8);
            var paths = dirs.prepare(course);
            var original = Files.writeString(temp.resolve("original"), "old");
            for (Path link : java.util.List.of(paths.state().resolve("sessions"),
                    paths.state().resolve("sessions/default.json"), paths.state().resolve("mcp.json"),
                    paths.work().resolve("AGENTS.md"), paths.work().resolve("skills/demo/SKILL.md"))) {
                Files.createDirectories(link.getParent());
                Files.createSymbolicLink(link, original);
                assertThatThrownBy(() -> dirs.prepare(course)).isInstanceOf(IOException.class);
                Files.delete(link);
            }
            assertThat(original).hasContent("old");
        }
    }

    @Test
    void refuseLinkedChildrenAndNestedStorage() throws Exception {
        try (var dirs = new CourseDirectories(temp, temp)) {
            Files.createSymbolicLink(dirs.workspace(Course.of(1)), temp);
            assertThatThrownBy(() -> dirs.prepare(Course.of(1))).isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> new CourseDirectories(temp, temp.resolve("launcher/work"))).isInstanceOf(IOException.class);
        Path other = Files.createDirectory(temp.resolve("other"));
        Files.createSymbolicLink(other.resolve("launcher"), temp);
        assertThatThrownBy(() -> new CourseDirectories(other, temp)).isInstanceOf(IOException.class);
    }
}
