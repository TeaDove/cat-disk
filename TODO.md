# Cat Disk roadmap

Cat Disk helps users see what occupies storage, organize files into predictable locations, and reclaim space
while protecting the files they want to keep.

1. **Ship one app for macOS, Windows, and Android.**
   - Share the catalog, rules, and common workflows in one Kotlin project using Kotlin Multiplatform and
     Compose Multiplatform. Use platform-specific access for storage, permissions, and packaging.
   - Deliver a release APK for Android and desktop installers with a bundled Java runtime for macOS and Windows.
   - Let each device map collections to local folders. Show the storage covered by the scan and any unavailable
     areas, especially on Android.

2. **Make an interactive disk map the starting screen.**
   - Draw a sunburst chart whose sectors are proportional to file and folder sizes. Click or tap a sector to
     drill into it, and use breadcrumbs to move back up.
   - Show sizes and file counts, surface the biggest items, and show how much storage is used and free on the
     selected volume. Open a file review directly from a sector.
   - Offer a physical folder view and a view by organization status. Show how much space holds organized files,
     items awaiting review, protected files, and cleanup candidates. Count each file once in storage totals.
   - Show the map as storage is scanned. Run content classification for the sources or groups selected for review.

3. **Turn Downloads and other incoming folders into a review queue.**
   - Let users select sources such as Downloads, messaging exports, camera media, scan imports, and project folders.
     Sort and filter by type, size, date, and review status.
   - Inventory photos, videos, screenshots, PDFs, documents, APKs, torrent files, and other items. Read ordinary
     metadata locally, including titles and file lists from torrent files and text from readable documents.
   - Suggest a destination for each group. Let users choose real folders for collections and save confirmed
     source-to-destination rules for future imports. Hold uncertain items for review.

4. **Classify photos and screenshots locally.**
   - Suggest broad, editable labels such as cars, meter readings, screenshots, documents, and other content.
     Allow multiple labels and let users correct or confirm a group before applying an action.
   - Treat car-sharing and film provenance as context. Use source folders, import batches, metadata, or user
     confirmation to establish it. Keep ambiguous items in the review queue.
   - Evaluate a lightweight image-and-text model such as EmbeddingGemma 2 Text-Vision for tagging and search.
     Offer a heavier local model such as Gemma 4 E2B as an optional download for selected descriptions.

5. **Classify and summarize videos locally.**
   - Sample four frames at fixed positions across a video. Show the sampled thumbnails and combine their labels
     into a short summary of the visible content.
   - Keep multiple scene labels and offer a more detailed review when the sampled frames disagree.
     Let users prioritize videos by their contribution to storage use.

6. **Apply batch actions from one review screen.**
   - Preview selected files and proposed actions, allow individual exclusions, and confirm the batch before
     applying it. Support marking files to keep, moving, renaming, compressing, archiving, and sending eligible
     items to the trash.
   - Preview old and new paths, preserve the original extension unless the format changes, and block overwrites.
     Keep an operation history that supports undo for moves and renames.
   - Report bytes organized and bytes reclaimed separately. Distinguish the estimated space to recover after
     emptying the trash from space that is already free.

7. **Protect irreplaceable files throughout the app.**
   - Flag personal documents and identity records for local review. Allow users to protect individual files
     or folders, and retain protection when items move or are renamed.
   - Make deletion unavailable for protected files, including through batch actions and deletion of a containing
     folder. Allow preview and confirmed moves into a selected personal archive.
   - Keep protected files and suspected sensitive documents on the device. Offer local text extraction or OCR
     for their review.

8. **Support the initial photo cleanup workflows.**
   - **Meter readings.** Review the group, exclude anything to keep, and send selected unprotected files to trash.
   - **Screenshots.** Prioritize old or large items and let users manually select which ones to keep or remove.
   - **Car-sharing photos.** After confirming the group, use the capture date. Offer deletion for photos older
     than one year. Offer compression or archiving for photos up to one year old. Review uncertain dates separately.
   - **Other old car photos.** Offer a separate archive with preview and confirmation.

9. **Compress and archive media.**
   - Compare the original with a smaller JPEG where appropriate. Show quality and size before applying a change,
     and preserve the original format when fine text or visual details need it. Preserve reliable capture
     metadata and the original frame order.
   - Create ZIP archives for keeping files together. Support transfer to a chosen destination or other storage,
     and verify the archive is readable with the expected files before offering to remove eligible local originals.
   - Show the measured savings. A move or archive on the same volume may reorganize files without freeing space.

10. **Collect film scans and give files readable names.**
    - Gather film photos from multiple folders into one user-selected collection and group them by roll when
      the source or user confirms the grouping. Preserve frame order and reliable capture dates.
    - Offer editable names based on available dates, roll and frame numbers, and short descriptions. Apply the
      same preview-based batch renaming to ordinary photos, videos, downloads, and other supported files.
    - Keep uncertain dates or descriptions for review and show proposed names alongside the originals.

11. **Identify recoverable project files on desktop.**
    - Show the space taken by source, binaries, build outputs, caches, downloaded dependencies, and other
      local data. Offer cleanup of confirmed reproducible items as a separate action.
    - Before offering to remove a whole Git checkout, verify that the needed history is available remotely
      and look for local commits, branches, tags, stashes, uncommitted changes, and untracked or ignored files.
      Show what still needs review when recovery cannot be verified.

12. **Offer opt-in GPT analysis for difficult files.**
    - Use local metadata, text extraction, OCR, and image analysis for the normal workflow. For an explicitly
      selected eligible file, offer to send a previewed excerpt, page, or image through the OpenAI API.
    - Let users configure API access, preview the expected cost, and limit spending per run. Track usage and
      stop submitting work when the configured budget is reached. Keep protected or suspected sensitive
      documents on the device.

13. **Make previous decisions reusable.**
    - Support search by content as well as file name and path.
    - Use confirmed labels, destinations, and keep decisions to suggest future actions. Let users inspect
      and edit saved rules, and confirm batches before applying destructive actions.

14. **Validate the first usable release on all three platforms.**
    - Start with the disk map, local photo grouping, a review queue, protected items, and batch actions for
      confirmed moves and eligible trash operations.
    - On desktop, organize a Downloads sample, collect one film roll while preserving frame order, and inspect
      one large project. On Android, find the biggest visible groups and review a batch of photos.
