package nexuschatgui;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.imageio.ImageIO;
import java.awt.Desktop;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Ponte locale (solo 127.0.0.1) tra il client Java e il BROWSER del PC.
 * Serve a usare webcam e riconoscimento vocale senza nessuna libreria:
 *   - /cam   : pagina che legge la webcam e manda i fotogrammi JPEG al client
 *   - /voice : pagina che ascolta il microfono (riconoscimento vocale di Edge/Chrome, in italiano)
 *              e manda al client le frasi capite ("Hey Nexus, ...")
 */
public final class LocalBridge {

    /** Vero durante una chiamata: l'ascolto vocale si mette in pausa. Impostato da CallManager. */
    public static volatile boolean callActive;
    /** Ascolto "Hey Nexus" attivo. Impostato da HeyNexus. */
    public static volatile boolean voiceEnabled = true;

    private static LocalBridge instance;
    private static boolean failed;

    public static synchronized LocalBridge get() {
        if (instance == null && !failed) {
            try {
                instance = new LocalBridge();
            } catch (IOException e) {
                failed = true;
            }
        }
        return instance;
    }

    private final String token = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private final HttpServer server;
    private final int port;

    private volatile byte[] frame;
    private volatile long frameTime;
    private volatile boolean camActive;
    private volatile long camPing;
    private volatile long voicePing;
    private volatile Consumer<String> voiceListener;
    private final java.util.List<String> voiceLog = new java.util.ArrayList<>();
    private byte[] lastDecodedSrc;
    private BufferedImage lastDecoded;

