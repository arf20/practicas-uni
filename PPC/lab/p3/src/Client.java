package ppc;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import javax.activation.DataHandler;
import javax.mail.util.ByteArrayDataSource;
import javax.xml.*;
import javax.xml.transform.*;
import javax.xml.transform.dom.*;
import javax.xml.transform.stream.*;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.Attr;
import javax.xml.validation.*;
import org.xml.sax.*;
import javax.xml.parsers.*;
import java.util.stream.*;
import com.google.gson.*;
import com.google.gson.stream.*;
import javax.net.ssl.*;
import java.security.*;
import javax.mail.*;
import javax.mail.internet.*;
import javax.mail.event.*;
import com.sun.mail.imap.*;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.*;


class MQTTPublisher {
    static final String BROKER_URI = "tcp://test.mosquitto.org:1883";
    static final String TOPIC_PREFIX = "ppc/arf20/p3";

    final String clientId;
    final MqttClient client;
    final Broker broker;

    public MQTTPublisher(Broker broker) throws Exception {
        this.broker = broker;

        System.out.println("[mqtt] connecting to " + BROKER_URI + "...");
        clientId = MqttClient.generateClientId();
        client = new MqttClient(BROKER_URI, clientId, new MemoryPersistence());
        MqttConnectOptions opts = new MqttConnectOptions();
        opts.setCleanSession(true);
        opts.setKeepAliveInterval(30); // segundos
        opts.setAutomaticReconnect(true);
        // options.setUserName("usuario");
        // options.setPassword("clave".toCharArray());
        opts.setWill(TOPIC_PREFIX + "/publisher/" + clientId + "/state",
            "offline".getBytes(StandardCharsets.UTF_8), 1, true);
        client.connect(opts);

        client.setCallback(new MqttCallback() {
            public void messageArrived(String topic, MqttMessage m) {
                String payload = new String(m.getPayload(), StandardCharsets.UTF_8);
                System.out.println("[mqtt] message received: " + topic + " -> " + payload);
                try {
                    handleControlMessage(topic, payload);
                } catch (Exception e) {
                    System.out.println("[mqtt] error handling control message: " + e);
                    e.printStackTrace();
                }
            }
            public void connectionLost(Throwable causa) {
                System.out.println("[mqtt] connection lost: " + causa);
            }
            public void deliveryComplete(IMqttDeliveryToken token) { }
        });

        client.subscribe(TOPIC_PREFIX + "/+/+/control", 1);
        System.out.println("[mqtt] connected, subscribed to " + TOPIC_PREFIX + "/+/+/control");
    }

    private static String getString(JsonObject o, String... keys) {
        for (String k : keys) {
            if (o.has(k) && !o.get(k).isJsonNull()) {
                JsonElement e = o.get(k);
                return e.isJsonPrimitive() ? e.getAsString() : e.toString();
            }
        }
        return null;
    }

    private void publishJson(String topic, JsonObject obj, boolean retained) throws Exception {
        client.publish(topic, obj.toString().getBytes(StandardCharsets.UTF_8), 1, retained);
    }

    private void sendResponse(String replyTo, JsonObject resp) {
        if (replyTo == null || replyTo.isEmpty()) {
            System.out.println("[mqtt] no reply topic, dropping response: " + resp);
            return;
        }
        try {
            publishJson(replyTo, resp, false);
            System.out.println("[mqtt] response to " + replyTo + ": " + resp);
        } catch (Exception e) {
            System.out.println("[mqtt] failed to send response to " + replyTo + ": " + e);
            e.printStackTrace();
        }
    }

