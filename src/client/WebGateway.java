package nexuschatgui;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Ponte web per NEXUS CHAT: permette di usare la chat dal telefono (browser) scansionando un QR.
 *
 * Il server di chat NON viene modificato: per ogni telefono il gateway apre una normale
 * connessione TCP al server (stesso protocollo del client Java) e fa da traduttore:
 *   browser -> POST /api/send   -> "MSG|dest|payload" sul socket
 *   socket  -> righe del server -> Server-Sent Events (/api/events) verso il browser
 *
 * Il gateway usa HTTP sulla rete locale per evitare i certificati autofirmati che i browser
 * dei telefoni spesso bloccano. La chat testuale funziona; webcam e microfono richiedono HTTPS
 * con un certificato attendibile.
 */
public final class WebGateway {

    private static final String PASS = "nexuschat";
    private static WebGateway instance;

    private final String token = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private HttpServer server;
    private boolean secure;
    private int port;

    /** Avvia il gateway (una sola volta) e lo ritorna; null se non e' stato possibile avviarlo. */
    public static synchronized WebGateway get() {
        if (instance == null) {
            WebGateway g = new WebGateway();
            if (!g.startServer()) {
                return null;
            }
            instance = g;
        }
        return instance;
    }

    /** Indirizzo da codificare nel QR. */
    public String url(String serverHostPort) {
        String s = serverHostPort == null ? "" : serverHostPort;
        String host = s.trim();
        int c = host.lastIndexOf(':');
        if (c > 0) {
            host = host.substring(0, c);
        }
        String useIp = ipToward(host);
        try {
            s = URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException ignore) {
            // UTF-8 esiste sempre
        }
        return (secure ? "https://" : "http://") + useIp + ":" + port + "/?t=" + token + "&s=" + s;
    }

    /** IP di questo PC sulla rete che porta al server di chat (e' quella in cui si trovano i telefoni). */
    static String ipToward(String host) {
        // Se il server chat e' remoto, usa l'interfaccia scelta per raggiungerlo.
        // Se e' localhost, individua invece l'interfaccia della rete locale predefinita.
        String target = host;
        try {
            InetAddress requested = InetAddress.getByName(host);
            if (requested.isAnyLocalAddress() || requested.isLoopbackAddress()) target = "1.1.1.1";
        } catch (Exception e) {
            target = "1.1.1.1";
        }
        try (DatagramSocket ds = new DatagramSocket()) {
            ds.connect(InetAddress.getByName(target), 53);
            InetAddress a = ds.getLocalAddress();
            if (a instanceof Inet4Address && !a.isAnyLocalAddress() && !a.isLoopbackAddress()) {
                return a.getHostAddress();
            }
        } catch (IOException | RuntimeException ignore) {
            // uso il metodo generico
        }
        return localIp();
    }

    public boolean isSecure() {
        return secure;
    }

    // =====================================================================
    // Avvio
    // =====================================================================

