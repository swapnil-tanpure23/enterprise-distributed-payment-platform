package com.example.merchant.domain.port;

import com.example.merchant.domain.model.ApiCredential;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CredentialRepository {

  void insert(ApiCredential credential);

  void update(ApiCredential credential);

  Optional<ApiCredential> findByPrefix(String prefix);

  /** Locks the credential until the current transaction ends. */
  Optional<ApiCredential> findForUpdate(UUID merchantId, UUID credentialId);

  List<ApiCredential> findByMerchant(UUID merchantId);
}
