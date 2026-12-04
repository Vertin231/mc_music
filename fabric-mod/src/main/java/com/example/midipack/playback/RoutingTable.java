package com.example.midipack.playback;

import com.example.midipack.instruments.mapping.OutOfRangePolicy;
import com.example.midipack.music.model.Part;
import com.example.midipack.music.model.PartId;
import com.example.midipack.music.model.Score;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Holds per-part SoundFont/preset routing and mute/solo mix state for a {@link Score}.
 */
public final class RoutingTable {
    private final Map<PartId, PartRouting> routes = new ConcurrentHashMap<>();
    private volatile String defaultSoundbankId;
    private volatile OutOfRangePolicy defaultPolicy = OutOfRangePolicy.OCTAVE_FOLD;

    public static RoutingTable forScore(Score score, String defaultSoundbankId, OutOfRangePolicy defaultPolicy) {
        RoutingTable table = new RoutingTable();
        table.defaultSoundbankId = defaultSoundbankId;
        table.defaultPolicy = defaultPolicy;
        for (Part part : score.parts()) {
            table.routes.put(part.id(), PartRouting.defaultFor(part.id(), defaultSoundbankId, defaultPolicy));
        }
        return table;
    }

    public PartRouting routeFor(PartId partId) {
        return routes.computeIfAbsent(partId,
                id -> PartRouting.defaultFor(id, defaultSoundbankId, defaultPolicy));
    }

    public void setRoute(PartRouting routing) {
        routes.put(routing.partId(), routing);
    }

    public List<PartRouting> allRoutes() {
        return routes.values().stream()
                .sorted(Comparator.comparing(PartRouting::partId))
                .toList();
    }

    public boolean hasAnySolo() {
        for (PartRouting r : routes.values()) {
            if (r.solo()) return true;
        }
        return false;
    }

    public boolean isAudible(PartId partId) {
        PartRouting r = routeFor(partId);
        if (r.muted()) return false;
        return !hasAnySolo() || r.solo();
    }

    public String defaultSoundbankId() {
        return defaultSoundbankId;
    }

    public void setDefaultSoundbankId(String defaultSoundbankId) {
        this.defaultSoundbankId = defaultSoundbankId;
    }
}
