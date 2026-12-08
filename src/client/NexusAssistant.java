package nexuschatgui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Nexus", assistente stile Siri. Capisce comandi in italiano scritti oppure detti a voce.
 * Risponde scrivendo e (se attivo) parlando.
 *
 * Voce, senza librerie esterne:
 *   - sintesi vocale: Windows (System.Speech via PowerShell), macOS ("say"), Linux ("espeak")
 *   - riconoscimento vocale: solo Windows (System.Speech via PowerShell). Altrove si scrive.
 */
public class NexusAssistant extends JDialog {

    /** Cio' che l'assistente puo' fare nell'applicazione. Tutti i metodi sono chiamati dal thread grafico. */
    public interface Actions {
        List<String> onlineNames();

        String me();

        String serverInfo();

        /** Es. "Marco (3), Anna (1)"; stringa vuota se non c'e' niente da leggere. */
        String unreadSummary();

        boolean call(String nick, boolean video);

        boolean sendText(String nick, String text);

        boolean openChat(String nick);
        default boolean endCall() { return false; }
        default boolean createGroup() { return false; }
        default boolean isInCall() { return false; }
    }

    private static final Color BG = new Color(24, 32, 47);
    private static final Color PANEL = new Color(33, 43, 61);
    private static final Color TEXT = new Color(240, 243, 246);
    private static final Color MUTED = new Color(140, 155, 175);

    private static final boolean WIN = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final boolean MAC = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");

    private static final String[] JOKES = {
        "Perche' i programmatori preferiscono il buio? Perche' la luce attira i bug!",
        "Un programmatore va al supermercato. La moglie: 'Prendi il latte, e se hanno le uova prendine sei.' Torna con sei latte.",
        "Ci sono 10 tipi di persone: chi capisce il binario e chi no.",
        "Il mio codice funziona. Non so perche'. Per questo non lo tocco piu'.",
        "Qual e' il colmo per un server? Non rispondere mai quando lo chiami.",
    };

