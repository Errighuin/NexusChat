package nexuschatgui;

import javax.imageio.ImageIO;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineEvent;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.AncestorEvent;
import javax.swing.event.AncestorListener;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.plaf.basic.BasicScrollBarUI;

import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Calendar;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * NEXUS CHAT - client grafico.
 *
 * Novita' di questa versione:
 *  - messaggi a contatti offline: restano "in attesa" e partono appena il contatto torna online
 *  - foto profilo (inviata automaticamente ai contatti)
 *  - invio di foto, GIF animate, video, file e messaggi vocali (registrati con il microfono)
 *  - notifiche (icona nella barra di sistema, oppure finestrella) + conteggio nel titolo
 *  - conferme di lettura (spunte) attivabili/disattivabili
 *  - PIN obbligatorio per entrare
 *  - rispondi, inoltra, modifica, elimina per me / per tutti
 *
 * Le chat private usano MSG|dest|payload; i gruppi usano GCREATE/GINFO/GMSG/GFROM.
 */
public class NexusChatGUI extends JFrame {

    // =====================================================================
    // COSTANTI
    // =====================================================================

    private static final String DEFAULT_HOST = "192.168.0.96";
    private static final int DEFAULT_PORT = 5555;
    private static final int MAX_TEXT = 2000;

    /** Separatore interno del payload (diverso da '|' per non confondere il server). */
    private static final String SEP = "\u001F";

