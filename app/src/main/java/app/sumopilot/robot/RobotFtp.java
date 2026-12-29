package app.sumopilot.robot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Puts files into the robot's storage. Its FTP server shows the folder /data/ftp. */
final class RobotFtp implements AutoCloseable {
    static final int PORT = 21;
    private static final int TIMEOUT_MS = 8000;

    private final String host;
    private final SumoClient.Binder binder;
    private final Socket control;

    RobotFtp(String host, int port, SumoClient.Binder binder) throws IOException {
        this.host = host;
        this.binder = binder;
        control = open(port);
        try {
            expect(2);
            if (ask("USER anonymous").startsWith("3")) ask("PASS sumopilot");
            command("TYPE I", 2);
        } catch (IOException e) {
            control.close();
            throw e;
        }
    }

    private Socket open(int port) throws IOException {
        Socket s = new Socket();
        try {
            if (binder != null) binder.bind(s);
            s.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            s.setSoTimeout(TIMEOUT_MS);
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    /** Creates the folder and those above it, unless they exist. */
    void folder(String path) throws IOException {
        for (int i = path.indexOf('/', 1); i >= 0; i = path.indexOf('/', i + 1)) ask("MKD " + path.substring(0, i));
        ask("MKD " + path);
    }

    void put(String path, byte[] data) throws IOException {
        Matcher m = Pattern.compile("(\\d+),(\\d+)\\)").matcher(command("PASV", 2));
        if (!m.find()) throw new IOException("no port for the file");
        try (Socket s = open(Integer.parseInt(m.group(1)) * 256 + Integer.parseInt(m.group(2)))) {
            command("STOR " + path, 1);
            OutputStream out = s.getOutputStream();
            out.write(data);
            out.flush();
        }
        expect(2);
        // A full storage is not always reported.
        String size = command("SIZE " + path, 2);
        if (!size.trim().endsWith(" " + data.length)) throw new IOException("file arrived incomplete: " + size);
    }

    private String command(String line, int wanted) throws IOException {
        send(line);
        return expect(wanted);
    }

    private String ask(String line) throws IOException {
        send(line);
        return reply();
    }

    private void send(String line) throws IOException {
        control.getOutputStream().write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
        control.getOutputStream().flush();
    }

    private String expect(int wanted) throws IOException {
        String r = reply();
        if (r.charAt(0) - '0' != wanted) throw new IOException("robot storage: " + r);
        return r;
    }

    private String reply() throws IOException {
        InputStream in = control.getInputStream();
        while (true) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int c;
            while ((c = in.read()) >= 0 && c != '\n') if (c != '\r') line.write(c);
            String s = line.toString("US-ASCII");
            if (s.matches("\\d{3} .*|\\d{3}")) return s;
            if (c < 0) throw new IOException("robot storage closed the connection");
        }
    }

    @Override public void close() throws IOException { control.close(); }
}
