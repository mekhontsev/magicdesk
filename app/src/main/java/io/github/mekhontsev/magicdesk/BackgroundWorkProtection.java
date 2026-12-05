package io.github.mekhontsev.magicdesk;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** One working-state owner per UID, shared by all active work leases. */
final class BackgroundWorkProtection<Owner> implements AutoCloseable {
    private final PlatformBackgroundWork mPlatform;
    private final Map<Owner, Set<Integer>> mClaims = new LinkedHashMap<>();
    private final Map<Integer, PlatformBackgroundWork.Session> mSessions = new LinkedHashMap<>();

    BackgroundWorkProtection(PlatformBackgroundWork platform) { mPlatform = platform; }

    void retain(Owner owner, Set<Integer> uids) throws Exception {
        final Set<Integer> next = new LinkedHashSet<>(mClaims.getOrDefault(owner, Set.of()));
        for (int uid : uids) if (uid >= 10000) next.add(uid);
        final Map<Integer, PlatformBackgroundWork.Session> acquired = new LinkedHashMap<>();
        try {
            for (int uid : next) if (!mSessions.containsKey(uid)) acquired.put(uid, mPlatform.begin(uid));
        } catch (Exception | Error error) {
            ResourceCleanup.all(acquired.values(), PlatformBackgroundWork.Session::close, error);
            throw error;
        }
        mSessions.putAll(acquired);
        mClaims.put(owner, next);
    }

    Set<Integer> uids(Owner owner) { return Set.copyOf(mClaims.getOrDefault(owner, Set.of())); }

    void release(Owner owner) {
        mClaims.remove(owner);
        final Set<Integer> retained = new LinkedHashSet<>();
        for (Set<Integer> claim : mClaims.values()) retained.addAll(claim);
        final var removed = new java.util.ArrayList<PlatformBackgroundWork.Session>();
        mSessions.entrySet().removeIf(entry -> {
            if (retained.contains(entry.getKey())) return false;
            removed.add(entry.getValue());
            return true;
        });
        ResourceCleanup.all(removed, PlatformBackgroundWork.Session::close, null);
    }

    boolean hasSessions() { return !mSessions.isEmpty(); }

    Map<Owner, Exception> refresh() {
        Map<Owner, Exception> failures = null;
        for (var session : mSessions.entrySet()) {
            try { session.getValue().refresh(); }
            catch (Exception error) {
                if (failures == null) failures = new LinkedHashMap<>();
                for (var claim : mClaims.entrySet()) {
                    if (claim.getValue().contains(session.getKey())) {
                        failures.putIfAbsent(claim.getKey(), error);
                    }
                }
            }
        }
        return failures == null ? Map.of() : failures;
    }

    @Override public void close() {
        var removed = java.util.List.copyOf(mSessions.values());
        mSessions.clear();
        mClaims.clear();
        ResourceCleanup.all(removed, PlatformBackgroundWork.Session::close, null);
    }
}