    private static final Pattern NICK_PATTERN = Pattern.compile("[\\p{L}\\p{N}_.\\-]{2,20}");
    private static final Pattern PIN_PATTERN = Pattern.compile("\\d{4,8}");
    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9_\\-]{1,40}");

    // Media
    private static final int MAX_FILE_BYTES = 8 * 1024 * 1024;   // limite per ogni allegato
    private static final int CHUNK_CHARS = 30000;                // caratteri base64 per riga
    private static final int MAX_CHUNKS = 600;
    private static final int MAX_REC_SECONDS = 120;
    private static final int THUMB_MAX = 260;
    private static final int AVATAR_SIZE = 128;

    // Stato di consegna dei miei messaggi
    private static final int STATUS_SENT = 0;      // 0 = valore dei vecchi salvataggi
    private static final int STATUS_PENDING = 1;
    private static final int STATUS_READ = 2;

    // Colori del tema
    private static final Color COLOR_BG_DARK = new Color(24, 32, 47);
    private static final Color COLOR_SIDEBAR = new Color(33, 43, 61);
    private static final Color COLOR_CHAT_BG = new Color(28, 37, 54);
    private static final Color COLOR_SELECTED = new Color(45, 58, 80);
    private static final Color COLOR_BUBBLE_SENT = new Color(42, 54, 76);
    private static final Color COLOR_BUBBLE_RECV = new Color(52, 73, 102);
    private static final Color COLOR_BUBBLE_DELETED = new Color(38, 48, 68);
    private static final Color COLOR_ACCENT_BLUE = new Color(0, 150, 255);
    private static final Color COLOR_TEXT_PRIMARY = new Color(240, 243, 246);
    private static final Color COLOR_TEXT_MUTED = new Color(140, 155, 175);
    private static final Color COLOR_ONLINE_GREEN = new Color(46, 204, 113);
    private static final Color COLOR_OFFLINE = new Color(110, 122, 140);
    private static final Color COLOR_DANGER = new Color(255, 82, 82);

    // Colori del logo
    private static final Color COLOR_CYAN = new Color(0, 200, 255);
    private static final Color COLOR_VIOLET = new Color(124, 77, 255);
    private static final Color COLOR_MAGENTA = new Color(255, 64, 160);
    private static final Color COLOR_YELLOW = new Color(255, 200, 0);
    private static final Color COLOR_ORANGE = new Color(255, 130, 40);

    private static final Color[] AVATAR_COLORS = {
            new Color(0, 168, 232), new Color(124, 77, 255), new Color(255, 64, 160),
            new Color(255, 140, 40), new Color(0, 184, 148), new Color(232, 67, 147),
            new Color(9, 132, 227), new Color(214, 48, 49)
    };

    private static final SimpleDateFormat HOUR_FMT = new SimpleDateFormat("HH:mm");
    private static final SimpleDateFormat DATE_FMT = new SimpleDateFormat("dd/MM HH:mm");

    /** Foto profilo (chiave = nickname minuscolo), mia e dei contatti. */
    private static final Map<String, BufferedImage> AVATARS = new ConcurrentHashMap<>();
    /** Cache anteprime immagini e durate audio (solo thread grafico). */
    private static final Map<String, ImageIcon> THUMBS = new HashMap<>();
    private static final Map<String, String> DURATIONS = new HashMap<>();

    // =====================================================================
    // MODELLO DATI (serializzabile)
    // =====================================================================

    static class ChatMessage implements Serializable {
        private static final long serialVersionUID = 1L;
        String id;
        String sender;
        String text;
        boolean mine;
        long time;
        boolean edited;
        boolean deleted;

        // --- campi aggiunti (i vecchi salvataggi restano compatibili)
        int status;                 // STATUS_SENT / STATUS_PENDING / STATUS_READ
        String replyId;
        String replySender;
        String replyText;
        boolean forwarded;
        String mediaKind;           // IMG, GIF, VID, AUD, FILE
        String mediaFile;           // nome del file salvato su disco
        String mediaName;           // nome originale mostrato
        boolean needsReceipt;       // messaggio ricevuto per cui devo ancora inviare la conferma
        boolean seen;               // l'ho visualizzato

        ChatMessage(String id, String sender, String text, boolean mine) {
            this.id = id;
            this.sender = sender;
            this.text = text;
            this.mine = mine;
            this.time = System.currentTimeMillis();
        }

        boolean hasMedia() {
            return mediaKind != null && mediaFile != null;
        }

        ChatMessage copy() {
            ChatMessage c = new ChatMessage(id, sender, text, mine);
            c.time = time;
            c.edited = edited;
            c.deleted = deleted;
            c.status = status;
            c.replyId = replyId;
            c.replySender = replySender;
            c.replyText = replyText;
            c.forwarded = forwarded;
            c.mediaKind = mediaKind;
            c.mediaFile = mediaFile;
            c.mediaName = mediaName;
            return c;
        }
    }

    static class Conversation implements Serializable {
        private static final long serialVersionUID = 1L;
        String nickname;
        String lastIp;
        List<ChatMessage> messages = new ArrayList<>();
        boolean archived;
        boolean blocked;
        boolean deleted;
        int unread;
        /** Modifiche / eliminazioni da inviare quando il contatto torna online. */
        List<String> outbox = new ArrayList<>();

        Conversation(String nickname) {
            this.nickname = nickname;
        }

        List<String> outbox() {
            if (outbox == null) {
                outbox = new ArrayList<>();
            }
            return outbox;
        }
    }

    static class GroupInfo implements Serializable {
        private static final long serialVersionUID = 1L;
        String id;
        String name;
        String creator;
        byte[] photo;
        Set<String> members = new LinkedHashSet<>();
        Set<String> admins = new LinkedHashSet<>();

        GroupInfo(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    static class Profile implements Serializable {
        private static final long serialVersionUID = 1L;
        String nickname;
        byte[] pinSalt;
        byte[] pinHash;
        Map<String, Conversation> conversations = new LinkedHashMap<>();
        Map<String, GroupInfo> groups = new LinkedHashMap<>();

        // --- campi aggiunti
        byte[] avatar;                                   // la mia foto (JPEG)
        Map<String, byte[]> contactAvatars = new LinkedHashMap<>();
        boolean noReceipts;                              // true = conferme di lettura disattivate
        boolean noNotify;                                // true = notifiche disattivate

        Profile(String nickname) {
            this.nickname = nickname;
        }

        boolean hasPin() {
            return pinHash != null && pinSalt != null;
        }

        void setPin(String pin) {
            if (pin == null || pin.isEmpty()) {
                pinSalt = null;
                pinHash = null;
                return;
            }
            pinSalt = new byte[16];
            new SecureRandom().nextBytes(pinSalt);
            pinHash = hash(pin, pinSalt);
        }

        boolean checkPin(String pin) {
            return hasPin() && pin != null && MessageDigest.isEqual(pinHash, hash(pin, pinSalt));
        }

        private static byte[] hash(String pin, byte[] salt) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                md.update(salt);
                byte[] h = md.digest(pin.getBytes(StandardCharsets.UTF_8));
                for (int i = 0; i < 20000; i++) {
                    md.reset();
                    md.update(salt);
                    h = md.digest(h);
                }
                return h;
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Salvataggio / caricamento (serializzazione) del profilo. */
    private static class ProfileStore {

        static Path dir() {
            return Paths.get(System.getProperty("user.home"), ".nexuschat");
        }

        static Path fileFor(String nick) {
            return dir().resolve("profilo_" + nick.toLowerCase(Locale.ROOT) + ".dat");
        }

        static Path mediaDir(String nick) {
            return dir().resolve("media_" + nick.toLowerCase(Locale.ROOT));
        }

        static synchronized Profile load(String nick) {
            Path f = fileFor(nick);
            if (!Files.exists(f)) {
                return null;
            }
            try (ObjectInputStream in = new ObjectInputStream(
                    new BufferedInputStream(Files.newInputStream(f)))) {
                Object o = in.readObject();
                if (o instanceof Profile) {
                    Profile p = (Profile) o;
                    if (p.conversations == null) {
                        p.conversations = new LinkedHashMap<>();
                    }
                    if (p.contactAvatars == null) {
                        p.contactAvatars = new LinkedHashMap<>();
                    }
                    if (p.groups == null) {
                        p.groups = new LinkedHashMap<>();
                    }
                    return p;
                }
            } catch (IOException | ClassNotFoundException | ClassCastException e) {
                // File danneggiato: lo metto da parte e riparto da un profilo nuovo
                try {
                    Files.move(f, f.resolveSibling(f.getFileName() + ".corrotto"),
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignore) {
                    // niente da fare
                }
            }
            return null;
        }

        static synchronized void save(Profile p) throws IOException {
            Files.createDirectories(dir());
            Path f = fileFor(p.nickname);
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            try (ObjectOutputStream out = new ObjectOutputStream(
                    new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                out.writeObject(p);
            }
            try {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Allegato in arrivo, ricostruito a pezzi. */
    private static class IncomingMedia {
        final String[] parts;
        int received;

        IncomingMedia(int total) {
            parts = new String[total];
        }
    }

    // =====================================================================
    // STATO DELL'APPLICAZIONE
    // =====================================================================

    private enum View {
        CHAT("Chat"), ARCHIVIATE("Archiviate"), BLOCCATE("Bloccate"), ELIMINATE("Eliminate");
        final String label;

        View(String label) {
            this.label = label;
        }
    }

    // Rete
    private Socket socket;
    private BufferedReader reader;
    private volatile PrintWriter writer;
    private volatile boolean connected = false;
    private String serverHost = DEFAULT_HOST;
    private int serverPort = DEFAULT_PORT;

    /** Coda di invio: un solo thread, cosi' l'ordine dei messaggi e' sempre rispettato. */
    private final ExecutorService sendQueue = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "nexus-sender");
        t.setDaemon(true);
        return t;
    });

    // Utente
    private Profile profile;
    private String myNickname;

    // Stato
    private final DefaultListModel<UserItem> userListModel = new DefaultListModel<>();
    private final JList<UserItem> userJList = new JList<>(userListModel);
    private final Map<String, UserItem> onlineUsers = new LinkedHashMap<>();
    private final Set<String> flushing = new HashSet<>();            // chat con invio in corso
    private final Set<String> avatarSentTo = new HashSet<>();        // contatti a cui ho gia' mandato la foto
    private final Map<String, IncomingMedia> incomingMedia = new HashMap<>();
    private boolean updatingList = false;
    private View currentView = View.CHAT;
    private String selectedKey = null;
    private boolean saveWarned = false;
    private ChatMessage replyTo = null;
    /** Autore effettivo del messaggio mentre viene elaborato un GFROM. */
    private String incomingGroupAuthor = null;

    // Registrazione vocale
    private volatile boolean recording = false;
    private volatile boolean recSend = true;
    private long recStart;
    private TargetDataLine micLine;
    private javax.swing.Timer recTimer;

    // Notifiche
        private TrayIcon trayIcon;

    // Chiamate, videochiamate e assistente
    private volatile CallManager calls;
    private NexusAssistant assistant;
    private FlatButton callButton;
    private FlatButton videoButton;
    private JPanel headerActions;

    // Componenti grafici
    private final JPanel chatMessagesPanel = new JPanel();
    private JScrollPane chatScrollPane;
    private final HintTextField inputField = new HintTextField();
    private final HintTextField searchField = new HintTextField();
    private FlatButton sendButton;
    private IconButton attachButton;
    private IconButton micButton;
    private JPanel replyBar;
    private final JLabel replyLabel = new JLabel(" ");
    private final JLabel headerAvatar = new JLabel();
    private final JLabel nameLabel = new JLabel();
    private final JLabel subLabel = new JLabel();
    private DotsButton chatMenuButton;
    private final JLabel myStatusLabel = new JLabel();
    private JLabel myAvatarLabel;

    // =====================================================================
    // COSTRUTTORE
    // =====================================================================

    public NexusChatGUI() {
        super("NEXUS CHAT");
        setIconImage(LogoIcon.image(64));

        if (!doLogin()) {
            dispose();
            System.exit(0);
        }

        loadAvatars();
        setupGUI();
        AudioPlayer.host = chatMessagesPanel;
        initCalls();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdown();
            }
        });
        addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowGainedFocus(WindowEvent e) {
                markViewed();
            }
        });

        setupTray();
        updateMyStatus();
        refreshList();
        renderChat(true);
        startListener();
        flushPendingGroups();
        setVisible(true);
    }

    // =====================================================================
    // LOGIN (nickname + server + PIN obbligatorio)
    // =====================================================================

    private boolean doLogin() {
        String nick = "";
        String server = DEFAULT_HOST + ":" + DEFAULT_PORT;
        String message = null;
        String previousNick = null;
        int pinAttempts = 0;

        while (true) {
            LoginDialog dialog = new LoginDialog(nick, server, message);
            dialog.setVisible(true);

            if (!dialog.confirmed) {
                return false;
            }

            nick = dialog.nickname;
            server = dialog.server;
            String pin = dialog.pin;
            String pin2 = dialog.pin2;
            message = null;

            if (previousNick == null || !previousNick.equalsIgnoreCase(nick)) {
                pinAttempts = 0;
            }
            previousNick = nick;

            if (!NICK_PATTERN.matcher(nick).matches()) {
                message = "Nickname non valido (2-20 caratteri: lettere, numeri, . _ -)";
                continue;
            }

            String[] hp = parseHostPort(server);
            if (hp == null) {
                message = "Indirizzo server non valido (esempio: 10.200.6.59:5555)";
                continue;
            }

            Profile p = ProfileStore.load(nick);
            if (p == null) {
                p = new Profile(nick);
            }

            if (p.hasPin()) {
                if (!p.checkPin(pin)) {
                    pinAttempts++;
                    if (pinAttempts >= 3) {
                        JOptionPane.showMessageDialog(null,
                                "Troppi tentativi errati. L'applicazione verra' chiusa.",
                                "PIN errato", JOptionPane.ERROR_MESSAGE);
                        return false;
                    }
                    message = "PIN errato. Tentativi rimasti: " + (3 - pinAttempts);
                    continue;
                }
            } else {
                // PIN obbligatorio: al primo accesso va creato (e confermato)
                if (!PIN_PATTERN.matcher(pin).matches()) {
                    message = "Per entrare devi impostare un PIN di 4-8 cifre";
                    continue;
                }
                if (!pin.equals(pin2)) {
                    message = "I due PIN non coincidono";
                    continue;
                }
                p.setPin(pin);
            }

            String err = connectToServer(hp[0], Integer.parseInt(hp[1]), nick);
            if (err != null) {
                message = err;
                continue;
            }

            serverHost = hp[0];
            serverPort = Integer.parseInt(hp[1]);
            if (p.groups == null) p.groups = new LinkedHashMap<>();
            profile = p;
            myNickname = nick;
            try {
                ProfileStore.save(profile);
            } catch (IOException e) {
                // non bloccante: verra' ritentato ai salvataggi successivi
            }
            return true;
        }
    }

    private static String[] parseHostPort(String s) {
        s = s == null ? "" : s.trim();
        if (s.isEmpty()) {
            return new String[]{DEFAULT_HOST, String.valueOf(DEFAULT_PORT)};
        }
        int idx = s.lastIndexOf(':');
        if (idx < 0) {
            return new String[]{s, String.valueOf(DEFAULT_PORT)};
        }
        String host = s.substring(0, idx).trim();
        String portStr = s.substring(idx + 1).trim();
        if (host.isEmpty()) {
            return null;
        }
        try {
            int port = Integer.parseInt(portStr);
            if (port < 1 || port > 65535) {
                return null;
            }
            return new String[]{host, String.valueOf(port)};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // =====================================================================
    // CONNESSIONE AL SERVER
    // =====================================================================

    /** Esegue la connessione e l'handshake. Ritorna null se ok, altrimenti il messaggio d'errore. */
    private String connectToServer(String host, int port, String nick) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), 5000);
            s.setSoTimeout(5000); // evita blocchi infiniti durante l'handshake

            BufferedReader r = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter w = new PrintWriter(
                    new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8)), true);

            String richiesta = r.readLine();
            if (!"NICK?".equals(richiesta)) {
                closeQuietly(s);
                return "Risposta del server non valida.";
            }

            w.println("NICK|" + nick);

            String risposta = r.readLine();
            if (risposta == null) {
                closeQuietly(s);
                return "Connessione interrotta.";
            }
            if (!risposta.startsWith("OK|")) {
                closeQuietly(s);
                return risposta.startsWith("ERROR|") ? risposta.substring(6) : risposta;
            }

            s.setSoTimeout(0);
            socket = s;
            reader = r;
            writer = w;
            connected = true;
            return null;

        } catch (SocketTimeoutException e) {
            closeQuietly(s);
            return "Il server non risponde (timeout).";
        } catch (IOException e) {
            closeQuietly(s);
            return "Impossibile connettersi al server: " + e.getMessage();
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            if (s != null && !s.isClosed()) {
                s.close();
            }
        } catch (IOException ignore) {
            // niente da fare
        }
    }

    private void startListener() {
        Thread t = new Thread(new ServerListener(reader), "nexus-listener");
        t.setDaemon(true);
        t.start();
    }

    private void reconnect() {
        if (connected) {
            return;
        }
        String err = connectToServer(serverHost, serverPort, myNickname);
        if (err != null) {
            JOptionPane.showMessageDialog(this, err, "Riconnessione", JOptionPane.ERROR_MESSAGE);
            return;
        }
        updateMyStatus();
        startListener();
        refreshList();
        flushPendingGroups();
    }

    private void flushPendingGroups() {
        if (!connected || profile == null || profile.conversations == null) return;
        for (String key : new ArrayList<>(profile.conversations.keySet())) {
            if (isGroupKey(key)) flushContact(key);
        }
    }

    private void onConnectionLost() {
        connected = false;
        closeQuietly(socket);
                onlineUsers.clear();
        avatarSentTo.clear();
        incomingMedia.clear();
        if (calls != null) {
            calls.onConnectionLost();
        }
        updateMyStatus();
        refreshList();
    }

    private void disconnetti() {
        try {
            if (connected && writer != null) {
                writer.println("QUIT");
            }
        } catch (RuntimeException ignore) {
            // chiusura comunque
        }
        connected = false;
        closeQuietly(socket);
    }

    private void shutdown() {
        if (recording) {
            stopRecording(false);
        }
                AudioPlayer.stop();
        if (calls != null) {
            calls.shutdown();
        }
        saveProfile();
        sendQueue.shutdownNow();
        disconnetti();
        if (trayIcon != null) {
            SystemTray.getSystemTray().remove(trayIcon);
        }
        dispose();
        System.exit(0);
    }

    /** Scrive sul socket (da qualunque thread). Nessuna finestra di dialogo. */
    private boolean transmit(String target, String payload) {
        PrintWriter w = writer;
        if (!connected || w == null) {
            return false;
        }
        if (isGroupKey(target)) {
            w.println("GMSG|" + groupIdFromKey(target) + "|" + payload);
        } else {
            w.println("MSG|" + target + "|" + payload);
        }
        if (w.checkError()) {
            SwingUtilities.invokeLater(() -> {
                if (connected) {
                    onConnectionLost();
                }
            });
            return false;
        }
        return true;
    }

    private boolean sendRaw(String line) {
        PrintWriter w = writer;
        if (!connected || w == null) return false;
        w.println(line);
        if (w.checkError()) {
            SwingUtilities.invokeLater(() -> { if (connected) onConnectionLost(); });
            return false;
        }
        return true;
    }

    // =====================================================================
    // RICEZIONE DAL SERVER
    // =====================================================================

    private class ServerListener implements Runnable {

        private final BufferedReader in;

        ServerListener(BufferedReader in) {
            this.in = in;
        }

        @Override
        public void run() {
            try {
                String line;
                while ((line = in.readLine()) != null) {
                    try {
                        handleServerLine(line);
                    } catch (RuntimeException ex) {
                        // una riga malformata non deve far morire il thread
                        ex.printStackTrace();
                    }
                }
            } catch (IOException e) {
                // socket chiuso o errore di rete
            }

            SwingUtilities.invokeLater(() -> {
                if (reader == in && connected) {
                    onConnectionLost();
                    JOptionPane.showMessageDialog(NexusChatGUI.this,
                            "Connessione al server interrotta.\nPuoi riconnetterti dal menu in alto a sinistra.",
                            "NEXUS CHAT", JOptionPane.WARNING_MESSAGE);
                }
            });
        }
    }

    private void handleServerLine(String response) {
        if (response.startsWith("LIST|")) {
            final String raw = response.substring(5);
            SwingUtilities.invokeLater(() -> updateOnlineUsers(raw));

        } else if (response.startsWith("FROM|")) {
            String[] parts = response.split("\\|", 3);
            if (parts.length == 3) {
                final String sender = parts[1];
                                final String payload = parts[2];
                CallManager cm = calls;
                if (cm != null && cm.onMedia(sender, payload)) {
                    return; // audio/video di una chiamata: gestito qui, fuori dal thread grafico
                }
                SwingUtilities.invokeLater(() -> onIncoming(sender, payload));
            }

        } else if (response.startsWith("GFROM|")) {
            String[] parts = response.split("\\|", 4);
            if (parts.length == 4) {
                final String groupId = parts[1];
                final String sender = parts[2];
                final String payload = parts[3];
                SwingUtilities.invokeLater(() -> onIncomingGroup(groupId, sender, payload));
            }

        } else if (response.startsWith("GINFO|")) {
            String[] parts = response.split("\\|", 7);
            if (parts.length == 7) {
                final String[] info = parts;
                SwingUtilities.invokeLater(() -> applyGroupInfo(info));
            }

        } else if (response.startsWith("ERROR|")) {
            final String msg = response.substring(6);
            SwingUtilities.invokeLater(() ->
                    JOptionPane.showMessageDialog(this, msg, "Errore dal server", JOptionPane.ERROR_MESSAGE));
        }
    }

    private void onIncomingGroup(String groupId, String author, String payload) {
        String key = groupKey(groupId);
        incomingGroupAuthor = author;
        try {
            onIncoming(key, payload);
        } finally {
            incomingGroupAuthor = null;
        }
    }

    private void applyGroupInfo(String[] p) {
        try {
            String id = p[1];
            String name = decode64(p[2]);
            GroupInfo g = profile.groups.get(id);
            if (g == null) g = new GroupInfo(id, name);
            g.name = name;
            g.creator = decode64(p[4]);
            g.members.clear();
            g.admins.clear();
            String members = decode64(p[5]);
            String admins = decode64(p[6]);
            for (String n : members.split(",")) if (!n.isBlank()) g.members.add(lower(n));
            for (String n : admins.split(",")) if (!n.isBlank()) g.admins.add(lower(n));
            g.photo = p[3].isEmpty() ? null : Base64.getDecoder().decode(p[3]);
            profile.groups.put(id, g);
            String key = groupKey(id);
            Conversation c = profile.conversations.get(key);
            if (c == null) {
                c = new Conversation(key);
                profile.conversations.put(key, c);
            }
            if (g.photo != null) {
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(g.photo));
                if (image != null) AVATARS.put(key, fit(image, 256, 256));
            }
            saveProfile();
            refreshList();
            if (key.equals(selectedKey)) {
                updateHeader();
                renderChat(false);
            }
        } catch (Exception ex) {
            System.err.println("Dati gruppo non validi: " + ex.getMessage());
        }
    }

    private static String decode64(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static boolean isGroupKey(String key) {
        return key != null && key.startsWith("group:");
    }

    private static String groupKey(String id) {
        return "group:" + id;
    }

    private static String groupIdFromKey(String key) {
        return key.substring("group:".length());
    }

    private String groupName(String key) {
        if (!isGroupKey(key)) return nicknameOf(key);
        GroupInfo g = profile.groups.get(groupIdFromKey(key));
        return g == null ? "Gruppo" : g.name;
    }

    private String authorFor(String conversationKey) {
        return isGroupKey(conversationKey) && incomingGroupAuthor != null
                ? incomingGroupAuthor : conversationKey;
    }

    private void updateOnlineUsers(String rawData) {
        Set<String> before = new HashSet<>(onlineUsers.keySet());
        onlineUsers.clear();

        if (!rawData.isEmpty()) {
            for (String entry : rawData.split(";")) {
                entry = entry.trim();
                if (entry.isEmpty()) {
                    continue;
                }
                String[] details = entry.split(",", 2);
                String nickname = details[0].trim();
                String ip = details.length == 2 ? details[1].trim() : "";

                if (nickname.isEmpty() || nickname.equalsIgnoreCase(myNickname)) {
                    continue; // non mostra se stessi
                }

                String key = nickname.toLowerCase(Locale.ROOT);
                onlineUsers.put(key, new UserItem(nickname, ip, true, null));

                Conversation c = profile.conversations.get(key);
                if (c != null) {
                    c.lastIp = ip;
                    c.nickname = nickname;
                }
            }
        }

        avatarSentTo.retainAll(onlineUsers.keySet());
        if (calls != null) {
            calls.checkPeerOnline(onlineUsers.keySet());
        }        refreshList();

        // contatti appena tornati online: consegna i messaggi in attesa e la foto profilo
        for (String key : new ArrayList<>(onlineUsers.keySet())) {
            if (!before.contains(key)) {
                onContactOnline(key);
            }
        }
    }

    private void onContactOnline(String key) {
        Conversation c = profile.conversations.get(key);
        UserItem u = onlineUsers.get(key);
        if (u == null || (c != null && c.blocked)) {
            return;
        }
        if (profile.avatar != null && avatarSentTo.add(key)) {
            sendAvatarTo(u.nickname);
        }
        flushContact(key);
    }

    // =====================================================================
    // MESSAGGI IN ARRIVO
    // =====================================================================

    private void onIncoming(String sender, String payload) {
        String key = lower(sender);
        if (key.equals(lower(myNickname))) {
            return;
        }

        Conversation existing = profile.conversations.get(key);
        if (existing != null && existing.blocked) {
            return; // contatto bloccato: ignorato
        }

        String[] p = payload.split(SEP, -1);
        String type = p[0];
        if ("M".equals(type) && p.length >= 8) {
            incomingText(sender, p);
        } else if ("M".equals(type) && p.length == 3) {
            // formato della versione precedente: M|id|testo
            incomingLegacy(sender, p[1], p[2]);
        } else if ("C".equals(type) && p.length >= 12) {
            incomingChunk(sender, p);
        } else if ("E".equals(type) && p.length >= 3) {
            incomingEdit(sender, p[1], p[2]);
        } else if ("D".equals(type) && p.length >= 2) {
            incomingDelete(sender, p[1]);
        } else if ("R".equals(type) && p.length >= 2) {
            incomingReceipt(sender, p[1]);
                } else if ("P".equals(type) && p.length >= 2) {
            incomingAvatar(sender, p[1]);
        } else if ("K".equals(type) && p.length >= 3) {
            if (calls != null) {
                calls.onSignal(sender, p);
            }
        } else if (("A".equals(type) || "V".equals(type)) && p.length >= 3) {
            // audio/video fuori chiamata: ignorato
        } else {
            // client "vecchio": messaggio semplice senza id
            incomingLegacy(sender, newId(), payload);
        }
    }

    private void incomingLegacy(String sender, String id, String rawText) {
        String text = clean(rawText);
        if (text.isEmpty() || !ID_PATTERN.matcher(id).matches()) {
            return;
        }
        acceptMessage(sender, new ChatMessage(id, authorFor(sender), text, false));
    }

    private void incomingText(String sender, String[] p) {
        String id = p[1];
        if (!ID_PATTERN.matcher(id).matches()) {
            return;
        }
        String text = clean(p[7]);
        if (text.isEmpty()) {
            return;
        }
        ChatMessage m = new ChatMessage(id, authorFor(sender), text, false);
        m.time = parseTime(p[2]);
        fillReply(m, p[3], p[4], p[5], p[6]);
        acceptMessage(sender, m);
    }

    private void incomingChunk(String sender, String[] p) {
        // C, id, time, kind, name, replyId, replySender, replyText, fwd, idx, total, dati
        String id = p[1];
        if (!ID_PATTERN.matcher(id).matches()) {
            return;
        }
        int idx;
        int total;
        try {
            idx = Integer.parseInt(p[9]);
            total = Integer.parseInt(p[10]);
        } catch (NumberFormatException e) {
            return;
        }
        if (total < 1 || total > MAX_CHUNKS || idx < 0 || idx >= total) {
            return;
        }

        String key = lower(sender);
        Conversation ex = profile.conversations.get(key);
        if (ex != null && findMessage(ex, id) != null) {
            return; // duplicato
        }

        String mk = key + "|" + id;
        IncomingMedia im = incomingMedia.get(mk);
        if (im == null || idx == 0) {
            if (idx != 0) {
                return; // manca l'inizio
            }
            im = new IncomingMedia(total);
            incomingMedia.put(mk, im);
        }
        if (im.parts.length != total) {
            return;
        }
        if (im.parts[idx] == null) {
            im.received++;
        }
        im.parts[idx] = p[11];
        if (im.received < total) {
            return;
        }
        incomingMedia.remove(mk);

        StringBuilder sb = new StringBuilder();
        for (String part : im.parts) {
            sb.append(part);
        }
        byte[] data;
        try {
            data = Base64.getDecoder().decode(sb.toString());
        } catch (IllegalArgumentException e) {
            return;
        }
        if (data.length > MAX_FILE_BYTES) {
            return;
        }

        String name = sanitizeName(p[4]);
        String stored = id + "_" + name;
        try {
            Files.createDirectories(mediaDir());
            Files.write(mediaDir().resolve(stored), data);
        } catch (IOException e) {
            return;
        }

        ChatMessage m = new ChatMessage(id, authorFor(sender), "", false);
        m.time = parseTime(p[2]);
        fillReply(m, p[5], p[6], p[7], p[8]);
        m.mediaKind = kindOf(name);     // ricalcolato qui: non mi fido del tipo dichiarato
        m.mediaFile = stored;
        m.mediaName = name;
        acceptMessage(sender, m);
    }

    private static void fillReply(ChatMessage m, String rId, String rSender, String rText, String fwd) {
        m.forwarded = "1".equals(fwd);
        if (ID_PATTERN.matcher(rId).matches()) {
            m.replyId = rId;
            m.replySender = ellipsizeChars(clean(rSender), 20);
            m.replyText = ellipsizeChars(clean(rText), 60);
        }
    }

    /** Inserisce un messaggio ricevuto nella chat giusta e avvisa l'utente. */
    private void acceptMessage(String sender, ChatMessage m) {
        String key = lower(sender);
        Conversation c = getConv(sender, true);

        if (findMessage(c, m.id) != null) {
            return; // duplicato
        }

        c.deleted = false; // un nuovo messaggio fa ricomparire la chat eliminata
        UserItem u = onlineUsers.get(key);
        if (u != null) {
            c.lastIp = u.ip;
        }
        if (!isGroupKey(key)) m.sender = c.nickname;
        m.mine = false;
        m.needsReceipt = !isGroupKey(key);

        boolean viewing = key.equals(selectedKey) && viewOf(c) == currentView;
        boolean seenNow = viewing && isActive();
        m.seen = seenNow;
        c.messages.add(m);

        if (viewing) {
            c.unread = 0;
        } else {
            c.unread++;
        }

        saveProfile();
        refreshList();
        if (viewing) {
            renderChat(true);
        }
        if (seenNow && !isGroupKey(key)) {
            sendReceipts(c);
        } else if (!seenNow) {
            String from = isGroupKey(key) ? groupName(key) : c.nickname;
            String shown = isGroupKey(key) ? authorFor(key) + ": " + describe(m) : describe(m);
            notifyIncoming(from, shown);
        }
    }

    private void incomingEdit(String sender, String id, String newText) {
        String key = lower(sender);
        Conversation c = profile.conversations.get(key);
        if (c == null) {
            return;
        }
        ChatMessage m = findMessage(c, id);
        String t = clean(newText);
        if (m == null || m.mine || m.deleted || m.hasMedia() || t.isEmpty()) {
            return; // un contatto puo' modificare solo i PROPRI messaggi di testo
        }
        m.text = t;
        m.edited = true;
        saveProfile();
        refreshList();
        if (key.equals(selectedKey)) {
            renderChat(false);
        }
    }

    private void incomingDelete(String sender, String id) {
        String key = lower(sender);
        Conversation c = profile.conversations.get(key);
        if (c == null) {
            return;
        }
        ChatMessage m = findMessage(c, id);
        if (m == null || m.mine) {
            return;
        }
        deleteMediaFile(m);
        m.deleted = true;
        m.text = "";
        m.mediaKind = null;
        saveProfile();
        refreshList();
        if (key.equals(selectedKey)) {
            renderChat(false);
        }
    }

    private void incomingReceipt(String sender, String ids) {
        String key = lower(sender);
        Conversation c = profile.conversations.get(key);
        if (c == null) {
            return;
        }
        boolean changed = false;
        for (String id : ids.split(",")) {
            ChatMessage m = findMessage(c, id.trim());
            if (m != null && m.mine && m.status != STATUS_READ) {
                m.status = STATUS_READ;
                changed = true;
            }
        }
        if (changed) {
            saveProfile();
            if (key.equals(selectedKey)) {
                renderChat(false);
            }
        }
    }

    private void incomingAvatar(String sender, String b64) {
        String key = lower(sender);
        if (b64.isEmpty()) {
            AVATARS.remove(key);
            profile.contactAvatars.remove(key);
        } else {
            if (b64.length() > 200000) {
                return;
            }
            byte[] data;
            try {
                data = Base64.getDecoder().decode(b64);
            } catch (IllegalArgumentException e) {
                return;
            }
            BufferedImage bi = decodeImage(data);
            if (bi == null || bi.getWidth() > 1024 || bi.getHeight() > 1024) {
                return;
            }
            AVATARS.put(key, bi);
            profile.contactAvatars.put(key, data);
        }
        saveProfile();
        refreshList();
    }

    private static ChatMessage findMessage(Conversation c, String id) {
        for (ChatMessage m : c.messages) {
            if (m.id != null && m.id.equals(id)) {
                return m;
            }
        }
        return null;
    }

    // =====================================================================
    // INVIO / CODA / CONFERME DI LETTURA
    // =====================================================================

    /** Controlla che si possa scrivere nella chat selezionata e la crea se serve. */
    private Conversation prepareOutgoing() {
        if (selectedKey == null) {
            JOptionPane.showMessageDialog(this, "Seleziona prima un contatto dalla lista!");
            return null;
        }
        Conversation existing = selectedConv();
        if (existing != null && (existing.blocked || existing.deleted)) {
            return null;
        }
        UserItem online = onlineUsers.get(selectedKey);
        String nick = isGroupKey(selectedKey) ? selectedKey
                : (online != null ? online.nickname : nicknameOf(selectedKey));
        Conversation c = getConv(nick, true);
        if (online != null) {
            c.lastIp = online.ip;
        }
        return c;
    }

    private void applyReply(ChatMessage m) {
        if (replyTo != null) {
            m.replyId = replyTo.id;
            m.replySender = replyTo.mine ? myNickname : replyTo.sender;
            m.replyText = ellipsizeChars(clean(describe(replyTo)), 60);
        }
    }

    private void afterQueued(Conversation c) {
        clearReply();
        saveProfile();
        refreshList();
        renderChat(true);
        flushContact(lower(c.nickname));
    }

    private void sendMessage() {
        String text = clean(inputField.getText());
        if (text.isEmpty()) {
            return;
        }
        Conversation c = prepareOutgoing();
        if (c == null) {
            return;
        }
        ChatMessage m = new ChatMessage(newId(), myNickname, text, true);
        m.status = STATUS_PENDING;
        applyReply(m);
        c.messages.add(m);
        inputField.setText("");
        afterQueued(c);
    }

    /** Mette in coda un allegato (foto, GIF, video, audio, file). */
    private void queueMedia(Path src, String displayName) {
        Conversation c = prepareOutgoing();
        if (c == null) {
            return;
        }
        String name = sanitizeName(displayName);
        String id = newId();
        String stored = id + "_" + name;
        try {
            Files.createDirectories(mediaDir());
            Files.copy(src, mediaDir().resolve(stored), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Impossibile leggere il file: " + e.getMessage(),
                    "Allegato", JOptionPane.ERROR_MESSAGE);
            return;
        }
        ChatMessage m = new ChatMessage(id, myNickname, "", true);
        m.status = STATUS_PENDING;
        m.mediaKind = kindOf(name);
        m.mediaFile = stored;
        m.mediaName = name;
        applyReply(m);
        c.messages.add(m);
        afterQueued(c);
    }

    private void attachFile() {
        if (selectedKey == null) {
            return;
        }
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Scegli foto, GIF, video o file (max 8 MB)");
        fc.addChoosableFileFilter(new FileNameExtensionFilter("Foto e GIF", "png", "jpg", "jpeg", "bmp", "gif"));
        fc.addChoosableFileFilter(new FileNameExtensionFilter("Video", "mp4", "mov", "avi", "mkv", "webm", "m4v"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File f = fc.getSelectedFile();
        if (f == null || !f.isFile()) {
            return;
        }
        if (f.length() > MAX_FILE_BYTES) {
            JOptionPane.showMessageDialog(this,
                    "Il file supera il limite di " + (MAX_FILE_BYTES / (1024 * 1024)) + " MB.",
                    "Allegato troppo grande", JOptionPane.WARNING_MESSAGE);
            return;
        }
        queueMedia(f.toPath(), f.getName());
    }

    /** Costruisce le righe da spedire per un messaggio (una sola per il testo, a pezzi per gli allegati). */
    private List<String> payloadsFor(ChatMessage m) throws IOException {
        List<String> out = new ArrayList<>();
        String rId = nz(m.replyId);
        String rS = nz(m.replySender);
        String rT = nz(m.replyText);
        String fwd = m.forwarded ? "1" : "0";

        if (m.mediaKind == null) {
            out.add("M" + SEP + m.id + SEP + m.time + SEP + rId + SEP + rS + SEP + rT + SEP + fwd + SEP + m.text);
        } else {
            byte[] data = Files.readAllBytes(mediaDir().resolve(m.mediaFile));
            String b64 = Base64.getEncoder().encodeToString(data);
            int total = Math.max(1, (b64.length() + CHUNK_CHARS - 1) / CHUNK_CHARS);
            for (int i = 0; i < total; i++) {
                String chunk = b64.substring(i * CHUNK_CHARS, Math.min(b64.length(), (i + 1) * CHUNK_CHARS));
                out.add("C" + SEP + m.id + SEP + m.time + SEP + m.mediaKind + SEP + nz(m.mediaName) + SEP
                        + rId + SEP + rS + SEP + rT + SEP + fwd + SEP + i + SEP + total + SEP + chunk);
            }
        }
        return out;
    }

    private static boolean hasWork(Conversation c) {
        if (!c.outbox().isEmpty()) {
            return true;
        }
        for (ChatMessage m : c.messages) {
            if (m.mine && m.status == STATUS_PENDING && !m.deleted) {
                return true;
            }
        }
        return false;
    }

    /**
     * Spedisce, se il contatto e' online, tutto cio' che e' in attesa:
     * prima modifiche/eliminazioni, poi i messaggi, poi le conferme di lettura.
     */
    private void flushContact(final String key) {
        final Conversation c = profile.conversations.get(key);
        final UserItem u = onlineUsers.get(key);
        if (c == null || (!isGroupKey(key) && u == null) || !connected || c.blocked || flushing.contains(key)) {
            return;
        }
        final String target = isGroupKey(key) ? key : u.nickname;
        final List<String> ctrl = new ArrayList<>(c.outbox());
        final List<ChatMessage> todo = new ArrayList<>();
        for (ChatMessage m : c.messages) {
            if (m.mine && m.status == STATUS_PENDING && !m.deleted) {
                todo.add(m.copy());
            }
        }
        if (ctrl.isEmpty() && todo.isEmpty()) {
            sendReceipts(c);
            return;
        }

        flushing.add(key);
        sendQueue.submit(() -> {
            int ctrlSent = 0;
            boolean ok = true;
            for (String p : ctrl) {
                if (!transmit(target, p)) {
                    ok = false;
                    break;
                }
                ctrlSent++;
            }
            if (ok) {
                for (ChatMessage m : todo) {
                    List<String> payloads;
                    try {
                        payloads = payloadsFor(m);
                    } catch (IOException ex) {
                        payloads = null; // allegato sparito dal disco: lo salto
                    }
                    if (payloads != null) {
                        for (String pl : payloads) {
                            if (!transmit(target, pl)) {
                                ok = false;
                                break;
                            }
                        }
                    }
                    if (!ok) {
                        break;
                    }
                    final String id = m.id;
                    SwingUtilities.invokeLater(() -> markSent(key, id));
                }
            }
            final int cs = ctrlSent;
            SwingUtilities.invokeLater(() -> {
                List<String> ob = c.outbox();
                ob.subList(0, Math.min(cs, ob.size())).clear();
                saveProfile();
                flushing.remove(key);
                if (connected && (isGroupKey(key) || onlineUsers.containsKey(key)) && hasWork(c)) {
                    flushContact(key);
                } else {
                    sendReceipts(c);
                }
            });
        });
    }

    private void markSent(String key, String id) {
        Conversation c = profile.conversations.get(key);
        if (c == null) {
            return;
        }
        ChatMessage m = findMessage(c, id);
        if (m != null && m.status == STATUS_PENDING) {
            m.status = STATUS_SENT;
            saveProfile();
            if (key.equals(selectedKey)) {
                renderChat(false);
            }
        }
    }

    /** Segna come viste le chat aperte e invia le conferme di lettura. */
    private void markViewed() {
        Conversation c = selectedConv();
        if (c == null || viewOf(c) != currentView || !isActive()) {
            return;
        }
        boolean changed = false;
        for (ChatMessage m : c.messages) {
            if (!m.mine && m.needsReceipt && !m.seen) {
                m.seen = true;
                changed = true;
            }
        }
        if (c.unread > 0) {
            c.unread = 0;
            changed = true;
        }
        if (changed) {
            saveProfile();
            userJList.repaint();
            updateTitle();
        }
        sendReceipts(c);
    }

    private void sendReceipts(Conversation c) {
        if (profile.noReceipts || !connected || c == null || c.blocked || isGroupKey(lower(c.nickname))) {
            return;
        }
        UserItem u = onlineUsers.get(lower(c.nickname));
        if (u == null) {
            return;
        }
        final List<ChatMessage> list = new ArrayList<>();
        StringBuilder ids = new StringBuilder();
        for (ChatMessage m : c.messages) {
            if (!m.mine && m.needsReceipt && m.seen) {
                if (ids.length() > 0) {
                    ids.append(',');
                }
                ids.append(m.id);
                list.add(m);
            }
        }
        if (list.isEmpty()) {
            return;
        }
        for (ChatMessage m : list) {
            m.needsReceipt = false;
        }
        saveProfile();
        final String payload = "R" + SEP + ids;
        final String target = u.nickname;
        sendQueue.submit(() -> {
            if (!transmit(target, payload)) {
                SwingUtilities.invokeLater(() -> {
                    for (ChatMessage m : list) {
                        m.needsReceipt = true;
                    }
                });
            }
        });
    }

    // =====================================================================
    // MODIFICA / ELIMINAZIONE / RISPOSTA / INOLTRO
    // =====================================================================

    private void editMessage(Conversation c, ChatMessage m) {
        Object res = JOptionPane.showInputDialog(this, "Modifica il messaggio:", "Modifica messaggio",
                JOptionPane.PLAIN_MESSAGE, null, null, m.text);
        if (res == null) {
            return;
        }
        String nuovo = clean(res.toString());
        if (nuovo.isEmpty() || nuovo.equals(m.text)) {
            return;
        }
        m.text = nuovo;
        if (m.status != STATUS_PENDING) {
            // il contatto l'ha gia' ricevuto: la modifica parte ora (o appena torna online)
            m.edited = true;
            c.outbox().add("E" + SEP + m.id + SEP + nuovo);
        }
        saveProfile();
        refreshList();
        renderChat(false);
        flushContact(lower(c.nickname));
    }

    private void deleteForAll(Conversation c, ChatMessage m) {
        int r = JOptionPane.showConfirmDialog(this, "Eliminare il messaggio per tutti?",
                "Elimina messaggio", JOptionPane.YES_NO_OPTION);
        if (r != JOptionPane.YES_OPTION) {
            return;
        }
        deleteMediaFile(m);
        if (m.status == STATUS_PENDING) {
            c.messages.remove(m);          // mai partito: basta toglierlo
        } else {
            m.deleted = true;
            m.text = "";
            m.mediaKind = null;
            c.outbox().add("D" + SEP + m.id);
        }
        saveProfile();
        refreshList();
        renderChat(false);
        flushContact(lower(c.nickname));
    }

    private void deleteForMe(Conversation c, ChatMessage m) {
        deleteMediaFile(m);
        c.messages.remove(m);
        saveProfile();
        refreshList();
        renderChat(false);
    }

    private void deleteMediaFile(ChatMessage m) {
        if (m.mediaFile != null) {
            THUMBS.remove(m.mediaFile);
            try {
                Files.deleteIfExists(mediaDir().resolve(m.mediaFile));
            } catch (IOException ignore) {
                // niente da fare
            }
        }
    }

    private void setReply(ChatMessage m) {
        replyTo = m;
        String who = m.mine ? "te stesso" : m.sender;
        replyLabel.setText("Rispondi a " + who + ":  " + ellipsizeChars(clean(describe(m)), 70));
        replyBar.setVisible(true);
        replyBar.getParent().revalidate();
        if (inputField.isEnabled()) {
            inputField.requestFocusInWindow();
        }
    }

    private void clearReply() {
        replyTo = null;
        if (replyBar != null) {
            replyBar.setVisible(false);
            if (replyBar.getParent() != null) {
                replyBar.getParent().revalidate();
            }
        }
    }

    private void forwardMessage(ChatMessage m) {
        List<String> keys = new ArrayList<>();
        DefaultListModel<String> model = new DefaultListModel<>();
        for (Map.Entry<String, UserItem> en : onlineUsers.entrySet()) {
            Conversation cv = profile.conversations.get(en.getKey());
            if (cv != null && (cv.blocked || cv.deleted)) {
                continue;
            }
            keys.add(en.getKey());
            model.addElement(en.getValue().nickname + "  (online)");
        }
        for (Map.Entry<String, Conversation> en : profile.conversations.entrySet()) {
            Conversation cv = en.getValue();
            if (keys.contains(en.getKey()) || cv.blocked || cv.deleted) {
                continue;
            }
            keys.add(en.getKey());
            model.addElement(cv.nickname + "  (offline)");
        }
        if (keys.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Non ci sono contatti a cui inoltrare.");
            return;
        }

        JList<String> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        JScrollPane sp = new JScrollPane(list);
        sp.setPreferredSize(new Dimension(280, 220));
        int r = JOptionPane.showConfirmDialog(this, new Object[]{"Inoltra a (puoi sceglierne piu' di uno):", sp},
                "Inoltra messaggio", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (r != JOptionPane.OK_OPTION) {
            return;
        }

        for (int idx : list.getSelectedIndices()) {
            String key = keys.get(idx);
            String nick = nicknameOf(key);

            ChatMessage f = new ChatMessage(newId(), myNickname, m.text, true);
            f.status = STATUS_PENDING;
            f.forwarded = true;
            if (m.hasMedia()) {
                try {
                    String stored = f.id + "_" + sanitizeName(m.mediaName);
                    Files.copy(mediaDir().resolve(m.mediaFile), mediaDir().resolve(stored),
                            StandardCopyOption.REPLACE_EXISTING);
                    f.text = "";
                    f.mediaKind = m.mediaKind;
                    f.mediaFile = stored;
                    f.mediaName = m.mediaName;
                } catch (IOException e) {
                    continue; // allegato non piu' disponibile
                }
            }
            getConv(nick, true).messages.add(f);
        }

        saveProfile();
        refreshList();
        renderChat(false);
        for (int idx : list.getSelectedIndices()) {
            flushContact(keys.get(idx));
        }
    }

    // =====================================================================
    // FOTO PROFILO
    // =====================================================================

    private void loadAvatars() {
        AVATARS.clear();
        BufferedImage mine = decodeImage(profile.avatar);
        if (mine != null) {
            AVATARS.put(lower(myNickname), mine);
        }
        for (Map.Entry<String, byte[]> en : profile.contactAvatars.entrySet()) {
            BufferedImage bi = decodeImage(en.getValue());
            if (bi != null) {
                AVATARS.put(en.getKey(), bi);
            }
        }
        if (profile.groups != null) {
            for (GroupInfo g : profile.groups.values()) {
                BufferedImage bi = decodeImage(g.photo);
                if (bi != null) AVATARS.put(groupKey(g.id), fit(bi, 256, 256));
            }
        }
    }

    private static BufferedImage decodeImage(byte[] b) {
        if (b == null || b.length == 0) {
            return null;
        }
        try {
            return ImageIO.read(new ByteArrayInputStream(b));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void chooseAvatar() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Scegli la tua foto profilo");
        fc.setFileFilter(new FileNameExtensionFilter("Immagini", "png", "jpg", "jpeg", "bmp", "gif"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        try {
            BufferedImage src = ImageIO.read(fc.getSelectedFile());
            if (src == null) {
                JOptionPane.showMessageDialog(this, "Formato immagine non supportato.",
                        "Foto profilo", JOptionPane.ERROR_MESSAGE);
                return;
            }
            int side = Math.min(src.getWidth(), src.getHeight());
            BufferedImage square = src.getSubimage((src.getWidth() - side) / 2, (src.getHeight() - side) / 2,
                    side, side);
            BufferedImage small = scaleTo(square, AVATAR_SIZE, AVATAR_SIZE);

            BufferedImage rgb = new BufferedImage(AVATAR_SIZE, AVATAR_SIZE, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, AVATAR_SIZE, AVATAR_SIZE);
            g.drawImage(small, 0, 0, null);
            g.dispose();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(rgb, "jpg", bos);

            profile.avatar = bos.toByteArray();
            AVATARS.put(lower(myNickname), rgb);
            saveProfile();
            myAvatarLabel.setIcon(new AvatarIcon(myNickname, 36, -1));
            avatarSentTo.clear();
            for (UserItem u : onlineUsers.values()) {
                Conversation cv = profile.conversations.get(u.key());
                if (cv == null || !cv.blocked) {
                    avatarSentTo.add(u.key());
                    sendAvatarTo(u.nickname);
                }
            }
            refreshList();
        } catch (IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(this, "Impossibile leggere l'immagine: " + e.getMessage(),
                    "Foto profilo", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void removeAvatar() {
        profile.avatar = null;
        AVATARS.remove(lower(myNickname));
        saveProfile();
        myAvatarLabel.setIcon(new AvatarIcon(myNickname, 36, -1));
        for (UserItem u : onlineUsers.values()) {
            final String target = u.nickname;
            final String payload = "P" + SEP;
            sendQueue.submit(() -> {
                transmit(target, payload);
            });
        }
        refreshList();
    }

    private void sendAvatarTo(final String nick) {
        byte[] a = profile.avatar;
        if (a == null) {
            return;
        }
        final String payload = "P" + SEP + Base64.getEncoder().encodeToString(a);
        sendQueue.submit(() -> {
            transmit(nick, payload);
        });
    }

    // =====================================================================
    // MESSAGGI VOCALI
    // =====================================================================

    private void toggleRecording() {
        if (recording) {
            stopRecording(true);
            return;
        }
        Conversation ex = selectedConv();
        if (selectedKey == null || (ex != null && (ex.blocked || ex.deleted))) {
            return;
        }

        Path tmp = null;
        try {
            tmp = Files.createTempFile("nexus_rec_", ".wav");
            AudioFormat fmt = new AudioFormat(16000f, 16, 1, true, false);
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, fmt);
            if (!AudioSystem.isLineSupported(info)) {
                Files.deleteIfExists(tmp);
                JOptionPane.showMessageDialog(this, "Nessun microfono disponibile.",
                        "Messaggio vocale", JOptionPane.ERROR_MESSAGE);
                return;
            }
            final TargetDataLine line = (TargetDataLine) AudioSystem.getLine(info);
            line.open(fmt);
            line.start();

            final Path out = tmp;
            micLine = line;
            recSend = true;
            recStart = System.currentTimeMillis();
            recording = true;

            Thread t = new Thread(() -> {
                try {
                    AudioSystem.write(new AudioInputStream(line), AudioFileFormat.Type.WAVE, out.toFile());
                } catch (IOException ignore) {
                    // registrazione interrotta
                }
                SwingUtilities.invokeLater(() -> finishRecording(out));
            }, "nexus-recorder");
            t.setDaemon(true);
            t.start();

            micButton.setKind(IconButton.STOP);
            updateInputState();
            recTimer = new javax.swing.Timer(250, e -> {
                long s = (System.currentTimeMillis() - recStart) / 1000;
                inputField.setHint(String.format("Registrazione %d:%02d   -   clicca il microfono per inviare, ESC per annullare",
                        s / 60, s % 60));
                if (s >= MAX_REC_SECONDS) {
                    stopRecording(true);
                }
            });
            recTimer.setInitialDelay(0);
            recTimer.start();

        } catch (LineUnavailableException | IOException | RuntimeException e) {
            recording = false;
            try {
                if (tmp != null) {
                    Files.deleteIfExists(tmp);
                }
            } catch (IOException ignore) {
                // niente da fare
            }
            JOptionPane.showMessageDialog(this, "Impossibile usare il microfono: " + e.getMessage(),
                    "Messaggio vocale", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stopRecording(boolean send) {
        if (!recording) {
            return;
        }
        recSend = send;
        recording = false;
        if (recTimer != null) {
            recTimer.stop();
        }
        TargetDataLine l = micLine;
        if (l != null) {
            l.stop();
            l.close();
        }
        micButton.setKind(IconButton.MIC);
        updateInputState();
    }

    private void finishRecording(Path tmp) {
        try {
            long ms = System.currentTimeMillis() - recStart;
            if (recSend && ms >= 800 && Files.size(tmp) > 2000 && Files.size(tmp) <= MAX_FILE_BYTES) {
                String name = "vocale_" + new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date()) + ".wav";
                queueMedia(tmp, name);
            }
        } catch (IOException ignore) {
            // niente da fare
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignore) {
                // niente da fare
            }
        }
    }

    // =====================================================================
    // NOTIFICHE
    // =====================================================================

    private void setupTray() {
        if (!SystemTray.isSupported()) {
            return;
        }
        try {
            trayIcon = new TrayIcon(LogoIcon.image(32), "NEXUS CHAT");
            trayIcon.setImageAutoSize(true);
            trayIcon.addActionListener(e -> bringToFront());
            SystemTray.getSystemTray().add(trayIcon);
        } catch (AWTException | RuntimeException e) {
            trayIcon = null;
        }
    }

    private void bringToFront() {
        setVisible(true);
        setState(Frame.NORMAL);
        toFront();
        requestFocus();
    }

    private void notifyIncoming(String from, String text) {
        if (profile.noNotify) {
            return;
        }
        Toolkit.getDefaultToolkit().beep();
        String shown = ellipsizeChars(text, 80);
        if (trayIcon != null) {
            trayIcon.displayMessage(from, shown, TrayIcon.MessageType.INFO);
        } else {
            Toast.show(from, shown);
        }
    }

    private void updateTitle() {
        int total = 0;
        for (Conversation c : profile.conversations.values()) {
            if (!c.blocked && !c.deleted) {
                total += c.unread;
            }
        }
        setTitle(total > 0 ? "NEXUS CHAT (" + total + ")" : "NEXUS CHAT");
    }

    // =====================================================================
    // GESTIONE CHAT (archivia / blocca / elimina)
    // =====================================================================

    private static View viewOf(Conversation c) {
        if (c == null) {
            return View.CHAT;
        }
        if (c.deleted) {
            return View.ELIMINATE;
        }
        if (c.blocked) {
            return View.BLOCCATE;
        }
        if (c.archived) {
            return View.ARCHIVIATE;
        }
        return View.CHAT;
    }

    private Conversation getConv(String nick, boolean create) {
        String key = nick.toLowerCase(Locale.ROOT);
        Conversation c = profile.conversations.get(key);
        if (c == null && create) {
            c = new Conversation(nick);
            profile.conversations.put(key, c);
        } else if (c != null) {
            c.nickname = nick;
        }
        return c;
    }

    private void clearGroupHistory(String key) {
        Conversation c = profile.conversations.get(key);
        if (c == null) return;
        int r = JOptionPane.showConfirmDialog(this, "Svuotare la cronologia locale di questo gruppo?",
                "Gruppo", JOptionPane.YES_NO_OPTION);
        if (r == JOptionPane.YES_OPTION) {
            c.messages.clear();
            c.unread = 0;
            c.outbox().clear();
            saveProfile();
            refreshList();
            renderChat(true);
        }
    }

    private void showGroupInfo(String key) {
        GroupInfo g = profile.groups.get(groupIdFromKey(key));
        if (g == null) return;
        StringBuilder sb = new StringBuilder("Creato da: ").append(g.creator).append("\n\nMembri:");
        for (String member : g.members) {
            sb.append("\n• ").append(member);
            if (g.admins.contains(member)) sb.append(" (amministratore)");
        }
        JOptionPane.showMessageDialog(this, sb.toString(), g.name, JOptionPane.INFORMATION_MESSAGE);
    }

    private Conversation selectedConv() {
        return selectedKey == null ? null : profile.conversations.get(selectedKey);
    }

    private String nicknameOf(String key) {
        UserItem u = onlineUsers.get(key);
        if (u != null) {
            return u.nickname;
        }
        Conversation c = profile.conversations.get(key);
        return c != null ? c.nickname : key;
    }

    private void afterStateChange() {
        saveProfile();
        refreshList();
        renderChat(false);
    }

    private void toggleArchive(String nick) {
        Conversation c = getConv(nick, true);
        c.archived = !c.archived;
        afterStateChange();
    }

    private void toggleBlock(String nick) {
        Conversation c = getConv(nick, true);
        if (!c.blocked) {
            int r = JOptionPane.showConfirmDialog(this,
                    "Bloccare " + nick + "?\nNon riceverai piu' i suoi messaggi.",
                    "Blocca contatto", JOptionPane.YES_NO_OPTION);
            if (r != JOptionPane.YES_OPTION) {
                return;
            }
            c.blocked = true;
        } else {
            c.blocked = false;
        }
        afterStateChange();
    }

    private void deleteChat(String nick) {
        int r = JOptionPane.showConfirmDialog(this,
                "Spostare la chat con " + nick + " in \"Eliminate\"?\nPotrai ripristinarla in seguito.",
                "Elimina chat", JOptionPane.YES_NO_OPTION);
        if (r != JOptionPane.YES_OPTION) {
            return;
        }
        Conversation c = getConv(nick, true);
        c.deleted = true;
        afterStateChange();
    }

    private void restoreChat(String nick) {
        Conversation c = getConv(nick, true);
        c.deleted = false;
        afterStateChange();
    }

    private void purgeChat(String key) {
        int r = JOptionPane.showConfirmDialog(this,
                "Eliminare DEFINITIVAMENTE la chat con " + nicknameOf(key) + "?\nL'operazione non e' reversibile.",
                "Elimina definitivamente", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (r != JOptionPane.YES_OPTION) {
            return;
        }
        Conversation c = profile.conversations.remove(key);
        if (c != null) {
            for (ChatMessage m : c.messages) {
                deleteMediaFile(m);
            }
        }
        afterStateChange();
    }

    private JPopupMenu buildChatMenu(String key) {
        Conversation c = profile.conversations.get(key);
        final String nick = nicknameOf(key);
        JPopupMenu pm = styledPopup();

        if (isGroupKey(key)) {
            pm.add(menuItem("Informazioni gruppo", e -> showGroupInfo(key)));
            pm.add(menuItem("Svuota cronologia locale", e -> clearGroupHistory(key)));
            return pm;
        }

        if (c != null && c.deleted) {
            pm.add(menuItem("Ripristina chat", e -> restoreChat(nick)));
            pm.add(menuItem("Elimina definitivamente", e -> purgeChat(key)));
        } else {
            boolean blocked = c != null && c.blocked;
            boolean archived = c != null && c.archived;
            pm.add(menuItem(archived ? "Rimuovi dall'archivio" : "Archivia chat", e -> toggleArchive(nick)));
            pm.add(menuItem(blocked ? "Sblocca contatto" : "Blocca contatto", e -> toggleBlock(nick)));
            pm.addSeparator();
            pm.add(menuItem("Elimina chat", e -> deleteChat(nick)));
        }
        return pm;
    }

    // =====================================================================
    // PIN
    // =====================================================================

    private String askPin(String message) {
        JPasswordField pf = new JPasswordField(10);
        pf.addAncestorListener(new AncestorListener() {
            @Override
            public void ancestorAdded(AncestorEvent event) {
                pf.requestFocusInWindow();
            }

            @Override
            public void ancestorRemoved(AncestorEvent event) {
            }

            @Override
            public void ancestorMoved(AncestorEvent event) {
            }
        });
        int r = JOptionPane.showConfirmDialog(this, new Object[]{message, pf}, "PIN",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (r != JOptionPane.OK_OPTION) {
            return null;
        }
        return new String(pf.getPassword()).trim();
    }

    private void changePin() {
        String cur = askPin("Inserisci il PIN attuale:");
        if (cur == null) {
            return;
        }
        if (!profile.checkPin(cur)) {
            JOptionPane.showMessageDialog(this, "PIN errato.", "PIN", JOptionPane.ERROR_MESSAGE);
            return;
        }
        String n1 = askPin("Nuovo PIN (4-8 cifre):");
        if (n1 == null) {
            return;
        }
        if (!PIN_PATTERN.matcher(n1).matches()) {
            JOptionPane.showMessageDialog(this, "Il PIN deve contenere da 4 a 8 cifre.",
                    "PIN", JOptionPane.ERROR_MESSAGE);
            return;
        }
        String n2 = askPin("Conferma il nuovo PIN:");
        if (n2 == null) {
            return;
        }
        if (!n1.equals(n2)) {
            JOptionPane.showMessageDialog(this, "I due PIN non coincidono.", "PIN", JOptionPane.ERROR_MESSAGE);
            return;
        }
        profile.setPin(n1);
        saveProfile();
        JOptionPane.showMessageDialog(this, "PIN aggiornato. Ti verra' chiesto al prossimo accesso.",
                "PIN", JOptionPane.INFORMATION_MESSAGE);
    }

    private void toggleReceipts() {
        profile.noReceipts = !profile.noReceipts;
        saveProfile();
        if (!profile.noReceipts) {
            markViewed();
        }
        renderChat(false);
    }

    private void toggleNotify() {
        profile.noNotify = !profile.noNotify;
        saveProfile();
    }

    private void showInfo() {
        JOptionPane.showMessageDialog(this,
                "NEXUS CHAT\n\nUtente: " + myNickname
                        + "\nServer: " + serverHost + ":" + serverPort
                        + "\n\nLe chat vengono salvate (serializzate) in:\n"
                        + ProfileStore.fileFor(profile.nickname)
                        + "\n\nGli allegati sono salvati in:\n" + mediaDir(),
                "Informazioni", JOptionPane.INFORMATION_MESSAGE, new LogoIcon(56));
    }

    private void saveProfile() {
        try {
            ProfileStore.save(profile);
        } catch (IOException e) {
            if (!saveWarned) {
                saveWarned = true;
                JOptionPane.showMessageDialog(this, "Impossibile salvare le chat: " + e.getMessage(),
                        "Errore di salvataggio", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    // =====================================================================
    // COSTRUZIONE DELL'INTERFACCIA
    // =====================================================================

    private void setupGUI() {
        setSize(1060, 700);
        setMinimumSize(new Dimension(840, 540));
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setLocationRelativeTo(null);

        getContentPane().setBackground(COLOR_BG_DARK);
        setLayout(new BorderLayout());

        add(buildSidebar(), BorderLayout.WEST);
        add(buildMainPanel(), BorderLayout.CENTER);

        // ESC annulla la registrazione vocale
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke("ESCAPE"), "cancelRec");
        getRootPane().getActionMap().put("cancelRec", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (recording) {
                    stopRecording(false);
                }
            }
        });
    }

    private JPanel buildSidebar() {
        JPanel sidebar = new JPanel(new BorderLayout());
        sidebar.setPreferredSize(new Dimension(330, 0));
        sidebar.setBackground(COLOR_SIDEBAR);

        // --- Brand: logo + titolo + menu
        JPanel brand = new JPanel(new BorderLayout());
        brand.setOpaque(false);
        brand.setBorder(new EmptyBorder(16, 16, 6, 10));

        JPanel brandLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        brandLeft.setOpaque(false);
        brandLeft.add(new JLabel(new LogoIcon(40)));
        GradientLabel title = new GradientLabel("NEXUS CHAT");
        title.setFont(font(Font.BOLD, 19));
        brandLeft.add(title);
        brand.add(brandLeft, BorderLayout.WEST);

        DotsButton menuButton = new DotsButton();
        menuButton.addActionListener(e -> showMainMenu(menuButton));
        brand.add(menuButton, BorderLayout.EAST);

        // --- Il mio stato
        JPanel me = new JPanel(new BorderLayout(10, 0));
        me.setOpaque(false);
        me.setBorder(new EmptyBorder(6, 16, 10, 16));
        myAvatarLabel = new JLabel(new AvatarIcon(myNickname, 36, -1));
        me.add(myAvatarLabel, BorderLayout.WEST);

        JPanel meText = new JPanel(new GridLayout(2, 1));
        meText.setOpaque(false);
        JLabel myName = new JLabel(myNickname);
        myName.setFont(font(Font.BOLD, 13));
        myName.setForeground(COLOR_TEXT_PRIMARY);
        myStatusLabel.setFont(font(Font.PLAIN, 12));
        meText.add(myName);
        meText.add(myStatusLabel);
        me.add(meText, BorderLayout.CENTER);

        FlatButton nexusBtn = new FlatButton("NEXUS", COLOR_MAGENTA, COLOR_ORANGE, 6, 14);
        nexusBtn.setToolTipText("Assistente Nexus (scritto o a voce)");
        nexusBtn.addActionListener(e -> showAssistant());
        JPanel nexusWrap = new JPanel(new GridBagLayout());
        nexusWrap.setOpaque(false);
        nexusWrap.add(nexusBtn);
        me.add(nexusWrap, BorderLayout.EAST);
        // --- Ricerca
        JPanel searchWrap = new JPanel(new BorderLayout());
        searchWrap.setOpaque(false);
        searchWrap.setBorder(new EmptyBorder(0, 16, 8, 16));
        styleTextField(searchField);
        searchField.setHint("Cerca contatti...");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                refreshList();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                refreshList();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                refreshList();
            }
        });
        searchWrap.add(searchField, BorderLayout.CENTER);

        // --- Schede: Chat / Archiviate / Bloccate / Eliminate
        JPanel tabs = new JPanel(new GridLayout(1, 4));
        tabs.setOpaque(false);
        tabs.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, COLOR_BG_DARK));
        ButtonGroup group = new ButtonGroup();
        for (View v : View.values()) {
            TabButton b = new TabButton(v.label);
            b.setSelected(v == currentView);
            b.addActionListener(e -> switchView(v));
            group.add(b);
            tabs.add(b);
        }

        JPanel top = verticalStack(brand, me, searchWrap, tabs);
        sidebar.add(top, BorderLayout.NORTH);

        // --- Lista contatti
        userJList.setBackground(COLOR_SIDEBAR);
        userJList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        userJList.setFixedCellHeight(64);
        userJList.setCellRenderer(new ContactRow());
        userJList.addListSelectionListener(e -> {
            if (e.getValueIsAdjusting() || updatingList) {
                return;
            }
            UserItem sel = userJList.getSelectedValue();
            if (sel == null) {
                return;
            }
            if (!sel.key().equals(selectedKey)) {
                if (recording) {
                    stopRecording(false);
                }
                clearReply();
            }
            selectedKey = sel.key();
            Conversation c = profile.conversations.get(selectedKey);
            if (c != null && c.unread > 0) {
                c.unread = 0;
                saveProfile();
            }
            updateHeader();
            updateInputState();
            renderChat(true);
            markViewed();
            updateTitle();
            userJList.repaint();
            if (inputField.isEnabled()) {
                inputField.requestFocusInWindow();
            }
        });
        userJList.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                popup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                popup(e);
            }

            private void popup(MouseEvent e) {
                if (!e.isPopupTrigger()) {
                    return;
                }
                int idx = userJList.locationToIndex(e.getPoint());
                if (idx < 0) {
                    return;
                }
                Rectangle r = userJList.getCellBounds(idx, idx);
                if (r == null || !r.contains(e.getPoint())) {
                    return;
                }
                UserItem it = userListModel.getElementAt(idx);
                buildChatMenu(it.key()).show(userJList, e.getX(), e.getY());
            }
        });

        JScrollPane userScroll = new JScrollPane(userJList);
        userScroll.setBorder(null);
        userScroll.getViewport().setBackground(COLOR_SIDEBAR);
        styleScrollBar(userScroll);
        sidebar.add(userScroll, BorderLayout.CENTER);

        return sidebar;
    }

    private JPanel buildMainPanel() {
        JPanel main = new JPanel(new BorderLayout());
        main.setBackground(COLOR_CHAT_BG);

        // --- Header
        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(COLOR_CHAT_BG);
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, COLOR_SIDEBAR),
                new EmptyBorder(10, 16, 10, 12)));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        left.setOpaque(false);
        left.add(headerAvatar);

        JPanel texts = new JPanel(new GridLayout(2, 1));
        texts.setOpaque(false);
        nameLabel.setFont(font(Font.BOLD, 15));
        nameLabel.setForeground(COLOR_TEXT_PRIMARY);
        subLabel.setFont(font(Font.PLAIN, 12));
        subLabel.setForeground(COLOR_TEXT_MUTED);
        texts.add(nameLabel);
        texts.add(subLabel);
        left.add(texts);
        header.add(left, BorderLayout.WEST);

        chatMenuButton = new DotsButton();
        chatMenuButton.addActionListener(e -> {
            if (selectedKey != null) {
                buildChatMenu(selectedKey).show(chatMenuButton, 0, chatMenuButton.getHeight());
            }
        });
        callButton = new FlatButton("CHIAMA", COLOR_ONLINE_GREEN, new Color(10, 160, 105), 7, 14);
        videoButton = new FlatButton("VIDEO", COLOR_CYAN, COLOR_VIOLET, 7, 14);
        callButton.setToolTipText("Chiamata audio");
        videoButton.setToolTipText("Videochiamata");
        callButton.addActionListener(e -> startCall(false));
        videoButton.addActionListener(e -> startCall(true));
        headerActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        headerActions.setOpaque(false);
        headerActions.add(callButton);
        headerActions.add(videoButton);
        headerActions.add(chatMenuButton);
        header.add(headerActions, BorderLayout.EAST);        header.setPreferredSize(new Dimension(10, 68));
        main.add(header, BorderLayout.NORTH);

        // --- Messaggi
        chatMessagesPanel.setLayout(new BoxLayout(chatMessagesPanel, BoxLayout.Y_AXIS));
        chatMessagesPanel.setBackground(COLOR_CHAT_BG);
        chatMessagesPanel.setBorder(new EmptyBorder(15, 18, 15, 18));

        chatScrollPane = new JScrollPane(chatMessagesPanel);
        chatScrollPane.setBorder(null);
        chatScrollPane.getViewport().setBackground(COLOR_CHAT_BG);
        chatScrollPane.getVerticalScrollBar().setUnitIncrement(16);
        chatScrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        styleScrollBar(chatScrollPane);
        main.add(chatScrollPane, BorderLayout.CENTER);

        // --- Parte bassa: barra "risposta" + barra di input
        JPanel south = new JPanel(new BorderLayout());
        south.setBackground(COLOR_CHAT_BG);

        replyBar = new JPanel(new BorderLayout(8, 0));
        replyBar.setBackground(COLOR_SIDEBAR);
        replyBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, COLOR_BUBBLE_SENT),
                new EmptyBorder(6, 18, 6, 10)));
        replyLabel.setFont(font(Font.ITALIC, 12));
        replyLabel.setForeground(COLOR_TEXT_MUTED);
        replyLabel.putClientProperty("html.disable", Boolean.TRUE);
        IconButton closeReply = new IconButton(IconButton.CLOSE);
        closeReply.setPreferredSize(new Dimension(28, 28));
        closeReply.addActionListener(e -> clearReply());
        replyBar.add(replyLabel, BorderLayout.CENTER);
        replyBar.add(closeReply, BorderLayout.EAST);
        replyBar.setVisible(false);
        south.add(replyBar, BorderLayout.NORTH);

        JPanel inputContainer = new JPanel(new BorderLayout(8, 0));
        inputContainer.setBackground(COLOR_CHAT_BG);
        inputContainer.setBorder(new EmptyBorder(14, 14, 16, 16));

        styleTextField(inputField);
        inputField.setFont(font(Font.PLAIN, 14));

        attachButton = new IconButton(IconButton.ATTACH);
        attachButton.setToolTipText("Allega foto, GIF, video o file");
        attachButton.addActionListener(e -> attachFile());

        micButton = new IconButton(IconButton.MIC);
        micButton.setToolTipText("Registra un messaggio vocale");
        micButton.addActionListener(e -> toggleRecording());

        sendButton = new FlatButton("INVIA", COLOR_CYAN, COLOR_VIOLET);
        ActionListener sendAction = e -> sendMessage();
        sendButton.addActionListener(sendAction);
        inputField.addActionListener(sendAction);

        JPanel right = new JPanel(new GridBagLayout());
        right.setOpaque(false);
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridy = 0;
        gc.insets = new Insets(0, 0, 0, 8);
        right.add(micButton, gc);
        gc.insets = new Insets(0, 0, 0, 0);
        right.add(sendButton, gc);

        JPanel leftBtn = new JPanel(new GridBagLayout());
        leftBtn.setOpaque(false);
        leftBtn.add(attachButton, new GridBagConstraints());

        inputContainer.add(leftBtn, BorderLayout.WEST);
        inputContainer.add(inputField, BorderLayout.CENTER);
        inputContainer.add(right, BorderLayout.EAST);
        south.add(inputContainer, BorderLayout.CENTER);
        main.add(south, BorderLayout.SOUTH);

        updateHeader();
        updateInputState();
        return main;
    }

    private static JPanel verticalStack(JComponent... comps) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        for (JComponent c : comps) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            c.setMaximumSize(new Dimension(Integer.MAX_VALUE, c.getPreferredSize().height));
            p.add(c);
        }
        return p;
    }

    private static void styleTextField(JTextField f) {
        f.setBackground(COLOR_BG_DARK);
        f.setForeground(COLOR_TEXT_PRIMARY);
        f.setCaretColor(COLOR_TEXT_PRIMARY);
        f.setDisabledTextColor(COLOR_TEXT_MUTED);
        f.setFont(font(Font.PLAIN, 13));
        f.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(COLOR_BUBBLE_SENT, 1, true),
                new EmptyBorder(10, 12, 10, 12)));
    }

    private static void styleScrollBar(JScrollPane sp) {
        JScrollBar bar = sp.getVerticalScrollBar();
        bar.setUI(new SlimScrollBarUI());
        bar.setPreferredSize(new Dimension(10, 0));
        bar.setUnitIncrement(16);
    }

    private void switchView(View v) {
        if (recording) {
            stopRecording(false);
        }
        clearReply();
        currentView = v;
        selectedKey = null;
        userJList.clearSelection();
        refreshList();
        renderChat(true);
    }

    private void showCreateGroupDialog() {
        if (!connected) {
            JOptionPane.showMessageDialog(this, "Devi essere connesso al server per creare un gruppo.",
                    "Crea gruppo", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (onlineUsers.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Non ci sono altri utenti online da aggiungere.",
                    "Crea gruppo", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        JDialog dialog = new JDialog(this, "Crea un gruppo", true);
        dialog.setSize(560, 610);
        dialog.setLocationRelativeTo(this);
        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBackground(COLOR_BG_DARK);
        root.setBorder(new EmptyBorder(18, 18, 16, 18));

        JLabel title = new JLabel("Nuovo gruppo");
        title.setFont(font(Font.BOLD, 21));
        title.setForeground(COLOR_TEXT_PRIMARY);
        root.add(title, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(8, 8));
        center.setOpaque(false);
        HintTextField search = new HintTextField();
        search.setHint("Cerca tra gli utenti online...");
        styleTextField(search);
        center.add(search, BorderLayout.NORTH);

        JPanel rows = new JPanel();
        rows.setOpaque(false);
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        JScrollPane scroll = new JScrollPane(rows);
        scroll.setBorder(BorderFactory.createLineBorder(COLOR_BUBBLE_SENT));
        scroll.getViewport().setBackground(COLOR_SIDEBAR);
        center.add(scroll, BorderLayout.CENTER);

        Set<String> selected = new LinkedHashSet<>();
        Set<String> admins = new LinkedHashSet<>();
        JLabel selectedLabel = new JLabel("Membri selezionati: nessuno");
        selectedLabel.setForeground(COLOR_CYAN);
        selectedLabel.setFont(font(Font.BOLD, 12));
        center.add(selectedLabel, BorderLayout.SOUTH);

        JTextField groupName = new JTextField();
        styleTextField(groupName);
        JButton photoButton = new JButton("Scegli foto gruppo...");
        final byte[][] photo = new byte[1][];
        photoButton.addActionListener(e -> {
            JFileChooser fc = new JFileChooser();
            fc.setDialogTitle("Foto del gruppo");
            if (fc.showOpenDialog(dialog) == JFileChooser.APPROVE_OPTION) {
                try {
                    byte[] data = Files.readAllBytes(fc.getSelectedFile().toPath());
                    if (data.length > 1024 * 1024 || ImageIO.read(new ByteArrayInputStream(data)) == null) {
                        JOptionPane.showMessageDialog(dialog, "Scegli un'immagine valida (massimo 1 MB).",
                                "Foto gruppo", JOptionPane.WARNING_MESSAGE);
                        return;
                    }
                    photo[0] = data;
                    photoButton.setText("Foto selezionata: " + ellipsizeChars(fc.getSelectedFile().getName(), 24));
                } catch (IOException ex) {
                    JOptionPane.showMessageDialog(dialog, "Impossibile leggere l'immagine: " + ex.getMessage());
                }
            }
        });

        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            rows.removeAll();
            String q = search.getText().trim().toLowerCase(Locale.ROOT);
            List<UserItem> contacts = new ArrayList<>(onlineUsers.values());
            contacts.sort(Comparator.comparing(u -> u.nickname.toLowerCase(Locale.ROOT)));
            for (UserItem user : contacts) {
                String k = lower(user.nickname);
                if (!q.isEmpty() && !k.contains(q)) continue;
                JPanel row = new JPanel(new BorderLayout(8, 0));
                row.setOpaque(false);
                row.setBorder(new EmptyBorder(5, 8, 5, 8));
                JLabel nick = new JLabel(user.nickname);
                nick.setForeground(COLOR_TEXT_PRIMARY);
                nick.setFont(font(Font.PLAIN, 13));
                JCheckBox admin = new JCheckBox("Amministratore");
                admin.setOpaque(false);
                admin.setForeground(COLOR_TEXT_MUTED);
                admin.setFont(font(Font.PLAIN, 11));
                admin.setSelected(admins.contains(k));
                admin.setEnabled(selected.contains(k));
                admin.addActionListener(ev -> {
                    if (admin.isSelected()) admins.add(k); else admins.remove(k);
                });
                JButton add = new JButton(selected.contains(k) ? "Aggiunto ✓" : "+");
                add.setForeground(selected.contains(k) ? COLOR_ONLINE_GREEN : COLOR_CYAN);
                add.addActionListener(ev -> {
                    if (selected.contains(k)) {
                        selected.remove(k);
                        admins.remove(k);
                    } else selected.add(k);
                    selectedLabel.setText("Membri selezionati: " + (selected.isEmpty() ? "nessuno" : String.join(", ", selected)));
                    rebuild[0].run();
                });
                row.add(nick, BorderLayout.CENTER);
                JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
                actions.setOpaque(false);
                actions.add(admin);
                actions.add(add);
                row.add(actions, BorderLayout.EAST);
                rows.add(row);
                rows.add(new JSeparator());
            }
            rows.revalidate();
            rows.repaint();
        };
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { rebuild[0].run(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { rebuild[0].run(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { rebuild[0].run(); }
        });
        rebuild[0].run();

        JPanel details = new JPanel(new GridBagLayout());
        details.setOpaque(false);
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0; gc.gridy = 0; gc.weightx = 1; gc.fill = GridBagConstraints.HORIZONTAL;
        gc.insets = new Insets(5, 0, 5, 8);
        JLabel nameLabel = new JLabel("Nome del gruppo");
        nameLabel.setForeground(COLOR_TEXT_PRIMARY);
        details.add(nameLabel, gc);
        gc.gridx = 1; gc.weightx = 3; gc.insets = new Insets(5, 0, 5, 0);
        details.add(groupName, gc);
        gc.gridx = 0; gc.gridy = 1; gc.gridwidth = 2; gc.weightx = 1;
        details.add(photoButton, gc);

        JPanel south = new JPanel(new BorderLayout(8, 8));
        south.setOpaque(false);
        south.add(details, BorderLayout.NORTH);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.setOpaque(false);
        JButton cancel = new JButton("Annulla");
        JButton create = new JButton("Crea gruppo");
        cancel.addActionListener(e -> dialog.dispose());
        create.addActionListener(e -> {
            String name = clean(groupName.getText());
            if (name.isEmpty() || name.length() > 50) {
                JOptionPane.showMessageDialog(dialog, "Inserisci un nome per il gruppo (massimo 50 caratteri).");
                return;
            }
            if (selected.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Aggiungi almeno un altro partecipante.");
                return;
            }
            String id = UUID.randomUUID().toString();
            String members64 = Base64.getEncoder().encodeToString(String.join(",", selected).getBytes(StandardCharsets.UTF_8));
            String admins64 = Base64.getEncoder().encodeToString(String.join(",", admins).getBytes(StandardCharsets.UTF_8));
            String name64 = Base64.getEncoder().encodeToString(name.getBytes(StandardCharsets.UTF_8));
            String photo64 = photo[0] == null ? "" : Base64.getEncoder().encodeToString(photo[0]);
            if (sendRaw("GCREATE|" + id + "|" + name64 + "|" + photo64 + "|" + members64 + "|" + admins64)) {
                dialog.dispose();
                JOptionPane.showMessageDialog(this, "Richiesta di creazione inviata. Il gruppo comparira' appena il server la conferma.",
                        "Crea gruppo", JOptionPane.INFORMATION_MESSAGE);
            }
        });
        buttons.add(cancel);
        buttons.add(create);
        south.add(buttons, BorderLayout.SOUTH);
        root.add(center, BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(root);
        dialog.setVisible(true);
    }

    private void showMainMenu(Component invoker) {
        JPopupMenu pm = styledPopup();
        JMenuItem rec = menuItem("Riconnetti al server", e -> reconnect());
        rec.setEnabled(!connected);
        pm.add(rec);
        pm.addSeparator();
        pm.add(menuItem("Crea gruppo", e -> showCreateGroupDialog()));
        pm.add(menuItem("Foto profilo...", e -> chooseAvatar()));
        if (profile.avatar != null) {
            pm.add(menuItem("Rimuovi foto profilo", e -> removeAvatar()));
        }
        pm.addSeparator();
        pm.add(menuItem("Conferme di lettura: " + (profile.noReceipts ? "NO" : "SI"), e -> toggleReceipts()));
        pm.add(menuItem("Notifiche: " + (profile.noNotify ? "NO" : "SI"), e -> toggleNotify()));
        pm.add(menuItem("Cambia PIN", e -> changePin()));
        pm.addSeparator();
        pm.add(menuItem("Informazioni", e -> showInfo()));
        pm.add(menuItem("Esci", e -> shutdown()));
        pm.show(invoker, 0, invoker.getHeight());
    }

    private static JPopupMenu styledPopup() {
        JPopupMenu pm = new JPopupMenu();
        pm.setBackground(COLOR_SIDEBAR);
        pm.setBorder(BorderFactory.createLineBorder(COLOR_BUBBLE_SENT));
        return pm;
    }

    private static JMenuItem menuItem(String text, ActionListener action) {
        JMenuItem it = new JMenuItem(text);
        it.setFont(font(Font.PLAIN, 13));
        it.setBackground(COLOR_SIDEBAR);
        it.setForeground(COLOR_TEXT_PRIMARY);
        it.setOpaque(true);
        it.setBorder(new EmptyBorder(7, 16, 7, 24));
        it.addActionListener(action);
        return it;
    }

    // =====================================================================
    // AGGIORNAMENTO INTERFACCIA
    // =====================================================================

    private void updateMyStatus() {
        if (connected) {
            myStatusLabel.setText("Online");
            myStatusLabel.setForeground(COLOR_ONLINE_GREEN);
            myStatusLabel.setIcon(new DotIcon(COLOR_ONLINE_GREEN, 9));
        } else {
            myStatusLabel.setText("Offline - non connesso");
            myStatusLabel.setForeground(COLOR_DANGER);
            myStatusLabel.setIcon(new DotIcon(COLOR_DANGER, 9));
        }
        myStatusLabel.setIconTextGap(6);
    }

    private void updateHeader() {
        if (selectedKey == null) {
            headerAvatar.setIcon(null);
            nameLabel.setText("Seleziona un contatto per iniziare");
            subLabel.setText(" ");
            subLabel.setIcon(null);
            chatMenuButton.setVisible(false);
            return;
        }

        if (isGroupKey(selectedKey)) {
            GroupInfo g = profile.groups.get(groupIdFromKey(selectedKey));
            String title = g == null ? "Gruppo" : g.name;
            headerAvatar.setIcon(new AvatarIcon(selectedKey, 40, -1));
            nameLabel.setText(title);
            int count = g == null ? 0 : g.members.size();
            subLabel.setText(count + (count == 1 ? " membro" : " membri")
                    + (g != null && g.admins.contains(lower(myNickname)) ? " • Amministratore" : ""));
            subLabel.setForeground(COLOR_CYAN);
            subLabel.setIcon(new DotIcon(COLOR_CYAN, 8));
            subLabel.setIconTextGap(6);
            chatMenuButton.setVisible(true);
            return;
        }

        String nick = nicknameOf(selectedKey);
        Conversation c = selectedConv();
        UserItem u = onlineUsers.get(selectedKey);
        String ip = u != null ? u.ip : (c != null && c.lastIp != null ? c.lastIp : "");

        boolean online = u != null;
        headerAvatar.setIcon(new AvatarIcon(nick, 40, online ? 1 : 0));
        nameLabel.setText(ip.isEmpty() ? nick : nick + " (" + ip + ")");

        String status;
        Color color;
        if (c != null && c.deleted) {
            status = "Chat eliminata";
            color = COLOR_TEXT_MUTED;
        } else if (c != null && c.blocked) {
            status = "Contatto bloccato";
            color = COLOR_DANGER;
        } else if (online) {
            status = "Online";
            color = COLOR_ONLINE_GREEN;
        } else {
            status = "Offline";
            color = COLOR_OFFLINE;
        }
        subLabel.setText(status);
        subLabel.setForeground(color);
        subLabel.setIcon(new DotIcon(color, 8));
        subLabel.setIconTextGap(6);
        chatMenuButton.setVisible(true);
    }

    private void updateInputState() {
        Conversation c = selectedConv();
        boolean can;
        String hint;

        if (selectedKey == null) {
            can = false;
            hint = "Seleziona un contatto per scrivere";
        } else if (c != null && c.deleted) {
            can = false;
            hint = "Chat eliminata - ripristinala per scrivere";
        } else if (c != null && c.blocked) {
            can = false;
            hint = "Contatto bloccato - sbloccalo per scrivere";
        } else if (!connected) {
            can = true;
            hint = "Non sei connesso: i messaggi partiranno alla riconnessione";
        } else if (isGroupKey(selectedKey)) {
            can = true;
            hint = "Scrivi un messaggio nel gruppo " + groupName(selectedKey) + "...";
        } else if (!onlineUsers.containsKey(selectedKey)) {
            can = true;
            hint = nicknameOf(selectedKey) + " e' offline: il messaggio partira' quando tornera' online";
        } else {
            can = true;
            hint = "Scrivi un messaggio per " + nicknameOf(selectedKey) + "...";
        }

        boolean rec = recording;
        inputField.setEnabled(can && !rec);
        sendButton.setEnabled(can && !rec);
        attachButton.setEnabled(can && !rec);
        micButton.setEnabled(can || rec);
        boolean canCall = connected && selectedKey != null && !isGroupKey(selectedKey)
                && onlineUsers.containsKey(selectedKey)
                && (c == null || (!c.blocked && !c.deleted)) && !rec;
        callButton.setEnabled(canCall);
        videoButton.setEnabled(canCall);        if (!rec) {
            inputField.setHint(hint);
        }
    }

    private void refreshList() {
        String filter = searchField.getText().trim().toLowerCase(Locale.ROOT);

        Map<String, UserItem> all = new LinkedHashMap<>();
        for (Map.Entry<String, UserItem> en : onlineUsers.entrySet()) {
            UserItem u = en.getValue();
            all.put(en.getKey(), new UserItem(u.nickname, u.ip, true, profile.conversations.get(en.getKey())));
        }
        for (Map.Entry<String, Conversation> en : profile.conversations.entrySet()) {
            if (!all.containsKey(en.getKey())) {
                Conversation cv = en.getValue();
                all.put(en.getKey(), new UserItem(cv.nickname, cv.lastIp == null ? "" : cv.lastIp, false, cv));
            }
        }
        for (GroupInfo g : profile.groups.values()) {
            String key = groupKey(g.id);
            Conversation cv = profile.conversations.get(key);
            if (cv == null) {
                cv = new Conversation(key);
                profile.conversations.put(key, cv);
            }
            all.put(key, new UserItem(g.name, "", true, cv, key));
        }

        List<UserItem> visible = new ArrayList<>();
        for (UserItem it : all.values()) {
            if (viewOf(it.conv) != currentView) {
                continue;
            }
            if (currentView == View.CHAT && !it.online && (it.conv == null || it.conv.messages.isEmpty())) {
                continue;
            }
            if (!filter.isEmpty() && !it.nickname.toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            visible.add(it);
        }

        visible.sort((a, b) -> {
            int cmp = Long.compare(b.lastTime(), a.lastTime());
            if (cmp != 0) {
                return cmp;
            }
            if (a.online != b.online) {
                return a.online ? -1 : 1;
            }
            return a.nickname.compareToIgnoreCase(b.nickname);
        });

        int sel = -1;
        updatingList = true;
        try {
            userListModel.clear();
            for (int i = 0; i < visible.size(); i++) {
                userListModel.addElement(visible.get(i));
                if (visible.get(i).key().equals(selectedKey)) {
                    sel = i;
                }
            }
            if (sel >= 0) {
                userJList.setSelectedIndex(sel);
            } else {
                userJList.clearSelection();
            }
        } finally {
            updatingList = false;
        }

        boolean dropped = false;
        if (selectedKey != null && viewOf(profile.conversations.get(selectedKey)) != currentView) {
            selectedKey = null;
            dropped = true;
        }

        updateHeader();
        updateInputState();
        updateTitle();
        if (dropped) {
            renderChat(true);
        }
    }

    // =====================================================================
    // DISEGNO DELLA CHAT
    // =====================================================================

    private void renderChat(boolean toBottom) {
        final JScrollBar bar = chatScrollPane.getVerticalScrollBar();
        final int oldValue = bar.getValue();

        chatMessagesPanel.removeAll();
        Conversation c = selectedConv();

        if (selectedKey == null) {
            chatMessagesPanel.add(Box.createVerticalGlue());
            JLabel logo = new JLabel(new LogoIcon(120));
            logo.setAlignmentX(Component.CENTER_ALIGNMENT);
            chatMessagesPanel.add(logo);
            chatMessagesPanel.add(Box.createVerticalStrut(14));
            chatMessagesPanel.add(centeredLabel("Seleziona un contatto per iniziare", 16, COLOR_TEXT_PRIMARY, Font.BOLD));
            chatMessagesPanel.add(Box.createVerticalStrut(6));
            chatMessagesPanel.add(centeredLabel(
                    "Tasto destro su un contatto o su un messaggio per le opzioni",
                    12, COLOR_TEXT_MUTED, Font.PLAIN));
            chatMessagesPanel.add(Box.createVerticalGlue());
        } else if (c == null || c.messages.isEmpty()) {
            chatMessagesPanel.add(Box.createVerticalGlue());
            chatMessagesPanel.add(centeredLabel("Nessun messaggio. Scrivi qualcosa!", 13, COLOR_TEXT_MUTED, Font.PLAIN));
            chatMessagesPanel.add(Box.createVerticalGlue());
        } else {
            for (ChatMessage m : new ArrayList<>(c.messages)) {
                addBubble(c, m);
            }
        }

        chatMessagesPanel.revalidate();
        chatMessagesPanel.repaint();

        SwingUtilities.invokeLater(() -> {
            if (toBottom) {
                bar.setValue(bar.getMaximum());
            } else {
                bar.setValue(oldValue);
            }
        });
    }

    private static JLabel centeredLabel(String text, int size, Color color, int style) {
        JLabel l = new JLabel(text);
        l.setFont(font(style, size));
        l.setForeground(color);
        l.setAlignmentX(Component.CENTER_ALIGNMENT);
        return l;
    }

    /** Etichetta di testo semplice (mai interpretata come HTML). */
    private static JLabel plainLabel(String text, Font f, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(f);
        l.setForeground(color);
        l.putClientProperty("html.disable", Boolean.TRUE);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private void addBubble(Conversation c, ChatMessage m) {
        final boolean isMe = m.mine;

        Color c1;
        Color c2;
        if (m.deleted) {
            c1 = COLOR_BUBBLE_DELETED;
            c2 = COLOR_BUBBLE_DELETED;
        } else if (isMe) {
            c1 = new Color(0, 120, 255);
            c2 = new Color(112, 72, 240);
        } else {
            c1 = COLOR_BUBBLE_RECV;
            c2 = COLOR_BUBBLE_RECV;
        }

        RoundedPanel bubble = new RoundedPanel(c1, c2, 18);
        bubble.setLayout(new BorderLayout(0, 2));
        bubble.setBorder(new EmptyBorder(8, 13, 6, 13));

        JLabel senderLabel = plainLabel(isMe ? "Tu" : m.sender, font(Font.BOLD, 11),
                isMe ? new Color(205, 228, 255) : avatarColor(m.sender).brighter());

        // --- contenuto
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setOpaque(false);

        if (m.deleted) {
            content.add(plainLabel("Messaggio eliminato", font(Font.ITALIC, 13), COLOR_TEXT_MUTED));
        } else {
            if (m.forwarded) {
                content.add(plainLabel("Inoltrato", font(Font.ITALIC, 11), new Color(200, 215, 235)));
                content.add(Box.createVerticalStrut(2));
            }
            if (m.replyId != null && !m.replyId.isEmpty()) {
                content.add(buildQuote(m));
                content.add(Box.createVerticalStrut(5));
            }
            if (m.hasMedia()) {
                JComponent media = buildMedia(m);
                media.setAlignmentX(Component.LEFT_ALIGNMENT);
                content.add(media);
            } else {
                Font f = font(Font.PLAIN, 13);
                String raw = breakLongWords(m.text);
                FontMetrics fm = new JLabel().getFontMetrics(f);
                int w = Math.max(30, Math.min(260, fm.stringWidth(raw) + 10));
                JLabel textLabel = new JLabel("<html><div style='width:" + w + "px'>" + escapeHTML(raw) + "</div></html>");
                textLabel.setFont(f);
                textLabel.setForeground(Color.WHITE);
                textLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
                content.add(textLabel);
            }
        }

        // --- piede: ora, "modificato", spunte
        String footer = formatTime(m.time) + (m.edited && !m.deleted ? "  \u00B7  modificato" : "");
        JLabel timeLabel = new JLabel(footer);
        timeLabel.setFont(font(Font.PLAIN, 10));
        timeLabel.setForeground(isMe ? new Color(215, 230, 255) : COLOR_TEXT_MUTED);
        JPanel footerPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        footerPanel.setOpaque(false);
        footerPanel.add(timeLabel);
        if (isMe && !m.deleted) {
            JLabel tick = new JLabel();
            tick.setFont(font(Font.BOLD, 10));
            if (m.status == STATUS_PENDING) {
                tick.setText("   in attesa");
                tick.setForeground(new Color(255, 225, 150));
            } else if (m.status == STATUS_READ && !profile.noReceipts) {
                tick.setText("   \u2713\u2713");
                tick.setForeground(new Color(120, 255, 210));
            } else {
                tick.setText("   \u2713");
                tick.setForeground(new Color(215, 230, 255));
            }
            footerPanel.add(tick);
        }

        bubble.add(senderLabel, BorderLayout.NORTH);
        bubble.add(content, BorderLayout.CENTER);
        bubble.add(footerPanel, BorderLayout.SOUTH);

        JPanel row = new JPanel(new BorderLayout());
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(4, 0, 4, 0));
        row.add(bubble, isMe ? BorderLayout.EAST : BorderLayout.WEST);
        // impedisce al BoxLayout di stirare verticalmente le bolle
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));

        // Menu del messaggio (tasto destro)
        boolean writable = !c.blocked && !c.deleted;
        JPopupMenu pm = styledPopup();
        if (m.deleted) {
            pm.add(menuItem("Rimuovi dalla cronologia", e -> deleteForMe(c, m)));
        } else {
            if (writable) {
                pm.add(menuItem("Rispondi", e -> setReply(m)));
            }
            pm.add(menuItem("Inoltra", e -> forwardMessage(m)));
            if (isMe && writable && !m.hasMedia()) {
                pm.add(menuItem("Modifica", e -> editMessage(c, m)));
            }
            if (m.hasMedia()) {
                Path p = mediaDir().resolve(m.mediaFile);
                if (!"FILE".equals(m.mediaKind)) {
                    pm.add(menuItem("Apri", e -> openExternal(p)));
                }
                pm.add(menuItem("Salva con nome...", e -> saveMediaAs(m)));
            } else {
                pm.add(menuItem("Copia testo", e ->
                        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(m.text), null)));
            }
            pm.addSeparator();
            if (isMe && writable) {
                pm.add(menuItem("Elimina per tutti", e -> deleteForAll(c, m)));
            }
            pm.add(menuItem("Elimina per me", e -> deleteForMe(c, m)));
        }
        attachPopup(row, pm);

        chatMessagesPanel.add(row);
    }

    /** Riquadro con il messaggio a cui si risponde. */
    private JComponent buildQuote(ChatMessage m) {
        String rs = nz(m.replySender);
        String who = rs.equalsIgnoreCase(myNickname) ? "Tu" : rs;
        Color dark = new Color(0, 0, 0, 70);
        RoundedPanel q = new RoundedPanel(dark, dark, 10);
        q.setLayout(new BorderLayout(6, 0));
        q.setBorder(new EmptyBorder(4, 6, 4, 8));

        JPanel bar = new JPanel();
        bar.setBackground(avatarColor(rs).brighter());
        bar.setPreferredSize(new Dimension(3, 10));
        q.add(bar, BorderLayout.WEST);

        JPanel t = new JPanel(new GridLayout(2, 1));
        t.setOpaque(false);
        t.add(plainLabel(who, font(Font.BOLD, 11), new Color(220, 235, 255)));
        t.add(plainLabel(ellipsizeChars(nz(m.replyText), 38), font(Font.PLAIN, 11), new Color(200, 210, 225)));
        q.add(t, BorderLayout.CENTER);

        q.setAlignmentX(Component.LEFT_ALIGNMENT);
        q.setMaximumSize(new Dimension(Integer.MAX_VALUE, q.getPreferredSize().height));
        return q;
    }

    // --- allegati nelle bolle -------------------------------------------------

    private Path mediaDir() {
        return ProfileStore.mediaDir(myNickname);
    }

    private JComponent buildMedia(ChatMessage m) {
        final Path p = mediaDir().resolve(m.mediaFile);
        final String kind = m.mediaKind;
        boolean exists = Files.exists(p);

        if (exists) {
            if ("IMG".equals(kind) || "GIF".equals(kind)) {
                ImageIcon icon = thumbnail(m.mediaFile, p, kind);
                if (icon != null) {
                    JLabel l = new JLabel(icon);
                    l.setCursor(new Cursor(Cursor.HAND_CURSOR));
                    l.setToolTipText("Clicca per ingrandire");
                    l.addMouseListener(new MouseAdapter() {
                        @Override
                        public void mouseClicked(MouseEvent e) {
                            if (SwingUtilities.isLeftMouseButton(e)) {
                                openImageViewer(p, kind);
                            }
                        }
                    });
                    return l;
                }
            } else if ("AUD".equals(kind) && isPlayable(nz(m.mediaName))) {
                return audioPanel(m, p);
            }
        }
        return fileCard(m, p, exists);
    }

    private ImageIcon thumbnail(String cacheKey, Path p, String kind) {
        ImageIcon cached = THUMBS.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        ImageIcon icon = null;
        try {
            if ("GIF".equals(kind)) {
                ImageIcon src = new ImageIcon(p.toString());
                int w = src.getIconWidth();
                int h = src.getIconHeight();
                if (w > 0 && h > 0) {
                    double s = Math.min(1.0, Math.min((double) THUMB_MAX / w, (double) THUMB_MAX / h));
                    icon = s < 1.0
                            ? new ImageIcon(src.getImage().getScaledInstance(
                            Math.max(1, (int) (w * s)), Math.max(1, (int) (h * s)), Image.SCALE_DEFAULT))
                            : src;
                }
            } else {
                BufferedImage bi = ImageIO.read(p.toFile());
                if (bi != null) {
                    icon = new ImageIcon(fit(bi, THUMB_MAX, THUMB_MAX));
                }
            }
        } catch (IOException | RuntimeException e) {
            icon = null;
        }
        if (icon != null) {
            THUMBS.put(cacheKey, icon);
        }
        return icon;
    }

    private JComponent audioPanel(ChatMessage m, Path p) {
        JPanel pnl = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        pnl.setOpaque(false);
        final String id = m.id;
        final PlayButton pb = new PlayButton(32, () -> AudioPlayer.isPlaying(id));
        pb.addActionListener(e -> {
            try {
                AudioPlayer.toggle(id, p, pb);
            } catch (Exception ex) {
                openExternal(p);
            }
        });
        String name = nz(m.mediaName);
        String label = name.startsWith("vocale_") ? "Messaggio vocale" : ellipsizeChars(name, 28);
        String dur = durationOf(m.mediaFile, p);
        pnl.add(pb);
        pnl.add(plainLabel(dur.isEmpty() ? label : label + "   " + dur, font(Font.PLAIN, 13), Color.WHITE));
        return pnl;
    }

    private JComponent fileCard(ChatMessage m, Path p, boolean exists) {
        JPanel card = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        card.setOpaque(false);
        String kind = m.mediaKind;
        String type;
        if ("VID".equals(kind)) {
            type = "Video";
        } else if ("AUD".equals(kind)) {
            type = "Audio";
        } else if ("IMG".equals(kind) || "GIF".equals(kind)) {
            type = "Immagine";
        } else {
            type = "File";
        }
        String size = "";
        if (exists) {
            try {
                size = "  (" + humanSize(Files.size(p)) + ")";
            } catch (IOException ignore) {
                // niente da fare
            }
        } else {
            size = "  (non disponibile)";
        }
        card.add(plainLabel(type + ": " + ellipsizeChars(nz(m.mediaName), 28) + size,
                font(Font.PLAIN, 13), Color.WHITE));
        if (exists) {
            boolean openable = !"FILE".equals(kind);
            FlatButton b = new FlatButton(openable ? "Apri" : "Salva...",
                    new Color(255, 255, 255, 70), new Color(255, 255, 255, 40), 5, 14);
            b.addActionListener(e -> {
                if (openable) {
                    openExternal(p);
                } else {
                    saveMediaAs(m);
                }
            });
            card.add(b);
        }
        return card;
    }

    private void openImageViewer(Path p, String kind) {
        try {
            Icon icon;
            if ("GIF".equals(kind)) {
                icon = new ImageIcon(p.toString());
            } else {
                BufferedImage bi = ImageIO.read(p.toFile());
                if (bi == null) {
                    openExternal(p);
                    return;
                }
                Dimension scr = Toolkit.getDefaultToolkit().getScreenSize();
                icon = new ImageIcon(fit(bi, (int) (scr.width * 0.8), (int) (scr.height * 0.8)));
            }
            JDialog d = new JDialog(this, "Anteprima", false);
            JLabel l = new JLabel(icon);
            l.setBorder(new EmptyBorder(8, 8, 8, 8));
            JScrollPane sp = new JScrollPane(l);
            sp.getViewport().setBackground(COLOR_BG_DARK);
            d.setContentPane(sp);
            d.pack();
            Dimension scr = Toolkit.getDefaultToolkit().getScreenSize();
            d.setSize(Math.min(d.getWidth(), (int) (scr.width * 0.85)),
                    Math.min(d.getHeight(), (int) (scr.height * 0.85)));
            d.setLocationRelativeTo(this);
            d.setVisible(true);
        } catch (IOException | RuntimeException e) {
            openExternal(p);
        }
    }

    private void openExternal(Path p) {
        try {
            if (!Files.exists(p)) {
                JOptionPane.showMessageDialog(this, "Il file non e' piu' disponibile.");
                return;
            }
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(p.toFile());
            } else {
                JOptionPane.showMessageDialog(this, "Apertura non supportata. File in:\n" + p);
            }
        } catch (IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(this, "Impossibile aprire il file: " + e.getMessage());
        }
    }

    private void saveMediaAs(ChatMessage m) {
        Path src = mediaDir().resolve(m.mediaFile);
        if (!Files.exists(src)) {
            JOptionPane.showMessageDialog(this, "Il file non e' piu' disponibile.");
            return;
        }
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File(nz(m.mediaName)));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        try {
            Files.copy(src, fc.getSelectedFile().toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Salvataggio non riuscito: " + e.getMessage(),
                    "Salva con nome", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void attachPopup(Component comp, JPopupMenu pm) {
        MouseAdapter ma = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                maybeShow(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeShow(e);
            }

            private void maybeShow(MouseEvent e) {
                if (e.isPopupTrigger()) {
                    pm.show(e.getComponent(), e.getX(), e.getY());
                }
            }
        };
        comp.addMouseListener(ma);
        if (comp instanceof Container) {
            for (Component ch : ((Container) comp).getComponents()) {
                attachPopup(ch, pm);
            }
        }
    }

    // =====================================================================
    // UTILITA'
    // =====================================================================

    // =====================================================================
    // CHIAMATE, VIDEOCHIAMATE E ASSISTENTE "NEXUS"
    // =====================================================================

    private void initCalls() {
        calls = new CallManager(new CallManager.Host() {
            @Override
            public boolean send(String target, String payload) {
                return transmit(target, payload);
            }

            @Override
            public String myNick() {
                return myNickname;
            }

            @Override
            public Window owner() {
                return NexusChatGUI.this;
            }
        });
    }

    private void startCall(boolean video) {
        if (selectedKey == null || !onlineUsers.containsKey(selectedKey)) {
            return;
        }
        calls.start(nicknameOf(selectedKey), video);
    }

    private void showAssistant() {
        if (assistant == null) {
            assistant = new NexusAssistant(this, new NexusAssistant.Actions() {
                @Override
                public List<String> onlineNames() {
                    List<String> l = new ArrayList<>();
                    for (UserItem u : onlineUsers.values()) {
                        l.add(u.nickname);
                    }
                    return l;
                }

                @Override
                public String me() {
                    return myNickname;
                }

                @Override
                public String serverInfo() {
                    return "Server: " + serverHost + ":" + serverPort + (connected ? " (connesso)" : " (non connesso)");
                }

                @Override
                public String unreadSummary() {
                    StringBuilder sb = new StringBuilder();
                    for (Conversation cv : profile.conversations.values()) {
                        if (cv.unread > 0 && !cv.blocked && !cv.deleted) {
                            if (sb.length() > 0) {
                                sb.append(", ");
                            }
                            sb.append(cv.nickname).append(" (").append(cv.unread).append(")");
                        }
                    }
                    return sb.toString();
                }

                @Override
                public boolean call(String nick, boolean video) {
                    UserItem u = onlineUsers.get(lower(nick));
                    if (u == null || calls == null) {
                        return false;
                    }
                    calls.start(u.nickname, video);
                    return true;
                }

                @Override
                public boolean sendText(String nick, String message) {
                    String key = lower(nick);
                    if (!onlineUsers.containsKey(key) && !profile.conversations.containsKey(key)) {
                        return false;
                    }
                    String t = clean(message);
                    if (t.isEmpty()) {
                        return false;
                    }
                    Conversation cv = getConv(nicknameOf(key), true);
                    if (cv.blocked) {
                        return false;
                    }
                    cv.deleted = false;
                    ChatMessage m = new ChatMessage(newId(), myNickname, t, true);
                    m.status = STATUS_PENDING;
                    cv.messages.add(m);
                    saveProfile();
                    refreshList();
                    if (key.equals(selectedKey)) {
                        renderChat(true);
                    }
                    flushContact(key);
                    return true;
                }

                @Override
                public boolean endCall() {
                    return calls != null && calls.endCurrentCall();
                }

                @Override
                public boolean isInCall() {
                    return calls != null && calls.inCall();
                }

                @Override
                public boolean createGroup() {
                    if (!connected) return false;
                    showCreateGroupDialog();
                    return true;
                }

                @Override
                public boolean openChat(String nick) {
                    String key = lower(nick);
                    if (!onlineUsers.containsKey(key) && !profile.conversations.containsKey(key)) {
                        return false;
                    }
                    if (currentView != View.CHAT) {
                        switchView(View.CHAT);
                    }
                    selectedKey = key;
                    Conversation cv = profile.conversations.get(key);
                    if (cv != null) {
                        cv.unread = 0;
                    }
                    refreshList();
                    renderChat(true);
                    markViewed();
                    bringToFront();
                    return true;
                }
            });
        }
        // Registra il collegamento tra il microfono del browser e l'assistente Java.
        // Senza questa registrazione il browser trascrive la voce, ma i comandi
        // (ad esempio "aiuto" o "chiama Marco") non arrivano mai a NexusAssistant.
        HeyNexus.install(() -> assistant);
        assistant.open();
    }

    private static Font font(int style, int size) {        return new Font("Segoe UI", style, size);
    }

    private static Graphics2D smooth(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g2;
    }

    private static Color avatarColor(String nick) {
        int h = nick == null ? 0 : nick.toLowerCase(Locale.ROOT).hashCode();
        return AVATAR_COLORS[(h & 0x7fffffff) % AVATAR_COLORS.length];
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static long parseTime(String s) {
        long now = System.currentTimeMillis();
        try {
            long t = Long.parseLong(s);
            return (t <= 0 || t > now) ? now : t;
        } catch (NumberFormatException e) {
            return now;
        }
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        s = s.replace('\r', ' ').replace('\n', ' ').replace(SEP, " ").trim();
        if (s.length() > MAX_TEXT) {
            s = s.substring(0, MAX_TEXT);
        }
        return s;
    }

    private static String ellipsizeChars(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, Math.max(0, max - 3)) + "...";
    }

    /** Nome file sicuro: niente percorsi, niente caratteri speciali. */
    private static String sanitizeName(String n) {
        n = n == null ? "" : n;
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", "_").trim();
        while (n.startsWith(".")) {
            n = n.substring(1);
        }
        if (n.length() > 80) {
            n = n.substring(n.length() - 80);
        }
        return n.isEmpty() ? "file" : n;
    }

    private static String kindOf(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".gif")) {
            return "GIF";
        }
        if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".bmp")) {
            return "IMG";
        }
        if (n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".avi") || n.endsWith(".mkv")
                || n.endsWith(".webm") || n.endsWith(".m4v")) {
            return "VID";
        }
        if (n.endsWith(".wav") || n.endsWith(".mp3") || n.endsWith(".ogg") || n.endsWith(".m4a")
                || n.endsWith(".aac") || n.endsWith(".flac") || n.endsWith(".aiff") || n.endsWith(".au")) {
            return "AUD";
        }
        return "FILE";
    }

    private static boolean isPlayable(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".wav") || n.endsWith(".aiff") || n.endsWith(".aif") || n.endsWith(".au");
    }

    private static String humanSize(long b) {
        if (b < 1024) {
            return b + " B";
        }
        if (b < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.0f KB", b / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", b / (1024.0 * 1024.0));
    }

    private static String durationOf(String cacheKey, Path p) {
        String d = DURATIONS.get(cacheKey);
        if (d != null) {
            return d;
        }
        d = "";
        try (AudioInputStream a = AudioSystem.getAudioInputStream(p.toFile())) {
            long frames = a.getFrameLength();
            float rate = a.getFormat().getFrameRate();
            if (frames > 0 && rate > 0) {
                int s = Math.round(frames / rate);
                d = String.format("%d:%02d", s / 60, s % 60);
            }
        } catch (Exception ignore) {
            // formato non leggibile
        }
        DURATIONS.put(cacheKey, d);
        return d;
    }

    /** Testo breve che descrive un messaggio (anteprime, notifiche, risposte). */
    private static String describe(ChatMessage m) {
        if (m.deleted) {
            return "Messaggio eliminato";
        }
        if (m.mediaKind != null) {
            if ("IMG".equals(m.mediaKind)) {
                return "Foto";
            }
            if ("GIF".equals(m.mediaKind)) {
                return "GIF";
            }
            if ("VID".equals(m.mediaKind)) {
                return "Video";
            }
            if ("AUD".equals(m.mediaKind)) {
                return nz(m.mediaName).startsWith("vocale_") ? "Messaggio vocale" : "Audio";
            }
            return "File: " + nz(m.mediaName);
        }
        return nz(m.text);
    }

    /** Riduce l'immagine (a passi, per una resa migliore) senza mai ingrandirla. */
    private static BufferedImage fit(BufferedImage src, int maxW, int maxH) {
        double s = Math.min(1.0, Math.min((double) maxW / src.getWidth(), (double) maxH / src.getHeight()));
        if (s >= 1.0) {
            return src;
        }
        return scaleTo(src, Math.max(1, (int) (src.getWidth() * s)), Math.max(1, (int) (src.getHeight() * s)));
    }

    private static BufferedImage scaleTo(BufferedImage src, int w, int h) {
        BufferedImage cur = src;
        int cw = src.getWidth();
        int ch = src.getHeight();
        while (cw / 2 >= w && ch / 2 >= h) {
            cw /= 2;
            ch /= 2;
            cur = drawScaled(cur, cw, ch);
        }
        return drawScaled(cur, w, h);
    }

    private static BufferedImage drawScaled(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    private static String escapeHTML(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("\n", "<br>");
    }

    /** Inserisce spazi "invisibili" nelle parole lunghissime, cosi' le bolle vanno a capo. */
    private static String breakLongWords(String s) {
        StringBuilder sb = new StringBuilder();
        int run = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            sb.append(ch);
            if (Character.isWhitespace(ch)) {
                run = 0;
            } else if (++run >= 24) {
                sb.append('\u200B');
                run = 0;
            }
        }
        return sb.toString();
    }

    private static String formatTime(long t) {
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(t);
        boolean sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR);
        return (sameDay ? HOUR_FMT : DATE_FMT).format(new Date(t));
    }

    private static String ellipsize(String s, FontMetrics fm, int maxW) {
        if (maxW <= 0) {
            return "";
        }
        if (fm.stringWidth(s) <= maxW) {
            return s;
        }
        int i = s.length();
        while (i > 0 && fm.stringWidth(s.substring(0, i) + "...") > maxW) {
            i--;
        }
        return s.substring(0, i) + "...";
    }

    private static void drawCentered(Graphics2D g2, String text, Font f, Color color, int w, int h) {
        g2.setFont(f);
        g2.setColor(color);
        FontMetrics fm = g2.getFontMetrics();
        int x = (w - fm.stringWidth(text)) / 2;
        int y = (h - fm.getHeight()) / 2 + fm.getAscent();
        g2.drawString(text, x, y);
    }

    // =====================================================================
    // RIPRODUZIONE AUDIO
    // =====================================================================

    private static class AudioPlayer {
        static JComponent host;
        private static Clip clip;
        private static String current;

        static boolean isPlaying(String key) {
            return clip != null && key.equals(current) && clip.isRunning();
        }

        static void toggle(String key, Path file, JComponent btn) throws Exception {
            boolean same = isPlaying(key);
            stop();
            if (same) {
                return;
            }
            try (AudioInputStream ais = AudioSystem.getAudioInputStream(file.toFile())) {
                final Clip c = AudioSystem.getClip();
                c.open(ais);
                clip = c;
                current = key;
                c.addLineListener(ev -> {
                    if (ev.getType() == LineEvent.Type.STOP) {
                        SwingUtilities.invokeLater(() -> {
                            if (clip == c) {
                                c.close();
                                clip = null;
                                current = null;
                                repaintHost();
                            }
                        });
                    }
                });
                c.start();
            }
            repaintHost();
        }

        static void stop() {
            if (clip != null) {
                Clip c = clip;
                clip = null;
                current = null;
                c.stop();
                c.close();
                repaintHost();
            }
        }

        private static void repaintHost() {
            if (host != null) {
                host.repaint();
            }
        }
    }

    // =====================================================================
    // CLASSI DI SUPPORTO GRAFICO
    // =====================================================================

    private static class UserItem {
        final String nickname;
        final String ip;
        final boolean online;
        final Conversation conv;
        final String keyOverride;

        UserItem(String nickname, String ip, boolean online, Conversation conv) {
            this(nickname, ip, online, conv, null);
        }

        UserItem(String nickname, String ip, boolean online, Conversation conv, String keyOverride) {
            this.nickname = nickname;
            this.ip = ip == null ? "" : ip;
            this.online = online;
            this.conv = conv;
            this.keyOverride = keyOverride;
        }

        String key() {
            return keyOverride != null ? keyOverride : nickname.toLowerCase(Locale.ROOT);
        }

        long lastTime() {
            if (conv == null || conv.messages.isEmpty()) {
                return 0;
            }
            return conv.messages.get(conv.messages.size() - 1).time;
        }

        String preview() {
            if (conv != null && !conv.messages.isEmpty()) {
                ChatMessage m = conv.messages.get(conv.messages.size() - 1);
                return (m.mine ? "Tu: " : "") + describe(m);
            }
            return ip.isEmpty() ? "" : "IP: " + ip;
        }
    }

    /** Riga della lista contatti: avatar, nome, anteprima, ora, badge messaggi non letti. */
    private static class ContactRow extends JPanel implements ListCellRenderer<UserItem> {
        private UserItem item;
        private boolean selected;

        ContactRow() {
            setOpaque(true);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends UserItem> list, UserItem value,
                                                      int index, boolean isSelected, boolean cellHasFocus) {
            this.item = value;
            this.selected = isSelected;
            return this;
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(10, 64);
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (item == null) {
                return;
            }
            Graphics2D g2 = smooth(g);
            int w = getWidth();
            int h = getHeight();

            g2.setColor(selected ? COLOR_SELECTED : COLOR_SIDEBAR);
            g2.fillRect(0, 0, w, h);
            if (selected) {
                g2.setPaint(new GradientPaint(0, 0, COLOR_CYAN, 0, h, COLOR_VIOLET));
                g2.fillRect(0, 0, 3, h);
            }

            new AvatarIcon(item.keyOverride != null ? item.keyOverride : item.nickname, 40,
                    item.keyOverride != null ? -1 : (item.online ? 1 : 0)).paintIcon(this, g2, 14, (h - 40) / 2);

            int textX = 66;
            int pad = 14;
            Conversation c = item.conv;

            // ora ultimo messaggio
            String time = "";
            if (c != null && !c.messages.isEmpty()) {
                time = formatTime(c.messages.get(c.messages.size() - 1).time);
            }
            g2.setFont(font(Font.PLAIN, 10));
            FontMetrics fmT = g2.getFontMetrics();
            int timeW = fmT.stringWidth(time);
            g2.setColor(COLOR_TEXT_MUTED);
            g2.drawString(time, w - pad - timeW, h / 2 - 8);

            // nome
            g2.setFont(font(Font.BOLD, 13));
            FontMetrics fmN = g2.getFontMetrics();
            g2.setColor(COLOR_TEXT_PRIMARY);
            g2.drawString(ellipsize(item.nickname, fmN, w - textX - pad - timeW - 8), textX, h / 2 - 6);

            // anteprima
            int unread = c != null ? c.unread : 0;
            int badgeW = unread > 0 ? 28 : 0;
            g2.setFont(font(Font.PLAIN, 12));
            FontMetrics fmP = g2.getFontMetrics();
            g2.setColor(COLOR_TEXT_MUTED);
            g2.drawString(ellipsize(item.preview(), fmP, w - textX - pad - badgeW), textX, h / 2 + 14);

            // badge non letti
            if (unread > 0) {
                String n = unread > 99 ? "99+" : String.valueOf(unread);
                int bw = 22;
                int bh = 18;
                int bx = w - pad - bw;
                int by = h / 2 + 2;
                g2.setPaint(new GradientPaint(bx, by, COLOR_MAGENTA, bx + bw, by + bh, COLOR_ORANGE));
                g2.fillRoundRect(bx, by, bw, bh, bh, bh);
                g2.translate(bx, by);
                drawCentered(g2, n, font(Font.BOLD, 10), Color.WHITE, bw, bh);
                g2.translate(-bx, -by);
            }

            // separatore
            g2.setColor(COLOR_BG_DARK);
            g2.drawLine(textX, h - 1, w, h - 1);
            g2.dispose();
        }
    }

    /** Logo NEXUS: esagono sfumato con fumetto e "N", piu' tre nodi colorati. */
    private static class LogoIcon implements Icon {
        private final int size;

        LogoIcon(int size) {
            this.size = size;
        }

        static BufferedImage image(int size) {
            BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            new LogoIcon(size).paintIcon(null, g, 0, 0);
            g.dispose();
            return img;
        }

        @Override
        public int getIconWidth() {
            return size;
        }

        @Override
        public int getIconHeight() {
            return size;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = smooth(g);
            g2.translate(x, y);
            double s = size / 100.0;
            g2.scale(s, s);

            // esagono
            Path2D hex = new Path2D.Double();
            for (int i = 0; i < 6; i++) {
                double a = Math.toRadians(-90 + 60 * i);
                double px = 50 + 44 * Math.cos(a);
                double py = 50 + 44 * Math.sin(a);
                if (i == 0) {
                    hex.moveTo(px, py);
                } else {
                    hex.lineTo(px, py);
                }
            }
            hex.closePath();

            g2.setPaint(new LinearGradientPaint(new Point2D.Double(8, 8), new Point2D.Double(92, 92),
                    new float[]{0f, 0.5f, 1f}, new Color[]{COLOR_CYAN, COLOR_VIOLET, COLOR_MAGENTA}));
            g2.fill(hex);
            g2.setStroke(new BasicStroke(8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(hex);

            // fumetto
            g2.setColor(new Color(255, 255, 255, 245));
            g2.fill(new RoundRectangle2D.Double(24, 28, 52, 36, 16, 16));
            Path2D tail = new Path2D.Double();
            tail.moveTo(34, 60);
            tail.lineTo(30, 77);
            tail.lineTo(49, 62);
            tail.closePath();
            g2.fill(tail);

            // lettera N
            g2.setPaint(new GradientPaint(36, 36, COLOR_VIOLET, 64, 58, COLOR_MAGENTA));
            g2.setStroke(new BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            Path2D n = new Path2D.Double();
            n.moveTo(38, 56);
            n.lineTo(38, 37);
            n.lineTo(62, 56);
            n.lineTo(62, 37);
            g2.draw(n);

            // nodi
            drawNode(g2, 50, 6, COLOR_YELLOW);
            drawNode(g2, 88.1, 72, COLOR_ONLINE_GREEN);
            drawNode(g2, 11.9, 72, COLOR_ORANGE);

            g2.dispose();
        }

        private static void drawNode(Graphics2D g2, double cx, double cy, Color color) {
            g2.setColor(Color.WHITE);
            g2.fill(new Ellipse2D.Double(cx - 8, cy - 8, 16, 16));
            g2.setColor(color);
            g2.fill(new Ellipse2D.Double(cx - 5.5, cy - 5.5, 11, 11));
        }
    }

    /** Avatar circolare: foto profilo se presente, altrimenti iniziale colorata, con pallino di stato. */
    private static class AvatarIcon implements Icon {
        private final String nick;
        private final int size;
        private final int status; // -1 nessuno, 0 offline, 1 online

        AvatarIcon(String nick, int size, int status) {
            this.nick = nick == null ? "?" : nick;
            this.size = size;
            this.status = status;
        }

        @Override
        public int getIconWidth() {
            return size;
        }

        @Override
        public int getIconHeight() {
            return size;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = smooth(g);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

            BufferedImage photo = AVATARS.get(nick.toLowerCase(Locale.ROOT));
            if (photo != null) {
                Shape old = g2.getClip();
                g2.clip(new Ellipse2D.Double(x, y, size, size));
                g2.drawImage(photo, x, y, size, size, null);
                g2.setClip(old);
            } else {
                Color base = avatarColor(nick);
                g2.setPaint(new GradientPaint(x, y, base.brighter(), x + size, y + size, base.darker()));
                g2.fillOval(x, y, size, size);

                String initial = nick.isEmpty() ? "?" : nick.substring(0, 1).toUpperCase(Locale.ROOT);
                g2.translate(x, y);
                drawCentered(g2, initial, font(Font.BOLD, (int) (size * 0.45)), Color.WHITE, size, size);
                g2.translate(-x, -y);
            }

            if (status >= 0) {
                int d = Math.max(10, size / 4 + 2);
                int dx = x + size - d - 1;
                int dy = y + size - d - 1;
                g2.setColor(COLOR_SIDEBAR);
                g2.fillOval(dx - 2, dy - 2, d + 4, d + 4);
                g2.setColor(status == 1 ? COLOR_ONLINE_GREEN : COLOR_OFFLINE);
                g2.fillOval(dx, dy, d, d);
            }
            g2.dispose();
        }
    }

    private static class DotIcon implements Icon {
        private final Color color;
        private final int size;

        DotIcon(Color color, int size) {
            this.color = color;
            this.size = size;
        }

        @Override
        public int getIconWidth() {
            return size;
        }

        @Override
        public int getIconHeight() {
            return size;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = smooth(g);
            g2.setColor(color);
            g2.fillOval(x, y, size, size);
            g2.dispose();
        }
    }

    /** Etichetta con testo a gradiente. */
    private static class GradientLabel extends JLabel {
        GradientLabel(String text) {
            super(text);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            int tw = Math.max(1, fm.stringWidth(getText()));
            int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g2.setPaint(new GradientPaint(0, 0, COLOR_CYAN, tw, 0, COLOR_MAGENTA));
            g2.drawString(getText(), 0, y);
            g2.dispose();
        }
    }

    private static class RoundedPanel extends JPanel {
        private final Color c1;
        private final Color c2;
        private final int arc;

        RoundedPanel(Color c1, Color c2, int arc) {
            this.c1 = c1;
            this.c2 = c2;
            this.arc = arc;
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            if (c1.equals(c2)) {
                g2.setColor(c1);
            } else {
                g2.setPaint(new GradientPaint(0, 0, c1, getWidth(), getHeight(), c2));
            }
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
            g2.dispose();
        }
    }

    private static class HintTextField extends JTextField {
        private String hint = "";

        void setHint(String hint) {
            this.hint = hint;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (getText().isEmpty() && hint != null && !hint.isEmpty()) {
                Graphics2D g2 = smooth(g);
                g2.setColor(COLOR_TEXT_MUTED);
                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                Insets in = getInsets();
                int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                g2.drawString(ellipsize(hint, fm, getWidth() - in.left - in.right), in.left, y);
                g2.dispose();
            }
        }
    }

    private static class FlatButton extends JButton {
        private final Color c1;
        private final Color c2;

        FlatButton(String text, Color c1, Color c2) {
            this(text, c1, c2, 11, 24);
        }

        FlatButton(String text, Color c1, Color c2, int vPad, int hPad) {
            super(text);
            this.c1 = c1;
            this.c2 = c2;
            setFont(font(Font.BOLD, 12));
            setForeground(Color.WHITE);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setBorder(new EmptyBorder(vPad, hPad, vPad, hPad));
            setCursor(new Cursor(Cursor.HAND_CURSOR));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            boolean on = isEnabled();
            Color a = on ? c1 : COLOR_OFFLINE;
            Color b = on ? c2 : COLOR_OFFLINE;
            if (on && getModel().isPressed()) {
                a = a.darker();
                b = b.darker();
            } else if (on && getModel().isRollover()) {
                a = a.brighter();
                b = b.brighter();
            }
            g2.setPaint(new GradientPaint(0, 0, a, getWidth(), 0, b));
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
            drawCentered(g2, getText(), getFont(), on ? Color.WHITE : new Color(200, 205, 215),
                    getWidth(), getHeight());
            g2.dispose();
        }
    }

    private static class TabButton extends JToggleButton {
        TabButton(String text) {
            super(text);
            setFont(font(Font.BOLD, 11));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setBorder(new EmptyBorder(10, 4, 10, 4));
            setCursor(new Cursor(Cursor.HAND_CURSOR));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            drawCentered(g2, getText(), getFont(),
                    isSelected() ? COLOR_TEXT_PRIMARY : COLOR_TEXT_MUTED, getWidth(), getHeight());
            if (isSelected()) {
                g2.setPaint(new GradientPaint(0, 0, COLOR_CYAN, getWidth(), 0, COLOR_VIOLET));
                g2.fillRoundRect(10, getHeight() - 3, getWidth() - 20, 3, 3, 3);
            }
            g2.dispose();
        }
    }

    /** Pulsante con tre puntini verticali (menu). */
    private static class DotsButton extends JButton {
        DotsButton() {
            setPreferredSize(new Dimension(34, 34));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setToolTipText("Opzioni");
            setCursor(new Cursor(Cursor.HAND_CURSOR));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            int w = getWidth();
            int h = getHeight();
            if (getModel().isRollover()) {
                g2.setColor(new Color(255, 255, 255, 28));
                g2.fillOval(0, 0, w, h);
            }
            g2.setColor(COLOR_TEXT_PRIMARY);
            for (int i = -1; i <= 1; i++) {
                g2.fillOval(w / 2 - 2, h / 2 - 2 + i * 7, 4, 4);
            }
            g2.dispose();
        }
    }

    /** Pulsanti tondi con icona disegnata: allega, microfono, stop registrazione, chiudi. */
    private static class IconButton extends JButton {
        static final int ATTACH = 0;
        static final int MIC = 1;
        static final int STOP = 2;
        static final int CLOSE = 3;

        private int kind;

        IconButton(int kind) {
            this.kind = kind;
            setPreferredSize(new Dimension(38, 38));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(new Cursor(Cursor.HAND_CURSOR));
        }

        void setKind(int k) {
            this.kind = k;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            int w = getWidth();
            int h = getHeight();
            int d = Math.min(w, h) - 2;
            int ox = (w - d) / 2;
            int oy = (h - d) / 2;
            int cx = w / 2;
            int cy = h / 2;
            boolean on = isEnabled();

            if (kind == STOP) {
                g2.setColor(on ? COLOR_DANGER : COLOR_OFFLINE);
                g2.fillOval(ox, oy, d, d);
                g2.setColor(Color.WHITE);
                g2.fillRoundRect(cx - 5, cy - 5, 10, 10, 3, 3);
            } else {
                if (on && getModel().isRollover()) {
                    g2.setColor(new Color(255, 255, 255, 28));
                    g2.fillOval(ox, oy, d, d);
                }
                g2.setColor(on ? COLOR_TEXT_PRIMARY : COLOR_OFFLINE);
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                if (kind == ATTACH) {
                    g2.drawOval(ox + 1, oy + 1, d - 2, d - 2);
                    g2.drawLine(cx - 6, cy, cx + 6, cy);
                    g2.drawLine(cx, cy - 6, cx, cy + 6);
                } else if (kind == MIC) {
                    g2.fillRoundRect(cx - 4, cy - 10, 8, 13, 8, 8);
                    g2.drawArc(cx - 8, cy - 8, 16, 14, 180, 180);
                    g2.drawLine(cx, cy + 6, cx, cy + 10);
                    g2.drawLine(cx - 4, cy + 10, cx + 4, cy + 10);
                } else {
                    g2.drawLine(cx - 5, cy - 5, cx + 5, cy + 5);
                    g2.drawLine(cx - 5, cy + 5, cx + 5, cy - 5);
                }
            }
            g2.dispose();
        }
    }

    /** Pulsante play/stop dentro le bolle dei messaggi vocali. */
    private static class PlayButton extends JButton {
        private final BooleanSupplier playing;

        PlayButton(int size, BooleanSupplier playing) {
            this.playing = playing;
            setPreferredSize(new Dimension(size, size));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(new Cursor(Cursor.HAND_CURSOR));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            int w = getWidth();
            int h = getHeight();
            g2.setColor(new Color(255, 255, 255, getModel().isRollover() ? 95 : 65));
            g2.fillOval(0, 0, w - 1, h - 1);
            g2.setColor(Color.WHITE);
            if (playing.getAsBoolean()) {
                g2.fillRoundRect(w / 2 - 6, h / 2 - 6, 4, 12, 2, 2);
                g2.fillRoundRect(w / 2 + 2, h / 2 - 6, 4, 12, 2, 2);
            } else {
                Path2D tri = new Path2D.Double();
                tri.moveTo(w / 2.0 - 4, h / 2.0 - 7);
                tri.lineTo(w / 2.0 + 7, h / 2.0);
                tri.lineTo(w / 2.0 - 4, h / 2.0 + 7);
                tri.closePath();
                g2.fill(tri);
            }
            g2.dispose();
        }
    }

    private static class SlimScrollBarUI extends BasicScrollBarUI {
        @Override
        protected void configureScrollBarColors() {
            super.configureScrollBarColors();
            thumbColor = new Color(70, 86, 112);
            trackColor = COLOR_CHAT_BG;
        }

        @Override
        protected JButton createDecreaseButton(int orientation) {
            return zeroButton();
        }

        @Override
        protected JButton createIncreaseButton(int orientation) {
            return zeroButton();
        }

        private JButton zeroButton() {
            JButton b = new JButton();
            Dimension z = new Dimension(0, 0);
            b.setPreferredSize(z);
            b.setMinimumSize(z);
            b.setMaximumSize(z);
            return b;
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle r) {
            g.setColor(trackColor);
            g.fillRect(r.x, r.y, r.width, r.height);
        }

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty() || !scrollbar.isEnabled()) {
                return;
            }
            Graphics2D g2 = smooth(g);
            g2.setColor(thumbColor);
            g2.fillRoundRect(r.x + 2, r.y + 2, r.width - 4, r.height - 4, 8, 8);
            g2.dispose();
        }
    }

    /** Finestrella di notifica (usata quando la barra di sistema non e' disponibile). */
    private static class Toast extends JWindow {
        private Toast(String title, String text) {
            setAlwaysOnTop(true);
            setFocusableWindowState(false);

            JPanel p = new JPanel(new BorderLayout(0, 3));
            p.setBackground(COLOR_SIDEBAR);
            p.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(COLOR_CYAN, 1),
                    new EmptyBorder(10, 14, 10, 14)));
            p.add(plainLabel(title, font(Font.BOLD, 13), COLOR_TEXT_PRIMARY), BorderLayout.NORTH);
            p.add(plainLabel(text, font(Font.PLAIN, 12), COLOR_TEXT_MUTED), BorderLayout.CENTER);
            setContentPane(p);
            pack();

            Rectangle r = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            setLocation(r.x + r.width - getWidth() - 16, r.y + r.height - getHeight() - 16);

            p.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    dispose();
                }
            });
            javax.swing.Timer tm = new javax.swing.Timer(4500, e -> dispose());
            tm.setRepeats(false);
            tm.start();
            setVisible(true);
        }

        static void show(String title, String text) {
            SwingUtilities.invokeLater(() -> new Toast(title, text));
        }
    }

    // =====================================================================
    // FINESTRA DI ACCESSO
    // =====================================================================

    private static class LoginDialog extends JDialog {
        boolean confirmed = false;
        String nickname = "";
        String server = "";
        String pin = "";
        String pin2 = "";

        LoginDialog(String nick, String serverText, String message) {
            super((Frame) null, "NEXUS CHAT - Accesso", true);
            setIconImage(LogoIcon.image(64));
            setResizable(false);

            JPanel root = new JPanel(new BorderLayout(0, 14));
            root.setBackground(COLOR_BG_DARK);
            root.setBorder(new EmptyBorder(24, 30, 22, 30));

            // intestazione
            JPanel head = new JPanel(new BorderLayout(16, 0));
            head.setOpaque(false);
            head.add(new JLabel(new LogoIcon(80)), BorderLayout.WEST);
            JPanel titles = new JPanel(new GridLayout(2, 1));
            titles.setOpaque(false);
            GradientLabel title = new GradientLabel("NEXUS CHAT");
            title.setFont(font(Font.BOLD, 28));
            JLabel sub = new JLabel("Accedi per iniziare a chattare");
            sub.setFont(font(Font.PLAIN, 13));
            sub.setForeground(COLOR_TEXT_MUTED);
            titles.add(title);
            titles.add(sub);
            head.add(titles, BorderLayout.CENTER);
            root.add(head, BorderLayout.NORTH);

            // campi
            JTextField nickField = new JTextField(nick, 22);
            JTextField serverField = new JTextField(serverText, 22);
            JPasswordField pinField = new JPasswordField(22);
            JPasswordField pin2Field = new JPasswordField(22);
            styleTextField(nickField);
            styleTextField(serverField);
            styleTextField(pinField);
            styleTextField(pin2Field);
            pinField.setEchoChar('\u2022');
            pin2Field.setEchoChar('\u2022');

            JPanel form = new JPanel(new GridBagLayout());
            form.setOpaque(false);
            GridBagConstraints gc = new GridBagConstraints();
            gc.gridx = 0;
            gc.weightx = 1;
            gc.fill = GridBagConstraints.HORIZONTAL;
            gc.anchor = GridBagConstraints.WEST;

            int row = 0;
            row = addField(form, gc, row, "Nickname", nickField);
            row = addField(form, gc, row, "Server (indirizzo:porta)", serverField);
            row = addField(form, gc, row, "PIN (obbligatorio, 4-8 cifre)", pinField);
            row = addField(form, gc, row, "Conferma PIN (solo al primo accesso)", pin2Field);

            JLabel hint = new JLabel("<html>Se hai gia' un PIN inseriscilo per entrare.<br>"
                    + "Al primo accesso scegli un PIN e ripetilo nel campo di conferma.</html>");
            hint.setFont(font(Font.PLAIN, 11));
            hint.setForeground(COLOR_TEXT_MUTED);
            gc.gridy = row++;
            gc.insets = new Insets(2, 0, 0, 0);
            form.add(hint, gc);

            JLabel msg = new JLabel(message == null ? " " : message);
            msg.setFont(font(Font.BOLD, 12));
            msg.setForeground(COLOR_DANGER);
            gc.gridy = row;
            gc.insets = new Insets(10, 0, 0, 0);
            form.add(msg, gc);

            root.add(form, BorderLayout.CENTER);

            JComponent qrPanel = WebQr.panel(serverText);
            if (qrPanel != null) {
                root.add(qrPanel, BorderLayout.EAST);
            }            


            // pulsanti
            FlatButton enter = new FlatButton("ENTRA", COLOR_CYAN, COLOR_VIOLET);
            FlatButton exit = new FlatButton("ESCI", new Color(70, 86, 112), new Color(90, 106, 132));
            enter.addActionListener(e -> {
                nickname = nickField.getText().trim();
                server = serverField.getText().trim();
                pin = new String(pinField.getPassword()).trim();
                pin2 = new String(pin2Field.getPassword()).trim();
                confirmed = true;
                dispose();
            });
            exit.addActionListener(e -> dispose());

            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
            buttons.setOpaque(false);
            buttons.add(exit);
            buttons.add(enter);
            root.add(buttons, BorderLayout.SOUTH);

            setContentPane(root);
            getRootPane().setDefaultButton(enter);
            pack();
            setLocationRelativeTo(null);

            final JComponent focusTarget = nick.isEmpty() ? nickField : pinField;
            SwingUtilities.invokeLater(focusTarget::requestFocusInWindow);
        }

        private static int addField(JPanel form, GridBagConstraints gc, int row, String label, JComponent field) {
            JLabel l = new JLabel(label);
            l.setFont(font(Font.BOLD, 12));
            l.setForeground(COLOR_TEXT_PRIMARY);
            gc.gridy = row++;
            gc.insets = new Insets(8, 0, 4, 0);
            form.add(l, gc);
            gc.gridy = row++;
            gc.insets = new Insets(0, 0, 0, 0);
            form.add(field, gc);
            return row;
        }
    }

    // =====================================================================
    // MAIN
    // =====================================================================

    private static void applyUiDefaults() {
        UIManager.put("OptionPane.background", COLOR_SIDEBAR);
        UIManager.put("Panel.background", COLOR_SIDEBAR);
        UIManager.put("OptionPane.messageForeground", COLOR_TEXT_PRIMARY);
        UIManager.put("Label.foreground", COLOR_TEXT_PRIMARY);
        UIManager.put("PopupMenu.background", COLOR_SIDEBAR);
        UIManager.put("MenuItem.background", COLOR_SIDEBAR);
        UIManager.put("MenuItem.foreground", COLOR_TEXT_PRIMARY);
        UIManager.put("MenuItem.selectionBackground", COLOR_SELECTED);
        UIManager.put("MenuItem.selectionForeground", Color.WHITE);
        UIManager.put("ToolTip.background", COLOR_BG_DARK);
        UIManager.put("ToolTip.foreground", COLOR_TEXT_PRIMARY);
    }

    public static void main(String[] args) {
        try {
            // Look and feel multipiattaforma: i colori personalizzati funzionano ovunque
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        } catch (Exception ignore) {
            // si usa quello di default
        }
        applyUiDefaults();
        SwingUtilities.invokeLater(() -> new NexusChatGUI());
    }
}
