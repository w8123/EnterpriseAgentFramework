package com.enterprise.ai.runtime.decision;

import com.enterprise.ai.runtime.planner.PlannerSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;
import java.util.Map;

/** Only server operators can grant an engine to an exact project/Agent pair. */
@ConfigurationProperties(prefix = "eaf.agent.decision", ignoreUnknownFields = false)
public record DecisionSettings(Map<String,Profile> profiles) {
    public DecisionSettings {
        profiles = profiles == null ? Map.of() : Map.copyOf(profiles);
    }

    public record Profile(String provider, String label, List<String> agents, Map<String,String> options,
                          @DefaultValue PlannerSettings.Limits limits) {
        public Profile {
            if (provider == null || provider.isBlank() || label == null || label.isBlank() || label.length() > 80
                    || agents == null || agents.isEmpty() || limits == null)
                throw new IllegalArgumentException("Incomplete decision profile");
            agents = List.copyOf(agents);
            options = options == null ? Map.of() : Map.copyOf(options);
        }
    }
}
