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

## For the developer

- Plain Java, no libraries. The website address is `HOST` in `MainActivity.java`.
- The website talks to the app through `window.LaundryApp` (`version()`, `hasCallAccess()`,
  `askCallAccess()`, `getCalls(numbersJson, sinceMs)`); see `public/js/calls.js` in the website repo.
- GitHub Actions builds every push. To publish a new version: on GitHub, Releases > Draft a new release, new tag like `v1.1`, Publish.
  The Release appears with `LaundryStaff.apk` attached.
- Releases are signed with the key in the repository secrets `KEYSTORE_B64`, `KEYSTORE_PASSWORD`,
  `KEY_ALIAS`, `KEY_PASSWORD`. Keep a copy of that key: without it, new versions can't update installed apps.
