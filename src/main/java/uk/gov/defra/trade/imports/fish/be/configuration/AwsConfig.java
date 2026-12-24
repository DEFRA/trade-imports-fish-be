package uk.gov.defra.trade.imports.fish.be.configuration;

import java.net.URI;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sts.StsClient;

@Slf4j
@Configuration
public class AwsConfig {

  @Value("${aws.region}")
  private String region;

  @Bean
  public AwsCredentialsProvider awsCredentialsProvider() {
    return DefaultCredentialsProvider.builder().build();
  }

  @Bean
  public S3Client s3Client(AwsCredentialsProvider credentials, @Value("${cdp.s3.endpoint:}") String endpoint) {
    var builder = S3Client.builder().region(Region.of(region)).credentialsProvider(credentials);
    if (!endpoint.isBlank()) {
      builder.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
    }
    return builder.build();
  }

  @Bean
  public StsClient stsClient(AwsCredentialsProvider credentials) {
    return StsClient.builder()
        .region(Region.of(region))
        .credentialsProvider(credentials)
        .build();
  }
}

