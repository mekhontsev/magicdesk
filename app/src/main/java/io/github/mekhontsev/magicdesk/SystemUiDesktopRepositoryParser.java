package io.github.mekhontsev.magicdesk;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Parses the task IDs retained by WMShell's desktop repository. */
final class SystemUiDesktopRepositoryParser {
    private static final String REPOSITORIES = "DesktopUserRepositories:";
    private static final String REPOSITORY = "DesktopRepository";
    private static final String CURRENT_USER = "currentUserId=";
    private static final String USER = "userId=";
    private static final String DISPLAY = "Display #";
    private static final String[] TASK_LISTS = {
            "activeTasks=",
            "visibleTasks=",
            "freeformTasksInZOrder=",
            "minimizedTasks="
    };

    private SystemUiDesktopRepositoryParser() {
    }

    static Set<Integer> parseTaskIds(
            final String output,
            final int targetDisplayId) {
        return parse(output).tasksOn(targetDisplayId);
    }

    static Map<Integer, Set<Integer>> parseTaskIdsByDisplay(
            final String output) {
        return parse(output).byDisplay();
    }

    record Repository(int userId, Map<Integer, Set<Integer>> byDisplay) {
        Set<Integer> tasksOn(int displayId) {
            return new LinkedHashSet<>(byDisplay.getOrDefault(displayId, Set.of()));
        }
    }

    static Repository parse(String output) {
        final Map<Integer, Set<Integer>> taskIdsByDisplay = new LinkedHashMap<>();
        int owner = -1;
        if (output == null || output.isEmpty()) {
            return new Repository(owner, taskIdsByDisplay);
        }

        boolean inRepositories = false;
        int repositoriesIndent = -1;
        boolean inCurrentUserRepository = false;
        Integer currentDisplayId = null;
        int displayIndent = -1;
        int currentUserId = -1;
        for (final String rawLine : output.split("\\R")) {
            final String line = rawLine.trim();
            final int indent = indentation(rawLine);
            if (REPOSITORIES.equals(line)) {
                inRepositories = true;
                repositoriesIndent = indent;
                inCurrentUserRepository = false;
                currentDisplayId = null;
                currentUserId = -1;
                continue;
            }
            if (!line.isEmpty() && indent <= repositoriesIndent) {
                inRepositories = false;
                inCurrentUserRepository = false;
                currentDisplayId = null;
            }
            if (!inRepositories || line.isEmpty()) {
                continue;
            }
            if (currentDisplayId != null && indent <= displayIndent) {
                currentDisplayId = null;
            }
            if (line.startsWith(CURRENT_USER)) {
                currentUserId = parseInteger(line.substring(CURRENT_USER.length()));
                inCurrentUserRepository = false;
                currentDisplayId = null;
                if (currentUserId >= 0 && currentUserId != owner) {
                    taskIdsByDisplay.clear();
                    owner = currentUserId;
                }
                continue;
            }
            if (REPOSITORY.equals(line)) {
                inCurrentUserRepository = false;
                currentDisplayId = null;
                continue;
            }
            if (line.startsWith(USER)) {
                final int repositoryUserId =
                        parseInteger(line.substring(USER.length()));
                inCurrentUserRepository = currentUserId >= 0
                        && repositoryUserId == currentUserId;
                currentDisplayId = null;
                continue;
            }
            if (line.startsWith(DISPLAY)) {
                final int separator = line.indexOf(':', DISPLAY.length());
                final int displayId = parseInteger(line.substring(
                        DISPLAY.length(), separator < 0 ? line.length() : separator));
                currentDisplayId = inCurrentUserRepository
                        ? Integer.valueOf(displayId) : null;
                displayIndent = indent;
                if (currentDisplayId != null) {
                    taskIdsByDisplay.computeIfAbsent(
                            currentDisplayId,
                            ignored -> new LinkedHashSet<>());
                }
                continue;
            }
            if (currentDisplayId == null) {
                continue;
            }
            for (final String prefix : TASK_LISTS) {
                if (line.startsWith(prefix)) {
                    addTaskIds(
                            line.substring(prefix.length()),
                            taskIdsByDisplay.get(currentDisplayId));
                    break;
                }
            }
        }
        return new Repository(owner, taskIdsByDisplay);
    }

    private static int indentation(final String line) {
        int offset = 0;
        while (offset < line.length() && Character.isWhitespace(line.charAt(offset))) {
            offset++;
        }
        return offset;
    }

    private static void addTaskIds(
            final String value,
            final Set<Integer> taskIds) {
        final int start = value.indexOf('[');
        final int end = value.indexOf(']', start + 1);
        if (start < 0 || end < 0) {
            return;
        }
        final String contents = value.substring(start + 1, end).trim();
        if (contents.isEmpty()) {
            return;
        }
        for (final String token : contents.split(",")) {
            final int taskId = parseInteger(token.trim());
            if (taskId >= 0) {
                taskIds.add(Integer.valueOf(taskId));
            }
        }
    }

    private static int parseInteger(final String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }
}
