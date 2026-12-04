# Summary

[Introduction](README.md)

# Getting Started

- [Installation](start/install.md)
- [Configuration](start/config.md)
- [Android module](start/android.md)
- [Moving to 1.0.0](start/migrate-1.0.md)

# Authentication

- [Overview](auth/index.md)
- [Sign-in](auth/login.md)
- [Sign-up](auth/signup.md)
- [Aduki ID Client](auth/id.md)
- [Token Lifecycle & Rights](auth/tokens.md)
- [DPoP](auth/dpop.md)
- [OIDC Client](auth/oidc.md)
- [Account Center & Unlock](auth/center.md)
- [Suite sign-in & Accounts Center](auth/suite.md)
  - [Checking differently signed apps](auth/suite-signers.md)
  - [Shared sign-in below Android 12 (design note)](auth/suite-below-12.md)
- [Partner apps (accounts on the device)](auth/partners.md)
- [Passkeys](auth/passkeys.md)
- [API Keys](auth/keys.md)
- [Two-Factor TOTP (deprecated)](auth/totp.md)

# Security Building Blocks

- [Overview](security/index.md)
- [Keystore](security/keystore.md)
- [Envelope Cipher](security/cipher.md)
- [Memory Sanitization](security/sanitizer.md)
- [TLS & Pinning](security/tls.md)
- [Sealed columns (Vault)](security/vault.md)

# Local Storage

- [Overview](store/index.md)
- [Entities](store/entities.md)
- [Indexes & Queries](store/indexes.md)
- [Transactions](store/transactions.md)

# Core Services

- [Mail Service](services/mail.md)
- [Conversations](services/conversation.md)
- [Profile](services/profile.md)
- [Mail Settings](services/settings.md)
- [Contacts Service](services/contacts.md)
- [Scheduling Service](services/scheduling.md)
- [Space client (draft)](services/space.md)
- [Calls and meetings](services/calls.md)
- [Billing](services/billing.md)
- [Sync Engine](services/sync.md)
- [Offline Outbox](services/outbox.md)
- [Lifecycle Manager](services/lifecycle.md)

# Reactive Architecture

- [Unidirectional Flow](reactive/index.md)
- [Jetpack Compose](reactive/compose.md)

# Network & Resilience

- [Transports](network/transports.md)
- [Circuit Breaker](network/circuit.md)
- [Failure handling](resilience.md)

# API Reference

- [Aduki](reference/client.md)
- [Error Handling](reference/errors.md)
