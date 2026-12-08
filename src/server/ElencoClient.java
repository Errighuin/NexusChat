package serverchat;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Gestisce client collegati e gruppi di chat. */
public class ElencoClient {

    private final List<GestioneClient> clienti = new ArrayList<>();
    private final Map<String, Gruppo> gruppi = new LinkedHashMap<>();
    private final Path archivioGruppi = Paths.get(System.getProperty("user.home"), ".nexuschat-server", "gruppi.dat");

    public ElencoClient() {
        caricaGruppi();
    }

    private static class Gruppo implements Serializable {
        private static final long serialVersionUID = 1L;
        final String id;
        String nome;
        String foto;
        String creatore;
        final Set<String> membri = new LinkedHashSet<>();
        final Set<String> amministratori = new LinkedHashSet<>();
        final List<String> messaggi = new ArrayList<>();

        Gruppo(String id, String nome, String foto, String creatore) {
            this.id = id;
            this.nome = nome;
            this.foto = foto;
            this.creatore = creatore;
            membri.add(creatore.toLowerCase());
            amministratori.add(creatore.toLowerCase());
        }
    }

    public synchronized boolean aggiungiClient(GestioneClient client) {
        for (GestioneClient c : clienti) {
            if (c.getNickname().equalsIgnoreCase(client.getNickname())) return false;
        }
        clienti.add(client);
        System.out.println("Client aggiunto: " + client.getNickname());
        return true;
    }

    public synchronized void rimuoviClient(GestioneClient client) {
        clienti.remove(client);
        System.out.println("Client disconnesso: " + client.getNickname());
    }

    public synchronized GestioneClient cercaClient(String nickname) {
        for (GestioneClient c : clienti) {
            if (c.getNickname().equalsIgnoreCase(nickname)) return c;
        }
        return null;
    }

    public void inviaMessaggio(String destinatario, String mittente, String messaggio) {
        GestioneClient client = cercaClient(destinatario);
        if (client != null) client.invia("FROM|" + mittente + "|" + messaggio);
    }

    public void aggiornaLista() {
        StringBuilder lista = new StringBuilder("LIST|");
        synchronized (this) {
            for (int i = 0; i < clienti.size(); i++) {
                GestioneClient c = clienti.get(i);
                if (i > 0) lista.append(';');
                lista.append(c.getNickname()).append(',').append(c.getIP());
            }
        }
        inviaATutti(lista.toString());
    }

    public synchronized void inviaATutti(String messaggio) {
        for (GestioneClient c : new ArrayList<>(clienti)) c.invia(messaggio);
    }

    /** Crea un gruppo. I membri possono essere offline: riceveranno i dati al login. */
    public void creaGruppo(GestioneClient creatore, String id, String nome64, String foto64,
                           String membri64, String admin64) {
        try {
            String nome = dec(nome64).trim();
            String foto = foto64;
            if (id.isBlank() || !id.matches("[a-fA-F0-9-]{8,64}") || nome.isBlank()) {
                creatore.invia("ERROR|Nome o identificativo del gruppo non valido");
                return;
            }
            Gruppo g = new Gruppo(id, nome, foto, creatore.getNickname());
            for (String n : dec(membri64).split(",")) {
                if (!n.isBlank()) g.membri.add(n.trim().toLowerCase());
            }
            for (String n : dec(admin64).split(",")) {
                if (!n.isBlank() && g.membri.contains(n.trim().toLowerCase())) {
                    g.amministratori.add(n.trim().toLowerCase());
                }
            }
            g.membri.add(creatore.getNickname().toLowerCase());
            g.amministratori.add(creatore.getNickname().toLowerCase());
            synchronized (this) {
                if (gruppi.containsKey(id)) {
                    creatore.invia("ERROR|Identificativo gruppo gia' esistente");
                    return;
                }
                gruppi.put(id, g);
            }
            salvaGruppi();
            inviaInfoGruppo(g);
            System.out.println("Creato gruppo " + nome + " (" + id + ")");
        } catch (IllegalArgumentException ex) {
            creatore.invia("ERROR|Dati del gruppo non validi");
        }
    }

