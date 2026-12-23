# This folder is no longer required

As of the LOCAL NETWORK architecture change, the Android app itself hosts
the web server and signaling (see `app/src/main/java/.../LocalWebServer.kt`,
`LocalServerService.kt`, and `SignalingHub.kt`).

You do **not** need to run `node server.js` on a laptop for the two-phone
demo described in the project README anymore.

This folder (and the old `browser/` folder, which has been superseded by
`app/src/main/assets/www/`) is kept only for reference / in case you want an
optional laptop-hosted fallback in the future. It is safe to delete both if
you don't need that fallback.
