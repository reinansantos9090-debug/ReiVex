# TAR extraction QA

Scope: local, uncompressed `.tar` files selected in **Outros arquivos**. The archive remains untouched. The user selects an authorized destination tree; extraction creates a new uniquely named `ReiVex TAR …` child and never targets the selected tree's existing entries directly.

## Supported input

- Classic ustar headers with strict UTF-8 names, ordinary regular files and directories.
- GNU long-name/link and PAX extension headers are intentionally rejected in the strict preflight, before Commons Compress parses them. Other TAR variants, links, sparse files, devices, FIFOs, and unknown type flags are rejected.
- The source is read once into a bounded app-private cache snapshot while the strict preflight runs. Commons Compress only reads that verified immutable snapshot. The snapshot has a 32 MiB disk reserve, the archive-size cap, and the same cancellation/time budget as extraction.
- Header checksum, octal sizes, declared body length and block padding are checked. TAR has no general file-content checksum, so the extractor does not claim CRC/content-hash verification.
- Limits: 1,500 entries, 256 MiB per regular file, 1 GiB total regular-file bytes, bounded archive bytes and a cooperative two-minute budget (a provider may block an individual call longer). Paths are limited to 16 components; case-folded collisions, differing source spellings for a shared directory prefix, NFC-equivalent duplicates and file/directory conflicts are rejected before any destination is created.

## Manual checks

1. Select a small ustar archive with a UTF-8 directory and regular file. Choose a writable SAF folder and confirm a new `ReiVex TAR …` folder contains the expected tree and bytes; confirm the original archive remains.
2. Try a valid `.tar` with a bad header checksum, truncated header/body, traversal name, duplicate case/Unicode-normalized path, differing case/NFC directory prefixes, file/directory conflict, link/device type, and PAX/GNU extension. Each must fail before writing external output.
3. Cancel the destination picker: no extraction starts. Cancel during extraction or force a provider write failure: only exact verified files created by this run are candidates for removal. Fresh directories intentionally remain: SAF may recursively delete directories, and checking emptiness is not atomic. The error reports that output may remain.
4. Exercise a provider that returns an unexpected URI/name, reuses an existing child, or aliases an output URI to the source/another created entry. The extractor must reject it before writing and avoid recursing into or deleting unverified content.

Automated synthetic fixtures live in `SafeTarPolicyTest.kt`; Android SAF/provider failure scenarios require device/provider QA and are not covered by the pure JVM policy tests.
