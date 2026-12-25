#!/usr/bin/env python3
"""PTY check for interactive showcase 21 clipboard read responses/cleanup."""
import base64
import fcntl
import os
import pty
import select
import struct
import subprocess
import sys
import termios
import time
import zlib

BIN = sys.argv[1] if len(sys.argv) > 1 else "./protocol-showcase"
OSC = b"\x1b]5522;"
ST = b"\x1b\\"


def b64(data):
    return base64.b64encode(data)


def png_bytes(w=2, h=2):
    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data +
                struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff))

    rows = b"".join(b"\x00" + bytes([255, 0, 0, 255]) * w for _ in range(h))
    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) +
            chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def packet(meta, payload=None):
    out = OSC + meta.encode()
    if payload is not None:
        out += b";" + payload
    return out + ST


def chunks(data, n=2):
    step = max(1, len(data) // n)
    return [data[i:i + step] for i in range(0, len(data), step)]


class Session:
    def __init__(self):
        self.master, slave = pty.openpty()
        fcntl.ioctl(slave, termios.TIOCSWINSZ, struct.pack("HHHH", 25, 80, 0, 0))
        self.proc = subprocess.Popen(
            [BIN], stdin=slave, stdout=slave, stderr=slave, close_fds=True)
        os.close(slave)
        self.buf = b""
        self.pos = 0

    def pump(self, timeout=0.05):
        ready, _, _ = select.select([self.master], [], [], timeout)
        if not ready:
            return
        try:
            data = os.read(self.master, 65536)
        except OSError:
            return
        if data:
            self.buf += data

    def wait_for(self, needle, timeout=5.0):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            idx = self.buf.find(needle, self.pos)
            if idx != -1:
                self.pos = idx + len(needle)
                return idx
            if self.proc.poll() is not None:
                self.pump(0)
                idx = self.buf.find(needle, self.pos)
                if idx != -1:
                    self.pos = idx + len(needle)
                    return idx
                raise AssertionError("process exited waiting for %r; output tail: %r" %
                                     (needle, self.buf[-400:]))
            self.pump(0.05)
        raise AssertionError("timeout waiting for %r; output tail: %r" %
                             (needle, self.buf[-400:]))

    def send(self, data):
        os.write(self.master, data)

    def open_showcase21(self):
        self.wait_for(b"Protocol Showcase - terminal protocol test menu")
        self.send(b"j" * 20 + b"\r")
        self.wait_for(b"21 Clipboard paste")
        self.wait_for(b"Press p to paste (q/Esc/Ctrl-] cancels)")

    def finish_and_close(self):
        # Showcase wait_key is at "Press any key to return..."; then cleanup,
        # then the menu; q exits and final cleanup runs.
        self.wait_for(b"Press any key to return...")
        self.send(b" ")
        self.wait_for(b"Protocol Showcase - terminal protocol test menu")
        self.send(b"q")
        end = time.monotonic() + 5.0
        while self.proc.poll() is None and time.monotonic() < end:
            self.pump(0.05)
        if self.proc.poll() is None:
            self.proc.kill()
            raise AssertionError("process did not exit on q")
        while self.pump(0):
            pass
        os.close(self.master)
        if self.proc.wait() != 0:
            raise AssertionError("process exit status %d" % self.proc.returncode)


def run_success():
    s = Session()
    try:
        s.open_showcase21()
        s.send(b"P")
        s.wait_for(b"\x1b]5522;type=read:id=showcase-paste:name=")
        s.wait_for(b";dGV4dC9wbGFpbiBpbWFnZS9wbmc=\x1b\\")

        text = b"hello\n\t\x1b[31mworld"
        png = png_bytes()
        reply = packet("type=read:status=OK")
        for part in chunks(text):
            reply += packet("type=read:status=DATA:mime=" + b64(b"text/plain").decode(),
                            b64(part))
        for part in chunks(png):
            reply += packet("type=read:status=DATA:mime=" + b64(b"image/png").decode(),
                            b64(part))
        reply += packet("type=read:status=DONE")
        s.send(reply)

        s.wait_for(b"Clipboard read: OK=yes DONE=yes types=2")
        s.wait_for(b"Text: MIME text/plain, %d bytes. Preview:\r\n  " % len(text))
        s.wait_for(b"hello\\n\\t\\e[31mworld")
        s.wait_for(b"Image: MIME image/png, %d encoded bytes." % len(png))
        s.wait_for(b"PNG header: 2x2, bit depth 8, color type 6.")
        s.wait_for(b"\x1b_Ga=t,f=100,i=106,q=2")
        s.wait_for(b"\x1b_Ga=p,i=106,p=1,c=12,r=6,q=2")
        s.wait_for(b"Kitty graphics: image 106 placed")
        s.wait_for(b"PASS if pressing p")
        s.send(b" ")
        s.wait_for(b"\x1b_Ga=d,d=I,i=106,q=2")
        s.wait_for(b"\x1b[?5522l")
        if b"\x1b_Ga=d,d=I,i=101,q=2" in s.buf:
            raise AssertionError("cleanup deleted unrelated image 101")
        s.wait_for(b"Protocol Showcase - terminal protocol test menu")
        s.send(b"q")
        while s.proc.poll() is None:
            s.pump(0.05)
        s.pump(0)
        os.close(s.master)
        if s.proc.wait() != 0:
            raise AssertionError("process exit status %d" % s.proc.returncode)
    finally:
        if s.proc.poll() is None:
            s.proc.kill()
            s.proc.wait()


def run_cancel():
    s = Session()
    try:
        s.open_showcase21()
        mark = len(s.buf)
        s.send(b"q")
        s.wait_for(b"Clipboard read cancelled.")
        if b"\x1b]5522;type=read" in s.buf[mark:]:
            raise AssertionError("cancel sent a clipboard read request")
        s.finish_and_close()
    finally:
        if s.proc.poll() is None:
            s.proc.kill()
            s.proc.wait()


def run_status(status, expected):
    s = Session()
    try:
        s.open_showcase21()
        s.send(b"p")
        s.wait_for(b"\x1b]5522;type=read:id=showcase-paste:")
        s.send(packet("type=read:status=" + status))
        s.wait_for(expected)
        s.finish_and_close()
    finally:
        if s.proc.poll() is None:
            s.proc.kill()
            s.proc.wait()


def run_empty():
    s = Session()
    try:
        s.open_showcase21()
        s.send(b"p")
        s.wait_for(b"\x1b]5522;type=read:id=showcase-paste:")
        s.send(packet("type=read:status=OK") + packet("type=read:status=DONE"))
        s.wait_for(b"Clipboard returned no text/plain or image/png data")
        s.finish_and_close()
    finally:
        if s.proc.poll() is None:
            s.proc.kill()
            s.proc.wait()


def run_timeout():
    s = Session()
    try:
        s.open_showcase21()
        s.send(b"p")
        s.wait_for(b"\x1b]5522;type=read:id=showcase-paste:")
        s.wait_for(b"No reply to clipboard read", timeout=6.0)
        s.wait_for(b"Hint: allow clipboard reads in the terminal and retry.")
        s.finish_and_close()
    finally:
        if s.proc.poll() is None:
            s.proc.kill()
            s.proc.wait()


def main():
    run_success()
    print("PASS pty clipboard_paste: p reads text+chunked PNG, metadata/display/cleanup ok")
    run_cancel()
    print("PASS pty clipboard_paste: q cancels before issuing a read")
    run_status("EPERM", b"Clipboard read denied (EPERM)")
    print("PASS pty clipboard_paste: EPERM denial hint")
    run_empty()
    print("PASS pty clipboard_paste: empty reply hint")
    run_timeout()
    print("PASS pty clipboard_paste: timeout hint")
    return 0


if __name__ == "__main__":
    sys.exit(main())
