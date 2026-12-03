package ppc;

import java.io.*;
import java.net.*;
import java.util.*;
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
    final String brokerUri = "tcp://test.mosquitto.org:1883";
    final String clientId;
    final MqttClient client;
    final Broker broker;

    public MQTTPublisher(Broker broker) throws Exception {
        this.broker = broker;

        System.out.println("[mqtt] connecting...");
        clientId = MqttClient.generateClientId();
        client = new MqttClient(brokerUri, clientId, new MemoryPersistence());
        MqttConnectOptions opts = new MqttConnectOptions();
        opts.setCleanSession(true);
        opts.setKeepAliveInterval(30); // segundos
        opts.setAutomaticReconnect(true);
        // options.setUserName("usuario");
        // options.setPassword("clave".toCharArray());
        opts.setWill("ppc/publisher/" + clientId.toString() + "/state", "offline".getBytes(), 1, true);
        client.connect(opts);

        client.setCallback(new MqttCallback() {
            public void messageArrived(String topic, MqttMessage m) {
                System.out.println("[mqtt] message received: " + topic + " -> " + new String(m.getPayload()));
                String[] telem = topic.split("/");
                // /ppc/<tipo>/<source>/control/<cmd>/<a1>/<a2>

                try {
                    if (telem.length == 6)
                        broker.sendCmd(telem[2], telem[4], telem[5]);
                    else if (telem.length == 7)
                        broker.sendCmd(telem[2], telem[4], telem[5], telem[6]);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
            public void connectionLost(Throwable causa) { }
            public void deliveryComplete(IMqttDeliveryToken token) { }
        });

        System.out.println("[mqtt] connected");
    }

    public void publishDatapoint(String source, String mag, float val, String unit) throws Exception {
        String type;
        if (mag.equals("temp") || mag.equals("humid") || mag.equals("press"))
            type = "meteo";
        else
            type = "quality";

        String path = "ppc/" + type + "/" + source + "/" + mag;
        client.publish(path, Float.toString(val).getBytes(), 1, true);

        System.out.println("[mqtt] publishing to " + path);
    }

    public void close() throws Exception {
        client.disconnect();
        client.close();
    }
}

class MailAgent implements Runnable, MessageCountListener {
    private final String mail_server = "mail.arf20.com";
    private final String agent_addr = "ppc-client@arf20.com";
    private final String agent_user = "ppc-test";
    private final String agent_pass = "ppcsucksass";

    private Broker broker;
    private Session session;
    private IMAPFolder folder;

    public MailAgent(Broker broker) throws Exception {
        this.broker = broker;
        Properties prop = System.getProperties();
        prop.put("mail.smtp.auth", false);
        prop.put("mail.smtp.starttls.enable", "false");
        prop.put("mail.smtp.host", mail_server);
        prop.put("mail.smtp.port", "587");
        session = Session.getDefaultInstance(prop, null);

        Store store = session.getStore("imap");
        store.connect(mail_server, agent_user, agent_pass);
        folder = (IMAPFolder)store.getFolder("INBOX");
        folder.open(Folder.READ_ONLY);
        folder.addMessageCountListener(this);

        //sendMessage("arf20@arf20.com", "test", "sdkfjhsdkgjsdhg", null);
    }

    private void sendMessage(String to, String subj, String body, String replyto) throws Exception {
        System.out.println("[mail] sending to " + to + ": " + subj + "...");

        Message message = new MimeMessage(session);
        message.setFrom(new InternetAddress(agent_addr));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(to));
        message.setSubject(subj);
        if (replyto != null)
            message.setHeader("In-Reply-To", replyto);

        MimeBodyPart mimeBodyPart = new MimeBodyPart();
        mimeBodyPart.setContent(body, "text/html; charset=utf-8");

        Multipart multipart = new MimeMultipart();
        multipart.addBodyPart(mimeBodyPart);

        message.setContent(multipart);

        Transport.send(message);

        System.out.println("[mail] sent");
    }

    public void messagesAdded(MessageCountEvent ev) {
        try {
            Message[] msgs = ev.getMessages();
            for (int i = 0; i < msgs.length; i++) {
                System.out.println("[mail] new message: " + ((InternetAddress)msgs[i].getFrom()[0]).getAddress() + "  " + msgs[i].getSubject());

                if (msgs[i].getSubject().toString().toLowerCase().equals("get")) {
                    String msgid = msgs[i].getHeader("Message-ID")[0];

                    StringBuilder sb = new StringBuilder();
                    sb.append("ppc sensor report\n\n");
                    for (Map.Entry<String, Set<Map.Entry<String, Datapoint>>> e : broker.getSourcesNow()) {
                        sb.append(e.getKey() + ":\n");
                        for (Map.Entry<String, Datapoint> ee : e.getValue()) {
                            sb.append("   " + ee.getValue().mag);
                            sb.append(": " + ee.getValue().val);
                            sb.append(" " + ee.getValue().unit + "\n");
                        }
                    }
                    sendMessage(((InternetAddress)msgs[i].getFrom()[0]).getAddress(), "pcc measurement data report", sb.toString(), msgid);
                }
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    public void messagesRemoved(MessageCountEvent e) { }

    @Override
    public void run() {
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

    private void serve(String method, String path, List<String[]> headers, List<String> body) throws Exception {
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
            sb.append("  <title>ppc</title>\n");
            sb.append(" </head>\n");
            sb.append(" <body>\n");
            sb.append("  <h1>PPC Broker</h1>\n");
            sb.append("  <h2><a href=\"/data.html\">Mostrar datos</a></h1>\n");
            sb.append("  <h2><a href=\"/api/\">API REST</a></h1>\n");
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
            sb.append("  <title>ppc</title>\n");
            sb.append(" </head>\n");
            sb.append(" <body>\n");
            sb.append("  <h1>PPC Broker</h1>\n");


            for (Map.Entry<String, Set<Map.Entry<String, Datapoint>>> e : broker.getSourcesNow()) {
                sb.append("  <h2>" + e.getKey() + "</h2>\n");
                sb.append("  <table>\n");
                sb.append("   <tr><th>Magnitude</th><th>Value</th><th>Unit</th></tr>\n");
                for (Map.Entry<String, Datapoint> ee : e.getValue()) {
                    sb.append("   <tr>\n");
                    sb.append("    <td>" + ee.getValue().mag + "</td>\n");
                    sb.append("    <td>" + ee.getValue().val+ "</td>\n");
                    sb.append("    <td>" + ee.getValue().unit + "</td>\n");
                    sb.append("   </tr>\n");
                }
                sb.append("  </table>\n");
            }

            sb.append(" </body>\n");
            sb.append("</html>");

            String response = response("200 OK", "text/html", sb.toString());
            sock.getOutputStream().write(response.getBytes());
            System.out.println("[site]  200 OK [" + response.length() + "]");
        } else if (method.equals("GET") && path.equals("/api/")) {
            // generate json
            String response = response("200 OK", "application/json", broker.getJSON());
            sock.getOutputStream().write(response.getBytes());
            System.out.println("[api]  200 OK [" + response.length() + "]");
        } else if (method.equals("GET") && path.startsWith("/api/cmd")) {
            // /api/cmd/<source>/<cmd>/<a1>/[a2]
            String[] cmdElem = path.substring(1).split("/");
            if (cmdElem.length == 5)
                broker.sendCmd(cmdElem[2], cmdElem[3], cmdElem[4]);
            else if (cmdElem.length == 6)
                broker.sendCmd(cmdElem[2], cmdElem[3], cmdElem[4], cmdElem[5]);
            System.out.println("[api] cmd source=" + cmdElem[2] + " cmd=" + cmdElem[3] + " args=" + cmdElem[4] +
                ((cmdElem.length == 6) ? ("," + cmdElem[5]) : ""));
            sock.getOutputStream().write(response("200 OK", null, null);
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
            ArrayList<String> body = new ArrayList<String>();
            if (method == "POST") {
                String bodyLine = null;
                while ((bodyLine = in.readLine()) != null) {
                    if (bodyLine.equals(""))
                        break;
                    body.add(bodyLine);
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
        ss.setNeedClientAuth(true);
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
    public String mag;
    public float val;
    public String unit;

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
    private HashMap<String, HashMap<String, Datapoint>> series;
    private HashMap<String, String> servers;

    private HTTPListener httpl;
    private HTTPSListener httpsl;
    private MailAgent maila;
    private MQTTPublisher mqttp;

    public Broker(Client client) {
        this.client = client;

        series = new HashMap<String, HashMap<String, Datapoint>>();
        servers = new HashMap<String, String>();

        try {
            httpl = new HTTPListener(this);
            Thread httpt = new Thread(httpl);
            httpt.start();

            httpsl = new HTTPSListener(this);
            Thread httpst = new Thread(httpsl);
            httpst.start();

            maila = new MailAgent(this);
            Thread mailt = new Thread(maila);
            mailt.start();

            mqttp = new MQTTPublisher(this);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }


    // /ppc/<tipo>/<source>/control/<cmd>/<a1>
    public void sendCmd(String source, String cmd, String val) throws Exception {
        client.sendCmd(servers.get(source), cmd, val);
    }

    // /ppc/<tipo>/<source>/control/<cmd>/<a1>/<a2>
    public void sendCmd(String source, String cmd, String val, String mag) throws Exception {
        client.sendCmd(servers.get(source), cmd, val, mag);
    }

    public void pushDatapoint(String source, String server, String mag, float val, String unit) {
        servers.put(server, source);

        HashMap<String, Datapoint> sourceSeries = series.get(source);

        if (sourceSeries != null) {
            // puts if mag does not exist or replaces if mag does exist
            sourceSeries.put(mag, new Datapoint(mag, val, unit));
        } else {
            // new source
            sourceSeries = new HashMap<String, Datapoint>();
            sourceSeries.put(mag, new Datapoint(mag, val, unit));
            series.put(source, sourceSeries);
        }

        try {
            mqttp.publishDatapoint(source, mag, val, unit);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    Set<Map.Entry<String, Set<Map.Entry<String, Datapoint>>>> getSourcesNow() {
        HashMap<String, Set<Map.Entry<String, Datapoint>>> views = new HashMap<>();

        for (Map.Entry<String, HashMap<String, Datapoint>> e : series.entrySet()) {
            views.put(e.getKey(), e.getValue().entrySet());
        }
        
        return views.entrySet();
    }

    public String getJSON() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        JsonWriter writer = new JsonWriter(new OutputStreamWriter(baos, "UTF-8"));

        writer.beginArray();

        for (Map.Entry<String, Set<Map.Entry<String, Datapoint>>> e : getSourcesNow()) {
            writer.beginObject();
            writer.name("source").value(e.getKey());
            writer.name("measurements");
            writer.beginArray();
            for (Map.Entry<String, Datapoint> ee : e.getValue()) {
                writer.beginObject();
                writer.name("magnitude").value(ee.getValue().mag);
                writer.name("value").value(ee.getValue().val);
                writer.name("unit").value(ee.getValue().unit);
                writer.endObject();
            }
            writer.endArray();
            writer.endObject();
        }

        writer.endArray();
        writer.close();

        return baos.toString();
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

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void decodeJSON(String s, String server) {
        JsonParser parser = new JsonParser();
        JsonObject r = parser.parse(s).getAsJsonObject();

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
                decodeXML(s.substring(33).getBytes(), p.getAddress().toString());
            } else if (s.startsWith("Content-Type: application/json")) {
                System.out.println("json[" + p.getLength() + "]");
                decodeJSON(s.substring(34), p.getAddress().toString());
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


