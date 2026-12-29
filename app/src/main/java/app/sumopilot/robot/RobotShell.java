package app.sumopilot.robot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/** Just enough telnet for the busybox shell on the robot. */
final class RobotShell implements AutoCloseable {
    static final int PORT = 23;
    private static final int TIMEOUT_MS = 8000;

    private final Socket socket = new Socket();
    private final InputStream in;
    private final OutputStream out;
    private int count = 100;

    RobotShell(String host, int port, SumoClient.Binder binder) throws IOException {
        try {
            if (binder != null) binder.bind(socket);
            socket.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            socket.setSoTimeout(TIMEOUT_MS);
            in = socket.getInputStream();
            out = socket.getOutputStream();
            run("true"); // swallows the greeting
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    /** @return everything the terminal showed, including the echoed command */
    String run(String command) throws IOException {
        int id = ++count;
        // The echoed command contains the formula, only its output contains the result.
        out.write((command + "\necho END$((" + (id - 1) + "+1))\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.flush();
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        long deadline = System.nanoTime() + 2L * TIMEOUT_MS * 1_000_000;
        while (System.nanoTime() < deadline) {
            int c = in.read();
            if (c == 255) {
                negotiate();
                continue;
            }
            if (c < 0) break;
            text.write(c);
            if (c == '\n') {
                String s = text.toString("UTF-8").replace("\r", "");
                int end = s.indexOf("\nEND" + id + "\n");
                if (end >= 0) return s.substring(0, end + 1);
            }
        }
        throw new SocketTimeoutException("no answer to: " + command.split("\n")[0]);
    }

    /** Declines every option the robot asks for and accepts what it does itself. */
    private void negotiate() throws IOException {
        int verb = in.read();
        if (verb < 251) return;
        int option = in.read();
        if (verb == 253) { // DO -> WONT
            out.write(new byte[] {(byte) 255, (byte) 252, (byte) option});
            out.flush();
        }
    }

    @Override public void close() throws IOException { socket.close(); }
}
