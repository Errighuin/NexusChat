package serverchat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;

public class ServerChat {

    public static void main(String[] args) {

        // Elenco condiviso dei client collegati
        ElencoClient elenco = new ElencoClient();

        try {

            // Creazione del server
            ServerSocket server = new ServerSocket(5555);

            System.out.println("SERVER AVVIATO");

            // Il server rimane sempre in ascolto
            while (true) {

                // Attende una nuova connessione
                Socket socket = server.accept();

                System.out.println("Nuovo client collegato: "
                        + socket.getInetAddress().getHostAddress());

                // Creazione del Thread dedicato al client
                GestioneClient client =
                        new GestioneClient(socket, elenco);

                // Avvio del Thread
                Thread t = new Thread(client);
                t.start();
            }

        } catch (IOException e) {
            System.out.println("Errore nel server: " + e.getMessage());
        }
    }
}