JAVAC := javac
JFLAGS := -cp gson-2.15.0.jar:javax.mail.jar:javax.activation.jar:org.eclipse.paho.client.mqttv3-1.3.0.jar --add-reads org.eclipse.paho.client.mqttv3=java.xml -d build/ -Xlint:deprecation

all: server.jar client.jar

server.jar: build/Server.class build/com/google/gson/Gson.class
	jar -c -f server.jar --main-class ppc.Server -C build . #Server.class ServerThread.class

client.jar: build/Client.class build/com/google/gson/Gson.class build/javax/mail/Version.class build/javax/activation/MimeType.class build/org/eclipse/paho/client/mqttv3/MqttClient.class
	jar -c -f client.jar --main-class ppc.Client -C build .

build/com/google/gson/Gson.class: gson-2.15.0.jar
	cd build && jar xf ../gson-2.15.0.jar

build/javax/mail/Version.class: javax.mail.jar
	cd build && jar xf ../javax.mail.jar

build/javax/activation/MimeType.class: javax.activation.jar
	cd build && jar xf ../javax.activation.jar

build/org/eclipse/paho/client/mqttv3/MqttClient.class: org.eclipse.paho.client.mqttv3-1.3.0.jar
	cd build && jar xf ../org.eclipse.paho.client.mqttv3-1.3.0.jar

build:
	mkdir build

build/Server.class: Server.java build
	javac $(JFLAGS) Server.java

build/Client.class: Client.java build
	javac $(JFLAGS) Client.java

.PHONY: clean
clean:
	rm -rf build server,jar client.jar


