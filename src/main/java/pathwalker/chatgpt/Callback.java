package pathwalker.chatgpt;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Waits for the browser to come back from signing in. Only this computer can reach it. */
final class Callback implements AutoCloseable {
    private static final int PORT = 1455;
    private static final String PATH = "/auth/callback";
    private static final int LOOK_MILLIS = 250;
    /** Browsers also open connections that they may need later. Those must not hold up the others. */
    private static final int SILENCE_MILLIS = 2000;
    private static final int MAX_LINE = 16_384;

    private final ServerSocket server;

    private Callback(ServerSocket server) {
        this.server = server;
    }

    static Callback open() throws IOException {
        InetAddress here = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        try {
            return new Callback(new ServerSocket(PORT, 10, here));
        } catch (IOException e) {
            // Something else uses that one. Any other is fine too.
            return new Callback(new ServerSocket(0, 10, here));
        }
    }

    String address() {
        return "http://127.0.0.1:" + server.getLocalPort() + PATH;
    }

    /** What the browser brings back. Anything that doesn't know the secret state is turned away. */
    Map<String, String> await(String state, Duration limit) throws IOException, InterruptedException, Trouble {
        long end = System.nanoTime() + limit.toNanos();
        server.setSoTimeout(LOOK_MILLIS);
        while (System.nanoTime() < end) {
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(SILENCE_MILLIS);
                Map<String, String> answer = read(socket);
                boolean known = answer != null && MessageDigest.isEqual(state.getBytes(StandardCharsets.UTF_8),
                        answer.getOrDefault("state", "").getBytes(StandardCharsets.UTF_8));
                reply(socket, known);
                if (known) {
                    return answer;
                }
            } catch (SocketTimeoutException e) {
                // Nobody there yet, or nothing to say.
            } catch (IOException e) {
                if (server.isClosed()) {
                    throw e;
                }
            }
        }
        throw new Trouble("Signing in took too long. Try again with /procedure signin.");
    }

    /** The values in the address that was asked for, or null when it is another one. */
    private static Map<String, String> read(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int c = in.read(); c >= 0 && c != '\n' && line.size() < MAX_LINE; c = in.read()) {
            line.write(c);
        }
        String[] request = line.toString(StandardCharsets.UTF_8).trim().split(" ");
        if (request.length != 3 || !request[0].equals("GET") || !request[1].startsWith(PATH + "?")) {
            return null;
        }
        return values(request[1].substring(PATH.length() + 1));
    }

    static Map<String, String> values(String query) {
        Map<String, String> values = new HashMap<>();
        for (String pair : query.split("&")) {
            int equals = pair.indexOf('=');
            if (equals > 0) {
                try {
                    values.put(URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
                            URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
                } catch (IllegalArgumentException e) {
                    // Not something a browser sends.
                }
            }
        }
        return values;
    }

    private static void reply(Socket socket, boolean known) throws IOException {
        String text = known ? "Pathwalker has the answer. You can close this page and go back to Minecraft." : "There is nothing here.";
        byte[] page = ("<!doctype html><meta charset=utf-8><title>Pathwalker</title><p style=\"font:18px sans-serif;margin:3em\">" + text)
                .getBytes(StandardCharsets.UTF_8);
        socket.getOutputStream().write(("HTTP/1.1 " + (known ? "200 OK" : "404 Not Found") + "\r\nContent-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + page.length + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().write(page);
        socket.getOutputStream().flush();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