    private void handleControlMessage(String topic, String payload) throws Exception {
        JsonObject req;
        try {
            JsonElement parsed = JsonParser.parseString(payload);
            if (!parsed.isJsonObject())
                throw new IllegalArgumentException("request is not a JSON object");
            req = parsed.getAsJsonObject();
        } catch (Exception e) {
            System.out.println("[mqtt] invalid JSON request, ignoring: " + e.getMessage());
            return;
        }

        String reqId = getString(req, "req_id", "request_id", "id");
        String replyTo = getString(req, "reply_to", "response_topic", "reply_topic");
        String clientId = getString(req, "client_id", "client");
        if (replyTo == null && clientId != null)
            replyTo = TOPIC_PREFIX + "/resp/" + clientId;
        if (replyTo == null && reqId != null)
            replyTo = TOPIC_PREFIX + "/resp/" + reqId;

        JsonObject resp = new JsonObject();
        if (reqId != null)
            resp.addProperty("req_id", reqId);
        else
            resp.add("req_id", JsonNull.INSTANCE);

        try {
            String topicSource = null;
            String prefixSlash = TOPIC_PREFIX + "/";
            if (topic.startsWith(prefixSlash)) {
                String[] telem = topic.substring(prefixSlash.length()).split("/");
                if (telem.length == 3 && telem[2].equals("control"))
                    topicSource = telem[1];
            }

            String source = getString(req, "source", "srv", "station");
            if (source == null)
                source = topicSource;
            if (source == null)
                throw new IllegalArgumentException("missing source");

            String op = getString(req, "op", "operation", "cmd", "command");
            if (op == null || op.isEmpty())
                throw new IllegalArgumentException("missing op");

            String cmd = null;
            String val = null;
            String mag = null;

            if (op.equals("cambia_parametro") || op.equals("cambiar_parametro") || op.equals("set_param")) {
                String freq = getString(req, "freq", "frequency");
                String format = getString(req, "format");
                String enable = getString(req, "enable", "enabled");
                String unit = getString(req, "unit");

                if (freq != null) {
                    cmd = "frequency";
                    val = freq;
                } else if (format != null) {
                    cmd = "format";
                    val = format;
                } else if (enable != null) {
                    cmd = "enable";
                    val = enable;
                } else if (unit != null) {
                    cmd = "unit";
                    val = unit;
                    mag = getString(req, "magnitude", "mag");
                    if (mag == null)
                        throw new IllegalArgumentException("missing magnitude for unit");
                } else {
                    String genericCmd = getString(req, "cmd", "command", "param");
                    String genericVal = getString(req, "value", "val", "arg");
                    if (genericCmd == null || genericVal == null)
                        throw new IllegalArgumentException("cambia_parametro requires freq, format, enable, unit or cmd+value");
                    cmd = genericCmd;
                    val = genericVal;
                    mag = getString(req, "magnitude", "mag");
                }
            } else if (op.equals("frequency") || op.equals("format") || op.equals("enable") || op.equals("unit")) {
                cmd = op;
                val = getString(req, "value", "val", "arg", "freq", "frequency", "format", "enable", "unit");
                if (op.equals("unit")) {
                    mag = getString(req, "magnitude", "mag");
                    if (mag == null)
                        throw new IllegalArgumentException("missing magnitude for unit");
                }
                if (val == null)
                    throw new IllegalArgumentException("missing value for " + op);
            } else {
                cmd = op;
                val = getString(req, "value", "val", "arg", "freq", "frequency", "format", "enable", "unit");
                mag = getString(req, "magnitude", "mag");
                if (val == null)
                    throw new IllegalArgumentException("missing value for " + op);
            }

            if (mag != null)
                broker.sendCmd(source, cmd, val, mag);
            else
                broker.sendCmd(source, cmd, val);

            resp.addProperty("status", "ok");
            resp.addProperty("source", source);
            resp.addProperty("cmd", cmd);
            resp.addProperty("value", val);
            if (mag != null)
                resp.addProperty("magnitude", mag);
        } catch (Exception e) {
            resp.addProperty("status", "error");
            resp.addProperty("error", e.getMessage() != null ? e.getMessage() : e.toString());
        }

        sendResponse(replyTo, resp);
    }

    public void publishDatapoint(String source, String mag, float val, String unit) throws Exception {
        String type = Broker.typeForMagnitude(mag);

        JsonObject dp = new JsonObject();
        dp.addProperty("source", source);
        dp.addProperty("magnitude", mag);
        dp.addProperty("value", val);
        dp.addProperty("unit", unit);

        String path = TOPIC_PREFIX + "/" + type + "/" + source + "/" + mag;
        publishJson(path, dp, true);
        System.out.println("[mqtt] publishing to " + path);
    }

    public void publishStationJson(String source, String type, String stationJson) throws Exception {
        String estadoPath = TOPIC_PREFIX + "/" + type + "/" + source + "/estado";
        client.publish(estadoPath, stationJson.getBytes(StandardCharsets.UTF_8), 1, true);
        System.out.println("[mqtt] publishing to " + estadoPath);
    }

    public void close() throws Exception {
        client.disconnect();
        client.close();
    }
}

class MailAgent implements Runnable, MessageCountListener {
    static final String MAIL_SERVER = "mail.arf20.com";
    static final String AGENT_ADDR = "ppc-test@arf20.com";
    static final String AGENT_USER = "ppc-test";
    static final String AGENT_PASS = "ppcsucksass";

    private Broker broker;
    private Session session;
    private IMAPFolder folder;
    private final Set<String> processedIds = ConcurrentHashMap.newKeySet();

    public MailAgent(Broker broker) throws Exception {
        this.broker = broker;
        Properties prop = System.getProperties();
        prop.put("mail.smtp.auth", false);
        prop.put("mail.smtp.starttls.enable", "false");
        prop.put("mail.smtp.host", MAIL_SERVER);
        prop.put("mail.smtp.port", "587");
        session = Session.getDefaultInstance(prop, null);

        Store store = session.getStore("imap");
        store.connect(MAIL_SERVER, AGENT_USER, AGENT_PASS);
        folder = (IMAPFolder)store.getFolder("INBOX");
        folder.open(Folder.READ_WRITE);
        folder.addMessageCountListener(this);
        System.out.println("[mail] connected (" + AGENT_ADDR + " @ " + MAIL_SERVER + ")");
    }

    private static String safeFileName(String source) {
        String s = source.replaceAll("[^A-Za-z0-9._-]", "_");
        return s.isEmpty() ? "station" : s;
    }

