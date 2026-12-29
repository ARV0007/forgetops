package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.ErasureState;

import java.util.UUID;

public final class SagaExceptions {

    private SagaExceptions() {
    }

    /** 404: this person has no erasure request (yet). */
    public static class NoErasure extends RuntimeException {
        public NoErasure(UUID subjectId) {
            super("No erasure request found for subject " + subjectId);
        }
    }

    /** 409: one erasure per person at a time. */
    public static class AlreadyRunning extends RuntimeException {
        public AlreadyRunning(UUID subjectId) {
            super("An erasure for subject " + subjectId + " is already in progress");
        }
    }

    /** 409: e.g. approving something that was already rejected, or retrying something not blocked. */
    public static class WrongState extends RuntimeException {
        public WrongState(String action, ErasureState state) {
            super("Cannot " + action + " an erasure that is " + state);
        }
    }

    /** 409: four-eyes rule, the person who asked for the erasure cannot approve it. */
    public static class SelfApproval extends RuntimeException {
        public SelfApproval(String by) {
            super("Four-eyes rule: " + by + " requested this erasure, so someone else must approve it");
        }
    }

    /** Day 19: Temporal didn't answer in time. Nothing is lost, the erasure goes on; ask again in a moment. */
    public static class Busy extends RuntimeException {
        public Busy(Throwable cause) {
            super("The erasure is running, but its status is not available right now. Ask again in a few seconds.", cause);
        }
    }
}