    private LocalBridge() throws IOException {
        HttpServer s = null;
        int p = 0;
        for (int i = 8081; i < 8095 && s == null; i++) {
            try {
                s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), i), 0);
                p = i;
            } catch (BindException ignore) {
                // porta occupata: provo la prossima
            }
        }
        if (s == null) {
            throw new IOException("nessuna porta libera");
        }
        server = s;
        port = p;
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "nexus-local");
            t.setDaemon(true);
            return t;
        }));
        server.start();
    }

    private String base() {
        return "http://localhost:" + port;
    }

    // =====================================================================
    // Webcam
    // =====================================================================

    /** Avvia la webcam del browser (apre la scheda se non e' gia' aperta). */
    public void startCamera() {
        frame = null;
        camActive = true;
        if (System.currentTimeMillis() - camPing > 4000) {
            openBrowser(base() + "/cam?t=" + token, false);
        }
    }

    public void stopCamera() {
        camActive = false;
    }

    /** Ultimo fotogramma ricevuto, oppure null se non ne arrivano. */
    public synchronized BufferedImage latestFrame() {
        byte[] b = frame;
        if (b == null || System.currentTimeMillis() - frameTime > 3000) {
            return null;
        }
        if (b != lastDecodedSrc) {
            try {
                lastDecoded = ImageIO.read(new ByteArrayInputStream(b));
                lastDecodedSrc = b;
            } catch (IOException e) {
                return null;
            }
        }
        return lastDecoded;
    }

    // =====================================================================
    // Voce
    // =====================================================================

    public void setVoiceListener(Consumer<String> l) {
        voiceListener = l;
    }

    /** La scheda con il microfono e' aperta e risponde? */
    public boolean voiceAlive() {
        return System.currentTimeMillis() - voicePing < 4000;
    }

    /** Aggiunge una riga alla scheda vocale. kind: heard (frase capita), bot (risposta scritta), say (risposta detta a voce). */
    public synchronized void pushVoiceLog(String kind, String text) {
        voiceLog.add(kind + "\t" + text.replace('\n', ' ').replace('\t', ' '));
    }

    private synchronized String voiceLogSince(int since) {
        StringBuilder sb = new StringBuilder().append(voiceLog.size());
        for (int i = Math.max(0, since); i < voiceLog.size(); i++) {
            sb.append('\n').append(voiceLog.get(i));
        }
        return sb.toString();
    }

    public void openVoicePage() {
        openBrowser(base() + "/voice?t=" + token, true);
    }

    // =====================================================================
    // HTTP
    // =====================================================================

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            String q = ex.getRequestURI().getRawQuery();
            if (q == null || !q.contains("t=" + token)) {
                send(ex, 403, "text/plain", "no");
                return;
            }
            switch (path) {
                case "/cam":
                    send(ex, 200, "text/html; charset=utf-8", CAM_PAGE);
                    break;
                case "/voice":
                    send(ex, 200, "text/html; charset=utf-8", VOICE_PAGE);
                    break;
                case "/cam/state":
                    camPing = System.currentTimeMillis();
                    send(ex, 200, "text/plain", camActive ? "1" : "0");
                    break;
                case "/cam/frame": {
                    byte[] b = readAll(ex.getRequestBody(), 400000);
                    if (b.length > 100) {
                        frame = b;
                        frameTime = System.currentTimeMillis();
                    }
                    send(ex, 200, "text/plain", "ok");
                    break;
                }
                case "/voice/state":
                    voicePing = System.currentTimeMillis();
                    send(ex, 200, "text/plain", (!voiceEnabled) ? "off" : callActive ? "paused" : "run");
                    break;
                case "/voice/log": {
                    java.util.regex.Matcher mm = java.util.regex.Pattern.compile("since=(\\d+)").matcher(q);
                    send(ex, 200, "text/plain; charset=utf-8", voiceLogSince(mm.find() ? Integer.parseInt(mm.group(1)) : 0));
                    break;
                }
                case "/voice/heard": {
                    String t = new String(readAll(ex.getRequestBody(), 4000), StandardCharsets.UTF_8).trim();
                    Consumer<String> l = voiceListener;
                    if (!t.isEmpty() && l != null) {
                        l.accept(t);
                    }
                    send(ex, 200, "text/plain", "ok");
                    break;
                }
                default:
                    send(ex, 404, "text/plain", "?");
            }
        } finally {
            ex.close();
        }
    }

    private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(b);
        }
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > max) {
                break;
            }
        }
        return bos.toByteArray();
    }

    // =====================================================================
    // Apertura del browser
    // =====================================================================

    private static void openBrowser(String url, boolean chromium) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (chromium && os.contains("win")) {
                new ProcessBuilder("cmd", "/c", "start", "", "msedge", url).start();   // Edge c'e' sempre su Windows 10/11
                return;
            }
            if (chromium && os.contains("mac")) {
                new ProcessBuilder("open", "-a", "Google Chrome", url).start();
                return;
            }
        } catch (IOException ignore) {
            // provo il browser predefinito
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (IOException | RuntimeException ignore) {
            // niente da fare
        }
    }

    // =====================================================================
    // Pagine
    // =====================================================================

    private static final String STYLE = "<meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
            + "<style>body{margin:0;background:#18202f;color:#f0f3f6;font:16px Segoe UI,system-ui,sans-serif;text-align:center;padding:24px}"
            + "h2{margin:0 0 14px;background:linear-gradient(90deg,#00c8ff,#ff40a0);-webkit-background-clip:text;background-clip:text;color:transparent}"
            + "video{width:320px;max-width:100%;border-radius:12px;background:#000}.m{color:#8c9baf;margin-top:14px}"
            + ".big{font-size:22px;margin:20px 0}</style>";

    private static final String CAM_PAGE = "<!DOCTYPE html><title>NEXUS - Webcam</title>" + STYLE
            + "<h2>NEXUS CHAT - Webcam</h2><video id=v autoplay muted playsinline></video>"
            + "<p id=s class=m>Consenti la webcam quando il browser lo chiede.</p>"
            + "<script>"
            + "var T=new URLSearchParams(location.search).get('t'),v=document.getElementById('v'),s=document.getElementById('s'),"
            + "st=null,tm=null,busy=false,cv=document.createElement('canvas'),g=cv.getContext('2d'),starting=false;"
            + "function q(p){return p+'?t='+T}"
            + "async function start(){if(st||starting)return;starting=true;try{"
            + "st=await navigator.mediaDevices.getUserMedia({video:{width:320,height:240},audio:false});"
            + "v.srcObject=st;s.textContent='Webcam attiva: la stai trasmettendo nella videochiamata.';tm=setInterval(frame,125)"
            + "}catch(e){s.textContent='Webcam non disponibile ('+e.name+'). Consenti la fotocamera per questo sito.'}starting=false}"
            + "function stop(){if(tm)clearInterval(tm);tm=null;if(st)st.getTracks().forEach(function(t){t.stop()});st=null;v.srcObject=null;"
            + "s.textContent='Videochiamata terminata. Puoi chiudere questa scheda: si riattivera da sola alla prossima.'}"
            + "function frame(){if(busy||!v.videoWidth)return;busy=true;cv.width=320;cv.height=Math.round(320*v.videoHeight/v.videoWidth);"
            + "g.drawImage(v,0,0,cv.width,cv.height);cv.toBlob(function(b){fetch(q('/cam/frame'),{method:'POST',body:b}).catch(function(){}).then(function(){busy=false})},'image/jpeg',0.6)}"
            + "setInterval(async function(){try{var r=await(await fetch(q('/cam/state'))).text();if(r==='1')start();else stop()}catch(e){}},1000);"
            + "</script>";

    private static final String VOICE_PAGE = "<!DOCTYPE html><title>NEXUS - Voce</title>" + STYLE
            + "<h2>NEXUS CHAT - Voce</h2><div id=s class=big>Avvio...</div>"
            + "<p class=m>Lascia aperta questa scheda e di' un comando, per esempio <b>chiama Imbu</b> oppure <b>Hey Nexus, chi e online</b>.</p>"
            + "<div id=l style='text-align:left;max-width:520px;margin:18px auto;font-size:15px'></div>"
            + "<script>"
            + "var T=new URLSearchParams(location.search).get('t'),s=document.getElementById('s'),l=document.getElementById('l'),"
            + "SR=window.SpeechRecognition||window.webkitSpeechRecognition,rec=null,run=false,denied=false,seen=0,quiet=0;"
            + "function q(p){return p+'?t='+T}"
            + "function add(k,t){var d=document.createElement('div');d.style.margin='6px 0';"
            + "d.style.color=k==='heard'?'#8c9baf':'#f0f3f6';d.textContent=(k==='heard'?'Ho sentito: ':'Nexus: ')+t;l.insertBefore(d,l.firstChild)}"
            + "function speak(t){if(!window.speechSynthesis)return;speechSynthesis.cancel();var u=new SpeechSynthesisUtterance(t);u.lang='it-IT';"
            + "u.onend=function(){quiet=Date.now()+1200};quiet=Date.now()+60000;speechSynthesis.speak(u)}"
            + "if(!SR){s.textContent='Questo browser non supporta il riconoscimento vocale. Usa Edge o Chrome.'}else{"
            + "function mk(){rec=new SR();rec.lang='it-IT';rec.continuous=true;rec.interimResults=false;"
            + "rec.onresult=function(e){if(speechSynthesis.speaking||Date.now()<quiet)return;"
            + "for(var i=e.resultIndex;i<e.results.length;i++){if(e.results[i].isFinal){var t=e.results[i][0].transcript.trim();"
            + "if(t){fetch(q('/voice/heard'),{method:'POST',body:t}).catch(function(){})}}}};"
            + "rec.onerror=function(e){if(e.error==='not-allowed'||e.error==='service-not-allowed'){denied=true;"
            + "s.textContent='Microfono bloccato: consentilo per questo sito (icona accanto all indirizzo) e ricarica la pagina.'}};"
            + "rec.onend=function(){run=false}}"
            + "mk();"
            + "setInterval(async function(){var r='';try{r=await(await fetch(q('/voice/state'))).text()}catch(e){return}"
            + "try{var g=(await(await fetch(q('/voice/log')+'&since='+seen)).text()).split('\\n');seen=parseInt(g[0])||seen;"
            + "for(var i=1;i<g.length;i++){if(!g[i])continue;var p=g[i].split('\\t');add(p[0],p[1]);if(p[0]==='say')speak(p[1])}}catch(e){}"
            + "if(denied)return;"
            + "if(r==='run'){if(!run){try{rec.start();run=true}catch(e){try{mk()}catch(x){}}}s.textContent='Nexus ti ascolta. Prova: chiama Imbu'}"
            + "else{if(run){try{rec.stop()}catch(e){}}s.textContent=r==='paused'?'In pausa (chiamata in corso)':'Ascolto disattivato'}},700)}"
            + "</script>";
}
