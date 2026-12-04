# Smart download discovery comparison

Compared the public Maglev repository (`Kaos599/Maglev`, checkout `6a34bc2`) with ReiVex (`reinansantos9090-debug/ReiVex`) on 2026-12-04, limited to browser discovery and smart-download review.

Maglev's browser keeps a visible `Files · N` entry point in `app/browser.tsx` and opens `components/browser/FoundTray.tsx` for the current page's found items. The tray adds file-type filters, per-item details, removal, clearing, and a scan-again action. Its `FoundClassifier.kt` also classifies an extensionless network resource when the request advertises audio/video and carries a Range header; it suppresses `.ts` network entries after an HLS playlist has been seen. ReiVex already has a different detector in `BrowserMediaCapture.kt`: it considers visible player sources, explicit download links, and eligible GET response metadata, then keeps bounded candidates in `BrowserMediaShelf`. `DownloadBrowserActivity.kt` shows file-type filters and source labels after the user opens its detected-download picker.

Two gaps were addressed. ReiVex collected page options while the picker was closed, but only refreshed its displayed candidates when the user opened the picker, so the toolbar gave no indication that reviewable options were available. Also, generic binary responses to extensionless media URLs were not eligible, even when the page had requested an explicit audio/video byte range.

The toolbar keeps the same entry point and explicit review flow. Passive observations are coalesced for 150 ms, the candidate count updates immediately when the picker opens, and an accessible badge reports the count. A five-second refresh also removes expired observations from the count while the page is idle. For extensionless candidates, ReiVex now requires an already observed successful GET response with status 206, an explicit audio/video `Accept`, a well-formed matching request `Range` and response `Content-Range`, and a consistent partial `Content-Length` when present. This happens in the existing fetch/XHR response observer; it does not send a probe or replay the request. A generic response type is accepted only with that combined evidence.

For `.ts` resources, the observer suppresses passive media responses only when the exact absolute URL, including its signed query, appears as a segment in a loaded HLS media playlist. Candidate identity and deduplication retain the full URL and query. Selecting an option still opens ReiVex's existing download offer for the user's review; discovery never starts a transfer. The count is in-memory state scoped to the keyed browser page, and existing navigation and disposal paths clear the shelf. No private-session code, cookies, network probing policy, or download authorization changed.

## Validation

- `BrowserDiscoveryBadgeTest` covers the empty, singular, plural, capped visual count, exact accessibility label, and home-page cases.
- `BrowserMediaOptionTest` checks the range-observed candidate policy.
- `browser-media-capture.test.cjs` adds fetch/XHR cases for valid and invalid range evidence and exact signed HLS segment suppression, alongside explicit download-link review and unsafe-response cases.
- Tests were added but not started here because the coordinating agent had already launched the shared suite.
- The Android app was not launched on a device or emulator in this task, so the toolbar badge was not visually verified end to end.
