// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.export;

import com.explore.aigateway.core.export.LedgerExportPolicy;
import com.explore.aigateway.core.export.LedgerExportSink;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Ledger exports in S3, or MinIO locally (ADR-19, plan 11.12).
 * <p>
 * Every object is written with server-side encryption requested ({@code AES256}, S3-managed keys): a store that cannot
 * encrypt refuses the write instead of storing plain objects. Every operation is confined to the tenant's prefix by
 * {@link LedgerExportPolicy#tenantPrefix}, which is the only way a prefix is built. A key handed to {@link #put} that is
 * not under that prefix is refused before any request.
 * <p>
 * Credentials: the AWS default chain in a deployment (task role); MinIO's access key in local runs, from the environment.
 * The SDK's retry is left at its default here, unlike the model adapters: a PUT of the same key with the same body is
 * idempotent, and an export run is repeatable.
 */
public class S3LedgerExportSink implements LedgerExportSink {

    public record Settings(String bucket, String region, URI endpoint, boolean pathStyle, Duration timeout) {
    }

    private final S3Client client;
    private final String bucket;

    public S3LedgerExportSink(Settings settings, AwsCredentialsProvider credentials) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(settings.region()))
                .credentialsProvider(credentials)
                .forcePathStyle(settings.pathStyle())
                // Checksums only when the operation needs one: aws-chunked uploads are not understood by every
                // S3-compatible store, and the body is small and written in one request.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .httpClient(UrlConnectionHttpClient.builder()
                        .connectionTimeout(settings.timeout())
                        .socketTimeout(settings.timeout())
                        .build())
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .retryStrategy(AwsRetryStrategy.defaultRetryStrategy())
                        .build());
        if (settings.endpoint() != null) {
            builder.endpointOverride(settings.endpoint());
        }
        this.client = builder.build();
        this.bucket = settings.bucket();
    }

    @Override
    public void put(String tenantId, String key, byte[] body) {
        String prefix = LedgerExportPolicy.tenantPrefix(tenantId);
        if (!key.startsWith(prefix) || key.contains("..")) {
            throw new IllegalArgumentException("export key is outside the tenant's prefix");
        }
        client.putObject(PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType("application/x-ndjson")
                .serverSideEncryption(ServerSideEncryption.AES256)
                .build(), RequestBody.fromBytes(body));
    }

    @Override
    public List<String> keys(String tenantId) {
        String prefix = LedgerExportPolicy.tenantPrefix(tenantId);
        List<String> keys = new ArrayList<>();
        for (S3Object o : client.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(bucket).prefix(prefix)
                .build()).contents()) {
            keys.add(o.key());
        }
        return keys;
    }

    @Override
    public int purge(String tenantId) {
        List<String> keys = keys(tenantId);
        int removed = 0;
        for (int i = 0; i < keys.size(); i += 1000) {
            List<ObjectIdentifier> batch = keys.subList(i, Math.min(i + 1000, keys.size())).stream()
                    .map(k -> ObjectIdentifier.builder().key(k).build()).toList();
            client.deleteObjects(b -> b.bucket(bucket).delete(Delete.builder().objects(batch).quiet(true).build()));
            removed += batch.size();
        }
        return removed;
    }

    /** For tests and the operator view: the encryption the store reports for one object. */
    public String encryptionOf(String key) {
        ServerSideEncryption sse = client.headObject(b -> b.bucket(bucket).key(key)).serverSideEncryption();
        return sse == null ? null : sse.toString();
    }
}
