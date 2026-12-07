# Android 21.x ChangeLog

[Migration Guides](https://github.com/urbanairship/android-library/tree/main/documentation/migration)

[All Releases](https://github.com/urbanairship/android-library/releases)

## Version 21.3.0 - December 7, 2026

Minor release that adds manual automation triggers and a callback for displayed in-app messages and Scenes, and fixes several issues.

### Changes
- Added manual automation triggers. Call `InAppAutomation.incrementManualTrigger(name)` to count toward a `manual` trigger's goal from your app's own code.
- Added `InAppMessaging.messageDisplayedEvents`, which emits each time an in-app message or Scene becomes visible.
- Improved D-pad and TalkBack support in Scenes and embedded views.
- Fixed `disable_back_button` being ignored on modal Scenes since 20.2.0.
- Fixed `uairship://run-actions` links dropping actions when an action value contained `=`.
- Fixed `MessageView` showing a previous message's load error when it loads a new message.
- Fixed the deprecated `Message.markUnread()` saving the message as read.
- Fixed several Scene layout issues, including RTL layouts, auto-height pagers, stack images, and backgrounds drawn under borders.
- Hardened against crashes due to disk I/O errors or a corrupted automation database.

## Version 21.2.0 - November 13, 2026

Minor release that fixes several crashes and ANRs and improves D-pad and TalkBack support in Scenes.

### Changes
- Added message list state and actions to `MessageCenterListState`
- Fixed several crashes and ANRs
- Improved D-pad and TalkBack support in Scenes
- Fixed several Scene layout and rendering issues

## Version 21.1.0 - October 22, 2026

Minor release that adds suspending actions, email open and click tracking consent, along with security hardening, Scene layout fixes, and reporting improvements.

### Changes
- Added `SuspendingAction`, a base class for actions implemented as suspend functions, along with `Action.runSuspending`. `CancelSchedulesAction`, `LandingPageAction`, and `ScheduleAction` now extend it.
- Added open and click tracking consent to `EmailRegistrationOptions` via `TrackingConsent`, and the matching opt-in and opt-out dates on `ContactChannel.Email.RegistrationInfo.Registered`.
- Added AI Debug screens for in-app message suppression and Scene text input.
- Fixed several Scene layout, sizing, and placement issues, including modal margins, banner and embedded sizing, decimal and large percentage sizes, and smoother pager page transitions.
- Fixed the first page change in a Scene pager skipping its animation, which could leave the Next button disabled while a text input had focus.
- Fixed Scenes displayed from a push not including the Scene's reporting context in their in-app events.
- Native Message Center Scene events now report the message's reporting context, including its message ID and campaign categories.
- Scene form result events now include the registration options used for email and SMS inputs that registered a channel.
- Message Center user tokens are now stored in the Android Keystore.
- Credentials and request bodies are no longer written to the log.
- Added a warning log when a link in an Airship web view uses a URL scheme the web view can't open.

## Version 21.0.3 - October 5, 2026

Patch release that fixes several issues. Apps that use Compose Message Center or legacy banners, or that depend on Firebase Performance Monitoring should update to this version or later.

### Changes
- Fixed a black frame and web view error handling in the Compose Message Center message screen
- Fixed legacy banner slide animations and display durations
- Fixed a crash when Firebase Performance Monitoring throws while Airship closes a network connection

## Version 21.0.2 - September 18, 2026

Patch release with additional Scene layout fixes and an asset cache hardening fix. Apps that use Scenes should update to this version or later.

### Changes
- Fixed Scene layout and image sizing issues affecting rows and containers that mix fixed-, percent-, and auto-sized content
- Hardened Scene asset caching against cache identifiers that could resolve outside the cache directory

## Version 21.0.1 - September 16, 2026

Patch release with a few Scene layout and sizing fixes. Apps that use Scenes should update to this version or later.

### Changes
- Fixed some layouts with percent- or ratio-sized content rendering with the wrong sizes
- Fixed pager indicator dots not appearing when a footer row was too narrow to fit them at their default size

## Version 21.0.0 - September 14, 2026

SDK 21.0 raises the minimum SDK to 26, moves public timestamps and durations to `java.time.Instant` and `kotlin.time.Duration`, brings on-device AI to Scenes and in-app experiences, adds Compose banner and embedded carousel hosts, and tightens the public API surface across every module. See the [Migration Guide](https://github.com/urbanairship/android-library/blob/main/documentation/migration/migration-guide-20-21.md) for details.

### Changes
- `minSdk` is now 26 (Android 8.0), and the SDK builds against `compileSdk` 36 with Kotlin 2.2.20 and JDK 17.
- Migrated public timestamps from `Long`/`Date` to `java.time.Instant` and durations from `Long` to `kotlin.time.Duration`. Every `Duration`-typed member ships a Java-friendly counterpart. JSON, wire formats, and persisted values are unchanged.
- Tightened the public API surface across all modules with `@RestrictTo`, which now also covers nested types and overrides. The layout module in particular went from 235 accidentally-public declarations to 9. A few APIs that were always meant to be public — `AirshipInputValidation.Request`, `ChannelType`, `InAppMessageColor`, and the custom view APIs — are no longer flagged as restricted.
- Added binary compatibility validation, so the public API of every module is now dumped to `api/` and checked in CI.
- Changed `PushProvider.getRegistrationToken` and `PushManager.performPushRegistration` to suspend functions. Custom `PushProvider` implementations must update their overrides.
- Removed the deprecated `PushManagerExtensions`. Both extensions are now members on `PushManager`.
- Renamed the layout event types on `EventType` and `EventAutomationTriggerType` from `IN_APP_*` to `LAYOUT_*`, since they are emitted by Scenes rather than only by in-app messages. `IN_APP_DISPLAY` and `IN_APP_RESOLUTION` keep their names. Reporting values sent to Airship are unchanged.
- Enabled `-Xconsistent-data-class-copy-visibility`, so `copy()` on `AutomationSchedule.ScheduleData.Deferred` and `EmbeddedViewItem` is no longer public.

#### On-Device AI
- Added on-device AI support for three usages, reached through `Airship.ai`: in-app message suppression, embedded view selection, and Scene text-input inference. Apps supply their own model by implementing `ModelAdapter`; prompts and context stay on the device, and app-supplied context is never sent to Airship.
- Added the `PrivacyManager.Feature.ON_DEVICE_AI` privacy manager feature gating on-device AI. It is included in `Feature.ALL`, but apps that enable an explicit set of features must add it or `Airship.ai` will behave as though no model were configured.

#### Scenes
- Added six `Permission` values — `APP_TRACKING_TRANSPARENCY`, `CAMERA`, `MICROPHONE`, `BLUETOOTH`, `PHOTO_LIBRARY`, and `CONTACTS` — for the Composer's new system-permission action.
- Added the `stack_image_view` view type and `redact_input` support for text input form fields.
- Let a modal's or banner's entrance and exit use different transition effects, matching web.
- Fixed a broad set of layout and sizing issues, including percent- and ratio-sized children under auto-sized parents, media sizing, pager indicator dot sizing, scroll viewport handling, banner placement parsing, and label text clipping and truncation. Verify your live Scenes after upgrading.
- Fixed label icon placement and gaps to resolve from the layout's start/end and the locale's direction, so `icon_start` is correct in RTL.
- Fixed score items and animated icon drawables not always starting.

#### Embedded Views
- Added `AirshipEmbeddedCarousel`, a Compose carousel container for embedded content.
- Added `filterInstances` to `AirshipEmbeddedView` and `AirshipEmbeddedViewGroup`, a predicate that decides which pending instances are eligible. `selection` still decides order.
- Added `AirshipEmbeddedSelection.ByAi`, which ranks pending content with an on-device model and falls back to priority, a comparator, or an instance list.
- Changed `AirshipEmbeddedSelection.ByInstanceId` to take an ordered list of instance IDs rather than one. It is now an allow-list — pending content that isn't named is excluded rather than ordered last.
- Fixed `AirshipEmbeddedInfo.priority` always reporting `0`, which made comparators that sort on it a no-op and made observer filters that test it match everything. `AirshipEmbeddedInfo` also gains `contentDescription`.

#### In-App Automation
- Added `InAppMessagingInterface.onCheckSuppression`, an app-side callback that can suppress a message before it displays and choose how the miss is reported.
- Added `AirshipBannerHost`, a Compose host for in-app message banners, with `rememberAirshipBannerHostState`.
- Changed display limit calculation to use a display ledger, with retention and compaction, and fixed limit enforcement gaps for shared display groups and penalized attempts. Shared-group pooling is behind an explicit opt-in.
- Added Experiment Groups variant control and miss resolution, and `audience_subset_overrides` support in audience hashing.
- Let a deferred response specify its audience miss behavior.
- Improved parse error handling, so a malformed schedule or payload from one source no longer prevents the rest from being parsed.

#### Message Center
- Added localized accessibility strings.
- Fixed message date formatting.

#### Preference Center
- Added support for embedding the Compose Preference Center in wrap content parents.
- Fixed XML Preference Center edge-to-edge insets.

#### Feature Flags
- Added a public `FeatureFlagManager.waitRefresh`, with a `waitRefreshPendingResult` counterpart for Java callers.

### Other Fixes
- Fixed remote data status not always updating as expected after a refresh.
- Hardened Live Update notification `PendingIntent`s.
- Fixed `PushMessage.isExpired` throwing on an out-of-range expiration.
- Fixed an inverted delay comparison in `EventManager.scheduleEventUpload`.
- Fixed `info.isChecked` not being set in accessibility delegates.

