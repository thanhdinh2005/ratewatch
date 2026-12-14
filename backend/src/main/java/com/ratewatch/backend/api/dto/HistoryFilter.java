package com.ratewatch.backend.api.dto;

import java.time.Instant;
import lombok.Data;
import org.springframework.data.domain.Sort;

@Data
public class HistoryFilter {

  private Instant from;
  private Instant to;

  private int pageNo = 0;
  private int pageSize = 10;

  private String sortBy = "fetchedAt";
  private Sort.Direction sortDir = Sort.Direction.DESC;
}
