package com.mycompany.agentesp3.protocol;

import jade.core.AID;
import jade.lang.acl.ACLMessage;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Trazador centralizado de mensajes FIPA ACL: imprime en consola la secuencia completa
 * (incluyendo {@code protocol}, {@code reply-with} e {@code in-reply-to} para verificar
 * el encadenamiento de conversaciones con {@code createReply()}) y notifica a la GUI Swing.
 */
public final class AclLogger {

    public interface Listener {
        void onAclMessage(String timestamp, String direction, String sender, String receiver,
                          String performative, String conversationId, String content);
    }

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    private AclLogger() {}

    public static void addListener(Listener listener) {
        if (listener != null) {
            LISTENERS.add(listener);
        }
    }

    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }

    public static void clearListeners() {
        LISTENERS.clear();
    }

    public static void logSend(String senderLocalName, ACLMessage msg) {
        String receivers = formatReceivers(msg);
        emit("SEND", senderLocalName, receivers, msg);
    }

    public static void logReceive(String receiverLocalName, ACLMessage msg) {
        String sender = msg.getSender() != null ? msg.getSender().getLocalName() : "?";
        emit("RECV", sender, receiverLocalName, msg);
    }

    private static void emit(String direction, String sender, String receiver, ACLMessage msg) {
        String ts = LocalTime.now().format(TIME_FMT);
        String perf = ACLMessage.getPerformative(msg.getPerformative());
        String convId = msg.getConversationId() != null ? msg.getConversationId() : "-";
        String proto = msg.getProtocol() != null ? msg.getProtocol() : "-";
        String rw = msg.getReplyWith() != null ? msg.getReplyWith() : "-";
        String irt = msg.getInReplyTo() != null ? msg.getInReplyTo() : "-";
        String content = msg.getContent() != null ? msg.getContent() : "";

        System.out.printf("[ACL %s] [%s] %s -> %s | perf=%s | proto=%s | conv=%s | rw=%s | irt=%s | content=\"%s\"%n",
                ts, direction, sender, receiver, perf, proto, convId, rw, irt, content);

        // Solo notificamos a la GUI en SEND (para no duplicar cada mensaje en la tabla de flujo)
        if ("SEND".equals(direction)) {
            for (Listener l : LISTENERS) {
                try {
                    l.onAclMessage(ts, direction, sender, receiver, perf, convId, content);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String formatReceivers(ACLMessage msg) {
        StringBuilder sb = new StringBuilder();
        Iterator<?> it = msg.getAllReceiver();
        while (it.hasNext()) {
            Object next = it.next();
            if (next instanceof AID aid) {
                if (sb.length() > 0) sb.append(",");
                sb.append(aid.getLocalName());
            }
        }
        return sb.length() > 0 ? sb.toString() : "?";
    }
}
