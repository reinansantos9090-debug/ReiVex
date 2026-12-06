# SAF folder-to-ZIP QA

The separate **Compactar uma pasta mantendo sua estrutura** action asks the Android SAF picker for a source folder, then asks separately for a destination folder. It includes the selected folder as the ZIP's top-level directory, preserves empty directories, and includes hidden entries returned by the provider. Providers may omit hidden entries from their listing. Existing file-only ZIP, GZIP, and TAR actions remain distinct.

## Boundaries and limits

- SAF child cursors are consumed incrementally; the manifest is capped at 1,500 entries and depth 16. Each file is limited to 256 MiB, total file data to 1 GiB, the staged ZIP to 1 GiB plus 16 MiB, and the operation checks a two-minute deadline. A blocking provider query/read can exceed that cooperative deadline until the provider returns.
- The archive is written to an app-private cache file first. The destination provider is not written until the source tree has been scanned again and matches the captured IDs, names, types, sizes, and modification times.
- The destination may not be the source folder or any directory in the source tree. Repeated document IDs/cycles, unsafe paths, NFC/case collisions, virtual documents, and known symlink MIME indicators are rejected.
- SAF has no general symlink/hardlink metadata contract. The implementation rejects virtual documents and recognizable symlink MIME labels and follows only child-document relationships confirmed by the provider; a provider that disguises a link as an ordinary document cannot be positively identified. SAF providers can also represent remote storage; the flow uses only the selected provider's content API and does not independently connect to a network.
- Cancellation and provider errors before final output leave no destination archive. If copying the staged ZIP fails, only the exact verified output document created for that run is eligible for deletion; no directory is recursively removed.

## Manual checks

1. Choose a folder containing nested files, an empty folder, and a hidden file. Pick a separate destination. Verify ZIP contents include the source folder name at the top, preserve nesting and the empty folder, and include the hidden file. Verify source files remain unchanged.
2. Choose the source itself or one of its descendant folders as destination. The operation must reject it without creating an archive.
3. Test a SAF provider that reports duplicate child IDs, cycles, aliases, a virtual document, or a false parent-child relation. The operation must stop before destination output.
4. Cancel during scan, source read, staged ZIP creation, or destination copy. Verify cancellation remains responsive and any partial destination file is deleted only when its exact created identity is still confirmed.
5. Inject read/write failures and insufficient cache space. Confirm the source is unchanged and the UI reports failure rather than success.

Automated policy fixtures are in `SafeZipFolderPolicyTest.kt`. Real SAF provider behavior and cancellation during provider I/O require Android/provider QA; no emulator result is claimed here.

Folder compression needs Android 10 (API 29) or later because the scanner
uses the public SAF isChildDocument API to confirm each parent-child relation.
On Android 7–9 the folder picker is not offered and the screen points to
**Selecionar arquivos**, which creates a flat ZIP. Direct calls to the folder
compressor are rejected before touching providers or cache. Extraction and
existing file-based compression remain unchanged. No reflective or hidden API
fallback is used. The API 28 regression is covered by
`SafeZipFolderAndroidCompatibilityTest.kt`; manually verify the help text and
that the flat ZIP picker still works on that version.
