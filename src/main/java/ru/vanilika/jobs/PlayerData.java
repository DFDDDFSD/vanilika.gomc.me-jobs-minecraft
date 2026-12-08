package ru.vanilika.jobs;

import java.util.*;

/** Всё, что плагин помнит об игроке. */
final class PlayerData {
    static final class JobState {
        int level = 1;
        double xp;
        int prestige;
        double earned;
    }

    final UUID id;
    String name = "?";
    /** Работы, на которых игрок работает сейчас. */
    final Set<String> active = new LinkedHashSet<>();
    /** Прогресс по каждой работе, сохраняется и после увольнения. */
    final Map<String, JobState> jobs = new LinkedHashMap<>();
    final Set<String> explored = new HashSet<>();
    final Map<String, Long> left = new HashMap<>();
    double totalEarned;
    long day = -1;
    double dailyEarned;
    boolean dailyDone;

    PlayerData(UUID id) {
        this.id = id;
    }

    JobState state(String jobId) {
        return jobs.computeIfAbsent(jobId, k -> new JobState());
    }

    /** Только посмотреть: ничего не создаёт. */
    JobState peek(String jobId) {
        JobState state = jobs.get(jobId);
        return state == null ? new JobState() : state;
    }
}
