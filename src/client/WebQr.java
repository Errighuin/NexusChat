package nexuschatgui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.image.BufferedImage;

/** Pannello QR con margine standard e dimensione ottimizzata per le fotocamere dei telefoni. */
public final class WebQr {

    private WebQr() {
    }

    /** Ritorna sempre un pannello: se qualcosa non va, mostra il motivo al posto del QR. */
    public static JComponent panel(String serverText) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        p.setBorder(new EmptyBorder(0, 26, 0, 0));

        JLabel title = new JLabel("Entra dal telefono");
        title.setFont(new Font("Segoe UI", Font.BOLD, 14));
        title.setForeground(new Color(240, 243, 246));
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(Box.createVerticalGlue());
        p.add(title);
        p.add(Box.createVerticalStrut(8));

        String note;
        try {
            WebGateway gw = WebGateway.get();
            if (gw == null) {
                throw new IllegalStateException("server web non avviato (porte 8080-8089 occupate?)");
            }
            String url = gw.url(serverText);
            QrCode qr = QrCode.encode(url);
            int quietZone = 4; // margine bianco standard per la lettura dei QR
            int scale = Math.max(4, 280 / (qr.size + quietZone * 2));
            int px = (qr.size + quietZone * 2) * scale;
            BufferedImage img = new BufferedImage(px, px, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < px; y++) {
                for (int x = 0; x < px; x++) {
                    img.setRGB(x, y, qr.get(x / scale - quietZone, y / scale - quietZone) ? 0x000000 : 0xFFFFFF);
                }
            }
            JLabel lab = new JLabel(new ImageIcon(img));
            lab.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
            lab.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(lab);
            p.add(Box.createVerticalStrut(8));
            note = "Inquadra il QR per aprire la chat dal telefono.<br>"
                    + "Non serve accedere prima dal PC.<br>"
                    + "Computer e telefono sulla stessa Wi-Fi.<br>"
                    + "Se bloccato, consenti Java nel firewall."
                    + "<br><br><font size=2>" + url.replaceAll("&", "&amp;") + "</font>";
        } catch (Throwable t) {
            note = "QR non disponibile:<br>" + String.valueOf(t.getMessage()).replace("<", "&lt;");
        }
        JLabel cap = new JLabel("<html><div style='width:210px'>" + note + "</div></html>");
        cap.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        cap.setForeground(new Color(140, 155, 175));
        cap.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(cap);
        p.add(Box.createVerticalGlue());
        return p;
    }
}
