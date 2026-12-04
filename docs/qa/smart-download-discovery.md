# Smart download discovery comparison

Compared the public Maglev repository (`Kaos599/Maglev`, checkout `6a34bc2`) with ReiVex (`reinansantos9090-debug/ReiVex`) on 2026-12-04, limited to browser discovery and smart-download review.

Maglev's browser keeps a visible `Files · N` entry point in `app/browser.tsx` and opens `components/browser/FoundTray.tsx` for the current page's found items. The tray adds file-type filters, per-item details, removal, clearing, and a scan-again action. ReiVex already has a different, more response-aware detector in `BrowserMediaCapture.kt`: it considers visible player sources, explicit download links, and eligible GET response metadata, then keeps bounded candidates in `BrowserMediaShelf`. `DownloadBrowserActivity.kt` shows file-type filters and source labels after the user opens its detected-download picker.

The gap was discoverability: ReiVex collected page options while the picker was closed, but only refreshed its displayed candidates when the user opened the picker. The existing toolbar gave no indication that the page already had reviewable options.

The change keeps the same toolbar entry point and explicit review flow. New observations now refresh its candidate list, and an accessible badge reports the number of options; passive updates are grouped in 150 ms windows, while an explicit tap refreshes immediately; a five-second refresh also removes expired observations from the count while the page is idle. Selecting an option still opens ReiVex's existing download offer for the user's review; discovery never starts a transfer. The count is in-memory state scoped to the keyed browser page, and the existing navigation and disposal paths clear the shelf. No private-session code, cookies, network probing policy, or download authorization changed.

## Validation

- `BrowserDiscoveryBadgeTest` covers the empty, singular, plural, capped visual count, exact accessibility label, and home-page cases.
- `browser-media-capture.test.cjs` covers current browser capture behavior, including explicit download-link review and rejecting unsafe or non-file responses.
- The Android app was not launched on a device or emulator in this task, so the toolbar badge was not visually verified end to end.
