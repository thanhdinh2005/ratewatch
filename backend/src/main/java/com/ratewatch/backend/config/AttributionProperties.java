package com.ratewatch.backend.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.util.Set;

@ConfigurationProperties(prefix = "app.attribution")
@Validated
public record AttributionProperties(
  @NotBlank String text,
  @NotBlank String url
) {
  public AttributionProperties {
    try {
      URI uri = URI.create(url);

      if (!uri.isAbsolute()
        || uri.getHost() == null
        || !Set.of("http", "https")
        .contains(uri.getScheme().toLowerCase())) {
        throw new IllegalArgumentException(
          "app.attribution.url must be an absolute HTTP(S) URL"
        );
      }
    } catch (RuntimeException exception) {
      throw new IllegalArgumentException(
        "Invalid configuration: app.attribution.url",
        exception
      );
    }
  }
}
