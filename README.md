# Laundry Staff app (Android)

The phone app for the shop's **Runners** and **Ironmen**. It opens the staff pages of the shop's
website (https://laundry-site.vighnesh-anoop-cs.workers.dev) and keeps them signed in, so they
don't need a browser. Anything changed on the website shows up in the app straight away.

## Install it on a staff phone

1. On the phone, open **https://github.com/vigy01218/laundry-staff-app/releases/latest**
2. Tap **LaundryStaff.apk** to download it.
3. Open the downloaded file. If the phone says it can't install apps from this source, tap
   **Settings**, switch on **Allow from this source**, then go back and tap **Install**.
4. Open **Laundry Staff** and sign in with the email and password the shop gave you.

To update, do the same steps with the newest release. It installs over the old one and keeps you signed in.

## Call records (runners)

When a runner opens the app, it asks: **"Allow Laundry Staff to access your phone call logs?"**
Tap **Allow**. The shop then sees in each order whether the customer was called, when, and for how long.

- Only calls with **this runner's customers** are sent. The website tells the app which numbers those are.
  Personal calls never leave the phone.
- Calls on WhatsApp are not in the phone's call list, so they can't be seen. Use the normal **Call** button.
- If a runner taps "Don't allow", the runner page keeps a yellow box with an **Allow** button.

## Order alerts (runners)

From version 1.1 the app shows alerts on the phone, even when the app is closed:

- **New pickup: order #49** when a new order is given to the runner (with the pickup day and time).
- **Order #49 is ready** when the Ironman finishes it: collect it from the shop and deliver it.
- **Collect ₹X today** every morning at 9 if customers who chose "pay later" still owe money.

From version 1.2 the phone **says "New order to pickup"** out loud (twice) for a new pickup, instead of the
usual alert sound, and an Ironman hears "New order to iron" when the shop gives them an order. It uses the phone's
own text-to-speech and the notification volume. If the phone has no text-to-speech, it plays the usual sound.

The first time, the runner page shows a yellow box **"Please turn on order alerts"**. Tap **Turn on alerts**, then **Allow**.
Tapping an alert opens the app. The shop owner can check each runner's phone in **Admin > Staff > Send a test alert**.

Alerts go through Firebase Cloud Messaging (free). The Firebase settings file is the repository secret
`GOOGLE_SERVICES_JSON` (the whole `google-services.json`), so it is not in this public repository. Without
that secret the app still builds and works, just without alerts. The website needs the matching
`FIREBASE_SERVICE_ACCOUNT` secret in Cloudflare (see FIREBASE-SETUP.md in the website repository).

## For the developer

- Plain Java. The only library is Firebase Cloud Messaging (order alerts). The website address is `HOST` in `MainActivity.java`.
- The website talks to the app through `window.LaundryApp` (`version()`, `hasCallAccess()`,
  `askCallAccess()`, `getCalls(numbersJson, sinceMs)`, `pushSupported()`, `pushToken()`, `hasPushAccess()`,
  `askPushAccess()`); see `public/js/calls.js` and `public/js/push.js` in the website repo. The app fires
  `laundryapp-permission`, `laundryapp-resume`, `laundryapp-pushtoken` and `laundryapp-push` window events.
- GitHub Actions builds every push. To publish a new version: on GitHub, Releases > Draft a new release, new tag like `v1.1`, Publish.
  The Release appears with `LaundryStaff.apk` attached.
- Releases are signed with the key in the repository secrets `KEYSTORE_B64`, `KEYSTORE_PASSWORD`,
  `KEY_ALIAS`, `KEY_PASSWORD`. Keep a copy of that key: without it, new versions can't update installed apps.
