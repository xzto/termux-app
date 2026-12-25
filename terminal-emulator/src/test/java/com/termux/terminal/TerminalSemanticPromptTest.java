package com.termux.terminal;

import junit.framework.TestCase;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;

public class TerminalSemanticPromptTest extends TestCase {

    private static byte[] payload(int kind, int promptKind, boolean hasExitCode, int exitCode,
            String command, String error) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(kind);
            out.writeInt(promptKind);
            out.writeInt(hasExitCode ? 1 : 0);
            out.writeInt(exitCode);
            byte[] commandBytes = command.getBytes(StandardCharsets.UTF_8);
            byte[] errorBytes = error.getBytes(StandardCharsets.UTF_8);
            out.writeInt(commandBytes.length);
            out.writeInt(errorBytes.length);
            out.write(commandBytes);
            out.write(errorBytes);
            return bytes.toByteArray();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    public void testDecodesNativeEventAndSanitizesText() {
        TerminalSemanticPrompt event = TerminalSemanticPrompt.fromBridge(payload(
            3, 0, false, 0, "echo hi\r\n\u001b[31m\u202e", "oops\u0000\t"));
        assertNotNull(event);
        assertEquals(TerminalSemanticPrompt.Kind.OUTPUT_START, event.kind);
        assertEquals(TerminalSemanticPrompt.PromptKind.PRIMARY, event.promptKind);
        assertEquals(TerminalSemanticPrompt.State.OUTPUT, event.state);
        assertFalse(event.hasExitCode);
        assertEquals(0, event.exitCode);
        assertEquals("echo hi [31m", event.command);
        assertEquals("", event.error);
    }

    public void testCommandEndCarriesExitCodeAndError() {
        TerminalSemanticPrompt event = TerminalSemanticPrompt.fromBridge(payload(
            4, 2, true, -7, "ignored", "bad news\nline"));
        assertNotNull(event);
        assertEquals(TerminalSemanticPrompt.Kind.COMMAND_END, event.kind);
        assertEquals(TerminalSemanticPrompt.PromptKind.PRIMARY, event.promptKind);
        assertEquals(TerminalSemanticPrompt.State.COMMAND_END, event.state);
        assertTrue(event.hasExitCode);
        assertEquals(-7, event.exitCode);
        assertEquals("", event.command);
        assertEquals("bad news line", event.error);
    }

    public void testPromptKindOnlyAppliesToPromptStartAndTruncates() {
        StringBuilder longError = new StringBuilder();
        for (int i = 0; i < 3000; i++) longError.append('x');
        TerminalSemanticPrompt event = new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.COMMAND_END, TerminalSemanticPrompt.PromptKind.RIGHT,
            true, 1, "cmd", longError.toString());
        assertEquals(TerminalSemanticPrompt.PromptKind.PRIMARY, event.promptKind);
        assertEquals(TerminalSemanticPrompt.MAX_ERROR_CHARS, event.error.length());

        TerminalSemanticPrompt prompt = new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.PROMPT_START, TerminalSemanticPrompt.PromptKind.SECONDARY,
            true, 9, "cmd", "err");
        assertEquals(TerminalSemanticPrompt.PromptKind.SECONDARY, prompt.promptKind);
        assertFalse(prompt.hasExitCode);
        assertEquals(0, prompt.exitCode);
        assertEquals("", prompt.command);
        assertEquals("", prompt.error);
    }

    public void testRejectsMalformedNativePayload() {
        assertNull(TerminalSemanticPrompt.fromBridge(null));
        assertNull(TerminalSemanticPrompt.fromBridge(new byte[0]));
        assertNull(TerminalSemanticPrompt.fromBridge(payload(0, 0, false, 0, "", "")));
        assertNull(TerminalSemanticPrompt.fromBridge(payload(9, 0, false, 0, "", "")));
        byte[] valid = payload(1, 0, false, 0, "", "");
        byte[] trailing = new byte[valid.length + 1];
        System.arraycopy(valid, 0, trailing, 0, valid.length);
        assertNull(TerminalSemanticPrompt.fromBridge(trailing));
        byte[] badLength = valid.clone();
        badLength[23] = 10;
        assertNull(TerminalSemanticPrompt.fromBridge(badLength));
    }

    public void testEqualsAndHashCode() {
        TerminalSemanticPrompt first = new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.INPUT_START, TerminalSemanticPrompt.PromptKind.PRIMARY,
            false, 0, "", "");
        TerminalSemanticPrompt second = new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.INPUT_START, TerminalSemanticPrompt.PromptKind.RIGHT,
            false, 0, "", "");
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertFalse(first.equals(new TerminalSemanticPrompt(
            TerminalSemanticPrompt.Kind.PROMPT_START, TerminalSemanticPrompt.PromptKind.PRIMARY,
            false, 0, "", "")));
    }

}
