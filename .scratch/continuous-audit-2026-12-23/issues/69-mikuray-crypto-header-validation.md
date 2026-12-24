# 69: Explicitly validate header lengths in MikuRayFileCrypto.decrypt

Type: task
Status: resolved
Blocked by: none

## What to build

`MikuRayFileCrypto.decrypt()` reads `version`, signed `saltLength`, signed
`ivLength`, and `cipherText` directly from `ByteBuffer` without checking
remaining bytes or valid bounds, relying on catching
`NegativeArraySizeException` / `BufferUnderflowException` and turning them into
a generic decryption failure message.

Validate the header explicitly before allocating buffers:

- `buffer.remaining() >= 2` for `version` and `saltLength`
- `saltLength` read as unsigned byte (`and 0xFF`) in `1..MAX_HEADER_FIELD_LENGTH`
- `buffer.remaining() > saltLength` so `ivLength` is present
- `ivLength` read as unsigned byte (`and 0xFF`) in `1..MAX_HEADER_FIELD_LENGTH`
- `buffer.remaining() > ivLength` so ciphertext is non-empty

Also cover the vertical slice through `MikuRayGroupFileManager.encryptPayloadToFile`
/ `decryptPayloadFromFile` and truncated/malformed header rejection.

## Acceptance criteria

- [x] Truncated headers, zero/oversized salt length, zero/oversized IV length, and empty ciphertext fail with descriptive `MikuRayCryptoException` messages instead of generic decryption errors.
- [x] Valid payloads round-trip cleanly through `MikuRayGroupFileManager.encryptPayloadToFile()` and `decryptPayloadFromFile()`.
- [x] `MikuRayCryptoAndGroupFileTest` passes.

## Answer

- RED: `MikuRayCryptoAndGroupFileTest.decryptExplicitlyRejectsTruncatedAndInvalidHeaderLengths`
  failed with the generic `Failed to decrypt .mikuray file (wrong password or corrupted file)`.
- GREEN: Added explicit remaining-byte and unsigned-length header checks in
  `MikuRayFileCrypto.decrypt()`. `MikuRayCryptoAndGroupFileTest` passed.
