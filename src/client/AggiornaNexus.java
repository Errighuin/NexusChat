import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/**
 * Aggiornamento di NexusChatGUI.java: "Hey Nexus" + voce + webcam tramite browser.
 * Uso:  java AggiornaNexus.java  "C:\\percorso\\NexusChatGUI.java"
 */
public class AggiornaNexus {
    static final String[][] EDITS = {
        {"Costruttore: avvia l'ascolto Hey Nexus",
         "        initCalls();\n        addWindowListener(new WindowAdapter() {",
         "        initCalls();\n        HeyNexus.install(this::ensureAssistant);\n        addWindowListener(new WindowAdapter() {"},
        {"showAssistant -> ensureAssistant (1/2)",
         "    private void showAssistant() {\n        if (assistant == null) {",
         "    private void showAssistant() {\n        ensureAssistant().open();\n    }\n\n    private NexusAssistant ensureAssistant() {\n        if (assistant == null) {"},
        {"showAssistant -> ensureAssistant (2/2)",
         "        assistant.open();\n    }",
         "        return assistant;\n    }"},
        {"Menu: interruttore Hey Nexus",
         "        pm.add(menuItem(\"Cambia PIN\", e -> changePin()));",
         "        pm.add(menuItem(\"Cambia PIN\", e -> changePin()));\n        pm.add(menuItem(\"Hey Nexus (voce): \" + (HeyNexus.isEnabled() ? \"SI\" : \"NO\"), e -> HeyNexus.toggle()));"}
    };

    static int count(String s, String f) {
        int n = 0, i = 0;
        while ((i = s.indexOf(f, i)) >= 0) { n++; i += f.length(); }
        return n;
    }

    public static void main(String[] a) throws Exception {
        if (a.length != 1) { System.out.println("Uso: java AggiornaNexus.java percorso/NexusChatGUI.java"); return; }
        Path p = Paths.get(a[0]);
        String raw = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        boolean crlf = raw.contains("\r\n");
        String src = raw.replace("\r\n", "\n");
        if (src.contains("ensureAssistant")) { System.out.println("Gia' aggiornato."); return; }
        StringBuilder miss = new StringBuilder();
        for (String[] e : EDITS) {
            int n = count(src, e[1]);
            if (n != 1) miss.append("  - ").append(e[0]).append(" (trovato ").append(n).append(" volte, ne serve 1)\n");
        }
        if (miss.length() > 0) {
            System.out.println("NESSUNA modifica applicata. Punti non trovati:\n" + miss);
            return;
        }
        for (String[] e : EDITS) { int i = src.indexOf(e[1]); src = src.substring(0, i) + e[2] + src.substring(i + e[1].length()); }
        Files.copy(p, Paths.get(a[0] + ".bak2"), StandardCopyOption.REPLACE_EXISTING);
        if (crlf) src = src.replace("\n", "\r\n");
        Files.write(p, src.getBytes(StandardCharsets.UTF_8));
        System.out.println("Fatto: " + EDITS.length + " modifiche applicate. Backup: " + a[0] + ".bak2");
    }
}