    private final Actions actions;
    private final JTextArea log = new JTextArea();
    private final JTextField input = new JTextField();
    private final JCheckBox voice = new JCheckBox("Voce", true);
    private final JButton listen = new JButton("Parla");
    private final JLabel status = new JLabel(" ");
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "nexus-assistant");
        t.setDaemon(true);
        return t;
    });
    private final Random rnd = new Random();
    private volatile Process speaking;

    public NexusAssistant(Frame owner, Actions actions) {
        super(owner, "Nexus - Assistente", false);
        this.actions = actions;

        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setBackground(BG);
        root.setBorder(new EmptyBorder(12, 12, 12, 12));

        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        log.setBackground(PANEL);
        log.setForeground(TEXT);
        log.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        log.setBorder(new EmptyBorder(8, 10, 8, 10));
        JScrollPane sp = new JScrollPane(log);
        sp.setBorder(BorderFactory.createLineBorder(new Color(42, 54, 76)));
        sp.setPreferredSize(new Dimension(440, 320));
        root.add(sp, BorderLayout.CENTER);

        status.setForeground(MUTED);
        status.setFont(new Font("Segoe UI", Font.ITALIC, 12));

        input.setBackground(PANEL);
        input.setForeground(TEXT);
        input.setCaretColor(TEXT);
        input.setFont(new Font("Segoe UI", Font.PLAIN, 14));
        input.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(42, 54, 76)), new EmptyBorder(8, 10, 8, 10)));
        input.addActionListener(e -> submit());

        listen.setBackground(new Color(255, 64, 160));
        listen.setForeground(Color.WHITE);
        listen.setFocusPainted(false);
        listen.setBorder(new EmptyBorder(9, 16, 9, 16));
        listen.addActionListener(e -> listenOnce());
        listen.setToolTipText("Ascolta un comando (usa Edge/Chrome). Oppure di' \"Hey Nexus\"");

        voice.setOpaque(false);
        voice.setForeground(TEXT);

        JPanel bottom = new JPanel(new BorderLayout(8, 4));
        bottom.setOpaque(false);
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.add(input, BorderLayout.CENTER);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.setOpaque(false);
        right.add(voice);
        right.add(listen);
        row.add(right, BorderLayout.EAST);
        bottom.add(status, BorderLayout.NORTH);
        bottom.add(row, BorderLayout.CENTER);
        root.add(bottom, BorderLayout.SOUTH);

        setContentPane(root);
        pack();
        setLocationRelativeTo(owner);
        say("Ciao, sono Nexus! Chiedimi \"aiuto\" per vedere cosa so fare.", false);
    }

    /** Mostra la finestra. */
    public void open() {
        setVisible(true);
        setAlwaysOnTop(true);          // sopra Edge e le altre finestre
        toFront();
        requestFocus();
        javax.swing.Timer t = new javax.swing.Timer(1500, e -> setAlwaysOnTop(false));
        t.setRepeats(false);
        t.start();
        input.requestFocusInWindow();
    }

    // =====================================================================
    // Dialogo
    // =====================================================================

    private void submit() {
        String t = input.getText().trim();
        if (t.isEmpty()) {
            return;
        }
        input.setText("");
        handle(t);
    }

    private void handle(String userText) {
        append("Tu: " + userText);
        status.setText("Nexus sta scrivendo...");
        String answer;
        try {
            answer = process(userText);
        } catch (RuntimeException e) {
            answer = "Ops, qualcosa e' andato storto: " + e.getMessage();
        }
        final String a = answer;
        javax.swing.Timer t = new javax.swing.Timer(450, e -> say(a, voice.isSelected()));
        t.setRepeats(false);
        t.start();
    }

    private void say(String text, boolean speak) {
        status.setText(" ");
        append("Nexus: " + text);
        boolean viaPage = HeyNexus.echo(speak ? "say" : "bot", text);   // la scheda del browser mostra (e dice) la risposta
        if (speak && !viaPage) {
            speak(text);
        }
    }

    private void append(String line) {
        log.append(line + "\n\n");
        log.setCaretPosition(log.getDocument().getLength());
    }

    // =====================================================================
    // Comprensione dei comandi
    // =====================================================================

    private static final Pattern SEND = Pattern.compile(
            "^(?:(?:per\\s+favore)\\s+)?(?:puoi\\s+)?(?:scrivi|scrivere|manda|mandare|mandami|invia|inviare|inviami|spedisci)(?:\\s+(?:un\\s+)?messaggio)?\\s+(?:a|ad|al|alla|allo)\\s+([\\p{L}\\p{N}_-]+)\\s*(?::|,|che|dicendo)?\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern VIDEO = Pattern.compile(
            "^(?:video\\s*chiama|fai\\s+una\\s+video\\s*chiamata\\s+a|avvia\\s+(?:una\\s+)?video\\s*chiamata\\s+(?:con|a))\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CALL = Pattern.compile(
            "^(?:chiama|telefona\\s+a|fai\\s+una\\s+chiamata\\s+a|avvia\\s+(?:una\\s+)?chiamata\\s+(?:con|a))\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern OPEN = Pattern.compile(
            "^(?:apri|mostra|vai)(?:\\s+la)?(?:\\s+chat)?(?:\\s+(?:con|di|da))?\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CALC = Pattern.compile(
            "^(?:calcola|quanto\\s+fa|quanto\\s+viene)\\s+(.+)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    String process(String raw) {
        String text = raw.trim();
        // toglie "ehi nexus", "ok nexus", "nexus,"
        text = text.replaceFirst("(?i)^(?:ehi|hey|ok|okay|ciao)?\\s*nex(?:us|o|os)[,:!]?\\s*", "").trim();
        if (text.isEmpty()) {
            return "Dimmi pure!";
        }
        String n = norm(text).replaceAll("[!?.,;:]+", " ").replaceAll("\\s+", " ").trim();
        Matcher m;

        // Comandi interpretati in modo tollerante: parole introduttive, ordine colloquiale e piccoli refusi.
        if (has(n, "termina chiamata", "chiudi chiamata", "chiudi la chiamata", "riattacca", "fine chiamata", "interrompi chiamata")) {
            return actions.endCall() ? "Chiamata terminata." : "Non c'e' una chiamata da terminare.";
        }
        if (has(n, "crea gruppo", "crea un gruppo", "nuovo gruppo", "creare gruppo", "creare un gruppo")) {
            return actions.createGroup() ? "Apro la finestra per creare un gruppo." : "Non posso creare un gruppo in questo momento.";
        }
        if (has(n, "stato chiamata", "sono in chiamata", "chiamata attiva")) {
            return actions.isInCall() ? "Si', c'e' una chiamata attiva." : "Al momento non sei in chiamata.";
        }
        if (isVideoIntent(n)) return startCall(extractFlexibleTarget(text, true), true);
        if (isCallIntent(n)) return startCall(extractFlexibleTarget(text, false), false);
        if (isOpenIntent(n)) {
            String target = extractOpenFlexibleTarget(text);
            String real = resolve(target);
            String who = real != null ? real : target;
            return !who.isEmpty() && actions.openChat(who)
                    ? "Ecco la chat con " + who + "." : "Non trovo la chat o il contatto \"" + target + "\".";
        }

        // "scrivi a ..." va riconosciuto prima di togliere la punteggiatura finale (fa parte del messaggio)
        if ((m = SEND.matcher(text)).matches()) {
            String who = m.group(1);
            String msg = m.group(2).trim();
            String real = resolve(who);
            if (actions.sendText(real != null ? real : who, msg)) {
                return "Fatto! Ho scritto a " + (real != null ? real : who) + ": \"" + msg + "\"";
            }
            return "Non riesco a scrivere a " + who + ". Controlla il nome.";
        }
        text = text.replaceAll("[?!.]+$", "").trim();
        if (text.isEmpty()) {
            return "Dimmi pure!";
        }
        n = norm(text);

        if ((m = VIDEO.matcher(text)).matches()) {
            return startCall(m.group(1), true);
        }
        if ((m = CALL.matcher(text)).matches()) {
            return startCall(m.group(1), false);
        }
        if ((m = OPEN.matcher(text)).matches() && !n.startsWith("apri il") ) {
            String real = resolve(m.group(1));
            String who = real != null ? real : m.group(1);
            return actions.openChat(who) ? "Ecco la chat con " + who + "." : "Non trovo " + who + ".";
        }
        if ((m = CALC.matcher(text)).matches()) {
            return calc(m.group(1));
        }

        if (has(n, "aiuto", "help", "cosa sai fare", "cosa puoi fare", "comandi")) {
            return "So fare queste cose:\n"
                    + "- \"chi e' online?\"\n"
                    + "- \"chiama Marco\" / \"videochiama Anna\"\n"
                    + "- \"scrivi a Marco ciao a tutti\"\n"
                    + "- \"apri chat con Anna\"\n"
                    + "- \"messaggi non letti\" / \"crea gruppo\"\n"
                    + "- \"termina chiamata\" / \"sono in chiamata?\"\n"
                    + "- \"che ore sono\" / \"che giorno e'\"\n"
                    + "- \"calcola 12*(3+4)\"\n"
                    + "- \"barzelletta\", \"tira un dado\", \"testa o croce\"\n"
                    + "- \"a che server sono connesso?\"";
        }
        if (has(n, "chi e online", "chi c e", "chi ce", "utenti online", "contatti online", "chi e connesso")) {
            List<String> on = actions.onlineNames();
            if (on.isEmpty()) {
                return "Al momento non c'e' nessuno online, a parte te.";
            }
            return on.size() == 1
                    ? "C'e' solo " + on.get(0) + " online."
                    : "Online ci sono " + on.size() + " persone: " + String.join(", ", on) + ".";
        }
        if (has(n, "non letti", "nuovi messaggi", "ho messaggi", "messaggi da leggere")) {
            String s = actions.unreadSummary();
            return s.isEmpty() ? "Non hai messaggi da leggere." : "Hai messaggi non letti da: " + s + ".";
        }
        if (has(n, "che ore", "che ora", "orario")) {
            return "Sono le " + new SimpleDateFormat("HH:mm", Locale.ITALY).format(new Date()) + ".";
        }
        if (has(n, "che giorno", "che data", "data di oggi", "oggi e")) {
            return "Oggi e' " + new SimpleDateFormat("EEEE d MMMM yyyy", Locale.ITALY).format(new Date()) + ".";
        }
        if (has(n, "server", "indirizzo", "il mio ip", "connesso a")) {
            return "Utente: " + actions.me() + ". " + actions.serverInfo();
        }
        if (has(n, "barzelletta", "battuta", "fammi ridere")) {
            return JOKES[rnd.nextInt(JOKES.length)];
        }
        if (has(n, "dado")) {
            return "Ho tirato il dado: " + (1 + rnd.nextInt(6)) + "!";
        }
        if (has(n, "testa o croce", "moneta")) {
            return rnd.nextBoolean() ? "E' uscita testa." : "E' uscita croce.";
        }
        if (has(n, "chi sei", "come ti chiami")) {
            return "Sono Nexus, l'assistente di NEXUS CHAT. Vivo dentro questo client e conosco i tuoi contatti.";
        }
        if (has(n, "grazie")) {
            return "Di niente!";
        }
        if (n.equals("ciao") || has(n, "buongiorno", "buonasera", "salve")) {
            return "Ciao " + actions.me() + "! Come posso aiutarti?";
        }
        if (has(n, "meteo")) {
            return "Fuori non lo so, ma qui allo stand ci sono 30 gradi di creativita'!";
        }
        return "Non ho capito. Prova con \"aiuto\" per vedere i comandi.";
    }

    private static boolean isOpenIntent(String n) {
        return n.contains("chat") && (n.contains("apri") || n.contains("aprire") || n.contains("mostra")
                || n.contains("visualizza") || n.contains("entra") || n.contains("vai"));
    }

    private static String extractOpenFlexibleTarget(String raw) {
        String n = norm(raw).replaceAll("[!?.,;:]+", " ").replaceAll("\\s+", " ").trim();
        String[] words = n.split(" ");
        int chat = -1;
        for (int i = 0; i < words.length; i++) if (words[i].equals("chat") || words[i].equals("conversazione")) { chat = i; break; }
        StringBuilder out = new StringBuilder();
        int start = chat >= 0 ? chat + 1 : 0;
        for (int i = start; i < words.length; i++) {
            String w = words[i];
            if (w.equals("con") || w.equals("di") || w.equals("per") || w.equals("a") || w.equals("la") || w.equals("il")) continue;
            if (w.equals("per") || w.equals("favore") || w.equals("adesso") || w.equals("ora")) break;
            if (w.equals("apri") || w.equals("aprire") || w.equals("mostra") || w.equals("visualizza") || w.equals("entra") || w.equals("vai") || w.equals("puoi") || w.equals("mi") || w.equals("la")) continue;
            if (out.length() > 0) out.append(' ');
            out.append(w);
        }
        return out.toString().replaceAll("[^\\p{L}\\p{N}_ -]", "").trim();
    }

    private static boolean isVideoIntent(String n) {
        if (has(n, "videochiama", "video chiama", "videochiamata", "video chiamata", "chiamata video", "chiama in video")) return true;
        if (!n.contains("video")) return false;
        for (String token : n.split(" ")) if (nearWord(token, "chiama") || nearWord(token, "chiamata") || nearWord(token, "chiamare")) return true;
        return false;
    }

    private static boolean isCallIntent(String n) {
        for (String token : n.split(" ")) {
            if (nearWord(token, "chiama") || nearWord(token, "chiamare") || nearWord(token, "chiamata")
                    || token.startsWith("chiamam") || nearWord(token, "telefona") || nearWord(token, "telefonare")) return true;
        }
        return false;
    }

    private static boolean nearWord(String value, String target) {
        if (value.equals(target) || value.startsWith(target)) return true;
        return value.length() >= 4 && distance(value, target) <= 1;
    }

    private static String extractFlexibleTarget(String raw, boolean video) {
        String n = norm(raw);
        String[] words = n.split("\\s+");
        int start = -1;
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (video) {
                if (w.startsWith("videochiam")) {
                    start = i + 1;
                    break;
                }
                if (w.equals("video")) {
                    start = i + 1;
                    if (start < words.length && (nearWord(words[start], "chiama") || nearWord(words[start], "chiamata") || nearWord(words[start], "chiamare"))) start++;
                    break;
                }
            } else if (nearWord(w, "chiama") || nearWord(w, "chiamare") || nearWord(w, "chiamata")
                    || w.startsWith("chiamam") || nearWord(w, "telefona") || nearWord(w, "telefonare")) {
                start = i + 1;
                break;
            }
        }
        if (start < 0 || start >= words.length) return "";
        StringBuilder who = new StringBuilder();
        for (int i = start; i < words.length; i++) {
            String w = words[i];
            if (w.equals("a") || w.equals("ad") || w.equals("con") || w.equals("il") || w.equals("la") || w.equals("un") || w.equals("una")) continue;
            if (w.equals("per") || w.equals("grazie") || w.equals("adesso") || w.equals("ora")) break;
            if (who.length() > 0) who.append(' ');
            who.append(w);
        }
        return who.toString().replaceAll("[^\\p{L}\\p{N}_ -]", "").trim();
    }

    private String startCall(String who, boolean video) {
        String real = resolve(who);
        if (real == null) {
            List<String> on = actions.onlineNames();
            return "Non trovo \"" + who + "\" tra i contatti online"
                    + (on.isEmpty() ? " (non c'e' nessuno online)." : " (ci sono: " + String.join(", ", on) + "). Ho sentito male? Riprova.");
        }
        return actions.call(real, video)
                ? (video ? "Avvio la videochiamata con " : "Chiamo ") + real + "..."
                : "Non riesco a chiamare " + real + " ora.";
    }

    /**
     * Trova il contatto online che assomiglia di piu' al nome detto/scritto: ignora maiuscole, accenti e spazi
     * ("in bu" = "Imbu") e perdona piccoli errori di trascrizione vocale. Ritorna null se non e' chiaro.
     */
    private String resolve(String who) {
        String w = norm(who).replace(" ", "");
        if (w.isEmpty()) {
            return null;
        }
        List<String> on = actions.onlineNames();
        for (String s : on) {
            if (compact(s).equals(w)) {
                return s;
            }
        }
        for (String s : on) {
            String c = compact(s);
            if (w.length() >= 2 && (c.startsWith(w) || (c.length() >= 3 && w.startsWith(c)))) {
                return s;
            }
        }
        String best = null;
        int bestD = Integer.MAX_VALUE;
        boolean tie = false;
        for (String s : on) {
            int d = distance(w, compact(s));
            if (d < bestD) {
                bestD = d;
                best = s;
                tie = false;
            } else if (d == bestD) {
                tie = true;
            }
        }
        if (best != null && !tie && bestD <= Math.max(1, Math.max(w.length(), compact(best).length()) / 3)) {
            return best;
        }
        return null;
    }

    private static String compact(String s) {
        return norm(s).replace(" ", "");
    }

    private static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                cur[j] = Math.min(Math.min(cur[j - 1], prev[j]) + 1,
                        prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
            prev = cur;
        }
        return prev[b.length()];
    }

    private static boolean has(String n, String... keys) {
        for (String k : keys) {
            if (n.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** Minuscolo, senza accenti ne' punteggiatura. */
    private static String norm(String s) {
        String t = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .replace("'", " ").replace("\u2019", " ");
        return t.replaceAll("\\s+", " ").trim();
    }

    // =====================================================================
    // Calcolatrice (+ - * / e parentesi; anche "per", "diviso", "piu'", "meno")
    // =====================================================================

    private String calc(String expr) {
        String e = norm(expr).replace(" per ", "*").replace(" x ", "*").replace(" diviso ", "/")
                .replace(" piu ", "+").replace(" meno ", "-").replace(",", ".").replace(" ", "");
        try {
            double v = new Object() {
                int pos = -1;
                int ch;
                String s = e;

                void next() {
                    ch = ++pos < s.length() ? s.charAt(pos) : -1;
                }

                boolean eat(int c) {
                    if (ch == c) {
                        next();
                        return true;
                    }
                    return false;
                }

                double parse() {
                    next();
                    double x = expression();
                    if (pos < s.length()) {
                        throw new IllegalArgumentException();
                    }
                    return x;
                }

                double expression() {
                    double x = term();
                    for (;;) {
                        if (eat('+')) {
                            x += term();
                        } else if (eat('-')) {
                            x -= term();
                        } else {
                            return x;
                        }
                    }
                }

                double term() {
                    double x = factor();
                    for (;;) {
                        if (eat('*')) {
                            x *= factor();
                        } else if (eat('/')) {
                            x /= factor();
                        } else {
                            return x;
                        }
                    }
                }

                double factor() {
                    if (eat('+')) {
                        return factor();
                    }
                    if (eat('-')) {
                        return -factor();
                    }
                    double x;
                    int start = pos;
                    if (eat('(')) {
                        x = expression();
                        if (!eat(')')) {
                            throw new IllegalArgumentException();
                        }
                    } else if ((ch >= '0' && ch <= '9') || ch == '.') {
                        while ((ch >= '0' && ch <= '9') || ch == '.') {
                            next();
                        }
                        x = Double.parseDouble(s.substring(start, pos));
                    } else {
                        throw new IllegalArgumentException();
                    }
                    return x;
                }
            }.parse();
            if (Double.isNaN(v) || Double.isInfinite(v)) {
                return "Il risultato non e' un numero valido.";
            }
            String r = v == Math.rint(v) && Math.abs(v) < 1e15
                    ? String.valueOf((long) v)
                    : String.format(Locale.ITALY, "%.4f", v).replaceAll("0+$", "");
            return "Il risultato e' " + r + ".";
        } catch (RuntimeException ex) {
            return "Non riesco a fare questo calcolo.";
        }
    }

    // =====================================================================
    // Voce
    // =====================================================================

    private void speak(String text) {
        HeyNexus.muteFor(1800 + text.length() * 75L);
        final String t = text.replace("\n", ". ").replaceAll("^- ", "");
        worker.submit(() -> {
            try {
                Process old = speaking;
                if (old != null) {
                    old.destroy();
                }
                ProcessBuilder pb;
                if (WIN) {
                    pb = new ProcessBuilder("powershell", "-NoProfile", "-Command",
                            "Add-Type -AssemblyName System.Speech;"
                            + "$s=New-Object System.Speech.Synthesis.SpeechSynthesizer;"
                            + "try{$s.SelectVoiceByHints('NotSet',[System.Globalization.CultureInfo]'it-IT')}catch{};"
                            + "$s.Speak($env:NEXUS_TTS)");
                    pb.environment().put("NEXUS_TTS", t);
                } else if (MAC) {
                    pb = new ProcessBuilder("say", "-v", "Alice", t);
                } else {
                    pb = new ProcessBuilder("espeak", "-v", "it", t);
                }
                pb.redirectErrorStream(true);
                speaking = pb.start();
                drain(speaking.getInputStream());
                speaking.waitFor();
            } catch (IOException | InterruptedException ignore) {
                // voce non disponibile: resta il testo
            }
        });
    }

    /** Pulsante "Parla": ascolta il prossimo comando tramite la scheda vocale del browser (Edge/Chrome). */
    private void listenOnce() {
        boolean alive = HeyNexus.arm(10000);
        if (alive) {
            status.setText("Ti ascolto... parla ora");
            javax.swing.Timer t = new javax.swing.Timer(10000, e -> status.setText(" "));
            t.setRepeats(false);
            t.start();
        } else {
            append("Nexus: Ho aperto una scheda del browser (Edge/Chrome) per usare il microfono. "
                    + "Consenti il microfono, poi di' \"Hey Nexus\" oppure premi di nuovo Parla.");
        }
    }

    /**
     * Riconosce i comandi anche quando il riconoscimento vocale sbaglia una o due lettere.
     * Non uso una sola regex rigida: SpeechRecognition spesso restituisce parole leggermente diverse.
     */
    public static boolean looksLikeCommand(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        String n = norm(text).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        if (n.isEmpty()) return false;
        if (has(n, "chi e online", "utenti online", "contatti online", "chi e connesso",
                "che ore", "che ora", "che giorno", "che data", "barzelletta", "fammi ridere",
                "messaggi non letti", "nuovi messaggi", "tira un dado", "testa o croce",
                "crea gruppo", "nuovo gruppo", "termina chiamata", "chiudi chiamata",
                "riattacca", "aiuto", "aiutami", "help", "cosa sai fare", "cosa puoi fare")) return true;
        for (String token : n.split("\\s+")) {
            if (nearWord(token, "aiuto") || nearWord(token, "help")) return true;
        }
        for (String token : n.split("\\s+")) {
            if (nearWord(token, "chiama") || nearWord(token, "chiamare")
                    || nearWord(token, "chiamata") || token.startsWith("chiamam")
                    || nearWord(token, "telefona") || nearWord(token, "telefonare")
                    || nearWord(token, "videochiama") || nearWord(token, "videochiamata")
                    || nearWord(token, "scrivi") || nearWord(token, "scrivere")
                    || nearWord(token, "manda") || nearWord(token, "mandare")
                    || nearWord(token, "invia") || nearWord(token, "inviare")
                    || nearWord(token, "spedisci") || nearWord(token, "apri")
                    || nearWord(token, "calcola")) return true;
        }
        return n.startsWith("quanto fa ") || n.startsWith("quanto viene ");
    }

    /** Mostra nella chat la frase che il microfono ha capito (cosi' si vede se ha capito male). */
    public void noteHeard(String text) {
        open();
        append("(ho sentito: \"" + text + "\")");
    }

    /** "Hey Nexus" senza comando: apre la chat con il bot. */
    public void wake() {
        open();
        say("Dimmi!", voice.isSelected());
    }

    /** Comando detto a voce. */
    public void voiceCommand(String text) {
        open();
        handle(text);
    }

    private static String drain(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
