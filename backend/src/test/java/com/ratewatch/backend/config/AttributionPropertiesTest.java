package com.ratewatch.backend.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * US-08 configuration contract.
 *
 * <p>Attribution là dữ liệu bắt buộc theo điều khoản provider; thiếu hoặc rỗng
 * phải **fail-fast lúc startup**, không được trả về JSON có {@code text: null}
 * hoặc {@code url: null} cho frontend.
 *
 * <p>Các test dùng {@link ApplicationContextRunner} để tái lập cả hai trường
 * hợp:
 * <ul>
 *   <li>có {@code application.yaml}: kiểm tra default đúng dòng provider yêu cầu;</li>
 *   <li>không có config nào: tái lập đúng trường hợp property bị null/thiếu.</li>
 * </ul>
 */
class AttributionPropertiesTest {

  private final ApplicationContextRunner withApplicationYaml =
    new ApplicationContextRunner()
      .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
      .withInitializer(new ConfigDataApplicationContextInitializer())
      .withUserConfiguration(PropertiesConfig.class);

  private final ApplicationContextRunner withoutConfigData =
    new ApplicationContextRunner()
      .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
      .withUserConfiguration(PropertiesConfig.class);

  @Test
  void defaultApplicationYamlMatchesProviderTerms() {
    withApplicationYaml.run(context -> {
      assertThat(context).hasNotFailed();

      AttributionProperties properties = context.getBean(AttributionProperties.class);

      assertThat(properties.text()).isEqualTo("Rates By Exchange Rate API");
      assertThat(properties.url()).hasToString("https://www.exchangerate-api.com");
    });
  }

  @Test
  void bindsValidOverride() {
    withoutConfigData
      .withPropertyValues(
        "app.attribution.text=Custom Attribution",
        "app.attribution.url=https://example.com/terms"
      )
      .run(context -> {
        assertThat(context).hasNotFailed();

        AttributionProperties properties = context.getBean(AttributionProperties.class);

        assertThat(properties.text()).isEqualTo("Custom Attribution");
        assertThat(properties.url()).hasToString("https://example.com/terms");
      });
  }

  @Test
  void failsStartupWhenTextMissing() {
    withoutConfigData
      .withPropertyValues("app.attribution.url=https://example.com/terms")
      .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void failsStartupWhenTextBlank() {
    withoutConfigData
      .withPropertyValues(
        "app.attribution.text=   ",
        "app.attribution.url=https://example.com/terms"
      )
      .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void failsStartupWhenUrlMissing() {
    withoutConfigData
      .withPropertyValues("app.attribution.text=Rates By Exchange Rate API")
      .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void failsStartupWhenUrlBlank() {
    withoutConfigData
      .withPropertyValues(
        "app.attribution.text=Rates By Exchange Rate API",
        "app.attribution.url=   "
      )
      .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void failsStartupWhenUrlIsMalformed() {
    withoutConfigData
      .withPropertyValues(
        "app.attribution.text=Rates By Exchange Rate API",
        "app.attribution.url=not a url"
      )
      .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void failsStartupWhenUrlIsRelative() {
    withoutConfigData
      .withPropertyValues(
        "app.attribution.text=Rates By Exchange Rate API",
        "app.attribution.url=/attribution"
      )
      .run(context -> assertThat(context).hasFailed());
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(AttributionProperties.class)
  static class PropertiesConfig {
  }
}
