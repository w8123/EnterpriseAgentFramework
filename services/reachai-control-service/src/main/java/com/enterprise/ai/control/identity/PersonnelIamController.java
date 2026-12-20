package com.enterprise.ai.control.identity;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static com.enterprise.ai.control.identity.PersonnelImportService.*;

/** Dedicated directory push, separate from interactive sign-in. No role or password fields. */
@RestController
@RequestMapping("/api/iam/personnel")
@RequiredArgsConstructor
public class PersonnelIamController {
    private final PersonnelImportService importer;
    @Value("${REACHAI_IAM_SYNC_TOKEN_SHA256:}")
    private String digest;

    @PostMapping("/preview")
    public Preview preview(@RequestHeader(value="Authorization",required=false) String header, @RequestBody Batch batch) {
        verify(header,digest);
        return importer.process(batch,"IAM",false,null);
    }

    @PostMapping("/confirm")
    public Preview confirm(@RequestHeader(value="Authorization",required=false) String header, @RequestBody Batch batch) {
        verify(header,digest);
        return importer.process(batch,"IAM",true,null);
    }

    static void verify(String header, String configured) {
        if (configured==null || !configured.matches("[a-fA-F0-9]{64}")) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (header!=null && header.startsWith("Bearer ") && header.length()>=39 && header.length()<=519) {
            try {
                byte[] actual = MessageDigest.getInstance("SHA-256").digest(header.substring(7).getBytes(StandardCharsets.UTF_8));
                if (MessageDigest.isEqual(actual,HexFormat.of().parseHex(configured))) return;
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException(ex);
            }
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }
}
