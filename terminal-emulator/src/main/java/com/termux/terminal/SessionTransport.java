package com.termux.terminal;

/** PTY byte transport for native sessions; package-private so JVM tests can stub it. */
interface SessionTransport extends OutboundBuffer.Target {

    void start();

    boolean resize(int rows, int cols, int cellWidth, int cellHeight);

    void onInboundConsumed();

    void close();

}
