# 2026-12-08 Library downloads failing (user screenshot)

Screenshot: `2026-12-08-library-download-failures.jpg` (sent by Jai on WhatsApp, Dec 8 18:14 IST).
Shows: "Download failed. Tap to retry", "Could not resolve audio. Tap to retry" (Paattum Naane, Isai Thamizh Nee Seida),
Believer stuck at 10%, other songs queued behind it (one transfer at a time).

Causes found in DownloadManager:
- Audio lookup was tried once with no retry, and only the first stream URL was ever used.
- The whole file was one long request; YouTube throttles/stalls those, so a transfer sat at a low percent and blocked the queue.
- Any single network error failed the download outright.

Fix: lookup retried 3x; every stream URL tried, then a fresh lookup; download in 4 MB ranges, each retried in place.
