# Data safety form answers
- Does the app collect or share any required user data types? **No.**
- Is all user data encrypted in transit? N/A: app has no network access (no INTERNET permission).
- Can users request data deletion? Yes, in-app "Delete all data" (Profile) or uninstall. No server-side data exists.
- Data collected / shared: **None** (all content stays on-device; no SDKs, analytics or ads).

## Permission declarations (if asked)
- POST_NOTIFICATIONS: notify when a sealed letter is ready.
- RECEIVE_BOOT_COMPLETED: re-arm delivery after reboot/update/time-zone change.
- RECORD_AUDIO: optional voice-note attachments, stored encrypted on-device only. Microphone feature is optional (`required=false`).
- VIBRATE: notification vibration.
No exact-alarm, foreground-service, location, contacts, storage or INTERNET permissions.

## App access / other declarations
- App access: all functionality available without login.
- Ads: none. Government app: no. Financial features: no. Health: no.
- Data safety "Security practices": data encrypted at rest on device (say so; "encrypted in transit" N/A).
