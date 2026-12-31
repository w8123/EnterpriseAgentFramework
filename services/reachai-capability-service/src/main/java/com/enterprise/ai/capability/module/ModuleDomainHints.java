package com.enterprise.ai.capability.module;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.Hint;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.enterprise.ai.capability.module.ProjectModuleStore.*;

/** Optional classification evidence. Only an accepted, typed asset can supply the subject id. */
final class ModuleDomainHints {
    private static final Pattern KEY = Pattern.compile("[\\p{L}\\p{N}_:@.-]{1,96}");
    private static final Pattern DESCRIPTION = Pattern.compile("[·•]|[（(]\\s*(?:含|包含|包括|涵盖|例如|如[：:])");
    private static final Pattern TECHNICAL = Pattern.compile(
            "(?i)(?:[\\w$]+\\.)+[\\w$]+|.*(?:controller|mapper|repository|serviceimpl|\\.vue|\\.java)$"
                    + "|[a-zA-Z0-9_$]+(?:Service|Facade|Client|Impl|DTO|DAO|Resource|Handler|Api)");

    private ModuleDomainHints() {}

    static List<Hint> match(Project project, List<Asset> assets, Map<CardKey, Domain> cards,
                            String domainsJson, ObjectMapper json) {
        var labels = labels(domainsJson, json);
        var result = new ArrayList<Hint>();
        for (var asset : assets) {
            if (!"ACCEPTED".equals(asset.status()) || !project.code().equals(asset.projectCode())) continue;
            var subject = asset.subject();
            var card = cards.get(new CardKey(subject.type(), asset.qualifiedName()));
            if (card == null) continue;
            String key = validKey(card.key()) ? card.key() : null;
            String name = labels.get(key);
            if (name == null) name = shortName(card.name());
            if (name != null || key != null && shortName(key) != null) {
                result.add(new Hint(subject.type(), subject.id(), key, name));
            }
        }
        return List.copyOf(result);
    }

    private static Map<String, String> labels(String source, ObjectMapper json) {
        var result = new HashMap<String, String>();
        if (source == null || source.isBlank()) return result;
        try {
            var domains = json.readTree(source);
            if (domains.isArray()) for (var domain : domains) {
                String key = domain.path("key").textValue();
                String name = shortName(domain.path("name").textValue());
                if (validKey(key) && name != null) result.put(key, name);
            }
        } catch (JsonProcessingException ignored) {
            // A malformed optional dictionary must not make the project directory unavailable.
        }
        return result;
    }

    private static boolean validKey(String key) {
        return key != null && KEY.matcher(key).matches() && !key.equals(".") && !key.equals("..");
    }

    private static String shortName(String value) {
        if (value == null || value.length() > 120 || value.codePoints().anyMatch(Character::isISOControl)) return null;
        String name = DESCRIPTION.split(value, 2)[0].strip();
        if (name.isEmpty() || name.length() > 48 || name.codePoints().noneMatch(Character::isLetter)
                || TECHNICAL.matcher(name).matches()) return null;
        return name;
    }
}