    private void sendReport(String to, String replyto, Map<String, List<Datapoint>> snapshot) throws Exception {
        System.out.println("[mail] sending report to " + to + "...");

        Message message = new MimeMessage(session);
        message.setFrom(new InternetAddress(AGENT_ADDR));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(to));
        message.setSubject("pcc measurement data report");
        if (replyto != null)
            message.setHeader("In-Reply-To", replyto);

        StringBuilder sb = new StringBuilder();
        sb.append("ppc sensor report\n\n");
        if (snapshot.isEmpty())
            sb.append("No data received yet.\n");
        for (Map.Entry<String, List<Datapoint>> e : snapshot.entrySet()) {
            sb.append(e.getKey() + ":\n");
            for (Datapoint d : e.getValue()) {
                sb.append("   " + d.mag);
                sb.append(": " + d.val);
                sb.append(" " + d.unit + "\n");
            }
        }

        MimeBodyPart textPart = new MimeBodyPart();
        textPart.setContent(sb.toString(), "text/plain; charset=utf-8");

        MimeMultipart multipart = new MimeMultipart("mixed");
        multipart.addBodyPart(textPart);

        for (Map.Entry<String, List<Datapoint>> e : snapshot.entrySet()) {
            String json = Broker.sourceJSON(e.getKey(), e.getValue()).toString();

            MimeBodyPart attachment = new MimeBodyPart();
            attachment.setDataHandler(new DataHandler(new ByteArrayDataSource(json, "application/json")));
            attachment.setFileName(safeFileName(e.getKey()) + ".json");
            attachment.setDisposition(Part.ATTACHMENT);
            multipart.addBodyPart(attachment);
        }

        message.setContent(multipart);
        Transport.send(message);

