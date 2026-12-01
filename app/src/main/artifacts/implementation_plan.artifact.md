# Fix Translation Model Download "No Effect" Issue

The translation model download issue is primarily caused by logical blocks in the `TranslationModelManagementCoordinator` that ignore user interactions (download/delete) while a background refresh is in progress. Additionally, the refresh itself was blocked if any download was active, preventing state updates.

## Proposed Changes

### [Translation Domain]

#### [MODIFY] [TranslationModelManagementCoordinator.kt](file:///Users/panda/三方项目/AIBrowser/app/src/main/java/com/leapsea/aibrowser/domain/translation/TranslationModelManagementCoordinator.kt)

- Allow `download()` and `delete()` operations even when `refreshing` is true. The concurrent updates will be handled by the atomic `state` update mechanism.
- Allow `refresh()` even when downloads or deletions are in progress. This allows the UI to update the status of other models while one is being processed.
- Ensure that the `refresh()` result preserves the current `downloadingLanguageTags` and `deletingLanguageTags` instead of potentially being blocked or having stale interactions.

### [Translation Data]

#### [MODIFY] [MlKitTranslationModelManager.kt](file:///Users/panda/三方项目/AIBrowser/app/src/main/java/com/leapsea/aibrowser/data/translation/MlKitTranslationModelManager.kt)

- Canonicalize language tags using `TranslateLanguage.fromLanguageTag` to ensure consistency between app-level tags and ML Kit internal representation.
- Add logging (via `Result` or internal mechanisms if available) to help diagnose ML Kit specific failures like missing Google Play Services or network condition mismatches.

## Verification Plan

### Automated Tests
- Run `TranslationModelManagementCoordinatorTest.kt` to ensure concurrent operations no longer block each other.
- Add a test case for `download()` during `refresh()`.

### Manual Verification
1. Open Settings -> Translation.
2. Immediately click "Download" for a language (before the "Checking..." status disappears).
3. Verify that the UI transitions to "Downloading" state.
4. Verify that the download completes and the UI updates to "Downloaded".
5. Test downloading on cellular when "Wi-Fi only" is enabled, verify it stays in "Downloading" (pending) and doesn't crash.
