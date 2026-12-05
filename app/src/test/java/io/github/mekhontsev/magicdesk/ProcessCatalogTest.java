package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public final class ProcessCatalogTest {
    private static final Comparator<SystemMonitorRepository.ProcessEntry> ORDER =
            Comparator.comparingInt(e -> e.process().pid);

    @Test public void completeTreeIsNotTruncatedAtAnArbitraryDepth() {
        var entries = new ArrayList<SystemMonitorRepository.ProcessEntry>();
        var expanded = new HashSet<SystemProcessSnapshot.Identity>();
        for (int pid = 1; pid <= 2048; pid++) {
            var entry = p(pid, 10001, pid - 1, pid);
            entries.add(entry);
            expanded.add(entry.process().identity());
        }
        var rows = new ProcessCatalog(entries).tree(process -> true, expanded, ORDER);
        assertEquals(entries.size(), rows.size());
        assertEquals(2047, rows.get(rows.size() - 1).depth());
    }

    @Test public void cycleRootIsAProcessInTheCycleNotItsFirstEnumeratedChild() {
        var child = p(1,10001,10,21); var a = p(10,10001,11,20); var b = p(11,10001,10,20);
        var catalog = new ProcessCatalog(List.of(child, b, a));
        assertEquals(List.of(10), catalog.tree(proc -> true, Set.of(), ORDER)
                .stream().map(row -> row.entry().process().pid).toList());
        var shown = catalog.tree(proc -> true, Set.of(a.process().identity()), ORDER);
        assertEquals(List.of(10, 1, 11), shown.stream().map(row -> row.entry().process().pid).toList());
        assertFalse(shown.get(2).children());
        assertEquals(Set.of(a.process().identity(), b.process().identity(), child.process().identity()),
                catalog.descendants(Set.of(11), 10001));
    }
    @Test public void cyclicAncestryStillHasOneExpandableRoot() {
        var a=p(10,10001,11,20); var b=p(11,10001,10,20);
        var catalog=new ProcessCatalog(List.of(a,b));
        var order=Comparator.comparingInt((SystemMonitorRepository.ProcessEntry e)->e.process().pid);
        assertEquals(1,catalog.tree(p->true,Set.of(),order).size());
        assertEquals(2,catalog.tree(p->true,Set.of(a.process().identity(),b.process().identity()),order).size());
    }
    private SystemMonitorRepository.ProcessEntry p(int pid, int uid, int parent, long start) {
        return new SystemMonitorRepository.ProcessEntry(SystemMonitorRepositoryTest.process(pid, uid, parent, start, 0), 0);
    }
    @Test public void descendantsRequireOwnerAndValidParentIncarnation() {
        var a=p(10,10001,1,20); var b=p(11,10001,10,21); var c=p(12,10002,10,22); var d=p(13,10001,10,5);
        var catalog=new ProcessCatalog(List.of(a,b,c,d));
        assertEquals(Set.of(a.process().identity(),b.process().identity()),catalog.descendants(Set.of(10),10001));
    }
    @Test public void filteredParentDoesNotHideMatchingChildren() {
        var a=p(10,10001,1,20); var b=p(11,10001,10,21);
        var rows=new ProcessCatalog(List.of(a,b)).tree(p->p.pid==11,Set.of(),Comparator.comparingInt(e->e.process().pid));
        assertEquals(1,rows.size()); assertEquals(0,rows.get(0).depth()); assertEquals(11,rows.get(0).entry().process().pid);
    }
    @Test public void expandedIdentityDoesNotExpandReusedPid() {
        var a=p(10,10001,1,20); var b=p(11,10001,10,21);
        var catalog=new ProcessCatalog(List.of(a,b));
        assertEquals(2,catalog.tree(p->true,Set.of(a.process().identity()),Comparator.comparingInt(e->e.process().pid)).size());
        assertEquals(1,catalog.tree(p->true,Set.of(p(10,10001,1,19).process().identity()),Comparator.comparingInt(e->e.process().pid)).size());
    }
}
