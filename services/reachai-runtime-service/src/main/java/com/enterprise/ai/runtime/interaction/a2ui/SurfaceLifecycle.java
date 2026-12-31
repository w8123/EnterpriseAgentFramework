package com.enterprise.ai.runtime.interaction.a2ui;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A resumed read replaces the original input surface with a read-only result.
 * Keep the complete snapshot for stateless clients and reconnects. */
public final class SurfaceLifecycle {
    private SurfaceLifecycle() {}

    static Map<String,Object> transition(Map<String,Object> snapshot, String id, String resultId) {
        var extension = new LinkedHashMap<String,Object>();
        ((Map<?,?>) snapshot.get("extension")).forEach((k,v) -> extension.put((String) k,v));
        var batch = (List<?>) ((Map<?,?>) extension.get("a2ui")).get("messages");
        var surface = (Map<?,?>) ((Map<?,?>) batch.get(0)).get("createSurface");
        var model = Map.of("version","1.0","updateDataModel",Map.of("surfaceId",id,"path","/","value",surface.get("dataModel")));
        var layout = Map.of("version","1.0","updateComponents",Map.of("surfaceId",id,"components",surface.get("components")));
        extension.put("surfaceDelta", delta(id,List.of(model,layout)));
        var result = new LinkedHashMap<>(snapshot);
        result.put("extension", extension);
        result.put("interactionId",resultId);
        return result;
    }

    public static Map<String,Object> close(String id) {
        return delta(id,List.of(Map.of("version","1.0","deleteSurface",Map.of("surfaceId",id))));
    }

    private static Map<String,Object> delta(String id, List<?> messages) {
        return Map.of("surfaceId",id,"baseRevision",1,"revision",2,"messages",messages);
    }
}
