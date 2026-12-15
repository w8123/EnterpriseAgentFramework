package com.enterprise.ai.runtime.sandbox;

import io.minio.MinioClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OfficeStorageConfiguration {
    @Bean
    @ConditionalOnProperty(name = "reachai.runtime.skill-sandbox.office-storage", havingValue = "s3")
    OfficeSnapshotBackend officeSnapshotBackend(
            @Value("${REACHAI_OFFICE_S3_ENDPOINT}") String endpoint,
            @Value("${REACHAI_OFFICE_S3_BUCKET}") String bucket,
            @Value("${REACHAI_OFFICE_S3_REGION:us-east-1}") String region,
            @Value("${REACHAI_OFFICE_S3_ACCESS_KEY}") String accessKey,
            @Value("${REACHAI_OFFICE_S3_SECRET_KEY}") String secretKey) {
        var client = MinioClient.builder().endpoint(endpoint).region(region).credentials(accessKey, secretKey).build();
        return new S3OfficeSnapshotBackend(client, bucket);
    }
}
