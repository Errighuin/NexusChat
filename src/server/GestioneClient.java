package serverchat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class GestioneClient implements Runnable {

    private final Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    private final ElencoClient elenco;
    private String nickname;
    private final String IP;

    public GestioneClient(Socket socket, ElencoClient elenco) {
        this.socket = socket;
        this.elenco = elenco;
        this.IP = socket.getInetAddress().getHostAddress();
    }

    @Override
    public void run() {
        try {
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
            invia("NICK?");
            String risposta = in.readLine();
            if (risposta == null || !risposta.startsWith("NICK|")) return;
            nickname = risposta.substring(5).trim();
            if (nickname.isEmpty() || nickname.contains("|") || nickname.contains(",") || nickname.contains(";")) {
                invia("ERROR|Nickname non valido");
                return;
            }
            if (!elenco.aggiungiClient(this)) {
                invia("ERROR|Nickname gia utilizzato");
                return;
            }
            invia("OK|Connessione effettuata");
            elenco.aggiornaLista();
            elenco.inviaGruppiUtente(this);
            System.out.println(nickname + " e' online");

            String messaggio;
            while ((messaggio = in.readLine()) != null) {
                if (messaggio.equals("LIST")) {
                    elenco.aggiornaLista();
                } else if (messaggio.startsWith("MSG|")) {
                    String[] p = messaggio.split("\\|", 3);
                    if (p.length == 3) {
                        GestioneClient target = elenco.cercaClient(p[1]);
                        if (target != null) target.invia("FROM|" + nickname + "|" + p[2]);
                        else invia("ERROR|Utente non online");
                    }
                } else if (messaggio.startsWith("GCREATE|")) {
                    String[] p = messaggio.split("\\|", 6);
                    if (p.length == 6) elenco.creaGruppo(this, p[1], p[2], p[3], p[4], p[5]);
                    else invia("ERROR|Richiesta di creazione gruppo non valida");
                } else if (messaggio.startsWith("GMSG|")) {
                    String[] p = messaggio.split("\\|", 3);
                    if (p.length == 3) elenco.inviaMessaggioGruppo(this, p[1], p[2]);
                } else if (messaggio.equals("QUIT")) {
                    break;
                }
            }
        } catch (IOException e) {
            System.out.println("Errore con il client " + nickname + ": " + e.getMessage());
        } finally {
            if (nickname != null) {
                elenco.rimuoviClient(this);
                elenco.aggiornaLista();
            }
            try { socket.close(); } catch (IOException e) {
                System.out.println("Errore nella chiusura del socket");
            }
            System.out.println("Connessione terminata");
        }
    }

    public synchronized void invia(String messaggio) {
        if (out != null) out.println(messaggio);
    }

    public String getNickname() { return nickname; }
    public String getIP() { return IP; }
}
