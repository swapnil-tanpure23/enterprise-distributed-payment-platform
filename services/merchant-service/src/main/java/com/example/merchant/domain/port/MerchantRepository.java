package com.example.merchant.domain.port;

import com.example.merchant.domain.model.Merchant;
import java.util.Optional;
import java.util.UUID;

public interface MerchantRepository {

  /** Fails with DUPLICATE_EXTERNAL_REFERENCE when the reference is taken. */
  void insert(Merchant merchant);

  void update(Merchant merchant);

  Optional<Merchant> find(UUID id);

  /** Locks the merchant until the current transaction ends. */
  Optional<Merchant> findForUpdate(UUID id);
}
