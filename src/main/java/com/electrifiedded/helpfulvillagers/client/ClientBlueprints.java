package com.electrifiedded.helpfulvillagers.client;

import com.electrifiedded.archaiclib.structure.Blueprint;
import com.electrifiedded.helpfulvillagers.HelpfulVillagers;
import com.electrifiedded.helpfulvillagers.network.MsgBlueprint;
import com.electrifiedded.helpfulvillagers.network.Net;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Blueprints the client got from the server (for projections and the marker screen), asked for once each. */
public final class ClientBlueprints {

    private static final Map<String, Blueprint> KNOWN = new HashMap<>();
    private static final Set<String> ASKED = new HashSet<>();
    private static final Set<String> UNKNOWN = new HashSet<>();

    private ClientBlueprints() {}

    public static Blueprint get(String id) {
        if (id == null || id.isEmpty()) return null;
        Blueprint b = KNOWN.get(id);
        if (b != null || UNKNOWN.contains(id)) return b;
        if (ASKED.add(id) && Net.channel != null) Net.channel.sendToServer(new MsgBlueprint(id, null));
        return null;
    }

    public static void receive(String id, byte[] data) {
        ASKED.remove(id);
        if (data == null || data.length == 0) {
            UNKNOWN.add(id);
            return;
        }
        try {
            KNOWN.put(id, Blueprint.fromBytes(data));
        } catch (Exception e) {
            HelpfulVillagers.LOG.warn("Bad blueprint {} from server: {}", id, e.toString());
            UNKNOWN.add(id);
        }
    }

    /** Leaving a world: its blueprints may differ from the next one's. */
    public static void clear() {
        KNOWN.clear();
        ASKED.clear();
        UNKNOWN.clear();
    }
}
