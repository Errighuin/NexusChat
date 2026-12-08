package nexuschatgui;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ascolto "Hey Nexus": le frasi arrivano dalla scheda vocale del browser (LocalBridge).
 * Se una frase inizia con "Hey Nexus" (o "ehi/ok Nexus", o solo "Nexus") si apre la chat con il bot
 * e il resto della frase e' il comando. Dopo una risposta, per qualche secondo si possono dire
 * altri comandi senza ripetere "Hey Nexus".
 */
public final class HeyNexus {

    private static final Path OFF = Paths.get(System.getProperty("user.home"), ".nexuschat", "heynexus.off");

    /** Inizio frase: [hey|ehi|ok] nexus (e le trascrizioni sbagliate piu' comuni), poi il comando. */
    private static final Pattern WAKE = Pattern.compile(
            "^\\s*(?:(?:hey|hei|ehi|ei|ok|okay|ehy|ciao)[\\s,]+)?"
            + "(?:nexus|nexo|nexos|nessus|nex|ne\\s?x\\s?us|next\\s?us)\\b[\\s,.!?:;-]*(.*)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL);

    private static Supplier<NexusAssistant> supplier;
    private static boolean enabled = true;
    private static volatile long armedUntil;
    private static volatile long mutedUntil;

    private HeyNexus() {
    }

    /** Da chiamare una volta, dopo il login. */
    public static void install(Supplier<NexusAssistant> assistantSupplier) {
        supplier = assistantSupplier;
        enabled = !Files.exists(OFF);
        LocalBridge.voiceEnabled = enabled;
        if (enabled) {
            start();
        }
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void toggle() {
        enabled = !enabled;
        LocalBridge.voiceEnabled = enabled;
        try {
            Files.createDirectories(OFF.getParent());
            if (enabled) {
                Files.deleteIfExists(OFF);
            } else {
                Files.write(OFF, new byte[0]);
            }
        } catch (IOException ignore) {
            // la scelta vale comunque per questa sessione
        }
        if (enabled) {
            start();
        }
    }

    private static void start() {
        LocalBridge b = LocalBridge.get();
        if (b == null) {
            return;
        }
        b.setVoiceListener(HeyNexus::onHeard);
        if (!b.voiceAlive()) {
            b.openVoicePage();
        }
    }

    /**
     * Pulsante "Parla": ascolta il prossimo comando senza dire "Hey Nexus".
     * @return true se la scheda vocale era gia' attiva; false se e' stato necessario aprirla.
     */
    public static boolean arm(long ms) {
        if (!enabled) {
            toggle();
        }
        LocalBridge b = LocalBridge.get();
        if (b == null) {
            return false;
        }
        b.setVoiceListener(HeyNexus::onHeard);
        armedUntil = System.currentTimeMillis() + ms;
        if (b.voiceAlive()) {
            return true;
        }
        b.openVoicePage();
        return false;
    }

    /**
     * Mostra (ed eventualmente fa dire) una riga nella scheda vocale del browser, che e' la finestra
     * che l'utente ha davanti mentre parla.
     * @return true se la scheda e' attiva (in tal caso e' lei a pronunciare le risposte)
     */
    public static boolean echo(String kind, String text) {
        LocalBridge b = LocalBridge.get();
        if (b == null) {
            return false;
        }
        b.pushVoiceLog(kind, text);
        boolean alive = b.voiceAlive();
        if (alive && "say".equals(kind)) {
            muteFor(1800 + text.length() * 75L);
        }
        return alive;
    }

    /** Mentre Nexus parla non deve ascoltare se stesso. */
    public static void muteFor(long ms) {
        mutedUntil = Math.max(mutedUntil, System.currentTimeMillis() + ms);
    }

    private static void onHeard(String text) {
        CallManager.log("VOCE sentito: " + text + (System.currentTimeMillis() < mutedUntil ? "  [ignorato: Nexus sta parlando]" : LocalBridge.callActive ? "  [ignorato: chiamata in corso]" : ""));
        // Mostra sempre la trascrizione nella scheda vocale: cosi' si distingue
        // un problema di riconoscimento da un comando che non viene interpretato.
        LocalBridge b = LocalBridge.get();
        if (b != null) b.pushVoiceLog("heard", text);
        if (System.currentTimeMillis() < mutedUntil || LocalBridge.callActive) {
            return;
        }
        SwingUtilities.invokeLater(() -> process(text));
    }

    static void process(String text) {
        NexusAssistant a = supplier == null ? null : supplier.get();
        if (a == null) {
            return;
        }
        long now = System.currentTimeMillis();
        String cmd = null;            // comando da eseguire
        boolean wakeOnly = false;     // solo "Hey Nexus", senza comando
        Matcher m = WAKE.matcher(text.trim());
        if (m.find()) {
            String rest = m.group(1).trim();
            if (rest.isEmpty()) {
                wakeOnly = true;
            } else {
                cmd = rest;
            }
        } else if (now < armedUntil || NexusAssistant.looksLikeCommand(text)) {
            cmd = text.trim();        // "chiama Imbu" funziona anche senza "Hey Nexus"
        } else {
            CallManager.log("VOCE ignorato (non e' un comando): " + text);
            return;                   // chiacchiere: ignorate
        }
        CallManager.log("VOCE comando: " + (cmd == null ? "(solo Hey Nexus)" : cmd));
        a.noteHeard(text);
        if (wakeOnly) {
            armedUntil = now + 10000;
            a.wake();
        } else {
            armedUntil = now + 8000;
            a.voiceCommand(cmd);
        }
    }
}
