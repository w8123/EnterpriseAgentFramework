package com.enterprise.ai.control.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/me/work")
@RequiredArgsConstructor
public class PersonalWorkController {
    private final PlatformRequestAuthorization authorization;
    private final PersonalWorkService work;
    private final PersonalWorkBriefing briefing;
    private final PersonalReportPreferences preferences;
    private final PersonalWorkBriefModelService models;

    @ModelAttribute("workActor")
    public PlatformAuthenticatedSession actor(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return authorization.requireInteractive(request);
    }

    @GetMapping("/summary")
    public PersonalWorkBriefing.Overview summary(@ModelAttribute(value="workActor", binding=false) PlatformAuthenticatedSession actor) {
        return briefing.overview(actor);
    }

    @GetMapping("/report-preferences")
    public PersonalWorkBriefing.Options preferences(@ModelAttribute(value="workActor", binding=false) PlatformAuthenticatedSession actor) {
        return briefing.options(actor);
    }

    @PutMapping("/report-preferences")
    public PersonalReportPreferences.Settings save(@ModelAttribute(value="workActor", binding=false) PlatformAuthenticatedSession actor,
                                                    @RequestBody PersonalReportPreferences.Update command) {
        return preferences.save(actor.user().getId(), command);
    }

    @GetMapping("/brief")
    public PersonalWorkBriefing.Digest brief(@ModelAttribute(value="workActor", binding=false) PlatformAuthenticatedSession actor,
                                            @RequestParam(defaultValue="today") String period,
                                            @RequestParam(defaultValue="false") boolean focused) {
        return briefing.brief(actor, period, focused);
    }

    @GetMapping("/brief/models")
    public java.util.List<PersonalWorkBriefModelService.Option> models(@ModelAttribute(value="workActor", binding=false) PlatformAuthenticatedSession actor) {
        return models.options(actor);
    }

    @PostMapping("/brief/generate")
    public PersonalWorkBriefing.Result generate(@ModelAttribute(value="workActor", binding=false) PlatformAuthenticatedSession actor,
                                               @RequestBody PersonalWorkBriefing.Generate command) {
        return briefing.generate(actor, command);
    }

    @GetMapping("/items")
    public PersonalWorkService.Page items(@ModelAttribute(value="workActor", binding=false) PlatformAuthenticatedSession actor,
                                          @ModelAttribute PersonalWorkService.Query query) {
        return work.list(actor, query);
    }

    @GetMapping("/items/{id}")
    public PersonalWorkService.Detail detail(@ModelAttribute(value="workActor", binding=false) PlatformAuthenticatedSession actor,
                                            @PathVariable String id) {
        return work.detail(actor, id);
    }

    @PostMapping("/read-state")
    public void read(@ModelAttribute(value="workActor", binding=false) PlatformAuthenticatedSession actor,
                     @RequestBody PersonalWorkService.ReadRequest command) {
        work.read(actor, command);
    }
}
