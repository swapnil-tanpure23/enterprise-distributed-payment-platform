package com.example.risk.domain.port;

import com.example.risk.domain.model.RiskLevel;
import java.time.Instant;
import java.util.UUID;

/** Risk levels of merchants. Every change is kept, with who made it and why. */
public interface MerchantLevels {

  void set(UUID merchantId, RiskLevel level, String note, String analyst, Instant now);
}