    private boolean startServer() {
        // HTTP in LAN evita gli avvisi/blocchi dei certificati HTTPS autofirmati sui telefoni.
        // La chat testuale funziona; webcam e microfono del browser richiedono HTTPS attendibile.
        try {
            for (int p = 8080; p < 8090 && server == null; p++) {
                try {
                    server = HttpServer.create(new InetSocketAddress("0.0.0.0", p), 0);
                    secure = false;
                    port = p;
                } catch (BindException ignore) {
                    // provo la porta successiva
                }
            }
            if (server == null) return false;
        } catch (IOException e) {
            return false;
        }
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "nexus-web");
            t.setDaemon(true);
            return t;
        }));
        server.start();

        Thread reaper = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(20000);
                } catch (InterruptedException e) {
                    return;
                }
                long now = System.currentTimeMillis();
                for (Session s : sessions.values()) {
                    if (now - s.lastSeen > 45000) {
                        s.close();
                        sessions.remove(s.id);
                    }
                }
            }
        }, "nexus-web-reaper");
        reaper.setDaemon(true);
        reaper.start();
        return true;
    }

    private SSLContext buildSsl() throws Exception {
        Path dir = Paths.get(System.getProperty("user.home"), ".nexuschat");
        Files.createDirectories(dir);
        StringBuilder san = new StringBuilder("dns:localhost");
        for (String a : allIps()) {
            san.append(",ip:").append(a);
        }
        Path ks = dir.resolve("web_" + Integer.toHexString(san.toString().hashCode()) + ".p12");
        if (!Files.exists(ks)) {
            String bin = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString();
            String[] cmds = {bin, "keytool"};
            boolean ok = false;
            for (String cmd : cmds) {
                try {
                    Process p = new ProcessBuilder(cmd, "-genkeypair", "-alias", "nexus", "-keyalg", "RSA",
                            "-keysize", "2048", "-validity", "825", "-storetype", "PKCS12",
                            "-keystore", ks.toString(), "-storepass", PASS, "-keypass", PASS,
                            "-dname", "CN=NexusChat", "-ext", "SAN=" + san)
                            .redirectErrorStream(true).start();
                    drain(p.getInputStream());
                    if (p.waitFor() == 0 && Files.exists(ks)) {
                        ok = true;
                        break;
                    }
                } catch (IOException ignore) {
                    // provo il comando successivo
                }
            }
            if (!ok) {
                return null;
            }
        }
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(ks)) {
            store.load(in, PASS.toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, PASS.toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    // =====================================================================
    // Richieste HTTP
    // =====================================================================

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            Map<String, String> q = query(ex.getRequestURI().getRawQuery());

            if ("/".equals(path) || "/index.html".equals(path)) {
                if (!token.equals(q.get("t"))) {
                    reply(ex, 403, "text/plain; charset=utf-8", "Link non valido. Scansiona di nuovo il QR code.".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                byte[] page = loadPage();
                if (page == null) {
                    reply(ex, 500, "text/plain; charset=utf-8", "nexus_web.html non trovato".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                reply(ex, 200, "text/html; charset=utf-8", page);
                return;
            }

            if (!path.startsWith("/api/") || !token.equals(q.get("t"))) {
                reply(ex, 403, "text/plain", "no".getBytes(StandardCharsets.UTF_8));
                return;
            }

            switch (path) {
                case "/api/connect":
                    connect(ex, q);
                    break;
                case "/api/events":
                    events(ex, q);
                    break;
                case "/api/send":
                    send(ex, q);
                    break;
                case "/api/quit": {
                    Session s = sessions.remove(q.get("sid"));
                    if (s != null) {
                        s.close();
                    }
                    reply(ex, 200, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
                    break;
                }
                default:
                    reply(ex, 404, "text/plain", "?".getBytes(StandardCharsets.UTF_8));
            }
        } catch (RuntimeException e) {
            try {
                reply(ex, 500, "text/plain", String.valueOf(e).getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignore) {
                // niente
            }
        } finally {
            ex.close();
        }
    }

    private void connect(HttpExchange ex, Map<String, String> q) throws IOException {
        String nick = q.getOrDefault("nick", "");
        String srv = q.getOrDefault("s", "");
        if (!nick.matches("[\\p{L}\\p{N}_.\\-]{2,20}")) {
            json(ex, "{\"error\":\"Nickname non valido (2-20 caratteri: lettere, numeri, . _ -)\"}");
            return;
        }
        String host = "localhost";
        int prt = 5555;
        int i = srv.lastIndexOf(':');
        try {
            if (i > 0) {
                host = srv.substring(0, i);
                prt = Integer.parseInt(srv.substring(i + 1).trim());
            } else if (!srv.isEmpty()) {
                host = srv;
            }
        } catch (NumberFormatException e) {
            json(ex, "{\"error\":\"Indirizzo server non valido\"}");
            return;
        }
        Session s = new Session(UUID.randomUUID().toString().replace("-", ""));
        String err = s.open(host, prt, nick);
        if (err != null) {
            json(ex, "{\"error\":" + quote(err) + "}");
            return;
        }
        sessions.put(s.id, s);
        json(ex, "{\"sid\":\"" + s.id + "\"}");
    }

    private void events(HttpExchange ex, Map<String, String> q) throws IOException {
        Session s = sessions.get(q.get("sid"));
        if (s == null) {
            reply(ex, 404, "text/plain", "sessione scaduta".getBytes(StandardCharsets.UTF_8));
            return;
        }
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);
        OutputStream out = ex.getResponseBody();
        try {
            out.write(": ok\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            while (!s.closed) {
                String line = s.inbox.poll(10, TimeUnit.SECONDS);
                s.lastSeen = System.currentTimeMillis();
                if (line == null) {
                    out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                } else if (line.isEmpty()) {
                    break; // segnale di chiusura
                } else {
                    out.write(("data: " + line + "\n\n").getBytes(StandardCharsets.UTF_8));
                }
                out.flush();
            }
        } catch (IOException | InterruptedException ignore) {
            // il browser ha chiuso lo stream
        }
    }

    private void send(HttpExchange ex, Map<String, String> q) throws IOException {
        Session s = sessions.get(q.get("sid"));
        String to = q.get("to");
        if (s == null || to == null || to.isEmpty()) {
            reply(ex, 404, "application/json", "{\"ok\":false}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        String body = new String(readAll(ex.getRequestBody()), StandardCharsets.UTF_8)
                .replace("\r", " ").replace("\n", " ");
        s.lastSeen = System.currentTimeMillis();
        boolean ok = s.send("MSG|" + to + "|" + body);
        json(ex, ok ? "{\"ok\":true}" : "{\"ok\":false}");
    }

    // =====================================================================
    // Sessione di un telefono = una connessione TCP verso il server di chat
    // =====================================================================

    private static final class Session {
        final String id;
        final LinkedBlockingQueue<String> inbox = new LinkedBlockingQueue<>();
        volatile boolean closed;
        volatile long lastSeen = System.currentTimeMillis();
        private Socket socket;
        private PrintWriter writer;

        Session(String id) {
            this.id = id;
        }

        String open(String host, int port, String nick) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(host, port), 5000);
                s.setSoTimeout(5000);
                BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter w = new PrintWriter(new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8)), true);
                if (!"NICK?".equals(r.readLine())) {
                    s.close();
                    return "Risposta del server non valida.";
                }
                w.println("NICK|" + nick);
                String resp = r.readLine();
                if (resp == null) {
                    s.close();
                    return "Connessione interrotta.";
                }
                if (!resp.startsWith("OK|")) {
                    s.close();
                    return resp.startsWith("ERROR|") ? resp.substring(6) : resp;
                }
                s.setSoTimeout(0);
                socket = s;
                writer = w;
                Thread t = new Thread(() -> {
                    try {
                        String line;
                        while (!closed && (line = r.readLine()) != null) {
                            inbox.offer(line);
                        }
                    } catch (IOException ignore) {
                        // socket chiuso
                    }
                    inbox.offer("ERROR|Connessione al server persa");
                    closed = true;
                }, "nexus-web-" + nick);
                t.setDaemon(true);
                t.start();
                return null;
            } catch (IOException e) {
                try {
                    s.close();
                } catch (IOException ignore) {
                    // niente
                }
                return "Impossibile connettersi al server: " + e.getMessage();
            }
        }

        boolean send(String line) {
            PrintWriter w = writer;
            if (closed || w == null) {
                return false;
            }
            w.println(line);
            return !w.checkError();
        }

        void close() {
            closed = true;
            try {
                if (writer != null) {
                    writer.println("QUIT");
                }
                if (socket != null) {
                    socket.close();
                }
            } catch (IOException | RuntimeException ignore) {
                // niente
            }
            inbox.offer("");
        }
    }

    // =====================================================================
    // Utilita'
    // =====================================================================

    private static byte[] loadPage() {
        byte[] embedded = WebPageData.bytes();
        if (embedded != null) {
            return embedded;
        }
        try (InputStream in = WebGateway.class.getResourceAsStream("nexus_web.html")) {
            if (in != null) {
                return readAll(in);
            }
        } catch (IOException ignore) {
            // provo dal disco
        }
        String[] candidates = {"nexus_web.html", "src/nexuschatgui/nexus_web.html",
                System.getProperty("user.home") + "/.nexuschat/nexus_web.html"};
        for (String c : candidates) {
            try {
                Path p = Paths.get(c);
                if (Files.exists(p)) {
                    return Files.readAllBytes(p);
                }
            } catch (IOException ignore) {
                // prossimo
            }
        }
        return null;
    }

    private static void reply(HttpExchange ex, int code, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, body.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(body);
        }
    }

    private static void json(HttpExchange ex, String s) throws IOException {
        reply(ex, 200, "application/json; charset=utf-8", s.getBytes(StandardCharsets.UTF_8));
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 32) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> m = new ConcurrentHashMap<>();
        if (raw == null) {
            return m;
        }
        for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            try {
                String k = URLDecoder.decode(i < 0 ? kv : kv.substring(0, i), "UTF-8");
                String v = i < 0 ? "" : URLDecoder.decode(kv.substring(i + 1), "UTF-8");
                m.put(k, v);
            } catch (UnsupportedEncodingException | IllegalArgumentException ignore) {
                // parametro rovinato
            }
        }
        return m;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static void drain(InputStream in) throws IOException {
        readAll(in);
    }

    static java.util.List<String> allIps() {
        java.util.List<String> l = new java.util.ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (ni.isUp() && !ni.isLoopback()) {
                    for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                        if (a instanceof Inet4Address) {
                            l.add(a.getHostAddress());
                        }
                    }
                }
            }
        } catch (SocketException ignore) {
            // niente
        }
        return l;
    }

    /** IP del PC nella rete locale (evita schede virtuali quando possibile). */
    static String localIp() {
        // Preferisce l'IP scelto dal sistema per la rete predefinita (di solito la Wi-Fi).
        try (DatagramSocket ds = new DatagramSocket()) {
            ds.connect(InetAddress.getByName("1.1.1.1"), 53);
            InetAddress a = ds.getLocalAddress();
            if (a instanceof Inet4Address && !a.isAnyLocalAddress() && !a.isLoopbackAddress()) {
                return a.getHostAddress();
            }
        } catch (IOException | RuntimeException ignore) {
            // fallback sulle interfacce attive
        }
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = (ni.getDisplayName() + " " + ni.getName()).toLowerCase();
                boolean virtual = name.contains("virtual") || name.contains("vmware") || name.contains("vbox")
                        || name.contains("docker") || name.contains("wsl") || name.contains("hyper-v")
                        || name.contains("loopback");
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        if (!virtual) return a.getHostAddress();
                        if (fallback == null) fallback = a.getHostAddress();
                    }
                }
            }
        } catch (SocketException ignore) {
            // fallback finale
        }
        return fallback != null ? fallback : "127.0.0.1";
    }

}
