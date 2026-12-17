package com.ratewatch.backend.api;

import com.ratewatch.backend.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * US-08 HTTP contract: {@code GET /api/rates/attribution} trả dòng attribution
 * dưới dạng {@code AppResponse}, lấy từ cấu hình.
 *
 * <p>Override cấu hình bằng giá trị khác default để chứng minh endpoint đọc từ
 * {@code app.attribution.*} chứ không hardcode. Giá trị default (dòng bắt buộc
 * theo điều khoản provider) được kiểm tra riêng trong
 * {@code AttributionPropertiesTest}.
 */
@SpringBootTest(properties = {
  "app.attribution.text=Rates By Example",
  "app.attribution.url=https://example.com/attribution"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class AttributionApiTest {

  @Autowired
  private MockMvc mockMvc;

  @Test
  void attributionEndpointUsesConfiguredTextAndUrl() throws Exception {
    mockMvc.perform(get("/rates/attribution"))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.success").value(true))
      .andExpect(jsonPath("$.status").value(200))
      .andExpect(jsonPath("$.data.text").value("Rates By Example"))
      .andExpect(jsonPath("$.data.url").value("https://example.com/attribution"));
  }
}