        System.out.println("[mail] sent report with " + snapshot.size() + " station attachment(s)");
    }

    private String getTextBody(Message msg) {
        try {
            Object content = msg.getContent();
            if (content instanceof String)
                return (String) content;
            if (content instanceof Multipart) {
                Multipart mp = (Multipart) content;
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < mp.getCount(); i++) {
                    BodyPart bp = mp.getBodyPart(i);
                    if (bp.isMimeType("text/plain")) {
                        Object c = bp.getContent();
                        if (c instanceof String)
                            sb.append((String) c).append("\n");
                    }
                }
                return sb.toString();
            }
        } catch (Exception e) {
            // A non-text body cannot be a request.
        }
        return "";
    }

    private boolean isRequest(Message msg) throws Exception {
        String subject = msg.getSubject();
        if (subject != null && subject.trim().equalsIgnoreCase("get"))
            return true;
        String body = getTextBody(msg);
        return body != null && body.trim().equalsIgnoreCase("get");
    }

    private String messageKey(Message msg) {
        try {
            String[] h = msg.getHeader("Message-ID");
            if (h != null && h.length > 0 && h[0] != null)
                return h[0];
            return "uid:" + folder.getUID(msg);
        } catch (Exception e) {
            return null;
        }
    }

    private void handleMessage(Message msg) {
        String key = null;
        try {
            key = messageKey(msg);
            if (key != null && !processedIds.add(key))
                return;

            String from = "?";
            Address[] fromAddr = msg.getFrom();
            if (fromAddr != null && fromAddr.length > 0)
                from = ((InternetAddress) fromAddr[0]).getAddress();

            System.out.println("[mail] new message: " + from + "  " + msg.getSubject());

            if (!isRequest(msg))
                return;

            if (fromAddr == null || fromAddr.length == 0) {
                System.out.println("[mail] request has no sender, ignoring");
                return;
            }

            String msgid = null;
            String[] h = msg.getHeader("Message-ID");
            if (h != null && h.length > 0)
                msgid = h[0];

            try {
                sendReport(from, msgid, broker.getSnapshot());
            } catch (Exception e) {
                if (key != null)
                    processedIds.remove(key);
                throw e;
            }
            try {
                msg.setFlag(Flags.Flag.SEEN, true);
            } catch (Exception e) {
                System.out.println("[mail] could not mark request as seen: " + e);
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public void messagesAdded(MessageCountEvent ev) {
        try {
            Message[] msgs = ev.getMessages();
            for (int i = 0; i < msgs.length; i++)
                handleMessage(msgs[i]);
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public void messagesRemoved(MessageCountEvent e) { }

    @Override
    public void run() {
        // Handle requests that were already waiting in the mailbox when we started.
        try {
            Message[] initial = folder.getMessages();
            for (int i = 0; i < initial.length; i++) {
                if (!initial[i].isSet(Flags.Flag.SEEN))
                    handleMessage(initial[i]);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        while (true) {
            try {
                folder.idle();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }
}


class WebServeThread implements Runnable {
    private Socket sock;
    private Broker broker;

    public WebServeThread(Socket sock, Broker broker) {
        this.sock = sock;
        this.broker = broker;
    }

    private String response(String status, String mimetype, String body) {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 " + status + "\n");
        sb.append("Connection: close\n");
        sb.append("Server: ppc p3\n");
        if (mimetype != null)
            sb.append("Content-Type: " + mimetype + "\n\n");
        if (body != null)
            sb.append(body);
        sb.append("\n");
        return sb.toString().replaceAll("\n", "\r\n");
    }

    private Map<String, String> parseQuery(String query) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        if (query == null || query.isEmpty())
            return params;
        for (String part : query.split("&")) {
            if (part.isEmpty())
                continue;
            String[] kv = part.split("=", 2);
            String key = URLDecoder.decode(kv[0], StandardCharsets.UTF_8);
            String val = (kv.length > 1) ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "";
            params.put(key, val);
        }
        return params;
    }

    private void serve(String method, String path, List<String[]> headers, String body) throws Exception {
        String query = "";
        int qpos = path.indexOf('?');
        if (qpos >= 0) {
            query = path.substring(qpos + 1);
            path = path.substring(0, qpos);
        }

        if (method.equals("GET") && path.equals("/")) {
            StringBuilder sb = new StringBuilder();
            sb.append("HTTP/1.1 301 Moved Permanently\n");
            sb.append("Connection: close\n");
            sb.append("Server: ppc p3\n");
            sb.append("Location: /index.html\n");
            String response = sb.toString().replaceAll("\n", "\r\n");
            sock.getOutputStream().write(response.getBytes());
            System.out.println("[site]  301 OK [" + response.length() + "]");
        } else if (method.equals("GET") && path.equals("/index.html")) {
            StringBuilder sb = new StringBuilder();
            sb.append("<!DOCTYPE html>\n<html>\n");
            sb.append(" <head>\n");
            sb.append("  <meta charset=\"utf-8\">\n");
            sb.append("  <title>ppc</title>\n");
            sb.append(" </head>\n");
            sb.append(" <body>\n");
            sb.append("  <h1>PPC Broker</h1>\n");
            sb.append("  <h2>HTTP/HTTPS gateway (read only)</h2>\n");
            sb.append("  <ul>\n");
            sb.append("   <li><a href=\"/data.html\">/data.html</a> (latest data, HTML)</li>\n");
            sb.append("  </ul>\n");
            sb.append("  <h2>API REST</h2>\n");
            sb.append("  <ul>\n");
            sb.append("   <li><a href=\"/api/get\">/api/get</a> - latest values as JSON (GET; optional filters <code>?server=&lt;id&gt;&amp;mag=&lt;magnitude&gt;</code>)</li>\n");
            sb.append("   <li><code>POST /api/cmd</code> with body <code>source=&lt;source&gt;&amp;cmd=&lt;cmd&gt;&amp;arg=&lt;arg&gt;[&amp;mag=&lt;magnitude&gt;]</code> - send control command, returns JSON</li>\n");
            sb.append("  </ul>\n");
            sb.append("  <h3>Probar POST /api/cmd</h3>\n");
            sb.append("  <form method=\"post\" action=\"/api/cmd\">\n");
            sb.append("   source: <input name=\"source\" value=\"s1\">\n");
            sb.append("   cmd: <input name=\"cmd\" value=\"frequency\">\n");
            sb.append("   arg: <input name=\"arg\" value=\"2\">\n");
            sb.append("   mag: <input name=\"mag\" value=\"\">\n");
            sb.append("   <button type=\"submit\">Enviar</button>\n");
            sb.append("  </form>\n");
            sb.append("  <h2>SMTP (read only)</h2>\n");
            sb.append("  <ul>\n");
            sb.append("   <li>Mailbox: " + MailAgent.AGENT_ADDR + " (server reads it via IMAP, replies via SMTP)</li>\n");
            sb.append("   <li>Request: subject or body equal to <code>get</code>. Reply: MIME multipart text + one JSON attachment per station.</li>\n");
            sb.append("  </ul>\n");
            sb.append("  <h2>MQTT</h2>\n");
            sb.append("  <ul>\n");
            sb.append("   <li>Broker: " + MQTTPublisher.BROKER_URI + "</li>\n");
            sb.append("   <li>Topic prefix: " + MQTTPublisher.TOPIC_PREFIX + "</li>\n");
            sb.append("   <li>Data topics (retained, QoS 1, JSON): " + MQTTPublisher.TOPIC_PREFIX + "/&lt;meteo|quality&gt;/&lt;source&gt;/&lt;magnitude&gt;</li>\n");
            sb.append("   <li>Station state (retained, QoS 1, JSON): " + MQTTPublisher.TOPIC_PREFIX + "/&lt;meteo|quality&gt;/&lt;source&gt;/estado</li>\n");
            sb.append("   <li>Control/request topic (QoS 1, JSON): " + MQTTPublisher.TOPIC_PREFIX + "/&lt;meteo|quality&gt;/&lt;source&gt;/control</li>\n");
            sb.append("   <li>Responses (QoS 1, JSON): published to the request <code>reply_to</code> topic, or to " + MQTTPublisher.TOPIC_PREFIX + "/resp/&lt;client_id|req_id&gt; if absent.</li>\n");
            sb.append("   <li>Request fields: <code>req_id</code>, <code>reply_to</code> or <code>client_id</code>, <code>op</code> and parameters; response echoes <code>req_id</code>.</li>\n");
            sb.append("   <li>Example: <code>{\"req_id\":\"1\",\"reply_to\":\"" + MQTTPublisher.TOPIC_PREFIX + "/resp/client1\",\"op\":\"cambia_parametro\",\"freq\":2}</code></li>\n");
            sb.append("  </ul>\n");
            sb.append(" </body>\n");
            sb.append("</html>");

            String response = response("200 OK", "text/html", sb.toString());
            sock.getOutputStream().write(response.getBytes());
            System.out.println("[site]  200 OK [" + response.length() + "]");
        } else if (method.equals("GET") && path.equals("/data.html")) {
            // generate html
            StringBuilder sb = new StringBuilder();
            sb.append("<!DOCTYPE html>\n<html>\n");
            sb.append(" <head>\n");
            sb.append("  <meta charset=\"utf-8\">\n");
            sb.append("  <title>ppc</title>\n");
            sb.append(" </head>\n");
            sb.append(" <body>\n");
            sb.append("  <h1>PPC Broker</h1>\n");


            for (Map.Entry<String, List<Datapoint>> e : broker.getSnapshot().entrySet()) {
                sb.append("  <h2>" + e.getKey() + "</h2>\n");
                sb.append("  <table>\n");
                sb.append("   <tr><th>Magnitude</th><th>Value</th><th>Unit</th></tr>\n");
                for (Datapoint d : e.getValue()) {
                    sb.append("   <tr>\n");
                    sb.append("    <td>" + d.mag + "</td>\n");
                    sb.append("    <td>" + d.val + "</td>\n");
                    sb.append("    <td>" + d.unit + "</td>\n");
                    sb.append("   </tr>\n");
                }
                sb.append("  </table>\n");
            }

            sb.append(" </body>\n");
            sb.append("</html>");

            String response = response("200 OK", "text/html", sb.toString());
            sock.getOutputStream().write(response.getBytes());
            System.out.println("[site]  200 OK [" + response.length() + "]");
        } else if (method.equals("GET") && path.equals("/api/get")) {
            // generate json, optional filters: ?server=<id>&mag=<magnitude>
            Map<String, String> params = parseQuery(query);
            String serverFilter = params.get("server");
            String magFilter = params.get("mag");
            String response = response("200 OK", "application/json", broker.getJSON(serverFilter, magFilter));
            sock.getOutputStream().write(response.getBytes());
            System.out.println("[api]  200 OK [" + response.length() + "]");
        } else if (path.equals("/api/cmd")) {
            if (!method.equals("POST")) {
                JsonObject result = new JsonObject();
                result.addProperty("status", "error");
                result.addProperty("error", "method not allowed, use POST /api/cmd");
                String response = response("405 Method Not Allowed", "application/json", result.toString());
                sock.getOutputStream().write(response.getBytes());
                System.out.println("[api] cmd method not allowed: " + method);
                return;
            }
            // POST /api/cmd with body source=<source>&cmd=<cmd>&arg=<arg>[&mag=<magnitude>]
            try {
                String paramString = (body != null && !body.trim().isEmpty()) ? body.trim() : query;
                Map<String, String> params = parseQuery(paramString);
                String source = params.get("source");
                String cmd = params.get("cmd");
                String val = params.get("arg");
                String mag = params.get("mag");

                if (source == null || source.isEmpty() || cmd == null || cmd.isEmpty() || val == null)
                    throw new IllegalArgumentException("expected POST /api/cmd with body source=<source>&cmd=<cmd>&arg=<arg>[&mag=<magnitude>]");
                if (mag != null && mag.isEmpty())
                    mag = null;
                if (!cmd.equals("format") && !cmd.equals("frequency") && !cmd.equals("enable") && !cmd.equals("unit"))
                    throw new IllegalArgumentException("unknown cmd: " + cmd);
                if (cmd.equals("unit") && (mag == null || mag.isEmpty()))
                    throw new IllegalArgumentException("missing mag for unit command");
                if (!cmd.equals("unit") && mag != null)
                    throw new IllegalArgumentException("mag is only valid for the unit command");

                if (mag != null)
                    broker.sendCmd(source, cmd, val, mag);
                else
                    broker.sendCmd(source, cmd, val);

                JsonObject result = new JsonObject();
                result.addProperty("status", "ok");
                result.addProperty("source", source);
                result.addProperty("cmd", cmd);
                result.addProperty("arg", val);
                if (mag != null)
                    result.addProperty("mag", mag);

                String response = response("200 OK", "application/json", result.toString());
                sock.getOutputStream().write(response.getBytes());
                System.out.println("[api] cmd source=" + source + " cmd=" + cmd + " args=" + val +
                    ((mag != null) ? ("," + mag) : ""));
            } catch (Exception e) {
                JsonObject result = new JsonObject();
                result.addProperty("status", "error");
                result.addProperty("error", e.getMessage() != null ? e.getMessage() : e.toString());

                String response = response("400 Bad Request", "application/json", result.toString());
                sock.getOutputStream().write(response.getBytes());
                System.out.println("[api] cmd error: " + e);
            }
        } else {
            String response = response("404 Not Found", null, null);
            sock.getOutputStream().write(response.getBytes());
            System.out.println("[web]  404 Not Found [" + response.length() + "]");
        }
    }

    @Override
    public void run() {
        try {
            // create reader and writer
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream()));

            // parse request
            String[] requestLine = in.readLine().split(" ");
            String method = requestLine[0];
            String path = requestLine[1];
            String httpVer = requestLine[2];

            // parse headers
            ArrayList<String[]> headers = new ArrayList<String[]>();
            String header = null;
            while ((header = in.readLine()) != null) {
                if (header.equals(""))
                    break;
                headers.add(header.split("\\s*:\\s*", 2));
            }

            // parse body
            String body = "";
            if (method.equals("POST")) {
                int contentLength = 0;
                for (String[] h : headers) {
                    if (h.length == 2 && h[0].equalsIgnoreCase("Content-Length")) {
                        try {
                            contentLength = Integer.parseInt(h[1].trim());
                        } catch (NumberFormatException e) {
                            contentLength = 0;
                        }
                    }
                }
                if (contentLength > 0) {
                    char[] cbuf = new char[contentLength];
                    int read = 0;
                    while (read < contentLength) {
                        int n = in.read(cbuf, read, contentLength - read);
                        if (n <= 0)
                            break;
                        read += n;
                    }
                    body = new String(cbuf, 0, read);
                }
            }

            // print them
            System.out.println("[web] " + method + " " + path + " " + httpVer + " -> ");

            // send response
            serve(method, path, headers, body);

            sock.close();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}

class HTTPSListener implements Runnable {
    private final int port = 8443;
    
    private SSLServerSocket ss;
    private Broker broker;

    public HTTPSListener(Broker broker) throws Exception {
        this.broker = broker;
        char[] password = "ppcppc".toCharArray();

        // TLS stuff
        KeyStore keyStore = KeyStore.getInstance("JKS");

        try (FileInputStream fis = new FileInputStream("servidor.ks")) {
            keyStore.load(fis, password);
        }

        KeyManagerFactory kmf = KeyManagerFactory.getInstance("SunX509");
        kmf.init(keyStore, password);

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(kmf.getKeyManagers(), null, null);
        SSLServerSocketFactory ssf = sslContext.getServerSocketFactory();

        ss = (SSLServerSocket)ssf.createServerSocket(8443);
        //ss.setNeedClientAuth(true);
        System.out.println("[https] listening on port " + port);
    }

    @Override
    public void run() {
        while (true) {
            try {
                SSLSocket c = (SSLSocket)ss.accept();
                System.out.println("[https] client accepted: " + c.getInetAddress());

                WebServeThread st = new WebServeThread(c, broker);
                Thread t = new Thread(st);
                t.start();
            } catch (IOException e) { e.printStackTrace(); }
        }
    }
}

class HTTPListener implements Runnable {
    private final int port = 8080;

    private ServerSocket ss;
    private Broker broker;

    public HTTPListener(Broker broker) throws IOException {
        this.broker = broker;
        ss = new ServerSocket(port);
        System.out.println("[http] listening on port " + port);
    }

    @Override
    public void run() {
        while (true) {
            try {
                Socket c = ss.accept();
                System.out.println("[http] client accepted: " + c.getInetAddress());

                WebServeThread st = new WebServeThread(c, broker);
                Thread t = new Thread(st);
                t.start();
            } catch (IOException e) { e.printStackTrace(); }
        }
    }
}

class Datapoint {
    public final String mag;
    public final float val;
    public final String unit;

    public Datapoint(String mag, float val, String unit) {
        this.mag = mag;
        this.val = val;
        this.unit = unit;
    }

    public String toString() {
        return mag + ": " + val + " " + unit;
    }
}

class Broker {
    private Client client;

    // store last discovered datapoints
    private final Map<String, Map<String, Datapoint>> series = new LinkedHashMap<>();
    // source id -> last known server address
    private final Map<String, String> servers = new HashMap<>();

    private HTTPListener httpl;
    private HTTPSListener httpsl;
    private MailAgent maila;
    private MQTTPublisher mqttp;

    public Broker(Client client) {
        this.client = client;

        try {
            httpl = new HTTPListener(this);
            Thread httpt = new Thread(httpl);
            httpt.start();
        } catch (Exception e) {
            e.printStackTrace();
        }

        try {
            httpsl = new HTTPSListener(this);
            Thread httpst = new Thread(httpsl);
            httpst.start();
        } catch (Exception e) {
            e.printStackTrace();
        }

        try {
            maila = new MailAgent(this);
            Thread mailt = new Thread(maila);
            mailt.start();
        } catch (Exception e) {
            e.printStackTrace();
        }

        try {
            mqttp = new MQTTPublisher(this);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static String typeForMagnitude(String mag) {
        if (mag.equals("temp") || mag.equals("humid") || mag.equals("press"))
            return "meteo";
        return "quality";
    }

    // /ppc/<tipo>/<source>/control/<cmd>/<a1>
    public void sendCmd(String source, String cmd, String val) throws Exception {
        String address;
        synchronized (this) {
            address = servers.get(source);
        }
        if (address == null)
            throw new IllegalArgumentException("unknown source: " + source);
        client.sendCmd(address, cmd, val);
    }

    // /ppc/<tipo>/<source>/control/<cmd>/<a1>/<a2>
    public void sendCmd(String source, String cmd, String val, String mag) throws Exception {
        String address;
        synchronized (this) {
            address = servers.get(source);
        }
        if (address == null)
            throw new IllegalArgumentException("unknown source: " + source);
        client.sendCmd(address, cmd, val, mag);
    }

    public void pushDatapoint(String source, String server, String mag, float val, String unit) {
        String stationJson;
        synchronized (this) {
            servers.put(source, server);

            Map<String, Datapoint> sourceSeries = series.get(source);
            if (sourceSeries == null) {
                sourceSeries = new LinkedHashMap<>();
                series.put(source, sourceSeries);
            }
            // puts if mag does not exist or replaces if mag does exist
            sourceSeries.put(mag, new Datapoint(mag, val, unit));

            stationJson = sourceJSON(source, new ArrayList<>(sourceSeries.values())).toString();
        }

        if (mqttp != null) {
            try {
                mqttp.publishDatapoint(source, mag, val, unit);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }
    
    public void publishStationJson(String source) throws Exception {
        Map<String, Datapoint> sourceSeries = series.get(source);
        String stationJson;
        synchronized (this) {
            stationJson = sourceJSON(source, new ArrayList<>(sourceSeries.values())).toString();
        }
        mqttp.publishStationJson(source, typeForMagnitude((String)sourceSeries.keySet().toArray()[0]), stationJson);
    }

    public synchronized Map<String, List<Datapoint>> getSnapshot() {
        Map<String, List<Datapoint>> snapshot = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Datapoint>> e : series.entrySet())
            snapshot.put(e.getKey(), new ArrayList<>(e.getValue().values()));
        return snapshot;
    }

    public static JsonObject sourceJSON(String source, List<Datapoint> dps) {
        JsonObject obj = new JsonObject();
        obj.addProperty("source", source);
        if (!dps.isEmpty())
            obj.addProperty("type", typeForMagnitude(dps.get(0).mag));

        JsonArray measurements = new JsonArray();
        for (Datapoint d : dps) {
            JsonObject m = new JsonObject();
            m.addProperty("magnitude", d.mag);
            m.addProperty("value", d.val);
            m.addProperty("unit", d.unit);
            measurements.add(m);
        }
        obj.add("measurements", measurements);
        return obj;
    }

    public String getJSON() {
        return getJSON(null, null);
    }

    public String getJSON(String serverFilter, String magFilter) {
        JsonArray array = new JsonArray();
        for (Map.Entry<String, List<Datapoint>> e : getSnapshot().entrySet()) {
            if (serverFilter != null && !serverFilter.isEmpty() && !e.getKey().equals(serverFilter))
                continue;
            List<Datapoint> filtered = new ArrayList<>();
            for (Datapoint d : e.getValue()) {
                if (magFilter == null || magFilter.isEmpty() || d.mag.equals(magFilter))
                    filtered.add(d);
            }
            if (!filtered.isEmpty())
                array.add(sourceJSON(e.getKey(), filtered));
        }
        return array.toString();
    }
}

class Client implements Runnable {
    private static final int port = 6767;
    private static final InetSocketAddress group = new InetSocketAddress("ff12::cafe", port);

    private MulticastSocket socket;
    private final NetworkInterface netif;

    private DocumentBuilder dbuilder;
    private Validator validator;
    private Transformer transformer;

    private Broker broker;

    public Client(String ifname) throws IOException, ParserConfigurationException, SAXException, TransformerConfigurationException {
        socket = new MulticastSocket(port);
        socket.setReuseAddress(true);
        netif = NetworkInterface.getByName(ifname);
        socket.joinGroup(group, netif);

        DocumentBuilderFactory dbFactory = DocumentBuilderFactory.newInstance();
        dbuilder = dbFactory.newDocumentBuilder();

        SchemaFactory sfactory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        Source schemaFile = new StreamSource(new File("data.xsd"));
        Schema schema = sfactory.newSchema(schemaFile);
        validator = schema.newValidator();

        broker = new Broker(this);
    }

    private void sendUnicast(String host, String msg) throws IOException {
        byte[] buf = msg.getBytes();
        DatagramPacket p = new DatagramPacket(buf, buf.length, InetAddress.getByName(host), port);
        socket.send(p);
    }

    private void decodeXML(byte[] bytes, String server) {
        Element root;

        try {
            Document document = dbuilder.parse(new ByteArrayInputStream(bytes));
            document.getDocumentElement().normalize();
            root = document.getDocumentElement();
            validator.validate(new DOMSource(root));
            System.out.println("[client]  xml good");

            NodeList nlserver = root.getElementsByTagName("server");
            NodeList nlmeas = root.getElementsByTagName("measurement");

            String source = nlserver.item(0).getTextContent();

            System.out.println("[client]  " + source + ":");
            
            for (int i = 0; i < nlmeas.getLength(); i++) {
                String mag = nlmeas.item(i).getAttributes().getNamedItem("magnitude").getTextContent();
                String val = nlmeas.item(i).getTextContent();
                String unit = nlmeas.item(i).getAttributes().getNamedItem("unit").getTextContent();
                System.out.println("[client]   " + mag + ": " + Float.parseFloat(val) + " " + unit);

                broker.pushDatapoint(source, server, mag, Float.parseFloat(val), unit);
            }
            
            broker.publishStationJson(source);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void decodeJSON(String s, String server) {
        JsonObject r = JsonParser.parseString(s).getAsJsonObject();

        String source = r.get("server").getAsString();
        System.out.println("[client]  " + source + ":");

        JsonArray meas = r.getAsJsonArray("measurements");

        for (JsonElement e : meas) {
            JsonObject m = e.getAsJsonObject();
            String mag = m.get("magnitude").getAsString();
            String val = m.get("value").getAsString();
            String unit = m.get("unit").getAsString();
            System.out.println("[client]   " + mag + ": " + val + " " + unit);

            broker.pushDatapoint(source, server, mag, Float.parseFloat(val), unit);
        }
    }

    @Override
    public void run() {
        byte[] buf = new byte[1024];
        while (true) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try { socket.receive(p); }
            catch (IOException e) { e.printStackTrace(); }
            String s = new String(p.getData(), 0, p.getLength());
            System.out.print("[client] message from " + p.getAddress() + ": ");

            if (s.startsWith("Content-Type: application/xml")) {
                System.out.println("xml[" + p.getLength() + "]");
                decodeXML(s.substring(33).getBytes(), p.getAddress().getHostAddress());
            } else if (s.startsWith("Content-Type: application/json")) {
                System.out.println("json[" + p.getLength() + "]");
                decodeJSON(s.substring(34), p.getAddress().getHostAddress());
            }
        }
    }

    private static void usage() {
        System.out.println("usage: client [-i <interface>] {listen | cmd <server> <command> <value> [magnitude]}");
        System.exit(1);
    }

    private static void sendPacket(String server, String content) throws Exception {
        byte[] buf = content.getBytes();
        DatagramSocket s = new DatagramSocket();
        DatagramPacket packet = new DatagramPacket(buf, buf.length, InetAddress.getByName(server), port+1);
        s.send(packet);
        s.close();
    }

    public static void sendCmd(String server, String cmd, String val) throws Exception {
        DocumentBuilderFactory dbFactory = DocumentBuilderFactory.newInstance();
        DocumentBuilder dbuilder = dbFactory.newDocumentBuilder();
        Document doc = dbuilder.newDocument();

        Element rootElement = doc.createElement("control");
        doc.appendChild(rootElement);

        Element cmdE = doc.createElement(cmd);
        cmdE.appendChild(doc.createTextNode(val));
        rootElement.appendChild(cmdE);

        DOMSource source = new DOMSource(doc);
        StringWriter sw = new StringWriter();
        StreamResult result = new StreamResult(sw);
        TransformerFactory transformerFactory = TransformerFactory.newInstance();
        Transformer transformer = transformerFactory.newTransformer();
        transformer.transform(source, result);
        sendPacket(server, sw.toString());
    }

    public static void sendCmd(String server, String cmd, String val, String mag) throws Exception {
        if (!cmd.equals("unit"))
            throw new IllegalArgumentException();

        DocumentBuilderFactory dbFactory = DocumentBuilderFactory.newInstance();
        DocumentBuilder dbuilder = dbFactory.newDocumentBuilder();
        Document doc = dbuilder.newDocument();

        Element rootElement = doc.createElement("control");
        doc.appendChild(rootElement);

        Element cmdE = doc.createElement(cmd);
        cmdE.appendChild(doc.createTextNode(val));
        rootElement.appendChild(cmdE);

        Attr magA = doc.createAttribute("magnitude");
        magA.setValue(mag);
        cmdE.setAttributeNode(magA);

        DOMSource source = new DOMSource(doc);
        StringWriter sw = new StringWriter();
        StreamResult result = new StreamResult(sw);
        TransformerFactory transformerFactory = TransformerFactory.newInstance();
        Transformer transformer = transformerFactory.newTransformer();
        transformer.transform(source, result);
        sendPacket(server, sw.toString());
    }

    public static void main(String[] args) {
        System.out.println("pcc practica2 cliente mxn");

        String ifname = "lo";
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("-i")) {
                if (args.length < 3)
                    usage();
                ifname = args[i+1];
                i++;
            } else if (args[i].equals("listen")) {
                try {
                    Client c = new Client(ifname);
                    Thread st = new Thread(c);
                    st.start();
                    st.join();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            } else if (args[i].equals("cmd")) {
                if (args.length - i < 3)
                    usage();

                try {
                    if (args[i+2].equals("format")) {
                        sendCmd(args[i+1], "format", args[i+3]);
                        break;
                    } else if (args[i+2].equals("frequency")) {
                        sendCmd(args[i+1], "frequency", args[i+3]);
                        break;
                    } else if (args[i+2].equals("enable")) {
                        sendCmd(args[i+1], "enable", args[i+3]);
                        break;
                    } else if (args[i+2].equals("unit") && ((args.length - i) == 5)) {
                        sendCmd(args[i+1], "unit", args[i+3], args[i+4]);
                        break;
                    } else
                        usage();
                } catch (Exception e) {
                    e.printStackTrace();
                    System.exit(1);
                }

            } else
                usage();
        }
    }
}


