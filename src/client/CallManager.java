package nexuschatgui;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Chiamate audio e videochiamate per NEXUS CHAT.
 *
 * Il server NON viene modificato: tutto viaggia dentro normali messaggi "MSG|dest|payload".
 *   K SEP op SEP id SEP video     segnalazione (INV, ACC, REJ, BUSY, END)
 *   A SEP id SEP base64(PCM)      audio 16 kHz, 16 bit, mono, little endian, 100 ms per pacchetto
 *   V SEP id SEP base64(JPEG)     un fotogramma video (circa 8 al secondo)
 *
 * Webcam: se nel progetto c'e' la libreria "webcam-capture" (sarxos) viene usata
 * (tramite reflection, quindi il progetto compila anche senza). Altrimenti, o premendo
 * "Schermo", si trasmette lo schermo del PC.
 */
public class CallManager {

    public static final String SEP = "\u001F";

    public interface Host {
        /** Invia un payload a un contatto (thread-safe). Ritorna false se non connesso. */
        boolean send(String target, String payload);

        String myNick();

        Window owner();
    }

    private static final AudioFormat FMT = new AudioFormat(16000f, 16, 1, true, false);
    private static final int CHUNK = 3200; // 100 ms
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9]{1,40}");

    private static final Color BG = new Color(24, 32, 47);
    private static final Color PANEL = new Color(33, 43, 61);
    private static final Color TEXT = new Color(240, 243, 246);
    private static final Color MUTED = new Color(140, 155, 175);
    private static final Color GREEN = new Color(46, 204, 113);
    private static final Color RED = new Color(255, 82, 82);

    private final Host host;
    private volatile Call call;

    public CallManager(Host host) {
        this.host = host;
    }

    /** Registro delle chiamate: ~/.nexuschat/chiamate.log (utile per capire cosa e' successo). */
    static void log(String msg) {
        try {
            java.nio.file.Path d = java.nio.file.Paths.get(System.getProperty("user.home"), ".nexuschat");
            java.nio.file.Files.createDirectories(d);
            java.nio.file.Files.write(d.resolve("chiamate.log"),
                    (new java.text.SimpleDateFormat("HH:mm:ss.SSS").format(new java.util.Date()) + "  " + msg + "\n")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException | RuntimeException ignore) {
            // il log non deve mai dare problemi
        }
    }

    // =====================================================================
    // API pubblica
    // =====================================================================

    /** Avvia una chiamata verso un contatto online (thread grafico). */
    public void start(String peer, boolean video) {
        log("START verso " + peer + " video=" + video);
        if (call != null) {
            log("START rifiutato: gia' in chiamata con " + call.peer);
            JOptionPane.showMessageDialog(host.owner(), "Sei gia' in una chiamata con " + call.peer + ".");
            return;
        }
        Call c = new Call(newId(), peer, video, false);
        call = c;
        try {
            c.win = new CallWindow(c);
        } catch (RuntimeException e) {
            call = null;
            log("ERRORE finestra: " + e);
            JOptionPane.showMessageDialog(host.owner(), "Impossibile aprire la finestra di chiamata: " + e);
            return;
        }
        boolean sent = host.send(peer, "K" + SEP + "INV" + SEP + c.id + SEP + (video ? "1" : "0"));
        log("INV inviato=" + sent + " id=" + c.id);
        if (!sent) {
            finish(c, "Non sei connesso al server", false);
            return;
        }
        c.win.showState("Sto chiamando " + peer + "...");
        c.startRing(false);
        javax.swing.Timer chk = new javax.swing.Timer(6000, e -> {
            if (call == c && !c.active && !c.ringed) {
                log("nessun RING da " + peer);
                c.win.showState(peer + " non risponde al segnale: ha installato la versione aggiornata del client?");
            }
        });
        chk.setRepeats(false);
        chk.start();
    }

    /** Segnalazione ricevuta (thread grafico). p = payload spezzato con SEP. */
    public void onSignal(String peer, String[] p) {
        if (p.length < 3 || !ID.matcher(p[2]).matches()) {
            return;
        }
        String op = p[1];
        String id = p[2];
        Call c = call;
        log("SEGNALE " + op + " da " + peer + " id=" + id);

        if ("INV".equals(op)) {
            if (c != null) {
                host.send(peer, "K" + SEP + "BUSY" + SEP + id + SEP + "0");
                return;
            }
            boolean video = p.length > 3 && "1".equals(p[3]);
            Call in = new Call(id, peer, video, true);
            call = in;
            in.win = new CallWindow(in);
            in.win.showState((video ? "Videochiamata" : "Chiamata") + " in arrivo da " + peer);
            in.startRing(true);
            host.send(peer, "K" + SEP + "RING" + SEP + id + SEP + "0");   // conferma: la chiamata e' arrivata
            return;
        }
        if (c == null || !c.id.equals(id) || !c.peer.equalsIgnoreCase(peer)) {
            return;
        }
        switch (op) {
            case "RING":
                if (!c.incoming && !c.active) {
                    c.ringed = true;
                    c.win.showState(peer + " sta squillando...");
                }
                break;
            case "ACC":
                if (!c.incoming && !c.active) {
                    beginMedia(c);
                }
                break;
            case "REJ":
                finish(c, "Chiamata rifiutata", false);
                break;
            case "BUSY":
                finish(c, peer + " e' gia' in una chiamata", false);
                break;
            case "END":
                finish(c, "Chiamata terminata", false);
                break;
            default:
                break;
        }
    }

    /**
     * Audio/video in arrivo. Chiamato direttamente dal thread di rete (NON dal thread grafico).
     * Ritorna true se il payload era audio/video (e quindi va scartato dal flusso dei messaggi).
     */
    public boolean onMedia(String peer, String payload) {
        boolean a = payload.startsWith("A" + SEP);
        boolean v = payload.startsWith("V" + SEP);
        if (!a && !v) {
            return false;
        }
        Call c = call;
        if (c == null || !c.active || !c.peer.equalsIgnoreCase(peer)) {
            return true;
        }
        String[] p = payload.split(SEP, 3);
        if (p.length < 3 || !p[1].equals(c.id)) {
            return true;
        }
        try {
            byte[] data = Base64.getDecoder().decode(p[2]);
            if (a) {
                if (c.playQ.size() > 8) {
                    c.playQ.clear();            // troppo ritardo: butto il vecchio
                }
                c.playQ.offer(data);
            } else {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(data));
                if (img != null) {
                    c.remote = img;
                    c.win.repaintVideo();
                }
            }
        } catch (IOException | RuntimeException ignore) {
            // pacchetto rovinato: lo salto
        }
        return true;
    }

    /** Se il contatto in chiamata non e' piu' online, chiude (thread grafico). */
    public void checkPeerOnline(java.util.Set<String> onlineKeys) {
        Call c = call;
        if (c != null && !onlineKeys.contains(c.peer.toLowerCase(Locale.ROOT))) {
            finish(c, c.peer + " si e' disconnesso", false);
        }
    }

    public void onConnectionLost() {
        Call c = call;
        if (c != null) {
            finish(c, "Connessione persa", false);
        }
    }

    public void shutdown() {
        Call c = call;
        if (c != null) {
            finish(c, null, true);
        }
    }

    public boolean inCall() {
        return call != null;
    }

    /** Termina la chiamata corrente, se presente. */
    public boolean endCurrentCall() {
        Call current = call;
        if (current == null) return false;
        hangup(current);
        return true;
    }

    // =====================================================================
    // Logica chiamata
    // =====================================================================

    private void accept(Call c) {
        if (call != c || c.active) {
            return;
        }
        host.send(c.peer, "K" + SEP + "ACC" + SEP + c.id + SEP + (c.video ? "1" : "0"));
        beginMedia(c);
    }

    private void hangup(Call c) {
        boolean reject = c.incoming && !c.active;
        finish(c, null, true, reject ? "REJ" : "END");
    }

    private void finish(Call c, String reason, boolean notify) {
        finish(c, reason, notify, "END");
    }

    private void finish(Call c, String reason, boolean notify, String op) {
        if (call != c) {
            return;
        }
        call = null;
        LocalBridge.callActive = false;
        c.running = false;
        c.active = false;
        if (notify) {
            host.send(c.peer, "K" + SEP + op + SEP + c.id + SEP + "0");
        }
        c.stopTimers();
        closeQuietly(c.mic);
        closeQuietly(c.spk);
        if (c.win != null) {
            c.win.end(reason);
        }
    }

    private void beginMedia(Call c) {
        try {
            TargetDataLine mic = (TargetDataLine) AudioSystem.getLine(new DataLine.Info(TargetDataLine.class, FMT));
            mic.open(FMT, CHUNK * 4);
            mic.start();
            c.mic = mic;
            SourceDataLine spk = (SourceDataLine) AudioSystem.getLine(new DataLine.Info(SourceDataLine.class, FMT));
            spk.open(FMT, CHUNK * 3);
            spk.start();
            c.spk = spk;
        } catch (Exception e) {
            finish(c, "Microfono/altoparlanti non disponibili", true);
            return;
        }

        c.stopRing();
        LocalBridge.callActive = true;
        c.active = true;
        c.running = true;
        c.startedAt = System.currentTimeMillis();
        c.win.showActive();

        daemon("call-mic", () -> {
            byte[] buf = new byte[CHUNK];
            while (c.running) {
                int got = 0;
                while (got < CHUNK && c.running) {
                    int n = c.mic.read(buf, got, CHUNK - got);
                    if (n <= 0) {
                        break;
                    }
                    got += n;
                }
                if (got < CHUNK) {
                    break;
                }
                if (!c.muted) {
                    String pl = "A" + SEP + c.id + SEP + Base64.getEncoder().encodeToString(buf);
                    if (!host.send(c.peer, pl)) {
                        break;
                    }
                }
            }
        });

        daemon("call-spk", () -> {
            try {
                while (c.running) {
                    byte[] d = c.playQ.poll(200, TimeUnit.MILLISECONDS);
                    if (d != null) {
                        c.spk.write(d, 0, d.length);
                    }
                }
            } catch (InterruptedException ignore) {
                // fine
            }
        });

        if (c.video) {
            daemon("call-video", () -> videoLoop(c));
        }
    }

    private void videoLoop(Call c) {
        Source cam = null;
        long camSince = 0;
        Robot robot = null;
        try {
            while (c.running) {
                long t0 = System.currentTimeMillis();
                if (c.camOff) {
                    if (cam != null) {
                        cam.close();
                        cam = null;
                    }
                    c.camWait = false;
                } else {
                    BufferedImage raw = null;
                    int width = 320;
                    if (!c.screen) {
                        if (cam == null) {
                            cam = Camera.open();                 // 1) libreria webcam-capture, se presente
                            if (cam == null) {
                                cam = BrowserCam.open();         // 2) webcam tramite il browser
                            }
                            camSince = t0;
                        }
                        if (cam == null) {
                            c.screen = true;                     // 3) schermo
                            c.win.refreshButtons();
                        } else {
                            raw = cam.grab();
                            c.camWait = raw == null;
                            if (raw == null && cam instanceof BrowserCam && t0 - camSince > 25000) {
                                cam.close();
                                cam = null;
                                c.screen = true;                 // nessun fotogramma: passo allo schermo
                                c.camWait = false;
                                c.win.refreshButtons();
                            }
                        }
                    }
                    if (c.screen) {
                        if (cam != null) {
                            cam.close();
                            cam = null;
                        }
                        c.camWait = false;
                        if (robot == null) {
                            robot = new Robot();
                        }
                        raw = robot.createScreenCapture(new Rectangle(Toolkit.getDefaultToolkit().getScreenSize()));
                        width = 480;
                    }
                    if (raw != null) {
                        BufferedImage s = scale(raw, width);
                        c.local = s;
                        if (!host.send(c.peer, "V" + SEP + c.id + SEP
                                + Base64.getEncoder().encodeToString(jpeg(s, 0.5f)))) {
                            break;
                        }
                    }
                    c.win.repaintVideo();
                }
                long wait = 125 - (System.currentTimeMillis() - t0);
                Thread.sleep(Math.max(15, wait));
            }
        } catch (InterruptedException | IOException | AWTException | RuntimeException ignore) {
            // fine
        } finally {
            if (cam != null) {
                cam.close();
            }
        }
    }

    // =====================================================================
    // Utilita'
    // =====================================================================

    private static void daemon(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private static void closeQuietly(DataLine l) {
        try {
            if (l != null) {
                l.stop();
                l.close();
            }
        } catch (RuntimeException ignore) {
            // niente
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    static BufferedImage scale(BufferedImage src, int w) {
        int h = Math.max(1, src.getHeight() * w / Math.max(1, src.getWidth()));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    static byte[] jpeg(BufferedImage img, float quality) throws IOException {
        ImageWriter w = ImageIO.getImageWritersByFormatName("jpg").next();
        ImageWriteParam pr = w.getDefaultWriteParam();
        pr.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        pr.setCompressionQuality(quality);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(bos)) {
            w.setOutput(ios);
            w.write(null, new IIOImage(img, null, null), pr);
        } finally {
            w.dispose();
        }
        return bos.toByteArray();
    }

    /** Webcam tramite la libreria "webcam-capture", caricata con la reflection. */
    private interface Source {
        BufferedImage grab();

        void close();
    }

    /** Webcam tramite la scheda del browser (nessuna libreria): vedi LocalBridge. */
    private static class BrowserCam implements Source {
        private final LocalBridge bridge;

        private BrowserCam(LocalBridge b) {
            bridge = b;
        }

        static Source open() {
            try {
                LocalBridge b = LocalBridge.get();
                if (b == null) {
                    return null;
                }
                b.startCamera();
                return new BrowserCam(b);
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public BufferedImage grab() {
            return bridge.latestFrame();
        }

        @Override
        public void close() {
            bridge.stopCamera();
        }
    }

    private static class Camera implements Source {
        private final Object cam;
        private final Method getImage;
        private final Method close;

        private Camera(Object cam, Method getImage, Method close) {
            this.cam = cam;
            this.getImage = getImage;
            this.close = close;
        }

        static Camera open() {
            try {
                Class<?> wc = Class.forName("com.github.sarxos.webcam.Webcam");
                Object cam = wc.getMethod("getDefault").invoke(null);
                if (cam == null) {
                    return null;
                }
                try {
                    Class<?> res = Class.forName("com.github.sarxos.webcam.WebcamResolution");
                    Object qvga = res.getField("QVGA").get(null);
                    Dimension d = (Dimension) res.getMethod("getSize").invoke(qvga);
                    wc.getMethod("setViewSize", Dimension.class).invoke(cam, d);
                } catch (Throwable ignore) {
                    // risoluzione di default
                }
                wc.getMethod("open").invoke(cam);
                return new Camera(cam, wc.getMethod("getImage"), wc.getMethod("close"));
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public BufferedImage grab() {
            try {
                return (BufferedImage) getImage.invoke(cam);
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public void close() {
            try {
                close.invoke(cam);
            } catch (Throwable ignore) {
                // niente
            }
        }
    }

    // =====================================================================
    // Stato di una chiamata
    // =====================================================================

    private class Call {
        final String id;
        final String peer;
        final boolean video;
        final boolean incoming;
        volatile boolean active;
        volatile boolean running;
        volatile boolean muted;
        volatile boolean camOff;
        volatile boolean screen;
        volatile boolean camWait;
        volatile boolean ringed;
        volatile BufferedImage remote;
        volatile BufferedImage local;
        volatile long startedAt;
        TargetDataLine mic;
        SourceDataLine spk;
        final LinkedBlockingQueue<byte[]> playQ = new LinkedBlockingQueue<>();
        CallWindow win;
        javax.swing.Timer ringTimer;
        javax.swing.Timer timeout;
        javax.swing.Timer clock;

        Call(String id, String peer, boolean video, boolean incoming) {
            this.id = id;
            this.peer = peer;
            this.video = video;
            this.incoming = incoming;
        }

        void startRing(boolean beep) {
            if (beep) {
                ringTimer = new javax.swing.Timer(1500, e -> Toolkit.getDefaultToolkit().beep());
                ringTimer.setInitialDelay(0);
                ringTimer.start();
            }
            timeout = new javax.swing.Timer(45000, e -> {
                if (!active) {
                    finish(this, incoming ? "Chiamata persa" : peer + " non risponde", true);
                }
            });
            timeout.setRepeats(false);
            timeout.start();
        }

        void stopRing() {
            if (ringTimer != null) {
                ringTimer.stop();
            }
            if (timeout != null) {
                timeout.stop();
            }
        }

        void stopTimers() {
            stopRing();
            if (clock != null) {
                clock.stop();
            }
        }
    }

    // =====================================================================
    // Finestra di chiamata
    // =====================================================================

    private class CallWindow extends JDialog {
        private final Call c;
        private final VideoPanel videoPanel;
        private final JLabel status = new JLabel(" ", SwingConstants.CENTER);
        private final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 8));
        private final JButton answer = btn("Rispondi", GREEN);
        private final JButton hang = btn("Chiudi", RED);
        private final JButton mute = btn("Muto", new Color(70, 86, 112));
        private final JButton cam = btn("Camera: ON", new Color(70, 86, 112));
        private final JButton src = btn("Schermo", new Color(70, 86, 112));

        CallWindow(Call c) {
            super(host.owner(), "NEXUS CHAT - " + (c.video ? "Videochiamata" : "Chiamata"), ModalityType.MODELESS);
            this.c = c;
            setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    hangup(c);
                }
            });

            JPanel root = new JPanel(new BorderLayout());
            root.setBackground(BG);

            status.setForeground(TEXT);
            status.setFont(new Font("Segoe UI", Font.BOLD, 14));
            status.setBorder(new EmptyBorder(10, 10, 6, 10));
            root.add(status, BorderLayout.NORTH);

            videoPanel = new VideoPanel(c);
            videoPanel.setPreferredSize(c.video ? new Dimension(560, 420) : new Dimension(380, 260));
            root.add(videoPanel, BorderLayout.CENTER);

            buttons.setBackground(PANEL);
            root.add(buttons, BorderLayout.SOUTH);

            answer.addActionListener(e -> accept(c));
            hang.addActionListener(e -> hangup(c));
            mute.addActionListener(e -> {
                c.muted = !c.muted;
                refreshButtons();
            });
            cam.addActionListener(e -> {
                c.camOff = !c.camOff;
                refreshButtons();
            });
            src.addActionListener(e -> {
                c.screen = !c.screen;
                refreshButtons();
            });

            if (c.incoming) {
                hang.setText("Rifiuta");
                buttons.add(answer);
            }
            buttons.add(hang);

            setContentPane(root);
            pack();
            setLocationRelativeTo(host.owner());
            setAlwaysOnTop(true);
            setVisible(true);
            toFront();
            requestFocus();
        }

        void showState(String s) {
            status.setText(s);
        }

        void showActive() {
            setAlwaysOnTop(false);
            buttons.removeAll();
            buttons.add(mute);
            if (c.video) {
                buttons.add(cam);
                buttons.add(src);
            }
            hang.setText("Chiudi");
            buttons.add(hang);
            refreshButtons();
            buttons.revalidate();
            buttons.repaint();
            c.clock = new javax.swing.Timer(1000, e -> {
                long s = (System.currentTimeMillis() - c.startedAt) / 1000;
                status.setText(c.peer + "   " + String.format("%d:%02d", s / 60, s % 60));
            });
            c.clock.setInitialDelay(0);
            c.clock.start();
        }

        void refreshButtons() {
            SwingUtilities.invokeLater(() -> {
                mute.setText(c.muted ? "Muto: SI" : "Muto");
                cam.setText(c.camOff ? "Camera: OFF" : "Camera: ON");
                src.setText(c.screen ? "Usa webcam" : "Schermo");
            });
        }

        void repaintVideo() {
            videoPanel.repaint();
        }

        void end(String reason) {
            if (reason != null) {
                status.setText(reason);
                buttons.removeAll();
                buttons.revalidate();
                buttons.repaint();
                javax.swing.Timer t = new javax.swing.Timer(1800, e -> dispose());
                t.setRepeats(false);
                t.start();
            } else {
                dispose();
            }
        }

        private JButton btn(String text, Color color) {
            JButton b = new JButton(text);
            b.setBackground(color);
            b.setForeground(Color.WHITE);
            b.setFocusPainted(false);
            b.setOpaque(true);
            b.setBorder(new EmptyBorder(9, 18, 9, 18));
            b.setFont(new Font("Segoe UI", Font.BOLD, 12));
            return b;
        }
    }

    private static class VideoPanel extends JPanel {
        private final Call c;

        VideoPanel(Call c) {
            this.c = c;
            setBackground(new Color(12, 16, 26));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            int w = getWidth();
            int h = getHeight();

            BufferedImage r = c.remote;
            if (c.video && r != null) {
                double s = Math.min((double) w / r.getWidth(), (double) h / r.getHeight());
                int dw = (int) (r.getWidth() * s);
                int dh = (int) (r.getHeight() * s);
                g2.drawImage(r, (w - dw) / 2, (h - dh) / 2, dw, dh, null);
            } else {
                int d = 96;
                g2.setPaint(new GradientPaint(0, 0, new Color(0, 200, 255), d, d, new Color(124, 77, 255)));
                g2.fillOval((w - d) / 2, h / 2 - d / 2 - 20, d, d);
                g2.setColor(Color.WHITE);
                g2.setFont(new Font("Segoe UI", Font.BOLD, 44));
                String ini = c.peer.isEmpty() ? "?" : c.peer.substring(0, 1).toUpperCase(Locale.ROOT);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(ini, (w - fm.stringWidth(ini)) / 2, h / 2 - 20 + fm.getAscent() / 2 - 4);
                g2.setFont(new Font("Segoe UI", Font.BOLD, 18));
                g2.setColor(TEXT);
                fm = g2.getFontMetrics();
                g2.drawString(c.peer, (w - fm.stringWidth(c.peer)) / 2, h / 2 + d / 2 + 16);
                if (c.video && c.active) {
                    g2.setFont(new Font("Segoe UI", Font.PLAIN, 12));
                    g2.setColor(MUTED);
                    String t = "In attesa del video...";
                    fm = g2.getFontMetrics();
                    g2.drawString(t, (w - fm.stringWidth(t)) / 2, h / 2 + d / 2 + 38);
                }
            }

            if (c.video && c.active && c.camWait && !c.screen) {
                g2.setFont(new Font("Segoe UI", Font.PLAIN, 12));
                String t = "Consenti la webcam nella scheda del browser che si e' aperta";
                FontMetrics f2 = g2.getFontMetrics();
                g2.setColor(new Color(0, 0, 0, 170));
                g2.fillRoundRect(8, h - 34, f2.stringWidth(t) + 20, 26, 12, 12);
                g2.setColor(Color.WHITE);
                g2.drawString(t, 18, h - 16);
            }

            BufferedImage l = c.local;
            if (c.video && l != null && !c.camOff) {
                int pw = Math.max(110, w / 4);
                int ph = pw * l.getHeight() / l.getWidth();
                g2.drawImage(l, w - pw - 10, h - ph - 10, pw, ph, null);
                g2.setColor(new Color(255, 255, 255, 160));
                g2.drawRect(w - pw - 10, h - ph - 10, pw, ph);
            }
            g2.dispose();
        }
    }
}
