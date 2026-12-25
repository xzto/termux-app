package com.termux.terminal;

import junit.framework.TestCase;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class TerminalSessionShellStatusTest extends TestCase {

    private static final class FakeBackend implements SessionBackend {
        final List<TerminalSemanticPrompt> pendingPrompts = new ArrayList<>();
        boolean semanticReset;
        List<TerminalProgramStatus> programStatus = Collections.emptyList();
        String terminfoName;
        int terminfoSetCount;
        int resets;
        int closes;

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }

        @Override public void reset() {
            resets++;
            pendingPrompts.clear();
            semanticReset = true;
            programStatus = Collections.emptyList();
        }

        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() {
            closes++;
            pendingPrompts.clear();
            programStatus = Collections.emptyList();
        }

        @Override public void setTerminfoName(String name) {
            terminfoSetCount++;
            terminfoName = name;
        }

        @Override public List<TerminalSemanticPrompt> takeSemanticPrompts() {
            if (pendingPrompts.isEmpty()) return Collections.emptyList();
            List<TerminalSemanticPrompt> copy = new ArrayList<>(pendingPrompts);
            pendingPrompts.clear();
            return copy;
        }

        @Override public boolean takeSemanticPromptReset() {
            boolean value = semanticReset;
            semanticReset = false;
            return value;
        }

        @Override public List<TerminalProgramStatus> getProgramStatusRecords() {
            return programStatus;
        }
    }

    /** Implements only the original interface; new shell status methods must default to no-ops. */
    private static final class DefaultBackend implements SessionBackend {
        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
    }

    private static final class OpenSession {
        final List<TerminalSemanticPrompt> semanticEvents = new ArrayList<>();
        final List<List<TerminalProgramStatus>> programStatusCallbacks = new ArrayList<>();
        int semanticCleared;
        int finishes;
        final FakeBackend backend;
        final TerminalSession session;

        OpenSession() {
            backend = new FakeBackend();
            TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
                TerminalSessionClient.class.getClassLoader(),
                new Class<?>[]{TerminalSessionClient.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "onSemanticPrompt":
                            semanticEvents.add((TerminalSemanticPrompt) args[1]);
                            break;
                        case "onSemanticPromptCleared":
                            semanticCleared++;
                            break;
                        case "onProgramStatusChanged":
                            programStatusCallbacks.add(
                                new ArrayList<>((List<TerminalProgramStatus>) args[1]));
                            break;
                        case "onSessionFinished":
                            finishes++;
                            break;
                        default:
                            break;
                    }
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    return null;
                });
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, client,
                (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> backend);
            try {
                session.updateSize(80, 24, 8, 16);
                fail("Native spawn must fail in JVM unit tests");
            } catch (RuntimeException | Error expected) {
                // Expected before the fake backend can be used without a PTY.
            }
            session.mBackendClosed = false;
            session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.ACCEPTED;
            session.mShellPid = 1234;
            backend.closes = 0;
        }

        void sync() {
            session.updateSize(80, 24, 8, 16);
        }

        void exit() throws Exception {
            Method handleExit = TerminalSession.class.getDeclaredMethod("handleExperimentalExit", int.class);
            handleExit.setAccessible(true);
            handleExit.invoke(session, 0);
        }
    }

    public void testSemanticPromptEventsForwardedAndStateTracked() {
        OpenSession open = new OpenSession();
        TerminalSemanticPrompt prompt = new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.PROMPT_START, TerminalSemanticPrompt.PromptKind.RIGHT,
            false, 0, "", "");
        TerminalSemanticPrompt output = new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.OUTPUT_START, TerminalSemanticPrompt.PromptKind.PRIMARY,
            false, 0, "echo hi", "");
        open.backend.pendingPrompts.add(prompt);
        open.backend.pendingPrompts.add(output);

        open.sync();
        assertEquals(2, open.semanticEvents.size());
        assertEquals(prompt, open.semanticEvents.get(0));
        assertEquals(output, open.semanticEvents.get(1));
        assertEquals(TerminalSemanticPrompt.State.OUTPUT, open.session.getSemanticPromptState());
        assertEquals(output, open.session.getLastSemanticPrompt());
        assertEquals(0, open.semanticCleared);
    }

    public void testSemanticResetClearsBeforeNewEvents() {
        OpenSession open = new OpenSession();
        TerminalSemanticPrompt prompt = new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.PROMPT_START, TerminalSemanticPrompt.PromptKind.PRIMARY,
            false, 0, "", "");
        open.backend.pendingPrompts.add(prompt);
        open.sync();
        assertEquals(TerminalSemanticPrompt.State.PROMPT, open.session.getSemanticPromptState());

        TerminalSemanticPrompt input = new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.INPUT_START, TerminalSemanticPrompt.PromptKind.PRIMARY,
            false, 0, "", "");
        open.backend.semanticReset = true;
        open.backend.pendingPrompts.add(input);
        open.sync();
        assertEquals(1, open.semanticCleared);
        assertEquals(TerminalSemanticPrompt.State.INPUT, open.session.getSemanticPromptState());
        assertEquals(input, open.session.getLastSemanticPrompt());
        assertEquals(2, open.semanticEvents.size());
    }

    public void testProgramStatusStateIsCopiedAndDeduplicated() {
        OpenSession open = new OpenSession();
        List<TerminalProgramStatus> records = new ArrayList<>();
        records.add(new TerminalProgramStatus("build", TerminalProgramStatus.State.WORKING,
            TerminalProgramStatus.Kind.NONE, 40, "cargo", "Build", "Compiling"));
        open.backend.programStatus = records;

        open.sync();
        assertEquals(1, open.programStatusCallbacks.size());
        assertEquals(records, open.session.getProgramStatusRecords());
        TerminalProgramStatus first = records.get(0);
        records.add(new TerminalProgramStatus("extra", TerminalProgramStatus.State.DONE,
            TerminalProgramStatus.Kind.NONE, -1, "cargo", "", ""));
        assertEquals(1, open.session.getProgramStatusRecords().size());

        open.backend.programStatus = Collections.singletonList(first);
        open.sync();
        assertEquals(1, open.programStatusCallbacks.size());
        assertTrue(open.session.getProgramStatusRecords().equals(
            Collections.singletonList(first)));
    }

    public void testClearMethodsNotifyOnceAndLeaveBackendState() {
        OpenSession open = new OpenSession();
        TerminalSemanticPrompt prompt = new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.PROMPT_START, TerminalSemanticPrompt.PromptKind.PRIMARY,
            false, 0, "", "");
        open.backend.pendingPrompts.add(prompt);
        open.backend.programStatus = Collections.singletonList(new TerminalProgramStatus(
            "id", TerminalProgramStatus.State.IDLE, TerminalProgramStatus.Kind.NONE, -1,
            "app", "", ""));
        open.sync();
        assertEquals(1, open.semanticEvents.size());
        assertEquals(1, open.programStatusCallbacks.size());

        open.session.clearSemanticPromptState();
        open.session.clearSemanticPromptState();
        assertEquals(1, open.semanticCleared);
        assertEquals(TerminalSemanticPrompt.State.NONE, open.session.getSemanticPromptState());
        assertNull(open.session.getLastSemanticPrompt());

        open.session.clearProgramStatus();
        open.session.clearProgramStatus();
        assertEquals(2, open.programStatusCallbacks.size());
        assertTrue(open.programStatusCallbacks.get(1).isEmpty());
        assertTrue(open.session.getProgramStatusRecords().isEmpty());
    }

    public void testResetAndExitClearStatus() throws Exception {
        OpenSession open = new OpenSession();
        open.backend.pendingPrompts.add(new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.PROMPT_START, TerminalSemanticPrompt.PromptKind.PRIMARY,
            false, 0, "", ""));
        open.backend.programStatus = Collections.singletonList(new TerminalProgramStatus(
            "id", TerminalProgramStatus.State.ERROR, TerminalProgramStatus.Kind.NONE, -1,
            "app", "", "failed"));
        open.sync();
        assertEquals(1, open.semanticEvents.size());
        assertFalse(open.session.getProgramStatusRecords().isEmpty());

        open.session.reset();
        assertEquals(1, open.semanticCleared);
        assertTrue(open.session.getProgramStatusRecords().isEmpty());
        assertEquals(2, open.programStatusCallbacks.size());
        assertTrue(open.programStatusCallbacks.get(1).isEmpty());

        open.backend.pendingPrompts.add(new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.OUTPUT_START, TerminalSemanticPrompt.PromptKind.PRIMARY,
            false, 0, "cmd", ""));
        open.backend.programStatus = Collections.singletonList(new TerminalProgramStatus(
            "id", TerminalProgramStatus.State.DONE, TerminalProgramStatus.Kind.NONE, -1,
            "app", "", ""));
        open.sync();
        assertFalse(open.session.getProgramStatusRecords().isEmpty());
        open.exit();
        assertEquals(2, open.semanticCleared);
        assertTrue(open.session.getProgramStatusRecords().isEmpty());
        assertEquals(1, open.backend.closes);
    }

    public void testDefaultBackendIsNoOp() throws Exception {
        final DefaultBackend backend = new DefaultBackend();
        List<String> callbacks = new ArrayList<>();
        TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
            TerminalSessionClient.class.getClassLoader(),
            new Class<?>[]{TerminalSessionClient.class},
            (proxy, method, args) -> {
                if (method.getName().equals("onSemanticPrompt")
                    || method.getName().equals("onSemanticPromptCleared")
                    || method.getName().equals("onProgramStatusChanged")) {
                    callbacks.add(method.getName());
                }
                if (method.getReturnType() == boolean.class) return false;
                if (method.getReturnType() == int.class) return 0;
                return null;
            });
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, client,
            (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> backend);
        try {
            session.updateSize(80, 24, 8, 16);
            fail("Native spawn must fail in JVM unit tests");
        } catch (RuntimeException | Error expected) {
            // Expected before the fake backend can be used without a PTY.
        }
        session.mBackendClosed = false;
        session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.ACCEPTED;
        session.mShellPid = 1234;
        session.setTerminfoName("xterm-termux-ghostty");
        session.setTerminfoName(null);
        session.updateSize(80, 24, 8, 16);
        session.reset();
        session.clearSemanticPromptState();
        session.clearProgramStatus();
        assertEquals(TerminalSemanticPrompt.State.NONE, session.getSemanticPromptState());
        assertNull(session.getLastSemanticPrompt());
        assertTrue(session.getProgramStatusRecords().isEmpty());
        assertTrue(callbacks.isEmpty());
    }

    public void testTerminfoNameAppliedBeforeInitAndLive() throws Exception {
        final FakeBackend backend = new FakeBackend();
        TerminalSessionClient client = (TerminalSessionClient) Proxy.newProxyInstance(
            TerminalSessionClient.class.getClassLoader(),
            new Class<?>[]{TerminalSessionClient.class},
            (proxy, method, args) -> {
                if (method.getReturnType() == boolean.class) return false;
                if (method.getReturnType() == int.class) return 0;
                return null;
            });
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10, client,
            (output, columns, rows, cellWidth, cellHeight, transcriptRows, sessionClient) -> backend);
        session.setTerminfoName("xterm-termux-ghostty");
        assertEquals(0, backend.terminfoSetCount);
        try {
            session.updateSize(80, 24, 8, 16);
            fail("Native spawn must fail in JVM unit tests");
        } catch (RuntimeException | Error expected) {
            // Expected before the fake backend can be used without a PTY.
        }
        assertEquals(1, backend.terminfoSetCount);
        assertEquals("xterm-termux-ghostty", backend.terminfoName);

        session.mBackendClosed = false;
        session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.ACCEPTED;
        session.mShellPid = 1234;
        session.setTerminfoName("xterm-256color");
        assertEquals(2, backend.terminfoSetCount);
        assertEquals("xterm-256color", backend.terminfoName);
        session.setTerminfoName(null);
        assertEquals(3, backend.terminfoSetCount);
        assertNull(backend.terminfoName);

        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i < 129; i++) tooLong.append('a');
        try {
            session.setTerminfoName(tooLong.toString());
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
        assertEquals(3, backend.terminfoSetCount);
    }

}
