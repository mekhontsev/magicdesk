package io.github.mekhontsev.magicdesk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Identity-safe process selection and tree projection, independent of the UI and Termux. */
final class ProcessCatalog {
    record Row(SystemMonitorRepository.ProcessEntry entry, int depth, boolean children) { }
    private final List<SystemMonitorRepository.ProcessEntry> entries;
    private final Map<Integer, SystemMonitorRepository.ProcessEntry> byPid = new LinkedHashMap<>();
    private final Map<Integer, List<SystemProcessSnapshot>> childrenByPid = new HashMap<>();

    ProcessCatalog(List<SystemMonitorRepository.ProcessEntry> entries) {
        for (var entry : entries) byPid.put(entry.process().pid, entry);
        this.entries = List.copyOf(byPid.values());
        for (var entry : this.entries) {
            var child = entry.process();
            var parent = byPid.get(child.parentPid);
            if (parent != null && validParent(child, parent.process()))
                childrenByPid.computeIfAbsent(child.parentPid, ignored -> new ArrayList<>()).add(child);
        }
    }

    List<SystemMonitorRepository.ProcessEntry> entries() { return entries; }

    SystemMonitorRepository.ProcessEntry find(SystemProcessSnapshot.Identity id) {
        var entry = byPid.get(id.pid());
        return entry != null && entry.process().uid == id.uid()
                && entry.process().startTicks == id.startTicks() ? entry : null;
    }

    Set<SystemProcessSnapshot.Identity> matching(Predicate<SystemProcessSnapshot> filter) {
        final var ids = new HashSet<SystemProcessSnapshot.Identity>();
        for (var e : byPid.values()) if (filter.test(e.process())) ids.add(e.process().identity());
        return Set.copyOf(ids);
    }

    Set<SystemProcessSnapshot.Identity> descendants(Set<Integer> roots, int uid) {
        if (roots.isEmpty() || uid < 0) return Set.of();
        final var ids = new HashSet<SystemProcessSnapshot.Identity>();
        final var pending = new ArrayDeque<SystemProcessSnapshot>();
        for (int pid : roots) {
            var root = byPid.get(pid);
            if (root != null && root.process().uid == uid) pending.add(root.process());
        }
        while (!pending.isEmpty()) {
            var p = pending.removeLast();
            if (!ids.add(p.identity())) continue;
            for (var child : childrenByPid.getOrDefault(p.pid, List.of()))
                if (child.uid == uid) pending.add(child);
        }
        return Set.copyOf(ids);
    }

    static boolean validParent(SystemProcessSnapshot child, SystemProcessSnapshot parent) {
        return child.parentPid == parent.pid && parent.startTicks <= child.startTicks && child.pid != parent.pid;
    }

    List<Row> tree(Predicate<SystemProcessSnapshot> filter, Set<SystemProcessSnapshot.Identity> expanded,
            Comparator<SystemMonitorRepository.ProcessEntry> order) {
        final var selected = new LinkedHashMap<Integer, SystemMonitorRepository.ProcessEntry>();
        for (var entry : byPid.values()) if (filter.test(entry.process())) selected.put(entry.process().pid, entry);
        final var parents = new HashMap<Integer, Integer>();
        for (var e : selected.values()) {
            var parent = selected.get(e.process().parentPid);
            if (parent != null && validParent(e.process(), parent.process()))
                parents.put(e.process().pid, parent.process().pid);
        }
        breakCycles(parents, selected.keySet());
        final var children = new LinkedHashMap<Integer, List<SystemMonitorRepository.ProcessEntry>>();
        final var roots = new ArrayList<SystemMonitorRepository.ProcessEntry>();
        for (var e : selected.values()) {
            var parent = parents.get(e.process().pid);
            if (parent == null) roots.add(e);
            else children.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(e);
        }
        roots.sort(order);
        for (var siblings : children.values()) siblings.sort(order);
        final var rows = new ArrayList<Row>();
        final var pending = new ArrayDeque<Row>();
        push(roots, 0, children, pending);
        while (!pending.isEmpty()) {
            var row = pending.removeLast();
            rows.add(row);
            var p = row.entry().process();
            if (row.children() && expanded.contains(p.identity()))
                push(children.get(p.pid), row.depth() + 1, children, pending);
        }
        return rows;
    }

    private static void push(List<SystemMonitorRepository.ProcessEntry> entries, int depth,
            Map<Integer, List<SystemMonitorRepository.ProcessEntry>> children, ArrayDeque<Row> pending) {
        for (int i = entries.size() - 1; i >= 0; i--) {
            var entry = entries.get(i);
            pending.addLast(new Row(entry, depth, children.containsKey(entry.process().pid)));
        }
    }

    // A process snapshot need not be a tree. Cut one edge on each cycle, not on its descendants.
    private static void breakCycles(Map<Integer, Integer> parents, Set<Integer> selected) {
        final var walks = new HashMap<Integer, Integer>();
        for (Integer origin : selected) {
            Integer current = origin;
            while (current != null) {
                Integer previous = walks.putIfAbsent(current, origin);
                if (previous != null) {
                    if (previous.equals(origin)) {
                        int root = current;
                        for (int pid = parents.get(current); pid != current; pid = parents.get(pid))
                            root = Math.min(root, pid);
                        parents.remove(root);
                    }
                    break;
                }
                current = parents.get(current);
            }
        }
    }
}