    public synchronized void inviaMessaggioGruppo(GestioneClient mittente, String id, String payload) {
        Gruppo g;
        synchronized (this) { g = gruppi.get(id); }
        if (g == null || !g.membri.contains(mittente.getNickname().toLowerCase())) {
            mittente.invia("ERROR|Non fai parte di questo gruppo");
            return;
        }
        List<GestioneClient> destinatari = new ArrayList<>();
        synchronized (this) {
            for (String membro : g.membri) {
                GestioneClient c = cercaClient(membro);
                if (c != null && c != mittente) destinatari.add(c);
            }
        }
        String line = "GFROM|" + id + "|" + mittente.getNickname() + "|" + payload;
        synchronized (g) {
            g.messaggi.add(line);
            // Limite di sicurezza: conserva gli ultimi 20.000 frame di protocollo per gruppo.
            if (g.messaggi.size() > 20000) g.messaggi.remove(0);
        }
        // Per gli allegati salva solo l'ultimo blocco, evitando una riscrittura enorme per ogni chunk.
        boolean salva = true;
        if (payload.startsWith("C\u001F")) {
            String[] campi = payload.split("\u001F", -1);
            try {
                salva = Integer.parseInt(campi[9]) == Integer.parseInt(campi[10]) - 1;
            } catch (Exception ex) {
                salva = false;
            }
        }
        if (salva) salvaGruppi();
        for (GestioneClient c : destinatari) c.invia(line);
    }

    /** Invia al nuovo client i gruppi di cui e' membro. */
    public void inviaGruppiUtente(GestioneClient client) {
        List<Gruppo> copia;
        synchronized (this) { copia = new ArrayList<>(gruppi.values()); }
        String nick = client.getNickname().toLowerCase();
        for (Gruppo g : copia) {
            if (g.membri.contains(nick)) {
                client.invia(info(g));
                synchronized (g) {
                    for (String messaggio : g.messaggi) client.invia(messaggio);
                }
            }
        }
    }

    private void inviaInfoGruppo(Gruppo g) {
        String line = info(g);
        List<GestioneClient> destinatari = new ArrayList<>();
        synchronized (this) {
            for (String membro : g.membri) {
                GestioneClient c = cercaClient(membro);
                if (c != null) destinatari.add(c);
            }
        }
        for (GestioneClient c : destinatari) c.invia(line);
    }

    private String info(Gruppo g) {
        return "GINFO|" + g.id + "|" + enc(g.nome) + "|" + (g.foto == null ? "" : g.foto)
                + "|" + enc(g.creatore) + "|" + enc(String.join(",", g.membri))
                + "|" + enc(String.join(",", g.amministratori));
    }

    @SuppressWarnings("unchecked")
    private void caricaGruppi() {
        if (!Files.exists(archivioGruppi)) return;
        try (ObjectInputStream in = new ObjectInputStream(
                new BufferedInputStream(Files.newInputStream(archivioGruppi)))) {
            Object value = in.readObject();
            if (value instanceof Map) {
                Map<String, Gruppo> caricati = (Map<String, Gruppo>) value;
                gruppi.putAll(caricati);
                System.out.println("Caricati " + gruppi.size() + " gruppi salvati");
            }
        } catch (IOException | ClassNotFoundException | ClassCastException ex) {
            System.err.println("Impossibile caricare i gruppi salvati: " + ex.getMessage());
        }
    }

    private synchronized void salvaGruppi() {
        try {
            Files.createDirectories(archivioGruppi.getParent());
            Path temp = archivioGruppi.resolveSibling(archivioGruppi.getFileName() + ".tmp");
            try (ObjectOutputStream out = new ObjectOutputStream(
                    new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeObject(new LinkedHashMap<>(gruppi));
            }
            try {
                Files.move(temp, archivioGruppi, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, archivioGruppi, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            System.err.println("Impossibile salvare i gruppi: " + ex.getMessage());
        }
    }

    private static String enc(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String dec(String s) {
        return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    }
}
