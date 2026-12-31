package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

/** Knowledge provider and Skill operations using the delegated console session. */
public interface McpPlatformExtendedModelSkillPort {

    ResponseEntity<?> listExternalKnowledgeProviders(PlatformAuthenticatedSession actor);

    ResponseEntity<?> listSkills(PlatformAuthenticatedSession actor, String search);

    ResponseEntity<?> getSkillDetail(PlatformAuthenticatedSession actor, long skillId);

    ResponseEntity<?> previewSkillFile(PlatformAuthenticatedSession actor, long skillId, long versionId, String path);

    ResponseEntity<?> listSkillAgentBindings(PlatformAuthenticatedSession actor, long skillId);

    ResponseEntity<?> updateSkillMetadata(PlatformAuthenticatedSession actor,
                                          long skillId,
                                          String displayName,
                                          String description);

    ResponseEntity<?> authorSkill(PlatformAuthenticatedSession actor,
                                  String publisher,
                                  String name,
                                  String displayName,
                                  String description,
                                  String visibility,
                                  String projectCode,
                                  String version,
                                  String skillMd,
                                  boolean publishImmediately);

    ResponseEntity<?> editSkillVersionFile(PlatformAuthenticatedSession actor,
                                           long skillId,
                                           long versionId,
                                           String path,
                                           String content,
                                           String version,
                                           String releaseNote,
                                           boolean publishImmediately);
}
