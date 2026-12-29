package com.forgetops.common;

import java.util.function.Supplier;

/**
 * Day 19: "only one at a time", across every running copy of the app (a lock inside one JVM can't do that).
 */
public interface ClusterLock {

    /** Runs the work while nobody else, in any instance, runs work under the same name. */
    <T> T alone(String name, Supplier<T> work);

    /** For tests and single-threaded use. */
    ClusterLock NONE = new ClusterLock() {
        @Override
        public <T> T alone(String name, Supplier<T> work) {
            return work.get();
        }
    };
}
